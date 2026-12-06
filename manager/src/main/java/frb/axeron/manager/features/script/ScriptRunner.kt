package frb.axeron.manager.features.script

import android.content.Context
import android.util.Log
import frb.axeron.manager.util.PrivilegeRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 脚本模块的执行器（一个 `.sh` 直接跑，输出口径与 shell 模块的运行界面一致）。
 *
 * 三种运行身份：
 *
 * | 身份 | 实际执行 | 能力 |
 * |---|---|---|
 * | [ScriptPermission.ROOT] | `su -c "sh <脚本>"` | 挂载 / setprop / 写 /data/adb |
 * | [ScriptPermission.SHELL] | Axeron server → Shizuku 回退（uid 2000） | secure settings / am / pm |
 * | [ScriptPermission.APP] | App 进程内 `sh` | 只能在自身域内活动 |
 *
 * 有 `#param:` 声明时，先做 `{{KEY}}` 替换，再执行一份临时副本（不改原脚本）。
 */
object ScriptRunner {

    private const val TAG = "ScriptRunner"

    /** 默认超时；脚本自己要长跑时由调用方传更大的值。 */
    const val DEFAULT_TIMEOUT_MS = 60_000L

    /**
     * 一次运行的结果。
     *
     * @param ok 退出码为 0
     * @param code 退出码（-1 表示进程没能启动 / 超时被终止）
     * @param output 合并后的输出（stdout + stderr）
     * @param durationMs 耗时
     * @param identity 本次实际使用的身份说明
     */
    data class RunResult(
        val ok: Boolean,
        val code: Int,
        val output: String,
        val durationMs: Long,
        val identity: String,
    )

    /**
     * 运行一个脚本模块。
     *
     * @param params `#param:` 收集到的值（key → value），没有参数传空表
     * @param onLine 逐行回调（界面实时追加）；最终输出仍以 [RunResult.output] 为准
     */
    suspend fun run(
        context: Context,
        module: ScriptModule,
        params: Map<String, String> = emptyMap(),
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        onLine: (String) -> Unit = {},
    ): RunResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()

        // ① 参数替换：有 #param 时生成一份临时副本，原脚本不动
        val original = ScriptStore.readContent(module)
        val effective = ScriptParams.apply(original, params)
        var tempCopy: File? = null
        // 临时副本写不出来（extFiles 不可写 / 空间不足）时，不能退回「原脚本」——
        // 那样 {{KEY}} 占位符会原样交给 sh，脚本拿到错误参数却依然「跑成功了」。
        // 改为用内联方式执行替换后的文本。
        var needInlineForParams = false
        val runPath = if (effective != original) {
            tempCopy = ScriptStore.writeRunCopy(context, module, effective)
            if (tempCopy == null) {
                needInlineForParams = true
                module.path
            } else {
                tempCopy.absolutePath
            }
        } else {
            module.path
        }

        var viaInline = false
        var raw = PrivilegeRouter.ExecResult(false, -1, "", "未执行")
        try {
            val inlineForParams = if (needInlineForParams) buildInlineCommand(effective) else null
            if (inlineForParams != null) {
                viaInline = true
                raw = exec(module.permission, inlineForParams, timeoutMs)
            } else {
                raw = exec(module.permission, buildCommand(runPath), timeoutMs)

                // ② 兜底：shell / root 读不到 extFiles 下的脚本时（部分 ROM 对
                // /sdcard/Android/data 有限制），输出里会出现 Permission denied / No such file。
                // 此时把脚本文本 base64 内联后重跑一次。
                if (!raw.ok && isPathBlocked(raw, runPath)) {
                    val inline = buildInlineCommand(effective)
                    if (inline != null) {
                        viaInline = true
                        raw = exec(module.permission, inline, timeoutMs)
                    }
                }
            }
        } finally {
            tempCopy?.let { runCatching { it.delete() } }
        }

        val merged = buildString {
            if (raw.out.isNotBlank()) append(raw.out.trimEnd()).append('\n')
            if (raw.err.isNotBlank()) append(raw.err.trimEnd()).append('\n')
        }.trimEnd('\n')

        val duration = System.currentTimeMillis() - started
        val identityBase = when (module.permission) {
            ScriptPermission.ROOT -> "root (uid 0)"
            ScriptPermission.SHELL ->
                if (PrivilegeRouter.isServerAlive()) "shell (uid 2000 · Axeron server)"
                else "shell (uid 2000 · Shizuku)"
            ScriptPermission.APP -> "app (sandbox)"
        }
        val identity = if (viaInline) "$identityBase · 内联" else identityBase

        merged.split('\n').forEach { onLine(it) }

        val result = RunResult(
            ok = raw.ok,
            code = raw.code,
            output = merged,
            durationMs = duration,
            identity = identity,
        )

        writeLog(context, module, result, params)
        result
    }

    /** 按身份分派执行。 */
    private suspend fun exec(
        permission: ScriptPermission,
        command: String,
        timeoutMs: Long,
    ): PrivilegeRouter.ExecResult = when (permission) {
        ScriptPermission.ROOT -> PrivilegeRouter.execAsRoot(command, timeoutMs)
        ScriptPermission.SHELL -> PrivilegeRouter.execAsShell(command, timeoutMs)
        ScriptPermission.APP -> execLocal(command, timeoutMs)
    }

    /** 把最近一次运行结果写入 `<脚本>.log`（时间头 + 身份 + 正文 + 结尾状态行）。 */
    private fun writeLog(
        context: Context,
        module: ScriptModule,
        result: RunResult,
        params: Map<String, String>,
    ) {
        runCatching {
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
            val body = buildString {
                appendLine("==== $stamp  ${module.name} ====")
                appendLine("# 身份: ${result.identity}")
                appendLine("# 脚本: ${module.path}")
                if (params.isNotEmpty()) {
                    // 参数值可能是密钥，日志里只留 KEY 名与长度，避免明文外泄
                    appendLine("# 参数: " + params.entries.joinToString(", ") { "${it.key}(len=${it.value.length})" })
                }
                appendLine(result.output.ifBlank { "（无输出）" })
                appendLine(
                    "# 退出码=${result.code}  耗时=${result.durationMs}ms  " +
                            if (result.ok) "结果=成功" else "结果=失败"
                )
            }
            ScriptStore.logFile(module).writeText(body)
        }.onFailure { Log.w(TAG, "writeLog failed: ${it.message}") }
    }

    /** 单引号转义，避免路径里的空格 / 引号破坏命令。 */
    private fun quote(text: String): String = "'" + text.replace("'", "'\\''") + "'"

    /** 命令形态：`sh '<path>' 2>&1`（合并 stderr，与 shell 模块回显口径一致）。 */
    private fun buildCommand(path: String): String = "sh ${quote(path)} 2>&1"

    /**
     * 路径执行失败，且失败原因是「读不到这个脚本文件」。
     *
     * 【修复】旧实现只按文本关键字判断（permission denied / no such file / not found），
     * 脚本**自己**在失败退出时打印这些词（很常见，比如 `wget` 报 not found）就会被误判，
     * 于是同一个脚本被内联再跑一遍 —— 对非幂等脚本等于执行两次。
     * 现在要求错误文本里出现**这个脚本路径**，才认为是「打不开脚本」；
     * 另外保留 busybox 系 `can't open` 的宽松匹配（它经常不带完整路径）。
     */
    private fun isPathBlocked(result: PrivilegeRouter.ExecResult, path: String): Boolean {
        if (result.code == 0) return false
        val text = (result.err + "\n" + result.out).lowercase()
        if (path.isNotBlank() && text.contains(path.lowercase())) return true
        return text.contains("can't open") || text.contains("cannot open")
    }

    /**
     * 内联执行形态：把脚本文本 base64 后交给 `sh`，不依赖文件路径可读。
     *
     * base64 只含 `A-Za-z0-9+/=`，脚本里的引号 / 换行 / 中文都不会破坏命令行。
     *
     * @return 命令串；脚本读不到或体积过大（命令行长度限制）时返回 null
     */
    private fun buildInlineCommand(content: String): String? = runCatching {
        if (content.isBlank()) return null
        val b64 = android.util.Base64.encodeToString(
            content.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP
        )
        // Android 命令行上限约 128KB，留足余量
        if (b64.length > 60_000) return null
        "echo " + quote(b64) + " | base64 -d | sh 2>&1"
    }.getOrNull()

    /**
     * App 自身身份执行（无 root、无 Shizuku 时的兜底）。
     *
     * 这条路径**不经过任何提权**，脚本只能做普通应用能做的事。
     */
    private fun execLocal(command: String, timeoutMs: Long): PrivilegeRouter.ExecResult = runCatching {
        val process = ProcessBuilder("/system/bin/sh", "-c", command)
            .redirectErrorStream(true)
            .start()

        // 读流必须与 waitFor 并行：脚本若自己进死循环不退出，
        // 「先读到 EOF 再 waitFor」会永久阻塞，超时形同虚设。
        val buffer = StringBuilder()
        val reader = Thread {
            runCatching {
                process.inputStream.bufferedReader().use { br ->
                    val chunk = CharArray(1024)
                    while (true) {
                        val n = br.read(chunk)
                        if (n <= 0) break
                        synchronized(buffer) { buffer.append(chunk, 0, n) }
                    }
                }
            }
        }
        reader.isDaemon = true
        reader.start()

        val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!finished) {
            runCatching { process.destroyForcibly() }
            // 强杀后管道会关闭，读线程很快 EOF；给它 1 秒把已产生的输出吐完。
            reader.join(1000)
            PrivilegeRouter.ExecResult(
                false, -1,
                synchronized(buffer) { buffer.toString() },
                "命令超时（${timeoutMs}ms）已终止",
            )
        } else {
            // 【修复】进程已退出，但读线程可能还在把最后几 KB 输出搬进 buffer；
            // 旧值 join(500) 在输出多时会把结尾截掉（日志看起来"少了最后几行"）。
            // 这里给足 2 秒，并做一次二次 join 兜底，仍拿不到就返回已有内容。
            reader.join(2000)
            if (reader.isAlive) reader.join(1000)
            val code = process.exitValue()
            PrivilegeRouter.ExecResult(
                code == 0, code,
                synchronized(buffer) { buffer.toString() },
                "",
            )
        }
    }.getOrElse { t ->
        PrivilegeRouter.ExecResult(false, -1, "", t.message ?: t.toString())
    }

    /** 读取上次运行的日志（没有则返回空串）。 */
    fun readLog(module: ScriptModule): String = runCatching {
        val file: File = ScriptStore.logFile(module)
        if (file.exists()) file.readText() else ""
    }.getOrDefault("")
}
