package frb.axeron.manager.features.shimmount

import android.content.Context
import android.util.Log
import frb.axeron.manager.features.linkmount.LinkMountEngine
import frb.axeron.manager.util.PrivilegeRouter
import java.io.IOException

/**
 * ShimMount 的 shell 引擎（与 LinkMount 引擎分离后的独立引擎）。
 *
 * 引擎脚本来自 `assets/scripts/shimmount`，部署到 `$BASE/shimmount.sh`。
 * 两个引擎共用同一个 shell user_de 目录（[LinkMountEngine.BASE]），但脚本、
 * 子命令、资源目录各自独立：
 *  - LinkMount：`$BASE/linkmount.sh` ↔ [LinkMountEngine]
 *  - ShimMount：`$BASE/shimmount.sh` ↔ 本对象
 *
 * 子命令直接传（不再带 `shimmount` 前缀）：
 * so | so-stdin | on | off | bin | install | restore | purge | add | del | has | merge | env | status | test | migrate
 */
object ShimMountEngine {

    private const val TAG = "ShimMountEngine"

    /** 引擎入口（ShimMount 引擎）。 */
    const val ENGINE = LinkMountEngine.BASE + "/shimmount.sh"

    /** assets 里的脚本位置。 */
    private const val ASSET = "scripts/shimmount"

    private fun quote(s: String): String = LinkMountEngine.quoteForShell(s)

    /**
     * 确保 ShimMount 引擎已部署到 [ENGINE] 并初始化目录。
     *
     * 【Android 14+ 缺组 shell】不再让 shell 读 App 的 `Android/data` 暂存文件
     * （缺 ext_data_rw/sdcard_rw 的 shell 读不到，cp 失败后 `cat > ENGINE`
     * 还会把原引擎截成 0 字节）：这里把 assets 的脚本字节直接经 **stdin 管道**
     * 交给 `cat > ENGINE.tmp`。
     *
     * 【0 字节修复】先写 `ENGINE.tmp` 并 `[ -s ]` 校验非空，再 `mv` 原子替换；
     * 任何失败都 `exit 1` 并保留原 ENGINE，绝不会留下 0 字节脚本。
     *
     * 内容相同（`cmp -s`）时删掉临时文件跳过替换（保持「不重写相同脚本」）。
     */
    suspend fun ensureDeployed(context: Context): Result<Unit> {
        if (!LinkMountEngine.isSupported()) {
            return Result.failure(IOException("ShimMount 仅支持 adb(shell) 工作模式"))
        }
        val bytes = runCatching { context.assets.open(ASSET).use { it.readBytes() } }.getOrNull()
        if (bytes == null || bytes.isEmpty()) {
            return Result.failure(IOException("引擎脚本缺失：assets/$ASSET"))
        }
        val e = quote(ENGINE)
        val tmp = quote("$ENGINE.tmp")
        val cmd = buildString {
            append("mkdir -p ").append(quote(LinkMountEngine.BASE)).append("; ")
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
            append("sh ").append(e).append(" init")
        }
        val r = PrivilegeRouter.execAsShell(cmd, 30_000L, stdin = bytes)
        if (!r.ok) {
            val msg = r.err.ifBlank { r.out }.ifBlank { "ShimMount 引擎部署失败" }
            Log.w(TAG, "deploy failed: $msg")
            return Result.failure(IOException(msg))
        }
        return Result.success(Unit)
    }

    /** 调用 ShimMount 引擎子命令，参数自动加引号。 */
    suspend fun run(vararg args: String, timeoutMs: Long = 30_000L): Result<String> {
        val cmd = (listOf("sh", ENGINE) + args.map { quote(it) }).joinToString(" ")
        return LinkMountEngine.shell(cmd, timeoutMs)
    }

    /**
     * 调用引擎子命令并从 **stdin** 喂入字节（如 `so-stdin`）。
     *
     * 用于 .so 这类二进制：App 读 assets / SAF uri → 直接经 stdin 交给 shell 落盘，
     * 不经过 `Android/data` 暂存，缺组 shell 也能装。
     */
    suspend fun runStdin(bytes: ByteArray, vararg args: String, timeoutMs: Long = 30_000L): Result<String> {
        val cmd = (listOf("sh", ENGINE) + args.map { quote(it) }).joinToString(" ")
        val r = PrivilegeRouter.execAsShell(cmd, timeoutMs, stdin = bytes)
        return if (r.ok) {
            Result.success(r.out)
        } else {
            Result.failure(IOException(r.err.ifBlank { r.out }.ifBlank { "exit=${r.code}" }))
        }
    }
}
