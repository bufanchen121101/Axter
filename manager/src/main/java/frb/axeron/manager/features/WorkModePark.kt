package frb.axeron.manager.features

import android.content.Context
import android.util.Log
import frb.axeron.api.Axeron
import frb.axeron.api.AxeronPluginService
import frb.axeron.api.core.AxeronSettings
import frb.axeron.manager.util.PrivilegeRouter
import frb.axeron.server.PluginInfo

/**
 * 【v6.1】切换工作模式（ADB / root / root-shell）后，把模块自动「停放」成待卸载·可恢复。
 *
 * 停放 = 对当前身份下所有非备份模块调用 [AxeronPluginService.uninstallPlugin]
 * （写 `<plugins>/<id>/remove` + `<plugins_update>/<id>/update_remove`）：
 * 卡片显示「重载 → 卸载」、开关关闭、运行按钮变灰、右下角出现「恢复」。
 *
 * 判定：新增持久化 [AxeronSettings.getLastWorkMode]（Identity.prefValue）。
 * 应用启动时与 [PrivilegeRouter.selectedIdentity] 比较：
 *  - 不同 → 停放当前身份下的模块，并写入新身份（避免重复执行）；
 *  - 相同 → 什么都不做；
 *  - 从未写过（首次安装 / 升级后首次启动）→ 只记录当前身份，不停放。
 *
 * 说明：ADB 与 root / root-shell 的模块目录是两套
 * （`.../com.android.shell/axeron/plugins` vs `.../android/axeron/plugins`），
 * 所以只在「进入新身份之后」对当前身份的目录做停放，不在旧身份里提前做。
 */
object WorkModePark {

    private const val TAG = "WorkModePark"

    /**
     * 启动时调用（后台线程）。
     *
     * @return 本次停放的模块数（0 = 没触发 / 没停成）
     */
    suspend fun onStartup(context: Context): Int {
        val current = PrivilegeRouter.selectedIdentity().prefValue
        val last = AxeronSettings.getLastWorkMode()
        if (last < 0) {
            // 首次运行：只记录当前身份，不停放。
            AxeronSettings.setLastWorkMode(current)
            return 0
        }
        if (last == current) return 0
        // binder 不可用：本次跳过错峰，下次启动再试（不写新身份，避免把「没停成」当成已完成）。
        val binderAlive = runCatching { Axeron.pingBinder() }.getOrDefault(false)
        if (!binderAlive) {
            Log.w(TAG, "park skipped: binder unavailable, retry next start")
            return 0
        }
        val plugins = runCatching { Axeron.getPlugins() }.getOrNull() ?: return 0
        var parked = 0
        var failed = 0
        for (p in plugins) {
            if (p == null || p.backup || p.dirId.isBlank()) continue
            val ok = runCatching {
                AxeronPluginService.uninstallPlugin(p.dirId, backup = false)
            }.getOrDefault(false)
            if (ok) parked++ else failed++
        }
        Log.i(TAG, "work mode changed $last -> $current : parked=$parked failed=$failed")
        // 触发后写入新身份，避免重复执行。
        AxeronSettings.setLastWorkMode(current)
        return parked
    }

    /**
     * 「恢复」按钮在非挂载层身份（root / root-shell / 无挂载层）下的「重新安装」：
     *  1) [AxeronPluginService.restorePlugin] 清 `remove` + `update_remove`（徽标消失、开关恢复可点）；
     *  2) 模块原本可用（未被 disable）→ [AxeronPluginService.togglePlugin] 重新启用 + ignite；
     *  3) 调用方刷新模块列表。
     *
     * 不重跑 customize.sh（没有原始 zip）。
     */
    suspend fun reinstallAfterPark(context: Context, plugin: PluginInfo): Boolean {
        val restored = runCatching {
            AxeronPluginService.restorePlugin(plugin.dirId, plugin.backup)
        }.getOrDefault(false)
        if (!restored) return false
        if (plugin.enabled) {
            val enabled = runCatching {
                AxeronPluginService.togglePlugin(plugin.dirId, true, plugin.backup)
            }.getOrDefault(false)
            if (enabled) {
                runCatching { AxeronPluginService.igniteSuspendService() }
            }
        }
        return true
    }
}
