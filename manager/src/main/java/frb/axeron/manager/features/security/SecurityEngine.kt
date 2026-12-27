package frb.axeron.manager.features.security

import android.content.Context
import android.util.Log
import frb.axeron.manager.features.linkmount.LinkMountEngine
import frb.axeron.manager.util.PrivilegeRouter
import java.io.IOException

/**
 * 全局安全设置（独立安全层）的 shell 引擎。
 *
 * 引擎脚本来自 `assets/scripts/secpolicy`，部署到 `$BASE/security.sh`。
 * 目录 / 开关 / 策略 / 日志全部独立：
 *  - 根目录 `$AXERONDIR/security`（不在 linkmount/ 里，与挂载规则互不影响）；
 *  - 开关标记 `security/enabled`（关闭 = 删标记 + 删 bin，注入端读不到就不注入）；
 *  - 策略 `security/policy.conf`（`key=value` 文本，整份原子替换）；
 *  - 日志 `security/log/deny.log`。
 *
 * 与 ShimMount / LinkMount 的共用点只有一处：命令层按 PATH 顺序串联
 * （安全 bin → ShimMount bin → 系统），由注入点拼环境时保证。
 */
object SecurityEngine {
    private const val TAG = "SecurityEngine"

    /** 安全层自己的根目录（不落在 linkmount/ 里）。 */
    const val BASE = "/data/user_de/0/com.android.shell/axeron/security"
    /** 引擎入口。 */
    const val ENGINE = "$BASE/security.sh"
    /** 策略文件。 */
    const val POLICY = "$BASE/policy.conf"
    /** 开关标记（运行时 / 安装期注入端的唯一判据）。 */
    const val ENABLED = "$BASE/enabled"
    /** 命令层包装器目录（注入 PATH 时放在最前）。 */
    const val BIN = "$BASE/bin"
    /** 安全 bin 里的 cmd 包装器（存在才注入 PATH）。 */
    const val CMD = "$BIN/cmd"
    /** 文件层禁写库目录（LD_PRELOAD，随开关开时才部署）。 */
    const val LIB_DIR = "$BASE/lib"
    /** 文件层禁写库：命中 `path=` 前缀的写类调用返回 EACCES（LD_PRELOAD，必须排最前）。 */
    const val LIB = "$LIB_DIR/libsec.so"
    /** 文件层禁写库在 assets 里的原名（按设备主 ABI 选一份）。 */
    private const val ASSET_LIB_PREFIX = "security/libsec-"

    /** assets 里的脚本位置（与 assets/scripts/linkmount 同目录）。 */
    private const val ASSET = "scripts/secpolicy"

    private fun quote(s: String): String = LinkMountEngine.quoteForShell(s)

    /** 只有 adb / shell 工作模式支持（root 模式的 AXERONDIR 不同，注入与部署对不上）。 */
    fun isSupported(): Boolean = LinkMountEngine.isSupported()

    /**
     * 确保引擎已部署到 [ENGINE] 并初始化目录。
     *
     * 与 LinkMountEngine / ShimMountEngine 同一套口径：assets 字节经 **stdin** 交给
     * shell 写临时文件，校验非空后 `mv` 原子替换；内容相同（cmp -s）则跳过替换；
     * 最后 `sh ENGINE init`（建目录、没有策略文件时落默认策略、开关关着时不留 bin）。
     */
    suspend fun ensureDeployed(context: Context): Result<Unit> {
        if (!isSupported()) {
            return Result.failure(IOException("全局安全设置仅支持 adb(shell) 工作模式"))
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
            append("sh ").append(e).append(" init")
        }
        val r = PrivilegeRouter.execAsShell(cmd, 30_000L, stdin = bytes)
        if (!r.ok) {
            val msg = r.err.ifBlank { r.out }.ifBlank { "全局安全设置引擎部署失败" }
            Log.w(TAG, "deploy failed: $msg")
            return Result.failure(IOException(msg))
        }
        return Result.success(Unit)
    }

    /** 调用引擎子命令，参数自动加引号。 */
    suspend fun run(vararg args: String, timeoutMs: Long = 30_000L): Result<String> {
        val cmd = (listOf("sh", ENGINE) + args.map { quote(it) }).joinToString(" ")
        return LinkMountEngine.shell(cmd, timeoutMs)
    }

    /** 调用引擎子命令并从 stdin 喂入字节（策略整份写入 policy-write 用）。 */
    suspend fun runStdin(bytes: ByteArray, vararg args: String, timeoutMs: Long = 30_000L): Result<String> {
        val cmd = (listOf("sh", ENGINE) + args.map { quote(it) }).joinToString(" ")
        val r = PrivilegeRouter.execAsShell(cmd, timeoutMs, stdin = bytes)
        return if (r.ok) {
            Result.success(r.out)
        } else {
            Result.failure(IOException(r.err.ifBlank { r.out }.ifBlank { "exit=${r.code}" }))
        }
    }

    /** 设备主 ABI 对应的 assets 库名（arm64-v8a / armeabi-v7a / x86_64）；不认识的 ABI 返回 null。 */
    private fun secLibAsset(): String? {
        val abi = runCatching { android.os.Build.SUPPORTED_ABIS?.firstOrNull() }.getOrNull()
            ?: return null
        val name = when {
            abi.startsWith("arm64") -> "arm64-v8a"
            abi.startsWith("armeabi") -> "armeabi-v7a"
            abi.startsWith("x86_64") -> "x86_64"
            else -> return null
        }
        return ASSET_LIB_PREFIX + name + ".so"
    }

    /**
     * 把文件层禁写库（LD_PRELOAD）部署到 [LIB]。
     *
     * 只有开关打开时才需要（关闭时引擎 `off` / `init` 会把 `$BASE/lib` 一起删掉）。
     * 与脚本部署同一套口径：assets 字节经 **stdin** 交给 shell 写临时文件，
     * 校验非空后 `mv` 原子替换；内容相同（cmp -s）则跳过替换。
     */
    suspend fun ensureLibDeployed(context: Context): Result<Unit> {
        if (!isSupported()) {
            return Result.failure(IOException("全局安全设置仅支持 adb(shell) 工作模式"))
        }
        val assetName = secLibAsset() ?: return Result.failure(
            IOException("当前设备 ABI 不支持文件层禁写库（仅 arm64-v8a / armeabi-v7a / x86_64）")
        )
        val bytes = runCatching { context.assets.open(assetName).use { it.readBytes() } }.getOrNull()
        if (bytes == null || bytes.isEmpty()) {
            return Result.failure(IOException("文件层禁写库缺失：assets/$assetName"))
        }
        val e = quote(LIB)
        val tmp = quote("$LIB.tmp")
        val cmd = buildString {
            append("mkdir -p ").append(quote(LIB_DIR)).append("; ")
            append("rm -f ").append(tmp).append("; ")
            append("if ! cat > ").append(tmp).append("; then rm -f ").append(tmp)
                .append("; echo 'deploy-lib: stdin write failed' >&2; exit 1; fi; ")
            append("[ -s ").append(tmp).append(" ] || { rm -f ").append(tmp)
                .append("; echo 'deploy-lib: empty lib' >&2; exit 1; }; ")
            append("chmod 644 ").append(tmp).append("; ")
            append("if [ -f ").append(e).append(" ] && cmp -s ").append(tmp).append(' ').append(e)
                .append(" 2>/dev/null; then rm -f ").append(tmp).append("; else ")
            append("mv -f ").append(tmp).append(' ').append(e)
                .append(" || { rm -f ").append(tmp)
                .append("; echo 'deploy-lib: replace failed' >&2; exit 1; }; fi; ")
            append("[ -s ").append(e).append(" ] || { echo 'deploy-lib: LIB empty' >&2; exit 1; }; ")
            // 【v5.8】加载自检：用真实 shell 带 LD_PRELOAD 起一次（坏库会让 sh 直接起不来）。
            // 失败 → 删库（注入端 [ -f ] 看不到库 → 只保留命令层）+ 返回失败。
            append("if LD_PRELOAD=").append(e).append(" /system/bin/sh -c : >/dev/null 2>&1; then :; else rm -f ")
                .append(e).append("; echo 'deploy-lib: preload self-test failed' >&2; exit 1; fi")
        }
        val r = PrivilegeRouter.execAsShell(cmd, 30_000L, stdin = bytes)
        if (!r.ok) {
            val msg = r.err.ifBlank { r.out }.ifBlank { "文件层禁写库部署失败" }
            Log.w(TAG, "deploy lib failed: $msg")
            return Result.failure(IOException(msg))
        }
        return Result.success(Unit)
    }
}
