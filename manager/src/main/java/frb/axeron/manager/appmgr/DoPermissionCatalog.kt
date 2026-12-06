package frb.axeron.manager.appmgr

import android.Manifest
import android.os.Build

/**
 * 「底层权限」目录 —— 完全照 OwnDroid 的做法。
 *
 * 数据来源（照抄，不改语义）：
 * `OwnDroid-master/app/src/main/java/com/bintianqi/owndroid/utils/DpmUtils.kt` 里的
 * `runtimePermissions`（33 项），中文名取
 * `app/src/main/res/values-zh-rCN/strings.xml` 的 `permission_*` 条目。
 *
 * 三个关键点与 OwnDroid 一致：
 *  1. 这份清单**与目标应用申请了哪些权限无关** —— 系统里每个应用都有这些权限的状态，
 *     所以「每个软件都有」，这正是「软件安装就有的底层权限」的含义。
 *  2. 状态读取 `DevicePolicyManager.getPermissionGrantState(admin, pkg, perm)`，
 *     写 `setPermissionGrantState(admin, pkg, perm, state)`，三态：允许 / 拒绝 / 默认。
 *  3. 按 `Build.VERSION.SDK_INT` 过滤（`requiresApi`），老系统上不显示还不存在的权限。
 */
object DoPermissionCatalog {

    /** 一项底层权限：权限名 + 中文名 + 最低系统版本。 */
    data class PermDef(
        val name: String,
        val label: String,
        val requiresApi: Int = Build.VERSION_CODES.M,
    )

    /**
     * 全部 33 项，顺序与 OwnDroid 的 `runtimePermissions` 完全一致
     * （通知 → 存储 → 媒体 → 相机/录音 → 位置 → 联系人 → 日历 → 蓝牙 →
     *   附近的 Wi-Fi → 电话 → 手机状态 → SIP → 超宽频 → 短信 → 通话记录 →
     *   WAP 推送 → 身体传感器 → 使用情况）。
     *
     * 注意 `READ_PHONE_NUMBERS` 在 OwnDroid 里同样标为「读取手机状态」，
     * 所以列表里会出现两条「读取手机状态」，这里保持不变（照抄其口径）。
     */
    val ALL: List<PermDef> = listOf(
        PermDef(Manifest.permission.POST_NOTIFICATIONS, "发送通知", Build.VERSION_CODES.TIRAMISU),
        PermDef(Manifest.permission.READ_EXTERNAL_STORAGE, "读取外部存储"),
        PermDef(Manifest.permission.WRITE_EXTERNAL_STORAGE, "写入外部存储"),
        PermDef(Manifest.permission.READ_MEDIA_AUDIO, "读取音频", Build.VERSION_CODES.TIRAMISU),
        PermDef(Manifest.permission.READ_MEDIA_VIDEO, "读取视频", Build.VERSION_CODES.TIRAMISU),
        PermDef(Manifest.permission.READ_MEDIA_IMAGES, "读取图片", Build.VERSION_CODES.TIRAMISU),
        PermDef(Manifest.permission.CAMERA, "相机"),
        PermDef(Manifest.permission.RECORD_AUDIO, "录音"),
        PermDef(Manifest.permission.ACCESS_COARSE_LOCATION, "粗略位置"),
        PermDef(Manifest.permission.ACCESS_FINE_LOCATION, "准确位置"),
        PermDef(Manifest.permission.ACCESS_BACKGROUND_LOCATION, "后台获取位置", Build.VERSION_CODES.Q),
        PermDef(Manifest.permission.READ_CONTACTS, "读取联系人"),
        PermDef(Manifest.permission.WRITE_CONTACTS, "写入联系人"),
        PermDef(Manifest.permission.READ_CALENDAR, "读取日历"),
        PermDef(Manifest.permission.WRITE_CALENDAR, "写入日历"),
        PermDef(Manifest.permission.BLUETOOTH_CONNECT, "蓝牙连接", Build.VERSION_CODES.S),
        PermDef(Manifest.permission.BLUETOOTH_SCAN, "蓝牙扫描", Build.VERSION_CODES.S),
        PermDef(Manifest.permission.BLUETOOTH_ADVERTISE, "使设备可被发现", Build.VERSION_CODES.S),
        PermDef(Manifest.permission.NEARBY_WIFI_DEVICES, "附近的Wi-Fi设备", Build.VERSION_CODES.TIRAMISU),
        PermDef(Manifest.permission.CALL_PHONE, "打电话"),
        PermDef(Manifest.permission.ANSWER_PHONE_CALLS, "接电话", Build.VERSION_CODES.O),
        PermDef(Manifest.permission.READ_PHONE_NUMBERS, "读取手机状态", Build.VERSION_CODES.O),
        PermDef(Manifest.permission.READ_PHONE_STATE, "读取手机状态"),
        PermDef(Manifest.permission.USE_SIP, "使用SIP"),
        PermDef(Manifest.permission.UWB_RANGING, "超宽频", Build.VERSION_CODES.S),
        PermDef(Manifest.permission.READ_SMS, "读取短信"),
        PermDef(Manifest.permission.RECEIVE_SMS, "接收短信"),
        PermDef(Manifest.permission.SEND_SMS, "发送短信"),
        PermDef(Manifest.permission.READ_CALL_LOG, "读取通话记录"),
        PermDef(Manifest.permission.WRITE_CALL_LOG, "写入通话记录"),
        PermDef(Manifest.permission.RECEIVE_WAP_PUSH, "接收WAP推送"),
        PermDef(Manifest.permission.BODY_SENSORS, "身体传感器"),
        PermDef(Manifest.permission.BODY_SENSORS_BACKGROUND, "后台使用身体传感器", Build.VERSION_CODES.TIRAMISU),
        PermDef(Manifest.permission.ACTIVITY_RECOGNITION, "查看使用情况", Build.VERSION_CODES.Q),
    ).filter { Build.VERSION.SDK_INT >= it.requiresApi }

    /** 权限名 → 定义。 */
    private val BY_NAME: Map<String, PermDef> = ALL.associateBy { it.name }

    /** 中文名（表里没有时借用 [PermissionLabels]，再不行用权限名尾部）。 */
    fun labelOf(permission: String): String =
        BY_NAME[permission]?.label
            ?: PermissionLabels.of(permission, permission.substringAfterLast('.'))

    /** 这项权限是否属于「底层权限」（决定放在哪个区、用哪条通道）。 */
    fun contains(permission: String): Boolean = BY_NAME.containsKey(permission)
}
