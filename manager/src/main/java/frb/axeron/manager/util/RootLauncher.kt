package frb.axeron.manager.util

import android.util.Log
import java.util.concurrent.TimeUnit

/**
 * 【v1.4.1】以 root 身份执行一条命令。
 *
 * 为什么单独开一个工具，而不是继续用 `Shell.getShell().isRoot` 判断：
 *
 * 本项目的默认 libsu builder 被 [frb.axeron.manager.ui.util.createShellBuilder] 覆写成
 * `sh -c "sh <axrun 脚本> || su"`。也就是说 libsu 会**先**尝试 axrun（Shizuku 身份，
 * uid 2000），只要 axrun 能跑起来就永远不会落到 `su`。于是在「既装了 Shizuku 又有 root」
 * 的设备上，`Shell.getShell().isRoot` 恒为 false，激活页的「root 启动」按钮必然报失败
 * —— 这正是用户反馈的「root 启动方案失效」。
 *
 * 这里绕开 libsu，直接用 `su -c` 起进程，只看退出码：
 *  - 不依赖 libsu 会话状态，不会被 axrun 抢占；
 *  - 不需要 libsu 已初始化（开机广播早期、DO 回调进程里也能用）；
 *  - 失败重试一次（su 管理器弹窗/守护进程刚拉起时首次常失败）。
 */
object RootLauncher {

    private const val TAG = "RootLauncher"
    private const val TIMEOUT_SEC = 30L
    private const val LOG_LIMIT = 4096

    /** 设备是否真的能拿到 root（`su -c id` 输出含 uid=0）。 */
    fun isRootAvailable(): Boolean = runCatching {
        val result = exec("id", TIMEOUT_SEC) ?: return@runCatching false
        val (output, code) = result
        code == 0 && output.contains("uid=0")
    }.getOrDefault(false)

    /**
     * 以 root 执行 [command]。
     *
     * @return true = 进程正常结束且退出码为 0
     */
    fun run(command: String): Boolean {
        repeat(2) { attempt ->
            val ok = runOnce(command)
            Log.d(TAG, "run attempt ${attempt + 1} -> $ok")
            if (ok) return true
            if (attempt == 0) {
                runCatching { Thread.sleep(1200) }
            }
        }
        return false
    }

    private fun runOnce(command: String): Boolean = runCatching {
        val result = exec(command, TIMEOUT_SEC) ?: return@runCatching false
        val (output, code) = result
        if (code != 0) {
            Log.w(TAG, "exit=$code output=${output.take(400)}")
        }
        code == 0
    }.getOrElse {
        Log.w(TAG, "su 执行失败: ${it.message}")
        false
    }

    /**
     * `su -c <command>`：**读流与 waitFor 并行**。
     *
     * 旧实现先把 stdout 读到 EOF 再 waitFor：su 尚未授权时（管理器弹窗挂着）既不写数据
     * 也不退出，`read()` 会永久阻塞 —— 超时判断形同虚设，调用线程被占死。
     *
     * @return (输出, 退出码)；`su` 进程无法启动时返回 null
     */
    private fun exec(command: String, timeoutSec: Long): Pair<String, Int>? = runCatching {
        val process = ProcessBuilder("su", "-c", command)
            .redirectErrorStream(true)
            .start()
        val output = StringBuilder()

        val reader = Thread {
            runCatching {
                process.inputStream.bufferedReader().use { br ->
                    val buffer = CharArray(1024)
                    while (true) {
                        val n = br.read(buffer)
                        if (n <= 0) break
                        synchronized(output) {
                            if (output.length < LOG_LIMIT) {
                                output.append(buffer, 0, minOf(n, LOG_LIMIT - output.length))
                            }
                        }
                    }
                }
            }
        }
        reader.isDaemon = true
        reader.start()

        val finished = process.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!finished) {
            runCatching { process.destroyForcibly() }
            reader.join(300)
            Log.w(TAG, "timeout after ${timeoutSec}s")
            null
        } else {
            reader.join(500)
            synchronized(output) { output.toString() } to process.exitValue()
        }
    }.getOrElse {
        Log.w(TAG, "su 启动失败: ${it.message}")
        null
    }
}
