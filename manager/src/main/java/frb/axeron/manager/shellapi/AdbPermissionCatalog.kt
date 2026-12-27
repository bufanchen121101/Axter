package frb.axeron.manager.shellapi

/**
 * 【v1.6.6】ADB 权限管理条目。
 *
 * 这些不是 Axeron 方法，而是 Android 权限（protectionLevel 为 signature / privileged /
 * development / appop）。列表固定在管理弹窗里，不依赖目标 App 是否声明。
 *
 * [typeLabel] 用最短的词说明系统按什么判它：
 *  - 开发：带 development 标志，ADB 通道可尝试 pm grant；
 *  - AppOps：WRITE_SETTINGS，走 appops；
 *  - 签名 / 特权：signature / privileged，普通 ADB 通道通常授不了，所以界面统一标“可能无法生效”。
 */
object AdbPermissionCatalog {

    data class Item(
        val permission: String,
        val shortName: String,
        val typeLabel: String,
        /** 非 null 表示用 appops 这条通道；值就是写进 appops 命令的 op 名。 */
        val appOp: String? = null,
    )

    val ALL: List<Item> = listOf(
        Item("android.permission.WRITE_SECURE_SETTINGS", "WRITE_SECURE_SETTINGS", "开发"),
        Item("android.permission.WRITE_SETTINGS", "WRITE_SETTINGS", "AppOps", "WRITE_SETTINGS"),
        Item("android.permission.WRITE_DEVICE_CONFIG", "WRITE_DEVICE_CONFIG", "签名"),
        Item("android.permission.READ_DEVICE_CONFIG", "READ_DEVICE_CONFIG", "签名"),
        Item("android.permission.WRITE_ALLOWLISTED_DEVICE_CONFIG", "WRITE_ALLOWLISTED_DEVICE_CONFIG", "签名"),
        Item("android.permission.CHANGE_CONFIGURATION", "CHANGE_CONFIGURATION", "开发"),
        Item("android.permission.SET_ANIMATION_SCALE", "SET_ANIMATION_SCALE", "开发"),
        Item("android.permission.SET_DEBUG_APP", "SET_DEBUG_APP", "开发"),
        Item("android.permission.SET_PROCESS_LIMIT", "SET_PROCESS_LIMIT", "开发"),
        Item("android.permission.SET_ALWAYS_FINISH", "SET_ALWAYS_FINISH", "开发"),
        Item("android.permission.DISABLE_HIDDEN_API_CHECKS", "DISABLE_HIDDEN_API_CHECKS", "签名"),
        Item("android.permission.LOG_COMPAT_CHANGE", "LOG_COMPAT_CHANGE", "特权"),
        Item("android.permission.READ_COMPAT_CHANGE_CONFIG", "READ_COMPAT_CHANGE_CONFIG", "特权"),
        Item("android.permission.OVERRIDE_COMPAT_CHANGE_CONFIG", "OVERRIDE_COMPAT_CHANGE_CONFIG", "特权"),
    )
}
