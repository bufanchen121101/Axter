package frb.axeron.manager.netmon

import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Process
import frb.axeron.manager.util.PrivilegeRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 某个应用的**上传 / 下载流量**统计。
 *
 * 数据来自系统自己的 [NetworkStatsManager]（即设置里「流量使用情况」的那份数据），
 * 与抓包无关：计的是真实收发字节数，短连接也算。
 *
 * 读取需要「使用情况访问」权限（`PACKAGE_USAGE_STATS`，属 appop）。三条获取路径：
 *  1. 有 root → `su -c appops set <pkg> GET_USAGE_STATS allow`；
 *  2. 有 ADB/Shizuku → 同一条命令以 shell 身份执行；
 *  3. 都没有 → 由界面引导用户到系统设置里手动勾选。
 */
object TrafficUsage {

    /** 上下行字节数。 */
    data class Traffic(val rx: Long, val tx: Long) {
        val total: Long get() = rx + tx
    }

    /** 现在能不能直接读系统流量统计。 */
    fun hasUsageAccess(context: Context): Boolean = runCatching {
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = appOps.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            context.packageName,
        )
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    /** 用 root / ADB 身份给自己开「使用情况访问」。 */
    suspend fun grantUsageAccess(context: Context): Boolean {
        val cmd = "appops set ${context.packageName} GET_USAGE_STATS allow"
        val r = PrivilegeRouter.exec(cmd, timeoutMs = 15_000L)
        if (!r.ok) return false
        // appops 改完到 AppOpsManager 侧生效有极短延迟，重试几次再下结论。
        repeat(5) {
            if (hasUsageAccess(context)) return true
            withContext(Dispatchers.IO) { Thread.sleep(120) }
        }
        return hasUsageAccess(context)
    }

    /**
     * 查某个 uid 在 [from]..[to] 区间内的流量。
     *
     * @return 无权限/查询失败时返回 null（调用方据此显示引导）
     */
    suspend fun query(context: Context, uid: Int, from: Long, to: Long): Traffic? = withContext(Dispatchers.IO) {
        if (!hasUsageAccess(context)) return@withContext null
        val manager = context.getSystemService(NetworkStatsManager::class.java) ?: return@withContext null
        var rx = 0L
        var tx = 0L
        var ok = false
        for (type in NETWORK_TYPES) {
            runCatching {
                @Suppress("DEPRECATION")
                manager.querySummary(type, null, from, to).use { stats ->
                    val bucket = NetworkStats.Bucket()
                    while (stats.hasNextBucket()) {
                        stats.getNextBucket(bucket)
                        if (bucket.uid != uid) continue
                        rx += bucket.rxBytes
                        tx += bucket.txBytes
                        ok = true
                    }
                }
            }
        }
        if (ok) Traffic(rx, tx) else Traffic(0, 0)
    }

    @Suppress("DEPRECATION")
    private val NETWORK_TYPES = listOf(
        ConnectivityManager.TYPE_WIFI,
        ConnectivityManager.TYPE_MOBILE,
    )

    /** 把字节数变成「12.3 MB」这样的短文本。 */
    fun format(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = listOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble() / 1024
        var index = 0
        while (value >= 1024 && index < units.lastIndex) {
            value /= 1024
            index++
        }
        return if (value >= 100) "${value.toInt()} ${units[index]}"
        else String.format("%.1f %s", value, units[index])
    }
}