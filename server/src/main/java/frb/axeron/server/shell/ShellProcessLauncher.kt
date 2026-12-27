package frb.axeron.server.shell

import android.os.Process
import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 【v1.6.5 · Root 执行 UID】按目标 uid 启动子进程。
 *
 * 规则：
 *  - `targetUid == 当前进程 uid` → 直接 `Runtime.exec`（默认行为，零开销）；
 *  - 当前进程是 root（uid 0）且 `targetUid ∈ {0, 1000, 2000}` → 优先用随包的 native starter
 *    （libaxeron.so 的 `--exec-uid=` 模式：fork 后 setgroups/setresgid/setresuid 再 exec），
 *    不依赖 su 语法；native helper 不存在/不可用时才退回 su 模板探测；
 *  - 非 root 服务却要求切换到别的 uid → 直接抛 SecurityException（fail-closed，不静默降级）。
 *
 * 注意：setuid 只改变 uid，不改 SELinux 域 —— 目标进程仍带着该 `su` 域的限制。
 */
object ShellProcessLauncher {

    private const val TAG = "ShellProcessLauncher"

    /** su 切换 uid 的语法模板（`%UID%` 是占位符）；null = 还没探测。 */
    private val templates: List<List<String>> = listOf(
        listOf("su", "-u", "%UID%", "-c"),
        listOf("su", "%UID%", "-c"),
        listOf("su", "-u%UID%", "-c"),
    )

    @Volatile
    private var chosen: List<String>? = null

    @Volatile
    private var probed: Boolean = false

    /**
     * 启动进程。
     *
     * @param cmd       newProcess 的 argv
     * @param env       环境变量（null = 继承）
     * @param dir       工作目录（null = 继承）
     * @param targetUid 目标执行 uid（0 / 1000 / 2000）
     */
    @JvmStatic
    fun start(
        cmd: Array<out String?>?,
        env: Array<out String?>?,
        dir: String?,
        targetUid: Int,
        helperPath: String? = null
    ): java.lang.Process {
        val argv: Array<String> = cmd?.filterNotNull()?.filter { it.isNotEmpty() }?.toTypedArray()
            ?: emptyArray()
        if (argv.isEmpty()) throw IllegalStateException("empty command")

        val self = Process.myUid()
        if (targetUid == self) {
            return exec(argv, env, dir)
        }
        if (self != 0) {
            throw SecurityException(
                "execUid $targetUid is not available from a non-root server (server uid=$self)"
            )
        }
        if (targetUid != 0 && targetUid != 1000 && targetUid != 2000) {
            throw SecurityException("unsupported execUid $targetUid")
        }

        // 【v1.6.6】优先走 native helper：不依赖 ROM 的 su 参数语法，也不被 su 重置环境。
        val helper = helperPath?.takeIf { it.isNotBlank() && File(it).isFile }
        if (helper != null) {
            try {
                val helperArgv = arrayOf(
                    helper,
                    "--exec-uid=$targetUid",
                    "--"
                ) + argv
                return exec(helperArgv, env, dir)
            } catch (_: Throwable) {
                // helper 不可执行时走下面的 su 探测兜底。
            }
        }

        val template = resolveTemplate()
            ?: throw SecurityException("cannot switch to execUid $targetUid: no usable su syntax")
        val prefix = template.map { it.replace("%UID%", targetUid.toString()) }
        val script = argv.joinToString(" ") { quote(it) }
        return try {
            exec((prefix + script).toTypedArray(), env, dir)
        } catch (t: Throwable) {
            // 缓存的语法失效（ROM 升级 / su 变更）→ 清掉缓存让下次重新探测。
            chosen = null
            probed = false
            throw t
        }
    }

    private fun exec(argv: Array<String>, env: Array<out String?>?, dir: String?): java.lang.Process {
        val envArray: Array<String>? = env?.filterNotNull()?.toTypedArray()
        return Runtime.getRuntime().exec(
            argv,
            envArray,
            if (dir != null) File(dir) else null
        )
    }

    /** 首次调用时探测可用的 su 切换语法并缓存。 */
    private fun resolveTemplate(): List<String>? {
        chosen?.let { return it }
        if (probed) return chosen
        synchronized(this) {
            chosen?.let { return it }
            if (probed) return chosen
            for (t in templates) {
                val probeArgv = t.map { it.replace("%UID%", "1000") } + "id"
                if (probe(probeArgv.toTypedArray())) {
                    Log.i(TAG, "su template selected: $t")
                    chosen = t
                    break
                }
            }
            probed = true
            if (chosen == null) Log.w(TAG, "no usable su syntax found")
            return chosen
        }
    }

    private fun probe(argv: Array<String>): Boolean = runCatching {
        val p = ProcessBuilder(*argv).redirectErrorStream(true).start()
        if (!p.waitFor(5, TimeUnit.SECONDS)) {
            p.destroy()
            return@runCatching false
        }
        val out = p.inputStream.bufferedReader().use { it.readText() }
        out.contains("uid=1000")
    }.getOrDefault(false)

    /** 单引号转义：`a'b` → `'a'\''b'`。 */
    private fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}
