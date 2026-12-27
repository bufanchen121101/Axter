package frb.axeron.manager.ui.screen

/**
 * 【v1.6.6】设置 → 致谢 → 参考项目。
 *
 * 来源：/sdcard/项目1/_整理/07_参考/（含子目录，已去重）。
 * 内部临时目录（_tmp_*、_kb_jadx、patchtest、liteexp 等）和重复副本不列入。
 */
object ReferenceProjects {
    data class Item(val name: String, val description: String)

    val ALL: List<Item> = listOf(
        Item("Shizuku", "ADB/Root 特权 API 服务"),
        Item("Shizuku-API", "Shizuku 客户端 API"),
        Item("Shevery", "Shizuku 分支（更换包名）"),
        Item("Stellar", "基于 Shizuku 的深度定制分支"),
        Item("KernelSU-Next", "KernelSU 分支"),
        Item("Dhizuku", "设备所有者权限工具"),
        Item("Dhizuku-API", "Dhizuku 的 API/SDK"),
        Item("OwnDroid", "设备所有者设备管理工具"),
        Item("AxManager (Axeron Manager)", "基于 ADB 权限的系统级控制原型"),
        Item("APatch", "内核级 Root 方案"),
        Item("KernelSU", "内核级 Root 方案"),
        Item("Magisk", "Root 与模块框架"),
        Item("Hail", "应用冻结工具"),
        Item("InstallerX Revived", "应用安装器（社区版）"),
        Item("Nova 挂起器", "通过设备所有者挂起应用的模块"),
        Item("AppManager", "Android 应用管理工具"),
        Item("Scene", "Android 系统调校工具"),
        Item("DeBloater", "系统预装应用精简工具"),
        Item("UAD", "Universal Android Debloater"),
        Item("NPatch", "免 Root 的 LSPatch/LSPosed 风格框架"),
        Item("LSPatch", "免 Root 的 Xposed 模块框架"),
        Item("Jiumi（揪咪）", "应用行为监测与管理工具"),
        Item("Operit AI", "开源 Android AI Agent"),
        Item("PocketPal AI", "本地 AI 助手"),
        Item("Metric", "Android 性能监视工具"),
        Item("ClawCodex", "Claude Code 的 Python 实现"),
        Item("Rootless Store", "无 Root 插件管理与运行时平台"),
        Item("Liquid Glass (Backdrop / AndroidLiquidGlass-kmp)", "Compose Multiplatform 液态玻璃效果库"),
        Item("LiquidGlass for Android", "Android View 液态玻璃效果库"),
        Item("Liquid Glass Lab", "Android/iOS 模糊与玻璃效果对比项目"),
        Item("AndroidX Compose 动画", "Compose 动画源码参考"),
        Item("AOSP", "Android 平台源码"),
    )
}
