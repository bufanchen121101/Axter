package frb.axeron.manager.features.linkmount

import android.content.Context
import android.util.Log
import frb.axeron.api.AxeronPluginService
import frb.axeron.manager.util.PrivilegeRouter
import java.io.IOException

/**
 * LinkMount 的 shell 引擎：分发、调用、输出收集。
 *
 * ## 为什么引擎要落在 shell 的 user_de 目录
 *
 * 引擎必须以 uid 2000 执行，且要能读写「模块目录」与「挂载目标」。本机实测：
 *  - `/sdcard` 是 FUSE，**禁止 symlink**（`ln -s` → Permission denied），不能作为挂载点；
 *  - `/data/local/tmp` 可用，但会被"清理加速"类工具扫掉；
 *  - `/data/user_de/0/com.android.shell/`（shell_data_file）可写、可建链接、重启不丢，
 *    且与 Axter 的 adb 模式模块目录 `.../axeron/plugins` 同一个文件系统，
 *    模块目录 `mv` 进 linkmount 是原子操作。
 *
 * ## 为什么入口脚本要先落到 extFiles
 *
 * App 自己没有权限写 `user_de/com.android.shell`，只能先把 assets 里的脚本写到
 * `getExternalFilesDir()`（App 可写、uid 2000 可读），再由 shell 身份 `cp` 到目标位置。
 */
object LinkMountEngine {

    private const val TAG = "LinkMountEngine"

    /** 引擎根目录（所有内容都在这个目录里，不往 user_de 根下散文件）。 */
    const val BASE = "/data/user_de/0/com.android.shell/axeron/linkmount"

    /** 引擎入口（LinkMount 引擎，与 ShimMount 引擎相互独立）。 */
    const val ENGINE = "$BASE/linkmount.sh"

    /** assets 里的脚本位置（与 assets/scripts/axoverlay 同目录）。 */
    private const val ASSET = "scripts/linkmount"

    /** adb（shell）模式下的模块目录。 */
    fun pluginDir(): String = AxeronPluginService.PLUGINDIR

    fun pluginPath(dirId: String): String = "${pluginDir()}/$dirId"

    /**
     * 只有 adb / shell 工作模式支持。
     *
     * root 模式（root / root-shell）的模块目录在 `user_de/0/android/axeron/plugins`，
     * 那条链路由 root 自己管理，按需求先不提供 LinkMount。
     */
    fun isSupported(): Boolean = runCatching { !AxeronPluginService.ROOT_MODE }.getOrDefault(false)

    /**
     * 不支持时的具体原因（界面提示用）；支持时返回 null。
     *
     * 【v4】root 模式仍然保持「不支持」，但提示要说清楚是工作模式不对，
     * 而不是笼统的「仅支持 adb(shell) 工作模式」。
     */
    fun unsupportedReason(): String? = runCatching {
        if (AxeronPluginService.ROOT_MODE) "LinkMount 仅支持 adb(shell) 工作模式（当前是 root 模式）"
        else null
    }.getOrElse { "无法判断工作模式：" + (it.message ?: "未知") }

    private fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /** 供业务层拼批量 shell 时复用同一套转义规则。 */
    fun quoteForShell(s: String): String = quote(s)

    /**
     * 确保引擎已部署到 [ENGINE] 并初始化目录。
     *
     * 【v4】与 ShimMount 相同：assets 字节经 **stdin** 交给 shell 写临时文件，
     * 校验非空后 `mv` 原子替换；不再经过 `getExternalFilesDir()`（Android 11+
     * 的 shell 读不到 App 的 Android/data，Android 14+ 更严）。
     * 内容相同（cmp -s）则跳过替换。
     */
    suspend fun ensureDeployed(context: Context): Result<Unit> {
        if (!isSupported()) {
            return Result.failure(IOException("LinkMount 仅支持 adb(shell) 工作模式"))
        }
        val bytes = runCatching { context.assets.open(ASSET).use { it.readBytes() } }.getOrNull()
        if (bytes == null || bytes.isEmpty()) {
            return Result.failure(IOException("引擎脚本缺失：assets/$ASSET"))
        }
        val e = quote(ENGINE)
        val tmp = quote("$ENGINE.tmp")
        val cmd = buildString {
            append("mkdir -p ").append(quote(BASE)).append("; ")
            append("rm -f ").append(tmp).append("; ")
            append("if ! cat > ").append(tmp).append("; then rm -f ").append(tmp)
                .append("; echo 'deploy: stdin write failed' >&2; exit 1; fi; ")
            append("[ -s ").append(tmp).append(" ] || { rm -f ").append(tmp)
                .append("; echo 'deploy: empty script' >&2; exit 1; }; ")
            append("if [ -f ").append(e).append(" ] && cmp -s ").append(tmp).append(' ').append(e)
                .append(" 2>/dev/null; then rm -f ").append(tmp).append("; else ")
            append("chmod 755 ").append(tmp).append(" && mv -f ").append(tmp).append(' ').append(e)
                .append(" || { rm -f ").append(tmp)
                .append("; echo 'deploy: replace failed' >&2; exit 1; }; fi; ")
            append("chmod 755 ").append(e).append("; ")
            append("[ -s ").append(e).append(" ] || { echo 'deploy: ENGINE empty' >&2; exit 1; }; ")
            append("rm -f ").append(quote("$BASE/axm.sh")).append("; ")
            append("sh ").append(e).append(" init")
        }
        val r = PrivilegeRouter.execAsShell(cmd, 30_000L, stdin = bytes)
        if (!r.ok) {
            val msg = r.err.ifBlank { r.out }.ifBlank { "LinkMount 引擎部署失败" }
            Log.w(TAG, "deploy failed: $msg")
            return Result.failure(IOException(msg))
        }
        return Result.success(Unit)
    }

    /**
     * 把整段输出截成“便于提示的一小段”：最后 4 行非空行、最多 400 字符。
     * 引擎的 mount/list 等命令会把每个目标的处理过程打到 stdout，
     * 之前整段被当 IOException.message 直接塞进 Toast，用户看到“一大堆文”。
     */
    private fun brief(s: String, maxLines: Int = 4, maxChars: Int = 400): String {
        val lines = s.trim().lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return ""
        val joined = lines.takeLast(maxLines).joinToString("\n")
        return if (joined.length <= maxChars) joined else "…" + joined.takeLast(maxChars)
    }

    /** 直接跑一条 shell 命令（走 uid 2000 通道）。 */
    suspend fun shell(command: String, timeoutMs: Long = 30_000L): Result<String> {
        val r = PrivilegeRouter.execAsShell(command, timeoutMs)
        return if (r.ok) {
            Result.success(r.out)
        } else {
            Result.failure(
                IOException(
                    brief(r.err.ifBlank { r.out }).ifBlank { "exit=${r.code}" }
                )
            )
        }
    }

    /** 调用引擎子命令，参数自动加引号。 */
    suspend fun run(vararg args: String, timeoutMs: Long = 30_000L): Result<String> {
        val cmd = (listOf("sh", ENGINE) + args.map { quote(it) }).joinToString(" ")
        return shell(cmd, timeoutMs)
    }

    /** 模块目录当前是否是一条符号链接（true = 已搬到挂载目录）。 */
    suspend fun isLinked(dirId: String): Boolean {
        val p = pluginPath(dirId)
        val cmd = "if [ -L " + quote(p) + " ]; then echo LINK; else echo REAL; fi"
        return runCatching {
            shell(cmd).getOrNull()?.lineSequence()?.any { it.trim() == "LINK" } == true
        }.getOrDefault(false)
    }

    /**
     * 模块是否带挂载 payload。
     *
     * 交给引擎自己的 `check` 判定：它同时认 `mount/manifest`、`manifest`、
     * `mount/settings.list`、`settings.list`。
     *
     * 【修复】早先这里只查 manifest，**纯 settings 事务模块（只有 settings.list）
     * 会被判成 NO_PAYLOAD**，于是 restore / afterInstall / syncInstalled 都不会调
     * `mount` —— 模块装上了、目录也搬了，但值从来没被写进去，表现就是「挂载没生效」。
     *
     * 【1.6.0】`check` 还会刷新 auto 规则（无 manifest 的普通模块：扫脚本里的
     * /storage 路径），HAS_PAYLOAD 一并包含 auto —— 无清单模块也能走 mount/unmount。
     */
    suspend fun hasPayload(dirId: String): Boolean {
        val out = runCatching { run("check", dirId).getOrNull() }.getOrNull() ?: return false
        return out.lineSequence().any { it.trim() == "HAS_PAYLOAD" }
    }
}
