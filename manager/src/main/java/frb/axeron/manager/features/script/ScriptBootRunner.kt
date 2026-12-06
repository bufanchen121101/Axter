package frb.axeron.manager.features.script

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 「激活时运行」执行器。
 *
 * 触发点：激活流程真正把 Axeron 服务拉起来之后（`ActivateViewModel.awaitRunning` 的收尾）。
 * 只跑用户勾了「激活时运行」开关、且仍然存在的脚本模块；每个脚本各自独立，一个失败不影响下一个。
 *
 * 为什么要等一会儿：服务进程是异步启动的，刚拿到 Running 的那一刻
 * root / shell 通道可能还没就绪，立刻跑会因为「拿不到身份」而全部失败。
 */
object ScriptBootRunner {

    private const val TAG = "ScriptBootRunner"

    /** 服务起来后等这么久再跑，给特权通道留出就绪时间。 */
    private const val SETTLE_DELAY_MS = 1500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 串行化，避免短时间内连续激活把同一批脚本跑多遍。 */
    private val mutex = Mutex()

    /**
     * 激活成功后异步运行全部「激活时运行」脚本。
     * 立即返回，不阻塞激活流程的 UI。
     */
    fun runAllOnActivated(context: Context) {
        val app = context.applicationContext
        scope.launch {
            mutex.withLock {
                delay(SETTLE_DELAY_MS)
                val list = runCatching { ScriptStore.autoRunList(app) }.getOrDefault(emptyList())
                if (list.isEmpty()) return@withLock
                Log.i(TAG, "auto-run begin, count=${list.size}")
                list.forEach { module ->
                    runCatching {
                        val result = ScriptRunner.run(app, module)
                        Log.i(TAG, "auto-run ${module.name}: code=${result.code}")
                    }.onFailure {
                        Log.w(TAG, "auto-run failed: ${module.name} ${it.message}")
                    }
                }
                Log.i(TAG, "auto-run done")
            }
        }
    }
}