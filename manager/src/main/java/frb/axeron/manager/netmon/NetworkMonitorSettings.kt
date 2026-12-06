package frb.axeron.manager.netmon

import android.content.Context

/**
 * 「网络活动记录」总开关（特权用户页「⋮」菜单里那一个）。
 *
 * 域名记录的真正数据源是**设备所有者的系统网络日志**
 * （`DevicePolicyManager.setNetworkLoggingEnabled` + `retrieveNetworkLogs` 的 `DnsEvent`），
 * 由系统在后台记录，本应用不需要常驻、也不需要建立 VPN。
 * 这里只保存用户的偏好，具体开关同步由调用方落到系统上
 * （见 `frb.axeron.manager.owner.DeviceOwnerExt.setNetworkLogging`）。
 *
 * 默认**开启**：默认允许多记；系统不支持时调用方会如实提示。
 */
object NetworkMonitorSettings {

    private const val PREF = "axter_netmon"
    private const val KEY_ENABLED = "enabled"

    fun isEnabled(context: Context): Boolean = runCatching {
        context.applicationContext
            .getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)
    }.getOrDefault(true)

    fun setEnabled(context: Context, enabled: Boolean) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ENABLED, enabled).apply()
        }
    }
}
