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
 *
 * 【1.6.0】新增 `mountNs` 参数：用 `su -M -c <command>` 进入**全局 mount namespace**
 * 执行（Magisk / KernelSU / APatch 三家 su 都认 `-M`，语义等价 `switch_mnt_ns(1)`）。
 * 老版本 su 不认 `-M` 时 fallback 到 `su -c "nsenter -t 1 -m -- sh -c '<command>'"`。
 */
object RootLauncher {

    private const val TAG = "RootLauncher"
    private const val TIMEOUT_SEC = 30L
    private const val LOG_LIMIT = 4096

    /** `su` 不认识 `-M` 时的错误特征（usage / unknown option 之类）。 */
    private val UNSUPPORTED_OPTION_HINTS = listOf(
        "usage",
        "unknown option",
        "invalid option",
        "unrecognized option",
        "illegal option",
        "unknown flag",
        "not supported",
    )

    /** 设备是否真的能拿到 root（`su -c id` 输出含 uid=0）。 */
    fun isRootAvailable(): Boolean = runCatching {
        val result = exec("id", TIMEOUT_SEC) ?: return@runCatching false
        val (output, code) = result
        code == 0 && output.contains("uid=0")
    }.getOrDefault(false)

    /**
     * 以 root 执行 [command]。
     *
     * @param mountNs true = 走 `su -M -c`（全局 mount namespace，老版本 fallback nsenter）
     * @return true = 进程正常结束且退出码为 0
     */
    fun run(command: String, mountNs: Boolean = false): Boolean {
        repeat(2) { attempt ->
            val ok = runOnce(command, mountNs)
            Log.d(TAG, "run(mountNs=$mountNs) attempt ${attempt + 1} -> $ok")
            if (ok) return true
            if (attempt == 0) {
                runCatching { Thread.sleep(1200) }
            }
        }
        return false
    }

    private fun runOnce(command: String, mountNs: Boolean): Boolean = runCatching {
        val result = (if (mountNs) execInGlobalMountNs(command) else exec(command, TIMEOUT_SEC))
            ?: return@runCatching false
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
     * `su -M -c <command>`：全局 mount namespace 执行。
     *
     * 若 `su -M` 返回非 0 且输出带「不认识该选项」的特征，则 fallback 到
     * `su -c "nsenter -t 1 -m -- sh -c '<command>'"`；
     * 若命令本身正常执行但失败（输出无这些特征），不再重复执行。
     */
    private fun execInGlobalMountNs(command: String): Pair<String, Int>? {
        val direct = execArgs(listOf("su", "-M", "-c", command), TIMEOUT_SEC) ?: return null
        if (direct.second == 0) return direct
        val out = direct.first
        val unsupported = UNSUPPORTED_OPTION_HINTS.any { out.contains(it, ignoreCase = true) }
        if (!unsupported) return direct
        Log.w(TAG, "su -M 不被支持，fallback nsenter：${out.take(200)}")
        return execArgs(
            listOf("su", "-c", "nsenter -t 1 -m -- sh -c ${shellQuote(command)}"),
            TIMEOUT_SEC
        )
    }

    /** 单引号包裹（内部的单引号按 shell 规则转义）。 */
    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /**
     * `su -c <command>`：**读流与 waitFor 并行**。
     *
     * 旧实现先把 stdout 读到 EOF 再 waitFor：su 尚未授权时（管理器弹窗挂着）既不写数据
     * 也不退出，`read()` 会永久阻塞 —— 超时判断形同虚设，调用线程被占死。
     *
     * @return (输出, 退出码)；`su` 进程无法启动时返回 null
     */
    private fun exec(command: String, timeoutSec: Long): Pair<String, Int>? =
        execArgs(listOf("su", "-c", command), timeoutSec)

    /** 任意 su 参数形态的通用执行器（读流与 waitFor 并行）。 */
    private fun execArgs(args: List<String>, timeoutSec: Long): Pair<String, Int>? = runCatching {
        val process = ProcessBuilder(args)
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
