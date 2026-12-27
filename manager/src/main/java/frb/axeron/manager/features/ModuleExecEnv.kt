package frb.axeron.manager.features

import android.content.Context
import frb.axeron.api.Axeron
import frb.axeron.manager.features.linkmount.LinkMount
import frb.axeron.manager.features.linkmount.LinkMountEngine
import frb.axeron.manager.features.security.Security
import frb.axeron.manager.features.security.SecurityEngine
import frb.axeron.manager.features.shimmount.ShimMount

/**
 * 【v5.9】点击运行与 WebView 的统一模块运行环境前缀。
 *
 * 和安装期 customize.sh 注入（functions.sh）与 Igniter 常驻脚本同一套：
 *  - ShimMount：LD_PRELOAD=libaxmmap.so + AXM_WRITE/AXM_MAP/AXM_BINDER_MAP + PATH + AXM_ID/RULES/ENGINE
 *  - LinkMount：PATH=linkmount/bin:$PATH + AXM_ID/RULES/ENGINE（无 LD_PRELOAD）
 *  - 全局安全设置：LD_PRELOAD 前置 libsec.so + AXM_SEC_POLICY + PATH=security/bin:$PATH
 *
 * 拼接顺序固定：**挂载层（ShimMount 优先，否则 LinkMount）→ 安全层**。
 * 安全层放最后，才能让安全 .so 与安全 bin 排到 LD_PRELOAD / PATH 最前
 * （顺序反了会让 ShimMount 先改写被禁路径，安全层就漏拦）。
 *
 * 【v6.0 · Bug2 / Bug3】判定统一走各层的 isActive(context)：
 * prefs（界面状态）+ 磁盘 marker + 关键文件 + isSupported() 同时成立才算生效。
 *  - Bug2：prefs 与 marker 不一致时，注入端按同一把尺子判，避免「界面开着但注入不到」；
 *  - Bug3：isActive 已含 isSupported()，root 模式下安全层同样不注入。
 *
 * 只在各层真正生效时输出；都没生效时返回空串，行为与原来一致。
 */
object ModuleExecEnv {

    /** 运行前缀（挂载层 → 安全层）。各层都没生效时返回空串。 */
    suspend fun prefix(context: Context, dirId: String): String {
        val sb = StringBuilder()
        var mountEmitted = false
        // ShimMount 与 LinkMount 互斥（开关侧另一个开着时会拒绝打开），这里按 ShimMount 优先判断。
        if (ShimMount.isActive(context)) {
            sb.append(ShimMount.envPrefix(dirId))
            mountEmitted = true
        } else if (LinkMount.isActive(context)) {
            sb.append(LinkMount.envPrefix(dirId))
            mountEmitted = true
        }
        if (Security.isActive(context)) {
            // 【v6.0 · Bug1】安全层单独生效时，挂载层没有给 AXM_ID（安全层假值会落到共享
            // view._.tsv），这里补齐本模块 ID，让假值按模块分开存。
            if (!mountEmitted && dirId.isNotBlank()) {
                sb.append("export AXM_ID=").append(LinkMountEngine.quoteForShell(dirId)).append("; ")
            }
            sb.append(Security.envPrefix())
        }
        return sb.toString()
    }

    /**
     * 【v6.0 · Bug2】App 启动同步：prefs（界面状态）→ 磁盘 marker（注入端唯一判据）。
     *
     * 只对 adb 模式生效（root 模式下三层都被 isSupported() 挡住，不动磁盘）。
     * 单层失败只写日志、不冒泡，避免拖垮冷启动。
     */
    suspend fun syncOnStartup(context: Context) {
        runCatching { ShimMount.syncSwitchWithMarker(context) }
        runCatching { LinkMount.syncSwitchWithMarker(context) }
        runCatching { Security.syncSwitchWithMarker(context) }
    }

    /**
     * 【v6.0 · Bug2 补充】【v6.1 · Bug7】切到 root 模式前，先关掉只支持 adb 的层
     * （ShimMount / LinkMount / 全局安全设置 Security）。
     *
     * 必须在 server 变成 root **之前**调用：disable() 内部要 ensureDeployed，
     * 而它依赖 isSupported()（adb 模式）。关不掉（binder 不在 / disable 失败）返回 false，
     * 调用方应中止身份切换并提示，避免留下半关状态。
     *
     * 【v6.1 · Bug7】Security 同样是 adb-only：不关的话切 root 后 prefs 仍为 true，
     * 界面状态和实际不一致，切回 adb 时还会自动生效 —— 所以这里一并关闭。
     *
     * 注：Axeron.getPlugins() 出错时返回空列表而不是 null，所以先用 Axeron.pingBinder()
     * 判断 binder 是否可用，再取模块列表。
     */
    suspend fun disableMountLayersBeforeRoot(context: Context): Boolean {
        val needShim = ShimMount.isSupported() && ShimMount.isEnabled(context)
        val needLink = LinkMount.isSupported() && LinkMount.isEnabled(context)
        val needSec = SecurityEngine.isSupported() && Security.isEnabled(context)
        if (!needShim && !needLink && !needSec) return true
        val binderAlive = runCatching { Axeron.pingBinder() }.getOrDefault(false)
        if (!binderAlive) return false
        val plugins = runCatching { Axeron.getPlugins() }.getOrNull() ?: return false
        if (needShim) {
            val outcome = runCatching { ShimMount.disable(context, plugins) }.getOrNull() ?: return false
            if (!outcome.ok) return false
        }
        if (needLink) {
            val outcome = runCatching { LinkMount.disable(context, plugins) }.getOrNull() ?: return false
            if (!outcome.ok) return false
        }
        if (needSec) {
            val outcome = runCatching { Security.disable(context) }.getOrNull() ?: return false
            if (!outcome.ok) return false
        }
        return true
    }

    /**
     * 【外层双引号转义】只用于 execWithIO / execWithIOFuture 的调用点。
     *
     * 它们最终把整条命令写进 `<busybox> sh -c "<命令>"`：外层 shell 会先展开双引号里的
     * `$VAR`、`$(...)`、反引号与 `\`。不转义的话：
     *  - 前缀里 `export PATH=安全bin:$PATH` 先被外层用「旧 PATH」展开；
     *  - 后面的 `export PATH=模块bin:$PATH` 同样用旧 PATH → 前面注入的 security / 挂载 bin 被覆盖；
     *  - `$?`、`$RES` 也被外层提前吃掉 → action 的退出码丢失。
     *
     * `execAsShell`（argv 直传、没有外层 sh）不要用：会把 `\$` 原样留给内层 shell。
     */
    fun forExecWithIO(cmd: String): String = cmd
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\$", "\\\$")
        .replace("`", "\\`")
}
