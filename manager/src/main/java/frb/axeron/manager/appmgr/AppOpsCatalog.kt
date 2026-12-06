package frb.axeron.manager.appmgr

/**
 * App Ops 的 op 目录。
 *
 * 数据来源：反编译 App Ops 9.0.7（`rikka.appops`）的
 * `resources/res/values-zh-rCN/strings.xml` 中 `op_name_<OP>` 条目（97 项），
 * 以及它的读取方式 `AppOpsManager.getOpsForPackage(uid, pkg, opInts)` /
 * 写入方式 `appops set <pkg> <op> <mode>`。
 *
 * 为什么要有这张表：`AppOpsManager` 公开 SDK 里**没有**枚举全部 op 的接口，
 * App Ops 自己也是把 op 名写死成清单的。op 名的规则固定为
 * `android:` + 大写名的小写形式（如 `READ_CLIPBOARD` → `android:read_clipboard`），
 * 所以这张表在任意 ROM 上都能直接用，不支持的项在读取时会被自然过滤掉。
 *
 * 与 [AppExtraOps.PermissionKind.DANGEROUS] 的分工：
 *  - 运行时权限（相机、录音、联系人…）→ 设备所有者 `setPermissionGrantState`；
 *  - 这里的 op（后台运行、传感器、剪贴板、通知、保持唤醒…）→ `appops set`。
 *    其中与运行时权限同义的 op（如 `android:camera`）不会重复出现，去重在
 *    [AppExtraOps.listPermissions] 里做。
 */
object AppOpsCatalog {

    /** 一项 op：大写名 + 中文名 + 分组标题。 */
    data class OpDef(
        val name: String,
        val label: String,
        val group: String,
    ) {
        /** `appops` 命令行与 `AppOpsManager` 都接受这种写法。 */
        val opStr: String get() = "android:" + name.lowercase()
    }

    const val G_LOCATION = "位置"
    const val G_CAMERA = "相机与麦克风"
    const val G_CONTACTS = "通讯录与通话"
    const val G_MESSAGES = "短信与日历"
    const val G_STORAGE = "存储与媒体"
    const val G_SENSOR = "剪贴板与传感器"
    const val G_NOTIFY = "通知与界面"
    const val G_AUDIO = "音量与音频"
    const val G_BACKGROUND = "后台与系统"
    const val G_CONNECT = "连接与开关"

    /** 表里没有、但本机 appops 表里确实有记录的 op（如 `GET_USAGE_STATS`）归到这里。 */
    const val G_OTHER = "其他底层权限"

    /** 分组顺序（UI 按这个顺序出小标题）。 */
    val GROUP_ORDER = listOf(
        G_LOCATION, G_CAMERA, G_CONTACTS, G_MESSAGES, G_STORAGE,
        G_SENSOR, G_NOTIFY, G_AUDIO, G_BACKGROUND, G_CONNECT, G_OTHER,
    )

    private val LOCATION = setOf(
        "FINE_LOCATION", "COARSE_LOCATION", "GPS", "LOCATION",
        "MONITOR_LOCATION", "MONITOR_HIGH_POWER_LOCATION",
        "WIFI_SCAN", "NEIGHBORING_CELLS", "MOCK_LOCATION",
        "ACCESS_MEDIA_LOCATION",
    )

    private val CAMERA = setOf(
        "CAMERA", "RECORD_AUDIO", "MUTE_MICROPHONE",
        "TAKE_AUDIO_FOCUS", "PLAY_AUDIO", "PROJECT_MEDIA",
    )

    private val CONTACTS = setOf(
        "READ_CONTACTS", "WRITE_CONTACTS",
        "CALL_PHONE", "PROCESS_OUTGOING_CALLS", "ANSWER_PHONE_CALLS", "ACCEPT_HANDOVER",
        "READ_CALL_LOG", "WRITE_CALL_LOG", "ADD_VOICEMAIL", "USE_SIP",
        "READ_PHONE_STATE", "READ_PHONE_NUMBERS", "READ_DEVICE_IDENTIFIERS",
    )

    private val MESSAGES = setOf(
        "READ_SMS", "SEND_SMS", "WRITE_SMS", "RECEIVE_SMS", "RECEIVE_MMS",
        "RECEIVE_WAP_PUSH", "RECEIVE_EMERGECY_SMS", "READ_ICC_SMS", "WRITE_ICC_SMS",
        "SMS_FINANCIAL_TRANSACTIONS", "READ_CELL_BROADCASTS",
        "READ_CALENDAR", "WRITE_CALENDAR",
    )

    private val STORAGE = setOf(
        "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE", "MANAGE_EXTERNAL_STORAGE",
        "READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "READ_MEDIA_AUDIO",
        "WRITE_MEDIA_IMAGES", "WRITE_MEDIA_VIDEO", "WRITE_MEDIA_AUDIO",
        "QUERY_ALL_PACKAGES", "WRITE_WALLPAPER", "WRITE_SETTINGS",
    )

    private val SENSOR = setOf(
        "READ_CLIPBOARD", "WRITE_CLIPBOARD",
        "BODY_SENSORS", "ACTIVITY_RECOGNITION",
        "USE_BIOMETRIC", "USE_FINGERPRINT", "VIBRATE",
    )

    private val NOTIFY = setOf(
        "POST_NOTIFICATION", "ACCESS_NOTIFICATIONS", "TOAST_WINDOW",
        "SYSTEM_ALERT_WINDOW", "PICTURE_IN_PICTURE", "TURN_ON_SCREEN",
        "ASSIST_SCREENSHOT", "ASSIST_STRUCTURE", "BIND_ACCESSIBILITY_SERVICE",
    )

    private val AUDIO = setOf(
        "AUDIO_MASTER_VOLUME", "AUDIO_MEDIA_VOLUME", "AUDIO_RING_VOLUME",
        "AUDIO_NOTIFICATION_VOLUME", "AUDIO_ALARM_VOLUME", "AUDIO_VOICE_VOLUME",
        "AUDIO_BLUETOOTH_VOLUME", "AUDIO_ACCESSIBILITY_VOLUME",
    )

    private val BACKGROUND = setOf(
        "RUN_IN_BACKGROUND", "START_FOREGROUND", "WAKE_LOCK", "BOOT_COMPLETED",
        "GET_ACCOUNTS", "GET_USAGE_STATS", "LOCK_APP", "SU",
        "REQUEST_INSTALL_PACKAGES", "REQUEST_DELETE_PACKAGES",
        "ACTIVATE_VPN", "MANAGE_IPSEC_TUNNELS", "TAKE_MEDIA_BUTTONS",
    )

    private val CONNECT = setOf(
        "BLUETOOTH_CHANGE", "BLUETOOTH_SCAN",
        "WIFI_CHANGE", "NFC_CHANGE", "DATA_CONNECT_CHANGE",
    )

    private fun groupOf(name: String): String = when (name) {
        in LOCATION -> G_LOCATION
        in CAMERA -> G_CAMERA
        in CONTACTS -> G_CONTACTS
        in MESSAGES -> G_MESSAGES
        in STORAGE -> G_STORAGE
        in SENSOR -> G_SENSOR
        in NOTIFY -> G_NOTIFY
        in AUDIO -> G_AUDIO
        in BACKGROUND -> G_BACKGROUND
        in CONNECT -> G_CONNECT
        else -> G_BACKGROUND
    }

    private fun defs(vararg pairs: Pair<String, String>): List<OpDef> =
        pairs.map { OpDef(it.first, it.second, groupOf(it.first)) }

    /**
     * 全部 op（97 项，顺序即界面顺序：按分组排好）。
     *
     * 某项在当前 ROM 上不存在时，[AppExtraOps] 读取阶段会拿到 `null` 并跳过，
     * 所以这里不需要按 SDK 版本裁剪。
     */
    val ALL: List<OpDef> = defs(
        // ── 位置 ──────────────────────────────────────────────────────────────
        "FINE_LOCATION" to "精准位置",
        "COARSE_LOCATION" to "粗略位置",
        "GPS" to "GPS",
        "LOCATION" to "使用位置",
        "MONITOR_LOCATION" to "监测位置",
        "MONITOR_HIGH_POWER_LOCATION" to "监控高电耗位置信息服务",
        "WIFI_SCAN" to "WLAN 扫描",
        "NEIGHBORING_CELLS" to "手机网络扫描",
        "MOCK_LOCATION" to "模拟位置",
        "ACCESS_MEDIA_LOCATION" to "从媒体文件中读取位置信息",
        // ── 相机与麦克风 ───────────────────────────────────────────────────────
        "CAMERA" to "相机",
        "RECORD_AUDIO" to "录制音频",
        "MUTE_MICROPHONE" to "将麦克风静音或取消静音",
        "TAKE_AUDIO_FOCUS" to "音频焦点",
        "PLAY_AUDIO" to "播放音频",
        "PROJECT_MEDIA" to "投影媒体",
        // ── 通讯录与通话 ───────────────────────────────────────────────────────
        "READ_CONTACTS" to "读取联系人",
        "WRITE_CONTACTS" to "修改联系人",
        "CALL_PHONE" to "拨打电话",
        "PROCESS_OUTGOING_CALLS" to "处理拨出电话",
        "ANSWER_PHONE_CALLS" to "接听电话",
        "ACCEPT_HANDOVER" to "继续进行来自其他应用的通话",
        "READ_CALL_LOG" to "读取通话记录",
        "WRITE_CALL_LOG" to "修改通话记录",
        "ADD_VOICEMAIL" to "添加语音邮件",
        "USE_SIP" to "使用 SIP",
        "READ_PHONE_STATE" to "读取手机状态",
        "READ_PHONE_NUMBERS" to "读取手机号码",
        "READ_DEVICE_IDENTIFIERS" to "读取设备识别码",
        // ── 短信与日历 ─────────────────────────────────────────────────────────
        "READ_SMS" to "读取短信",
        "SEND_SMS" to "发送短信",
        "WRITE_SMS" to "编写短信",
        "RECEIVE_SMS" to "接收短信",
        "RECEIVE_MMS" to "接收彩信",
        "RECEIVE_WAP_PUSH" to "接收 WAP PUSH 消息",
        "RECEIVE_EMERGECY_SMS" to "接收紧急短信",
        "READ_ICC_SMS" to "读取 ICC 短信",
        "WRITE_ICC_SMS" to "写入 ICC 短信",
        "SMS_FINANCIAL_TRANSACTIONS" to "付费短信权限",
        "READ_CELL_BROADCASTS" to "读取小区广播",
        "READ_CALENDAR" to "读取日历",
        "WRITE_CALENDAR" to "修改日历",
        // ── 存储与媒体 ─────────────────────────────────────────────────────────
        "READ_EXTERNAL_STORAGE" to "读取存储空间",
        "WRITE_EXTERNAL_STORAGE" to "写入存储空间",
        "MANAGE_EXTERNAL_STORAGE" to "管理所有文件",
        "READ_MEDIA_IMAGES" to "读取你的照片收藏",
        "READ_MEDIA_VIDEO" to "读取你的视频收藏",
        "READ_MEDIA_AUDIO" to "读取你的音乐收藏",
        "WRITE_MEDIA_IMAGES" to "写入你的照片收藏",
        "WRITE_MEDIA_VIDEO" to "写入你的视频收藏",
        "WRITE_MEDIA_AUDIO" to "写入你的音乐收藏",
        "QUERY_ALL_PACKAGES" to "查询所有软件包",
        "WRITE_WALLPAPER" to "写入壁纸",
        "WRITE_SETTINGS" to "修改系统设置",
        // ── 剪贴板与传感器 ─────────────────────────────────────────────────────
        "READ_CLIPBOARD" to "读取剪贴板内容",
        "WRITE_CLIPBOARD" to "修改剪贴板内容",
        "BODY_SENSORS" to "身体传感器",
        "ACTIVITY_RECOGNITION" to "识别身体活动",
        "USE_BIOMETRIC" to "使用生物识别硬件",
        "USE_FINGERPRINT" to "指纹",
        "VIBRATE" to "振动",
        // ── 通知与界面 ─────────────────────────────────────────────────────────
        "POST_NOTIFICATION" to "通知",
        "ACCESS_NOTIFICATIONS" to "访问通知",
        "TOAST_WINDOW" to "显示 Toast",
        "SYSTEM_ALERT_WINDOW" to "显示在其他应用的上层",
        "PICTURE_IN_PICTURE" to "进入画中画模式",
        "TURN_ON_SCREEN" to "开启屏幕",
        "ASSIST_SCREENSHOT" to "辅助屏幕截图",
        "ASSIST_STRUCTURE" to "辅助结构",
        "BIND_ACCESSIBILITY_SERVICE" to "使用无障碍服务",
        // ── 音量与音频 ─────────────────────────────────────────────────────────
        "AUDIO_MASTER_VOLUME" to "主音量",
        "AUDIO_MEDIA_VOLUME" to "媒体音量",
        "AUDIO_RING_VOLUME" to "铃声音量",
        "AUDIO_NOTIFICATION_VOLUME" to "通知音量",
        "AUDIO_ALARM_VOLUME" to "闹钟音量",
        "AUDIO_VOICE_VOLUME" to "语音音量",
        "AUDIO_BLUETOOTH_VOLUME" to "蓝牙音量",
        "AUDIO_ACCESSIBILITY_VOLUME" to "无障碍功能音量",
        // ── 后台与系统 ─────────────────────────────────────────────────────────
        "RUN_IN_BACKGROUND" to "在后台运行",
        "START_FOREGROUND" to "运行前台服务",
        "WAKE_LOCK" to "保持唤醒状态",
        "BOOT_COMPLETED" to "开机自启动",
        "GET_ACCOUNTS" to "获取帐号",
        "GET_USAGE_STATS" to "获取使用情况统计信息",
        "LOCK_APP" to "锁定应用",
        "SU" to "获取 ROOT 权限",
        "REQUEST_INSTALL_PACKAGES" to "请求安装应用",
        "REQUEST_DELETE_PACKAGES" to "请求删除应用",
        "ACTIVATE_VPN" to "激活 VPN",
        "MANAGE_IPSEC_TUNNELS" to "建立和管理 IPsec Tunnels",
        "TAKE_MEDIA_BUTTONS" to "媒体按钮",
        // ── 连接与开关 ─────────────────────────────────────────────────────────
        "BLUETOOTH_CHANGE" to "开启蓝牙",
        "BLUETOOTH_SCAN" to "蓝牙扫描",
        "WIFI_CHANGE" to "更改 Wi-Fi 状态",
        "NFC_CHANGE" to "切换 NFC",
        "DATA_CONNECT_CHANGE" to "切换移动数据",
    )

    private val BY_NAME: Map<String, OpDef> = ALL.associateBy { it.name.uppercase() }

    /** op 名 → 定义（接受 `android:xxx` 或裸名）。 */
    fun of(op: String?): OpDef? {
        if (op.isNullOrBlank()) return null
        val bare = op.substringAfter(':').uppercase()
        return BY_NAME[bare]
    }

    /** op 的可读名；表里没有时把 op 名美化一下（不返回空）。 */
    fun labelOf(op: String): String =
        of(op)?.label ?: op.substringAfter(':').replace('_', ' ')

    /** 分组顺序号（表外项排最后）。 */
    fun orderOf(group: String?): Int = GROUP_ORDER.indexOf(group).let { if (it < 0) GROUP_ORDER.size else it }
}
