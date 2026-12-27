package frb.axeron.manager.ui.viewmodel

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.application
import androidx.lifecycle.viewModelScope
import frb.axeron.api.Axeron
import frb.axeron.manager.ui.util.HanziToPinyin
import frb.axeron.manager.util.InstalledApps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PrivilegeViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val FLAG_ALLOWED = 1 shl 1
        private const val FLAG_DENIED = 1 shl 2
        private const val MASK_PERMISSION = FLAG_ALLOWED or FLAG_DENIED
    }

    var isRefreshing: Boolean by mutableStateOf(false)
        private set

    var search by mutableStateOf("")

    /**
     * 【特权页 · 显示系统应用】顶栏「⋮」菜单里的开关。
     *
     * 置 true 后列表把系统应用一起列出（仍排除本应用自身，避免把自己也当成可管理的第三方应用）。
     * 由于 [privilegeList] 是 derivedStateOf，读到这里会在开关变化时自动重组过滤结果，
     * 不需要重新扫描安装列表。
     */
    var showSystem by mutableStateOf(false)

    val privilegeList by derivedStateOf {
        // 【v1.6.2 修复 · 搜索框只有空白时绕过「显示系统应用」过滤】
        // 旧实现直接对原始字符串 `search.isEmpty()` 判断。只要搜索框里有一个空格
        // （空白字符在界面上看不见，placeholder 又因「非空」而隐藏，看起来还是空框），
        // 就会走进下面的搜索分支 —— 该分支为了「能搜到系统应用」不再按 FLAG_SYSTEM 过滤，
        // 于是整机 400+ 个应用（含全部系统应用）被列出来，而「显示系统应用」开关仍是关闭。
        // 现在统一用 trim 后的关键字：纯空白 = 没有搜索。匹配也只用 trimmed 值。
        val currentSearch = search.trim()
        val allPrivileges = privileges.values

        if (currentSearch.isEmpty()) {
            allPrivileges.filter { it.isNotSystemOrSelf() }.toList()
        } else {
            // 【修复 · 搜不到系统应用】
            // 旧实现无论有没有关键字都先过一遍 isNotSystemOrSelf()。而该判据在
            // 「显示系统应用」关闭时会把所有 FLAG_SYSTEM 的包全部剔除 ——
            // 于是用户就算输入了准确的包名/应用名，系统应用也永远命中不了。
            // 现在的口径：一旦有搜索关键字，就不再按「显示系统应用」过滤
            // （用户明确输入了要找的东西），只排除本应用自身；
            // 同时补上「APK 文件名」匹配，与 OwnDroid 的查找口径对齐。
            allPrivileges.asSequence()
                .filter { it.uid != android.os.Process.myUid() }
                .filter { app ->
                    app.label.contains(currentSearch, true) ||
                            app.packageName.contains(currentSearch, true) ||
                            app.apkFileName().contains(currentSearch, true) ||
                            //Panggil hanya jika perlu
                            (currentSearch.any { it.code > 128 } &&
                                    HanziToPinyin.getInstance().toPinyinString(app.label)
                                        .contains(currentSearch, true))
                }
                .toList()
        }
        // 【修复 · 组合期写状态】
        // 旧实现在这里 `.also { isRefreshing = false }`：派生状态是在**组合期间读取**的，
        // 在读取过程中改另一个 mutableState 属于「组合期写状态」，会触发重组警告甚至
        // 反复重组。刷新标志已在 loadInstalledApps 的 finally 里复位，这里不再碰状态。
    }

    // Helper Extension
    private fun AppsViewModel.AppInfo.isNotSystemOrSelf(): Boolean {
        // 本应用自身永远不列出（改了它自己也轮不到「给别的应用授权」）。
        if (uid == android.os.Process.myUid()) return false
        if (showSystem) return true
        // 【容错】枚举口径放宽后（MATCH_UNINSTALLED_PACKAGES），个别包可能没有
        // applicationInfo；旧实现 `applicationInfo!!` 会直接抛 NPE 让整页白掉。
        val flags = packageInfo.applicationInfo?.flags ?: 0
        return (flags and ApplicationInfo.FLAG_SYSTEM) == 0
    }

    /**
     * 该应用安装包的文件名（如 `base.apk`、`Chrome.apk`）。
     *
     * 与 OwnDroid 一样支持「按 APK 文件名搜索」：有些系统应用的**应用名和包名都很怪**
     * （甚至只有合成包名），但用户能在文件管理器里看到它的 apk 名字。
     * 取不到就返回空串，不参与匹配。
     */
    private fun AppsViewModel.AppInfo.apkFileName(): String =
        packageInfo.applicationInfo?.sourceDir?.substringAfterLast('/') ?: ""

    /**
     * 已安装应用表：**包名 → AppInfo**。
     *
     * 【为什么不再用 uid 作 key（v1.5.0 修复「系统应用显示不全」）】
     * 旧实现是 `associate { uid to AppInfo }`，即「一个 uid 只留最后一个包」。
     * 但系统应用大量**共用 uid**（国产 ROM 上 uid 1000 能挤几十个包），
     * 结果 332 个系统包只剩 237 行，用户看到的就是「系统应用并不全」。
     * 现在一行 = 一个包；而特权本身仍是**按 uid 授予**的（见 [grant] / [revoke]），
     * 所以同 uid 的包会在一次授予后一起变成「已授予」。
     */
    var privileges by mutableStateOf<Map<String, AppsViewModel.AppInfo>>(HashMap())
        private set

    /**
     * 已授予特权的**uid** 数（同 uid 的多个包只算一个，与旧版计数口径保持一致）。
     */
    val privilegedCount by derivedStateOf {
        privileges.values.filter { it.isAdded }.map { it.uid }.distinct().size
    }

    fun granted(uid: Int): Boolean {
        return (Axeron.getFlagsForUid(uid, MASK_PERMISSION) and FLAG_ALLOWED) == FLAG_ALLOWED
    }

    /** 授予：Axeron 的开关是按 uid 记的，所以同 uid 的所有包一起更新。 */
    fun grant(uid: Int) {
        Axeron.updateFlagsForUid(uid, MASK_PERMISSION, FLAG_ALLOWED)
        privileges = privileges.mapValues { (_, app) ->
            if (app.uid == uid) app.copy(isAdded = true) else app
        }
    }

    /** 撤销：同 [grant]，按 uid 一起回写。 */
    fun revoke(uid: Int) {
        Axeron.updateFlagsForUid(uid, MASK_PERMISSION, 0)
        privileges = privileges.mapValues { (_, app) ->
            if (app.uid == uid) app.copy(isAdded = false) else app
        }
    }

    /**
     * 枚举已安装包。
     *
     * 【口径来源】参考项目 OwnDroid 的 `utils/Utils.kt:185`：
     * ```
     * val getInstalledAppsFlags =
     *     if (VERSION.SDK_INT >= 24) MATCH_DISABLED_COMPONENTS or MATCH_UNINSTALLED_PACKAGES else 0
     * ```
     * 这**不是**可选项：被 `pm hide` 隐藏的包、已卸载但保留数据的包，只有带上
     * `MATCH_UNINSTALLED_PACKAGES` 才会出现在结果里；被停用的组件要靠
     * `MATCH_DISABLED_COMPONENTS` 才不被过滤。旧实现传 `0`，所以 systemhelper
     * 这类被隐藏的组件永远读不出来。
     */
    private fun getApplications(): List<PackageInfo> {
        return application.packageManager.getInstalledPackages(InstalledApps.flags)
    }

    /**
     * 该包是否「隐藏 / 已卸载但保留数据」。
     *
     * 判据很直接：它出现在 `MATCH_UNINSTALLED_PACKAGES` 的结果里，却**读不到**
     * 不带 flag 的 `getPackageInfo` —— 说明它对普通调用方不可见。
     * 这比 `DevicePolicyManager.isApplicationHidden` 覆盖面更广
     * （后者只能查到由 DO 隐藏的包，而且调用方必须是 DO）。
     */
    private fun isHidden(pm: PackageManager, packageName: String, info: ApplicationInfo): Boolean {
        // 只有「确实装着、却读不到」才叫已隐藏；卸载后留下的数据壳不算
        // （那种包既不能授权也不能用，不该出现在列表里，见 loadInstalledApps 的过滤）。
        if (!InstalledApps.isInstalled(info)) return false
        return runCatching { pm.getPackageInfo(packageName, 0) }.isFailure
    }

    fun loadInstalledApps(refresh: Boolean = true) {
        if (isRefreshing && refresh) return

        viewModelScope.launch {
            isRefreshing = refresh
            var result: HashMap<String, AppsViewModel.AppInfo>? = null
            try {
                val pm = application.packageManager

                result = withContext(Dispatchers.IO) {
                    val out = HashMap<String, AppsViewModel.AppInfo>()
                    getApplications().forEach { packageInfo ->
                        // 个别「只剩壳」的包没有 applicationInfo，拿不到 uid 就没法授权，
                        // 直接跳过（旧实现这里也是 return@forEach，只是用了 `!!` 会先崩）。
                        val appInfo = packageInfo.applicationInfo ?: return@forEach
                        // 枚举口径放宽后会把「卸载后留下数据」的包也列出来，
                        // 它们既不能授权也不能管理，直接跳过（否则用户会点到无效项）。
                        if (!InstalledApps.isInstalled(appInfo)) return@forEach
                        val name = packageInfo.packageName
                        val uid = appInfo.uid
                        out[name] = AppsViewModel.AppInfo(
                            // 与 OwnDroid 的 `getAppInfo` 同一口径：取不到名字就用包名兜底，
                            // 保证隐藏包也有一行可读的内容（不会出现空标题）。
                            label = runCatching { appInfo.loadLabel(pm).toString().trim() }
                                .getOrNull()
                                ?.takeIf { it.isNotEmpty() }
                                ?: name,
                            packageInfo = packageInfo,
                            isAdded = granted(uid),
                            hidden = isHidden(pm, name, appInfo),
                            suspended = (appInfo.flags and ApplicationInfo.FLAG_SUSPENDED) != 0,
                        )
                    }
                    out
                }
            } catch (t: Throwable) {
                // 【修复】旧实现出异常时 isRefreshing 永远停在 true，
                // 下拉刷新会被 `if (isRefreshing && refresh) return` 直接吞掉，页面卡死在刷新态。
                result = null
            } finally {
                result?.let { privileges = it }
                isRefreshing = false
            }
        }
    }
}