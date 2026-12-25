package frb.axeron.manager.appmgr

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 一次「可恢复的卸载」的**卸载方式**。
 *
 * 只收录用户口径里的三类「特殊方式卸载」：
 *  1. [ADB_USER]  —— ADB/shell(uid 2000) 执行 `pm uninstall --user`（**仅当前用户**移除）；
 *  2. [DO_USER]   —— 设备所有者走特殊接口（Dhizuku + `deletePackageAsUser`，或
 *                    `PackageInstaller` + `DELETE_SYSTEM_APP`）**仅当前用户**移除；
 *  3. [ROOT_MOUNT]—— root 身份写入 systemless 屏蔽模块（开机由挂载层覆盖 APK）。
 *
 * 另补 [ROOT_USER]：root 身份执行 `pm uninstall --user`（不是挂载）。
 * 这类同样能用 `pm install-existing` 恢复，故一并记录 —— 否则用户会看到
 * 「root 模式下卸载的应用没进恢复列表」。
 *
 * **不记录**的两类（按用户口径，恢复列表里不显示）：
 *  - ADB 直接卸载（`pm uninstall <pkg>`，全用户）；
 *  - 设备所有者直接卸载（`PackageInstaller` 无 `DELETE_SYSTEM_APP`，全用户）。
 * 这两种是真删除，系统里已无包可「恢复」，写进去只会给出永远失败的按钮。
 *
 * ## [UNRECORDED] 为什么存在（本轮改动）
 * 恢复列表的数据源已改为**系统实时扫描**（见 [UninstalledApps]），
 * 因此会列出「不是本应用卸的」条目 —— 这些条目没有记录可查，
 * 用本值表示「方式未知，但系统里查得到、可以恢复」。
 */
enum class RestoreKind(val label: String) {
    ADB_USER("ADB · 当前用户"),
    DO_USER("设备所有者 · 当前用户"),
    ROOT_USER("Root · 当前用户"),
    ROOT_MOUNT("Root · 系统挂载"),

    /**
     * 系统里实时扫描到的「当前用户已卸载 / 被隐藏」应用，但**没有**本应用的卸载记录。
     *
     * 典型来源：用户在别的工具里卸的、通过 ADB / 设备所有者直接卸的，
     * 或本来就被 `pm hide` 隐藏的包。这类条目在系统里仍查得到包，
     * `pm install-existing` 就能装回，只是「当时用什么方式卸的」无从得知。
     */
    UNRECORDED("系统已卸载 · 未记录方式"),
}

/**
 * 一条可恢复的卸载记录。
 *
 * @param pkg        包名（唯一键）
 * @param label      卸载时读到的应用名（卸载后 PM 仍可能读到，但存一份防止 APK 被清掉）
 * @param kind       卸载方式，决定恢复通道与卡片上的标注
 * @param userSerial 卸载时针对的用户序号（`pm --user` 用的那个，与既有卸载命令同口径）
 * @param modulePath 仅 [RestoreKind.ROOT_MOUNT] 使用：**模块内**相对路径，
 *                   形如 `/system/app/Foo/Foo.apk`（不含 `/data/adb/modules/<id>` 前缀）
 * @param manager    写入时的 root 管理器名（Magisk/KernelSU/APatch），只用于提示文案
 * @param systemApp  卸载目标当时是否为系统应用
 * @param timeMs     记录时间
 */
data class RestoreEntry(
    val pkg: String,
    val label: String,
    val kind: RestoreKind,
    val userSerial: Long,
    val modulePath: String? = null,
    val manager: String = "",
    val systemApp: Boolean = false,
    val timeMs: Long = System.currentTimeMillis(),
)

/**
 * 可恢复卸载记录的持久化。
 *
 * 设计边界（不改公共路径）：
 *  - 只用 manager 模块自己的 `SharedPreferences`，**不碰** `AxeronSettings`（api 模块，
 *    跨进程共享，模块通道也读它）；
 *  - 用 Android 内置 `org.json` 序列化，不引入新依赖、不建 Room 表；
 *  - 同包名**覆盖**（一个应用只保留最新一次卸载记录），上限 [MAX_ENTRIES] 条。
 */
object AppRestoreStore {

    private const val PREFS = "axter_app_restore"
    private const val KEY = "entries"
    private const val MAX_ENTRIES = 200

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 读取全部记录（最新在前）。任何解析异常都退化为「空列表」，绝不抛给界面。 */
    fun list(context: Context): List<RestoreEntry> {
        val raw = runCatching { prefs(context).getString(KEY, null) }.getOrNull()
            ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<RestoreEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val pkg = o.optString("pkg").trim()
            if (pkg.isEmpty()) continue
            val kind = runCatching { RestoreKind.valueOf(o.optString("kind")) }
                .getOrDefault(RestoreKind.ADB_USER)
            out += RestoreEntry(
                pkg = pkg,
                label = o.optString("label").ifBlank { pkg },
                kind = kind,
                userSerial = o.optLong("userSerial", 0L),
                modulePath = o.optString("modulePath").takeIf { it.isNotBlank() },
                manager = o.optString("manager"),
                systemApp = o.optBoolean("systemApp", false),
                timeMs = o.optLong("timeMs", 0L),
            )
        }
        return out
    }

    /** 新增/更新一条记录（同包名覆盖，最新在前）。 */
    fun add(context: Context, entry: RestoreEntry) {
        val cur = list(context).toMutableList()
        cur.removeAll { it.pkg == entry.pkg }
        cur.add(0, entry)
        while (cur.size > MAX_ENTRIES) cur.removeAt(cur.lastIndex)
        save(context, cur)
    }

    /** 删除一条（恢复成功后调用）。 */
    fun remove(context: Context, pkg: String) {
        val cur = list(context).toMutableList()
        cur.removeAll { it.pkg == pkg }
        save(context, cur)
    }

    /** 清空全部记录。 */
    fun clear(context: Context) {
        save(context, emptyList())
    }

    private fun save(context: Context, entries: List<RestoreEntry>) {
        val arr = JSONArray()
        entries.forEach { e ->
            runCatching {
                arr.put(
                    JSONObject()
                        .put("pkg", e.pkg)
                        .put("label", e.label)
                        .put("kind", e.kind.name)
                        .put("userSerial", e.userSerial)
                        .put("modulePath", e.modulePath ?: "")
                        .put("manager", e.manager)
                        .put("systemApp", e.systemApp)
                        .put("timeMs", e.timeMs)
                )
            }
        }
        runCatching { prefs(context).edit().putString(KEY, arr.toString()).apply() }
    }
}
