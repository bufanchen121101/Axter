package frb.axeron.manager.util

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File

/**
 * 已安装应用的**枚举口径**（与参考项目 OwnDroid 的 `getInstalledAppsFlags` 逐字一致）。
 *
 * 旧实现用 `getInstalledPackages(0)` / `getInstalledApplications(GET_META_DATA)`：
 * 后者与「能不能列出包」毫无关系，而 `0` 意味着**不要任何附加集合**——
 * 于是被 `pm hide` 隐藏的包、被停用（disabled）的包、已卸载但保留数据的包
 * 统统不会出现在列表里。用户在特权页搜 `systemhelper` 搜不到，根因就在这里。
 *
 * `MATCH_UNINSTALLED_PACKAGES` 会连「隐藏 / 已卸载但保留数据」的包一起返回，
 * `MATCH_DISABLED_COMPONENTS` 保证被停用的组件不被过滤。两者组合才是全量口径。
 *
 * 注意：这是 `PackageManager` 的常量，`MATCH_UNINSTALLED_PACKAGES` 在 API 24 起可用，
 * 低版本没有该语义（返回 0 与原行为一致）。
 */
object InstalledApps {

    /** 枚举全部已安装包时使用的 flags。 */
    val flags: Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
        } else {
            0
        }

    /**
     * 这个包现在**确实装着**，而不是「卸载后留下的数据壳」。
     *
     * [flags] 会把残留包一起列出来（这是能读到被隐藏包的代价）。但残留包既不能授权、
     * 也不能管理，混在列表里只会让人误点，所以展示层面要用本函数排掉；
     * 而「已隐藏」徽标也必须以本函数为前置条件 —— 真装着的包读不到才叫隐藏。
     *
     * ## 为什么不能只看 `FLAG_INSTALLED`（本轮 bug）
     *
     * `FLAG_INSTALLED` 表示「**对当前用户**已安装」。它在两种情况下都是 0：
     *   1. 真的卸载了，只剩数据目录（残留壳，应当排掉）；
     *   2. 被 `pm hide` / 厂商「底层保护白名单」隐藏 —— 包还在、还能被管理，
     *      只是当前用户不可见（`systemhelper` 这类就属于这种）。
     *
     * 旧实现只认 flag，于是把第 2 类当成残留壳一起丢掉：查询其实已经拿到了它
     * （`MATCH_UNINSTALLED_PACKAGES` 会返回），却在展示前被过滤掉 ——
     * 参考项目 OwnDroid 不做这道过滤，所以它能列出来，我们列不出来。
     *
     * 区分两种情况的可靠信号是**安装包文件还在不在**：残留壳的 `sourceDir`
     * 指向已删除的路径，被隐藏的包 `sourceDir`（`/data/app/…/base.apk`）依然存在，
     * 而 `/data/app` 是可遍历、APK 可 stat 的，普通应用身份即可判断。
     */
    fun isInstalled(info: ApplicationInfo): Boolean {
        val installedForUser = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                (info.flags and ApplicationInfo.FLAG_INSTALLED) != 0
        if (installedForUser) return true
        return isApkPresent(info)
    }

    /**
     * 安装包文件是否还在（用于区分「被隐藏」与「卸载后残留」）。
     *
     * 只做一次 `exists()`，不读文件、不解压，代价可忽略；权限不足/异常一律按「不在」处理，
     * 保持与旧行为（排掉）一致，不会把真残留壳放进来。
     */
    private fun isApkPresent(info: ApplicationInfo): Boolean {
        val path = info.sourceDir
        if (path.isNullOrEmpty()) return false
        return runCatching { File(path).exists() }.getOrDefault(false)
    }
}
