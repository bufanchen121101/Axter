package frb.axeron.manager.appmgr

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager

/**
 * 「当前用户不可见（已卸载 / 被隐藏）但包仍存在」的应用**实时扫描**。
 *
 * ## 为什么不看卸载记录
 * 用户口径：被 ADB / 设备所有者卸载的应用，系统里其实「查得到」，不需要先经过
 * 本应用卸一遍才给恢复。因此列表的数据源改为实时查询；记录只用来补充
 * 「当时用的是哪种方式」，以及那些系统里彻底看不见的挂载型条目
 * （见 [AppRestoreViewModel] 的合并逻辑）。
 *
 * ## 判据（逐行对照 Scene 反编译实现）
 * Scene 的「应用找回」（`ActivityAppRetrieve`）里取列表的是 `a/jl0.a(Context)`：
 *
 * ```java
 * for (PackageInfo pi : pm.getInstalledPackages(MATCH_UNINSTALLED_PACKAGES)) {
 *     try { pm.getApplicationInfo(pi.packageName, 0); }   // 普通口径读得到 → 没卸载
 *     catch (Exception e) {                                // 读不到 → 已卸载 / 被隐藏
 *         list.add(pm.getApplicationInfo(pi.packageName, MATCH_UNINSTALLED_PACKAGES));
 *     }
 * }
 * ```
 *
 * 这条判据同时覆盖两种「当前用户看不到」的状态：
 *  - `pm uninstall --user <serial>`（ADB / DO / root 的用户级卸载）；
 *  - `pm hide`（隐藏：包还在，需要 `pm unhide` 才能恢复）。
 * 两者在恢复动作上是同一套命令（unhide + enable + install-existing），所以合并列出。
 *
 * ## 为什么不能只看 FLAG_INSTALLED
 * 见 [frb.axeron.manager.util.InstalledApps.isInstalled] 的注释：`pm hide` 与
 * 用户级卸载在该位上都是 0，而 `MATCH_UNINSTALLED_PACKAGES` 会把两者一起返回。
 * 这里要的恰恰是「两者都要能恢复」，所以直接沿用 Scene 的可见性判据。
 *
 * 只做包查询、不执行任何 shell 命令，因此**不需要任何权限身份**；
 * 真正的恢复动作仍由 [AppRestoreOps] 按当前身份执行。
 */
object UninstalledApps {

    /** 一条可恢复的「不可见应用」。 */
    data class Item(
        val pkg: String,
        val label: String,
        /** 系统应用（决定卡片是否标「系统应用」）。 */
        val systemApp: Boolean,
    )

    /**
     * 扫描当前用户「不可见但包还在」的应用。
     *
     * 失败（厂商裁剪权限、PM 异常）一律退化为空列表，绝不抛给界面。
     * 结果按应用名排序，方便肉眼找。
     */
    fun scan(context: Context): List<Item> {
        val pm = context.packageManager
        val packages = runCatching {
            pm.getInstalledPackages(PackageManager.MATCH_UNINSTALLED_PACKAGES)
        }.getOrNull() ?: return emptyList()

        val out = ArrayList<Item>()
        for (pi in packages) {
            val pkg = pi.packageName ?: continue
            if (pkg == context.packageName) continue
            // 普通口径读得到 → 当前用户正常可见，不是「已卸载」
            val visible = runCatching { pm.getApplicationInfo(pkg, 0) }.isSuccess
            if (visible) continue
            val info = runCatching {
                pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
            }.getOrNull() ?: continue
            // 连 install-existing 都无从下手的空壳（没有 APK 路径）直接跳过
            if (info.sourceDir.isNullOrEmpty()) continue
            val label = runCatching { info.loadLabel(pm)?.toString().orEmpty() }
                .getOrDefault("")
                .ifBlank { pkg }
            out += Item(
                pkg = pkg,
                label = label,
                systemApp = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
            )
        }
        out.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
        return out
    }
}
