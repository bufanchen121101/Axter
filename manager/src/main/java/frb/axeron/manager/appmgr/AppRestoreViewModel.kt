package frb.axeron.manager.appmgr

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import frb.axeron.manager.owner.DeviceOwnerExt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「恢复」页的 ViewModel。
 *
 * 列表数据源（本轮改动，用户口径：ADB / 设备所有者卸掉的也要能直接找到）：
 *  1. [UninstalledApps] 实时扫描 —— 当前用户「不可见但包还在」的应用，
 *     包含 `pm uninstall --user`（ADB / DO / root）与 `pm hide` 两种状态；
 *  2. [AppRestoreStore] 记录 —— **只补两类信息**：
 *     · 扫描到的包如果之前被本应用卸过，用记录里的方式做标注；
 *     · 挂载型（[RestoreKind.ROOT_MOUNT]）被屏蔽后 PM 完全看不到，
 *       扫描永远扫不到，只能靠记录列出来并走删模块条目的恢复路径。
 *
 * 另外顺带算每条「当前用户是否已装回」（给卡片标「已恢复」），
 * 并在恢复后把真实结果交给界面。
 *
 * 不改动任何既有 ViewModel / 公共方法。
 */
class AppRestoreViewModel : ViewModel() {

    /** 全部可恢复条目（有卸载方式的排在前面，其余按应用名）。 */
    var entries by mutableStateOf<List<RestoreEntry>>(emptyList())
        private set

    /** 包名 → 当前用户是否已装回（true 表示该条已经恢复）。 */
    var installedMap by mutableStateOf<Map<String, Boolean>>(emptyMap())
        private set

    /** 正在恢复的包名（用于禁用按钮）。 */
    var busyPkg by mutableStateOf<String?>(null)
        private set

    /** 最近一次结果文案（Snackbar）。 */
    var lastResult by mutableStateOf<String?>(null)
        private set

    fun consumeResult() {
        lastResult = null
    }

    /** 重新扫描系统、合并记录，并刷新「是否已装回」状态。 */
    fun refresh(context: Context) {
        viewModelScope.launch {
            val serial = DeviceOwnerExt.userSerial(context)
            val list = withContext(Dispatchers.IO) {
                val records = AppRestoreStore.list(context)
                val byPkg = records.associateBy { it.pkg }
                val scanned = UninstalledApps.scan(context)
                val scannedPkgs = HashSet<String>(scanned.size)

                val merged = ArrayList<RestoreEntry>(scanned.size + records.size)
                scanned.forEach { item ->
                    scannedPkgs += item.pkg
                    val rec = byPkg[item.pkg]
                    merged += if (rec != null) {
                        // 有记录：保留「当时怎么卸的」，名称/系统标记用扫描到的最新值
                        rec.copy(label = item.label, systemApp = item.systemApp)
                    } else {
                        RestoreEntry(
                            pkg = item.pkg,
                            label = item.label,
                            kind = RestoreKind.UNRECORDED,
                            userSerial = serial,
                            systemApp = item.systemApp,
                            timeMs = 0L,
                        )
                    }
                }
                // 挂载型：屏蔽生效时 PM 看不到该包，扫描不到，只能从记录补
                records.forEach { rec ->
                    if (rec.kind == RestoreKind.ROOT_MOUNT && rec.pkg !in scannedPkgs) {
                        merged += rec
                    }
                }
                merged.sortedWith(
                    compareBy<RestoreEntry> {
                        if (it.kind == RestoreKind.UNRECORDED) 1 else 0
                    }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.label }
                )
            }
            entries = list
            installedMap = withContext(Dispatchers.IO) {
                list.associate { it.pkg to AppRestoreOps.isInstalledForUser(context, it.pkg) }
            }
        }
    }

    /** 执行恢复。任何异常都转成人话，绝不让协程崩溃。 */
    fun restore(context: Context, entry: RestoreEntry) {
        if (busyPkg != null) return
        busyPkg = entry.pkg
        viewModelScope.launch {
            val outcome = runCatching { AppRestoreOps.restore(context, entry) }
                .getOrElse { t ->
                    AppRestoreOps.Outcome(
                        false,
                        "恢复失败：" + (t.message ?: t.javaClass.simpleName),
                    )
                }
            lastResult = outcome.message
            busyPkg = null
            refresh(context)
        }
    }

    /** 清掉一条已经失效的记录（用户手动清除时用）。 */
    fun forget(context: Context, pkg: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { AppRestoreStore.remove(context, pkg) }
            refresh(context)
        }
    }
}