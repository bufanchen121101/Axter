package frb.axeron.manager.appmgr

/**
 * 权限的中文可读名。
 *
 * `PackageManager` 自带的 `loadLabel` 对系统权限经常返回英文长句
 * （例如 `ACCESS_CACHE_FILESYSTEM` → "Allow read content provider"），
 * 甚至对很多内部权限直接返回权限名本身，列表里就没法看了。
 *
 * 这里做三层兜底：
 *  1. 本表命中（按权限名最后一段匹配）→ 中文名；
 *  2. `loadLabel` 返回了像样的名字（含中文 / 不长且不是英文句子）→ 用它；
 *  3. 都不行 → 把 `SHOUTING_SNAKE_CASE` 美化成 `Shouting snake case`。
 */
object PermissionLabels {

    /** 按「权限名最后一段」查表。 */
    private val TABLE: Map<String, String> = mapOf(
        // ── 运行时权限（危险权限，对应 OwnDroid 那 34 项）──────────────────
        "POST_NOTIFICATIONS" to "发送通知",
        "READ_EXTERNAL_STORAGE" to "读取外部存储",
        "WRITE_EXTERNAL_STORAGE" to "写入外部存储",
        "READ_MEDIA_AUDIO" to "读取音频",
        "READ_MEDIA_VIDEO" to "读取视频",
        "READ_MEDIA_IMAGES" to "读取图片",
        "READ_MEDIA_VISUAL_USER_SELECTED" to "读取所选的图片/视频",
        "CAMERA" to "相机",
        "RECORD_AUDIO" to "录音",
        "ACCESS_COARSE_LOCATION" to "粗略位置",
        "ACCESS_FINE_LOCATION" to "精确位置",
        "ACCESS_BACKGROUND_LOCATION" to "后台位置",
        "ACCESS_MEDIA_LOCATION" to "照片中的位置信息",
        "READ_CONTACTS" to "读取联系人",
        "WRITE_CONTACTS" to "写入联系人",
        "GET_ACCOUNTS" to "获取账户列表",
        "READ_CALENDAR" to "读取日历",
        "WRITE_CALENDAR" to "写入日历",
        "BLUETOOTH_CONNECT" to "连接蓝牙设备",
        "BLUETOOTH_SCAN" to "扫描蓝牙设备",
        "BLUETOOTH_ADVERTISE" to "广播蓝牙",
        "NEARBY_WIFI_DEVICES" to "附近的 Wi-Fi 设备",
        "CALL_PHONE" to "拨打电话",
        "ANSWER_PHONE_CALLS" to "接听电话",
        "READ_PHONE_STATE" to "读取手机状态",
        "READ_PHONE_NUMBERS" to "读取手机号码",
        "READ_BASIC_PHONE_STATE" to "读取基础手机状态",
        "USE_SIP" to "SIP 网络通话",
        "UWB_RANGING" to "超宽频测距",
        "READ_SMS" to "读取短信",
        "RECEIVE_SMS" to "接收短信",
        "SEND_SMS" to "发送短信",
        "RECEIVE_MMS" to "接收彩信",
        "RECEIVE_WAP_PUSH" to "接收 WAP 推送",
        "READ_CALL_LOG" to "读取通话记录",
        "WRITE_CALL_LOG" to "写入通话记录",
        "PROCESS_OUTGOING_CALLS" to "处理拨出电话",
        "BODY_SENSORS" to "身体传感器",
        "BODY_SENSORS_BACKGROUND" to "后台身体传感器",
        "ACTIVITY_RECOGNITION" to "活动识别",
        "HIGH_SAMPLING_RATE_SENSORS" to "高频传感器",
        "PACKAGE_USAGE_STATS" to "查看使用情况",
        "VIBRATE" to "振动",
        "WAKE_LOCK" to "保持唤醒",
        "FOREGROUND_SERVICE" to "前台服务",
        "RECEIVE_BOOT_COMPLETED" to "开机自启",
        "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" to "忽略电池优化",
        "SCHEDULE_EXACT_ALARM" to "精确闹钟",
        "USE_EXACT_ALARM" to "精确闹钟（免申请）",
        "ACCESS_NOTIFICATION_POLICY" to "勿扰模式访问",
        "INTERNET" to "访问网络",
        "ACCESS_NETWORK_STATE" to "读取网络状态",
        "CHANGE_NETWORK_STATE" to "修改网络状态",
        "ACCESS_WIFI_STATE" to "读取 Wi-Fi 状态",
        "CHANGE_WIFI_STATE" to "修改 Wi-Fi 状态",
        "CHANGE_WIFI_MULTICAST_STATE" to "修改 Wi-Fi 组播状态",
        "BLUETOOTH" to "蓝牙（旧版）",
        "BLUETOOTH_ADMIN" to "管理蓝牙（旧版）",
        "NFC" to "NFC",
        "USE_BIOMETRIC" to "使用生物识别",
        "USE_FINGERPRINT" to "使用指纹",
        "SET_WALLPAPER" to "设置壁纸",
        "SET_WALLPAPER_HINTS" to "设置壁纸尺寸提示",
        "EXPAND_STATUS_BAR" to "展开状态栏",
        "DISABLE_KEYGUARD" to "禁用锁屏",
        "MODIFY_AUDIO_SETTINGS" to "修改音频设置",
        "READ_SYNC_SETTINGS" to "读取同步设置",
        "WRITE_SYNC_SETTINGS" to "修改同步设置",
        "READ_SYNC_STATS" to "读取同步统计",
        "AUTHENTICATE_ACCOUNTS" to "认证账户",
        "MANAGE_ACCOUNTS" to "管理账户",
        "USE_CREDENTIALS" to "使用账户凭据",
        "INSTALL_SHORTCUT" to "创建快捷方式",
        "UNINSTALL_SHORTCUT" to "删除快捷方式",
        "TRANSMIT_IR" to "发射红外",
        "FLASHLIGHT" to "手电筒",
        "CALL_COMPANION_APP" to "通话伴侣应用",
        "QUERY_ALL_PACKAGES" to "查询所有已安装应用",
        "ACCESS_LOCATION_EXTRA_COMMANDS" to "额外定位指令",
        "BIND_ACCESSIBILITY_SERVICE" to "绑定无障碍服务",
        "BIND_NOTIFICATION_LISTENER_SERVICE" to "绑定通知监听服务",
        "BIND_INPUT_METHOD" to "绑定输入法",
        "BIND_DEVICE_ADMIN" to "绑定设备管理器",
        "BIND_VPN_SERVICE" to "绑定 VPN 服务",
        "BIND_JOB_SERVICE" to "绑定后台任务服务",
        "BIND_WALLPAPER" to "绑定壁纸服务",
        "BIND_QUICK_SETTINGS_TILE" to "绑定快捷设置磁贴",
        "BIND_SCREENING_SERVICE" to "绑定来电筛选服务",
        "BIND_CARRIER_SERVICES" to "绑定运营商服务",
        "BIND_TELECOM_CONNECTION_SERVICE" to "绑定通话连接服务",
        "BIND_VOICE_INTERACTION" to "绑定语音交互服务",
        "BIND_REMOTEVIEWS" to "绑定远程视图",
        "BIND_APPWIDGET" to "绑定桌面小部件",
        "BIND_TEXT_SERVICE" to "绑定文字服务",
        "BIND_CHOOSER_TARGET_SERVICE" to "绑定分享目标服务",
        "BIND_CONDITION_PROVIDER_SERVICE" to "绑定情景提供者",
        "BIND_DREAM_SERVICE" to "绑定屏保服务",
        "BIND_MIDI_DEVICE_SERVICE" to "绑定 MIDI 设备服务",
        "BIND_NFC_SERVICE" to "绑定 NFC 服务",
        "BIND_PRINT_SERVICE" to "绑定打印服务",
        "BIND_AUTOFILL_SERVICE" to "绑定自动填充服务",
        "BIND_COMPANION_DEVICE_SERVICE" to "绑定伴侣设备服务",

        // ── 特殊访问（appops 类）─────────────────────────────────────────
        "MANAGE_EXTERNAL_STORAGE" to "所有文件访问",
        "SYSTEM_ALERT_WINDOW" to "显示在其他应用上层",
        "REQUEST_INSTALL_PACKAGES" to "安装未知来源应用",
        "REQUEST_DELETE_PACKAGES" to "请求卸载应用",
        "WRITE_SETTINGS" to "修改系统设置",
        "WRITE_SECURE_SETTINGS" to "修改安全设置",
        "READ_LOGS" to "读取系统日志",
        "DUMP" to "转储系统服务",
        "READ_FRAME_BUFFER" to "读取屏幕画面",
        "CAPTURE_AUDIO_OUTPUT" to "录制系统音频输出",
        "CAPTURE_VIDEO_OUTPUT" to "录制系统视频输出",
        "MODIFY_PHONE_STATE" to "修改手机状态",
        "MANAGE_ONGOING_CALLS" to "管理进行中的通话",
        "CALL_PRIVILEGED" to "特权拨号",
        "WRITE_SMS" to "写入短信",
        "INSTALL_LOCATION_PROVIDER" to "安装定位提供者",
        "ACCESS_MOCK_LOCATION" to "模拟位置",
        "GLOBAL_SEARCH" to "全局搜索",
        "SET_ALARM" to "设置闹钟",
        "SET_TIME" to "设置系统时间",
        "SET_TIME_ZONE" to "设置时区",
        "SET_ANIMATION_SCALE" to "设置动画速度",
        "SET_ALWAYS_FINISH" to "设置离开即销毁",
        "SET_ORIENTATION" to "设置屏幕方向",
        "SET_DEBUG_APP" to "设置调试应用",
        "SET_PROCESS_LIMIT" to "设置进程上限",
        "SET_ACTIVITY_WATCHER" to "监视界面活动",
        "SET_PREFERRED_APPLICATIONS" to "设置首选应用",
        "CHANGE_CONFIGURATION" to "修改配置",
        "CHANGE_COMPONENT_ENABLED_STATE" to "启用/禁用组件",
        "CHANGE_BACKGROUND_DATA_SETTING" to "修改后台数据设置",
        "DEVICE_POWER" to "设备电源控制",
        "REBOOT" to "重启设备",
        "SHUTDOWN" to "关机",
        "STATUS_BAR" to "状态栏控制",
        "STATUS_BAR_SERVICE" to "状态栏服务",
        "KILL_BACKGROUND_PROCESSES" to "结束后台进程",
        "SIGNAL_PERSISTENT_PROCESSES" to "向常驻进程发信号",
        "FORCE_BACK" to "强制返回",
        "BROADCAST_STICKY" to "发送粘性广播",
        "BROADCAST_PACKAGE_REMOVED" to "广播应用移除",
        "BROADCAST_SMS" to "广播短信",
        "BROADCAST_WAP_PUSH" to "广播 WAP 推送",
        "DELETE_PACKAGES" to "卸载应用（系统级）",
        "INSTALL_PACKAGES" to "安装应用（系统级）",
        "CLEAR_APP_CACHE" to "清除应用缓存（系统级）",
        "CLEAR_APP_USER_DATA" to "清除应用数据（系统级）",
        "DELETE_CACHE_FILES" to "删除缓存文件",
        "MOUNT_UNMOUNT_FILESYSTEMS" to "挂载/卸载文件系统",
        "ACCESS_CACHE_FILESYSTEM" to "访问缓存文件系统",
        "ACCESS_SURFACE_FLINGER" to "访问图形合成器",
        "ACCESS_CHECKIN_PROPERTIES" to "访问检入属性表",
        "ACCESS_DOWNLOAD_MANAGER" to "访问下载管理器",
        "ACCESS_DRM_CERTIFICATES" to "访问 DRM 证书",
        "ACCESS_INPUT_FLINGER" to "访问输入分发器",
        "ACCESS_KEYGUARD_SECURE_STORAGE" to "访问锁屏安全存储",
        "ACCESS_NOTIFICATIONS" to "访问通知队列",
        "ACCESS_CONTENT_PROVIDERS_EXTERNALLY" to "外部访问内容提供者",
        "INTERACT_ACROSS_USERS" to "跨用户交互",
        "INTERACT_ACROSS_USERS_FULL" to "跨用户完全交互",
        "INTERACT_ACROSS_PROFILES" to "跨资料交互",
        "INTERNAL_SYSTEM_WINDOW" to "内部系统窗口",
        "MANAGE_USB" to "管理 USB",
        "MANAGE_USERS" to "管理用户",
        "MANAGE_PROFILE_AND_DEVICE_OWNERS" to "管理资料所有者/设备所有者",
        "MANAGE_DEVICE_ADMINS" to "管理设备管理器",
        "MANAGE_APP_TOKENS" to "管理应用令牌",
        "MANAGE_APP_OPS_MODES" to "管理应用操作权限",
        "MANAGE_APP_OPS_STATS" to "管理应用操作统计",
        "UPDATE_APP_OPS_STATS" to "更新应用操作统计",
        "MANAGE_DOCUMENTS" to "管理文档",
        "MANAGE_MEDIA" to "管理媒体",
        "MANAGE_CA_CERTIFICATES" to "管理 CA 证书",
        "MANAGE_ROLE_HOLDERS" to "管理角色持有者",
        "INSTALL_SELF_UPDATES" to "自我更新安装",
        "INSTALL_PACKAGE_UPDATES" to "安装包更新",
        "INSTALL_GRANT_RUNTIME_PERMISSIONS" to "安装时授予运行时权限",
        "CONNECTIVITY_INTERNAL" to "内部网络连接",
        "CONNECTIVITY_USE_RESTRICTED_NETWORKS" to "使用受限网络",
        "NETWORK_SETTINGS" to "网络设置",
        "NETWORK_STACK" to "网络栈",
        "NET_ADMIN" to "网络管理",
        "NET_RAW" to "原始网络套接字",
        "MODIFY_NETWORK_ACCOUNTING" to "修改网络统计",
        "WRITE_APN_SETTINGS" to "修改 APN 设置",
        "WRITE_GSERVICES" to "修改 Google 服务配置",
        "WRITE_DEVICE_CONFIG" to "修改设备配置",
        "READ_DEVICE_CONFIG" to "读取设备配置",
        "WRITE_STATS" to "写入统计",
        "READ_STATS" to "读取统计",
        "PACKAGE_VERIFICATION_AGENT" to "应用校验代理",
        "PACKAGE_USAGE_STATS_INTERNAL" to "内部使用情况统计",
        "RECOVER_STORAGE" to "恢复存储",
        "RETRIEVE_WINDOW_CONTENT" to "读取窗口内容",
        "SUBSCRIBED_FEEDS_READ" to "读取订阅源",
        "SUBSCRIBED_FEEDS_WRITE" to "写入订阅源",
        "READ_TV_LISTINGS" to "读取电视节目单",
        "READ_INPUT_STATE" to "读取输入状态",
        "READ_PRIVILEGED_PHONE_STATE" to "读取特权手机状态",
        "READ_WALLPAPER_INTERNAL" to "读取内置壁纸",
        "SET_WALLPAPER_COMPONENT" to "设置壁纸组件",
        "SET_SCREEN_COMPATIBILITY" to "设置屏幕兼容模式",
        "SET_VR_MANAGER" to "设置 VR 管理器",
        "WRITE_MEDIA_STORAGE" to "写入媒体存储",
        "GET_DETAILED_TASKS" to "获取详细任务信息",
        "REAL_GET_TASKS" to "获取真实任务信息",
        "REMOVE_TASKS" to "移除任务",
        "REORDER_TASKS" to "调整任务顺序",
        "STOP_APP_SWITCHES" to "停止应用切换",
        "FACTORY_TEST" to "出厂测试",
        "BRICK" to "变砖指令",
        "CONTROL_LOCATION_UPDATES" to "控制定位更新",
        "PERSISTENT_ACTIVITY" to "常驻界面",
        "BILLING" to "应用内计费",
        "ACCOUNT_MANAGER" to "账户管理器",
        "CRYPT_KEEPER" to "加密保管",
        "ACCESS_IMS_CALL_SERVICE" to "访问 IMS 通话服务",
        "BIND_CALL_REDIRECTION_SERVICE" to "绑定呼叫转接服务",
        "BIND_CALL_REDIRECTION_PROPERTY" to "呼叫转接属性",
        "BIND_CARRIER_MESSAGING_SERVICE" to "绑定运营商短信服务",
        "BIND_CONTROLS" to "绑定控制项",
        "BIND_CROSS_PROFILE_SERVICE" to "绑定跨资料服务",
        "BIND_DEVICE_ADMIN_2" to "绑定设备管理器（新版）",
        "INTERACT_ACROSS_USERS_FULL_2" to "跨用户完全交互（新版）",
    )

    /** 一律不当作「可读名」的英文句式前缀/特征。 */
    private val ENGLISH_SENTENCE = Regex("^(Allow|Allows|Permission|Permissions|Access|Required)\\b")

    /**
     * 给出可读名。
     *
     * @param permission 完整权限名（`android.permission.XXX`）
     * @param rawLabel   `PermissionInfo.loadLabel` 的结果，可能为空
     */
    fun of(permission: String, rawLabel: String?): String {
        val short = permission.substringAfterLast('.')
        TABLE[short]?.let { return it }

        val raw = rawLabel?.trim().orEmpty()
        val usable = raw.isNotEmpty() &&
                raw != permission &&
                raw != short &&
                !ENGLISH_SENTENCE.containsMatchIn(raw) &&
                raw.length <= 24 &&
                (raw.any { it.code > 0x2E80 } || !raw.contains(' '))
        if (usable) return raw

        return pretty(short)
    }

    /** `MANAGE_USB` → `Manage usb`；`BODY_SENSORS` → `Body sensors`。 */
    private fun pretty(short: String): String {
        if (short.isBlank()) return short
        val words = short.lowercase().split('_').filter { it.isNotEmpty() }
        if (words.isEmpty()) return short
        return words.mapIndexed { index, w ->
            if (index == 0) w.replaceFirstChar { it.uppercase() } else w
        }.joinToString(" ")
    }
}
