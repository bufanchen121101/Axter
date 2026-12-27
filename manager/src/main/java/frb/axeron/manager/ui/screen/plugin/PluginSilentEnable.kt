package frb.axeron.manager.ui.screen.plugin

import android.content.Context
import android.util.Log
import frb.axeron.api.AxeronPluginService
import frb.axeron.server.PluginInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 启用一个模块。
 *
 * 【R1】启用成功后不再做后台静默抓取（原 scheduleSilentCapture / captureRealRun 已删除），
 * 只做「写标记 + ignite」这两步真正生效的动作。
 */
object PluginSilentEnable {

    private const val TAG = "PluginSilentEnable"

    /**
     * 启用一个模块。
     *
     * 只做「写标记 + ignite」这两步真正生效的动作，立即返回。
     */
    suspend fun enable(context: Context, plugin: PluginInfo): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val ok = AxeronPluginService.togglePlugin(plugin.dirId, true, plugin.backup)
                Log.i(TAG, "togglePlugin(${plugin.dirId}, true) = $ok")
                if (!ok) {
                    return@withContext Result.failure(
                        IllegalStateException("togglePlugin 返回 false（${plugin.prop.name}）")
                    )
                }
                try {
                    AxeronPluginService.igniteSuspendService()
                } catch (t: Throwable) {
                    // ignite 失败不影响「已启用」这个事实，与原有逻辑一致
                    Log.e(TAG, "igniteSuspendService 失败（启用已生效）", t)
                }
                Result.success(Unit)
            } catch (t: Throwable) {
                Log.e(TAG, "启用失败 dirId=${plugin.dirId}", t)
                Result.failure(t)
            }
        }
}
