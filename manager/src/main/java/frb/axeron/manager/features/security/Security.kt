package frb.axeron.manager.features.security

import android.content.Context
import android.util.Log
import frb.axeron.manager.features.linkmount.LinkMountEngine

/**
 * 全局安全设置（独立安全层）的 App 侧入口：开关、策略模型、注入前缀。
 *
 * 开关口径与 ShimMount 一致：SharedPreferences 是界面状态，`security/enabled`
 * 标记文件才是注入端的唯一判据（`on` 落标记 + 生成 bin，`off` 删标记 + 删 bin）。
 */
object Security {
    private const val TAG = "Security"
    private const val PREF = "security"
    private const val KEY_ENABLED = "enabled"

    /** 一次操作的结果（与 ShimMount.Outcome 同形）。 */
    data class Outcome(val ok: Boolean, val message: String? = null)

    /** 界面侧开关（与标记文件同步由 enable/disable 完成）。 */
    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    private fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    /**
     * 注入用环境前缀：LD_PRELOAD（文件层）+ PATH（命令层）。
     *
     * 顺序硬约束（方案实测）：
     *  - `LD_PRELOAD` 里安全层 .so 必须排最前（先看用户原始路径，再交给 ShimMount 的映射层，
     *    否则映射后的路径不命中策略）；
     *  - `PATH` 里安全 bin 必须排在最前（安全 bin → ShimMount/LinkMount bin → 系统）。
     *
     * 两者都是「前置」：调用方要把它放在 ShimMount / LinkMount 的前缀**之后**再拼接
     * （后执行的前置 → 最终排最前）。LD_PRELOAD 用 `${LD_PRELOAD:+ $LD_PRELOAD}` 自拼接，
     * 所以同样必须在挂载层已经 export 之后执行。
     *
     * 库文件只在开关打开时才部署（关 = 引擎 off 会删掉 $BASE/lib）；
     * 这里再加一层 `[ -f 库 ]` 保护：库缺失时 bionic 会直接报错起不来，不能盲目挂。
     * 开关关着时不要拼（调用方判断）。
     */
    fun envPrefix(): String {
        val lib = LinkMountEngine.quoteForShell(SecurityEngine.LIB)
        val policy = LinkMountEngine.quoteForShell(SecurityEngine.POLICY)
        return buildString {
            // 【v5.8】加载自检：带 LD_PRELOAD 起一个最小 shell 能成功才挂
            // （坏库会让带 LD_PRELOAD 的 sh 全部起不来 —— emulated TLS 事故的兜底）。
            append("if [ -f ").append(lib).append(" ] && LD_PRELOAD=").append(lib)
                .append(" /system/bin/sh -c : >/dev/null 2>&1; then export LD_PRELOAD=").append(lib)
                .append("\${LD_PRELOAD:+ \$LD_PRELOAD}; export AXM_SEC_POLICY=").append(policy)
                .append("; fi; ")
            append("export PATH=").append(LinkMountEngine.quoteForShell(SecurityEngine.BIN))
                .append(":\$PATH; ")
        }
    }

    /**
     * 【v6.0 · Bug2】【v6.1 · Bug1】注入端判据：磁盘标记 `enabled` + 命令层包装器 `bin/cmd` 都在。
     *
     * App 的 uid 进不去 shell 的 user_de 目录（700），只能借 shell 通道 stat。
     *
     * 【v6.1 · Bug1】三态返回值：
     *  - null  = 通道不可用 / 命令失败（状态未知，调用方不得据此改写界面状态）；
     *  - true  = 就绪（标记与关键文件都在）；
     *  - false = 通道可用但标记/文件缺失。
     */
    private suspend fun markerReady(): Boolean? {
        val q = { s: String -> LinkMountEngine.quoteForShell(s) }
        val cmd = "if [ -f " + q(SecurityEngine.ENABLED) + " ] && [ -x " + q(SecurityEngine.CMD) +
                " ]; then echo SEC_READY; fi"
        val r = LinkMountEngine.shell(cmd, 8_000L)
        if (r.isFailure) return null
        return (r.getOrNull() ?: "").contains("SEC_READY")
    }

    /**
     * 【v6.0 · Bug2 / Bug3】注入端统一判定：
     * prefs（界面状态）+ marker + 关键文件 + isSupported() 同时成立才算生效。
     *
     * UI 侧仍用 [isEnabled]；root 模式下 [SecurityEngine.isSupported] 为 false → 不注入。
     */
    suspend fun isActive(context: Context): Boolean =
        SecurityEngine.isSupported() && isEnabled(context) && markerReady() == true

    /**
     * 【v6.0 · Bug2】【v6.1 · Bug1】启动同步：prefs（界面状态）↔ 磁盘 marker（注入端唯一判据）对齐，幂等。
     *
     *  - 通道不可用（markerReady 返回 null）→ 不改 prefs，直接返回（下次再同步）；
     *  - prefs = true 但 marker / 关键文件缺失 → 重新部署（引擎 + 禁写库）并 `on`；失败只记日志、不回置 prefs
     *    （避免把「通道暂时失败」当成「用户关了」导致开关被误关）；
     *  - prefs = false 但 marker 还在 → 跑 `off` 清残留（旧版本 / 清数据留下的），失败直接删标记兜底。
     * root 模式（isSupported = false）不动磁盘，返回 false。
     */
    suspend fun syncSwitchWithMarker(context: Context): Boolean {
        if (!SecurityEngine.isSupported()) return false
        val enabled = isEnabled(context)
        val ready = markerReady()
        if (ready == null) {
            Log.w(TAG, "syncSwitchWithMarker: shell channel unavailable, keep prefs")
            return false
        }
        if (enabled) {
            if (ready) return true
            val deployed = runCatching { SecurityEngine.ensureDeployed(context) }.getOrNull()
            if (deployed == null || deployed.isFailure) {
                Log.w(TAG, "syncSwitchWithMarker: deploy failed, keep prefs")
                return false
            }
            // 文件层：部署失败不阻塞命令层（与 enable() 口径一致），只记日志。
            runCatching { SecurityEngine.ensureLibDeployed(context) }
            val on = runCatching { SecurityEngine.run("on") }.getOrNull()
            if (on == null || on.isFailure) {
                Log.w(TAG, "syncSwitchWithMarker: on failed, keep prefs")
                return false
            }
            if (markerReady() != true) {
                Log.w(TAG, "syncSwitchWithMarker: marker not ready after on, keep prefs")
                return false
            }
            return true
        }
        if (ready) {
            runCatching { SecurityEngine.run("off") }
            if (markerReady() == true) {
                val q = { s: String -> LinkMountEngine.quoteForShell(s) }
                runCatching { LinkMountEngine.shell("rm -f " + q(SecurityEngine.ENABLED), 8_000L) }
            }
        }
        return false
    }

    /**
     * 注入点用：真正生效（isActive）才返回前缀，否则返回空串（调用方直接追加即可）。
     *
     * 【v6.0 · Bug2 / Bug3】不再只看 prefs：marker 缺失或切到 root 模式都返回空串。
     */
    suspend fun envPrefixOrEmpty(context: Context): String =
        if (isActive(context)) envPrefix() else ""


    /** 打开全局安全设置：部署引擎 → on（落标记 + 生成 bin）→ 记界面状态。 */
    suspend fun enable(context: Context): Outcome {
        if (!SecurityEngine.isSupported()) {
            return Outcome(false, "全局安全设置仅支持 adb(shell) 工作模式")
        }
        SecurityEngine.ensureDeployed(context).exceptionOrNull()?.let {
            return Outcome(false, it.message ?: "引擎部署失败")
        }
        // 【v5.7 · 禁写路径文件层】先部署安全库（`on` 之后不再碰 lib）；失败不阻塞命令层，
        // 只在提示里说明文件层未生效。
        val libErr = SecurityEngine.ensureLibDeployed(context).exceptionOrNull()
        val on = SecurityEngine.run("on")
        if (on.isFailure) {
            Log.w(TAG, "enable: on failed: " + (on.exceptionOrNull()?.message ?: ""))
            return Outcome(
                false,
                "打开全局安全设置失败：" + (on.exceptionOrNull()?.message ?: "引擎拒绝")
            )
        }
        setEnabled(context, true)
        return if (libErr != null) {
            Outcome(true, "全局安全设置已开启（文件层未生效：" + (libErr.message ?: "禁写库缺失") + "）")
        } else {
            Outcome(true, "全局安全设置已开启")
        }
    }

    /** 关掉全局安全设置：off（删标记 + 删 bin + 清模块视图假值）→ 记界面状态。 */
    suspend fun disable(context: Context): Outcome {
        SecurityEngine.ensureDeployed(context)
        val off = SecurityEngine.run("off")
        setEnabled(context, false)
        return if (off.isSuccess) {
            Outcome(true, "全局安全设置已关闭")
        } else {
            Outcome(
                false,
                "关闭时引擎返回失败：" + (off.exceptionOrNull()?.message ?: "")
            )
        }
    }
}

/**
 * 策略内容（与引擎 `$BASE/policy.conf` 的 `key=value` 文本一一对应）。
 *
 *  - apps：受保护应用（参数中出现包名即拦）
 *  - paths：禁写路径（文件层，libsec.so 拦截）
 *  - settings：禁改的 settings 键（`<system|secure|global>:<key>`）
 */
data class SecurityPolicy(
    val apps: List<String> = emptyList(),
    val paths: List<String> = emptyList(),
    val settings: List<String> = emptyList(),
) {
    /** 序列化成引擎 policy-write 接受的文本（整份写入，原子替换）。 */
    fun serialize(): String = buildString {
        appendLine("# Axter 全局安全设置策略（App 写入）")
        apps.forEach { appendLine("app=$it") }
        paths.forEach { appendLine("path=$it") }
        settings.forEach { appendLine("setting=$it") }
    }

    companion object {
        /** 容忍注释 / 空行 / 不认识的行（旧格式或半个文件都不会炸）。 */
        fun parse(text: String): SecurityPolicy {
            val apps = ArrayList<String>()
            val paths = ArrayList<String>()
            val settings = ArrayList<String>()
            text.lineSequence().forEach { raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                val i = line.indexOf('=')
                if (i <= 0) return@forEach
                val k = line.substring(0, i).trim()
                val v = line.substring(i + 1).trim()
                if (v.isEmpty()) return@forEach
                when (k) {
                    "app" -> if (v !in apps) apps.add(v)
                    "path" -> if (v !in paths) paths.add(v)
                    "setting" -> if (v !in settings) settings.add(v)
                }
            }
            return SecurityPolicy(apps, paths, settings)
        }
    }
}