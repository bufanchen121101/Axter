package frb.axeron.manager.netmon

import android.content.Context
import frb.axeron.manager.util.PrivilegeRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 「网络活动」页的数据来源解析：**现场有什么身份，就用精度最高的那一档**。
 *
 * 这套「能力矩阵」是建立在参考项目 Jiumi 之上的生发部分。Jiumi 的做法是
 * 「只要能用 perfetto 就用 perfetto」，没有就什么都不显示；Axter 的处境不同：
 * 用户手上可能只有 ADB(Shizuku)、也可能已经是设备所有者（DO），
 * 所以这里把三条来源拆开各自判断，再给出一个**字节精度**结论：
 *
 * | 精度 | 含义 | 触发条件 |
 * |---|---|---|
 * | [Precision.EXACT] | 能按连接/域名给出字节数 | perfetto `android.network_packets` 可用（A14+） |
 * | [Precision.PER_UID] | 只能给「这个应用一共收发了多少」 | 有「使用情况访问」权限（NetworkStatsManager） |
 * | [Precision.NONE] | 字节数未知（**显示「—」而不是 0**） | 两者都不可用 |
 *
 * 特意不把 [Precision.PER_UID] 冒充成「按域名的字节」：那是另一份数据，
 * 混在一起会让用户误以为某个域名只用了这么多流量。
 */
object TrafficSources {

    /** 字节精度。 */
    enum class Precision {
        /** 包级采样：能归到具体地址 / 域名。 */
        EXACT,

        /** 系统统计口径：只有按应用合计。 */
        PER_UID,

        /** 完全拿不到字节。 */
        NONE,
    }

    /** 一条来源的展示状态。 */
    data class Source(
        val name: String,
        val available: Boolean,
        val detail: String,
    )

    /** 本次页面加载时的来源快照。 */
    data class Snapshot(
        val domain: Source,
        val connection: Source,
        val bytes: Source,
        val precision: Precision,
    )

    /**
     * 汇总一次来源状态。
     *
     * @param owner 本应用是不是设备所有者（决定能不能读系统 DNS 日志）
     * @param loggingEnabled 系统网络日志是否已开启
     */
    suspend fun snapshot(
        context: Context,
        owner: Boolean,
        loggingEnabled: Boolean,
    ): Snapshot {
        val hasChannel = ConnectionProbe.hasChannel()
        val exact = runCatching { PacketTrace.isSupported() }.getOrDefault(false)
        val perUid = TrafficUsage.hasUsageAccess(context)

        val domain = when {
            owner && loggingEnabled -> Source(
                name = "系统网络日志（域名）",
                available = true,
                detail = "设备所有者的 DnsEvent，系统后台记录，进程被杀也照记",
            )

            owner -> Source(
                name = "系统网络日志（域名）",
                available = false,
                detail = "现在是设备所有者，但系统网络日志没开，打开下面的开关即可",
            )

            else -> Source(
                name = "系统网络日志（域名）",
                available = false,
                detail = "当前不是设备所有者；域名只能靠已记录的历史或连接反查",
            )
        }

        val connection = Source(
            name = "内核连接（Root / ADB）",
            available = hasChannel,
            detail = if (hasChannel) {
                "读 /proc/net 的 socket 表，按 uid 归属；只覆盖存活连接"
            } else {
                "需要 Root 或 ADB（Shizuku / Axeron server）身份"
            },
        )

        val bytes = when {
            exact -> Source(
                name = "字节计数（Perfetto）",
                available = true,
                detail = "包级采样（Android 14+ 的 android.network_packets），可归到具体地址与域名",
            )

            perUid -> Source(
                name = "字节计数（系统统计）",
                available = true,
                detail = "系统流量统计，只能给出「这个应用合计收发了多少」，不能按域名拆分",
            )

            else -> Source(
                name = "字节计数",
                available = false,
                detail = "需要 Android 14+ 的包级采样，或「使用情况访问」权限；当前都不可用",
            )
        }

        val precision = when {
            exact -> Precision.EXACT
            perUid -> Precision.PER_UID
            else -> Precision.NONE
        }

        return Snapshot(domain, connection, bytes, precision)
    }

    /**
     * 「使用情况访问」的自动授权（生发点之一）。
     *
     * Jiumi 只在自己的界面里提示用户去系统设置手动勾选；这里只要存在
     * root / Shizuku / Axeron server 任一身份，就直接
     * `appops set <pkg> GET_USAGE_STATS allow` 给自己开上，用户不用离开页面。
     *
     * @return 最终是否可用（无特权身份且未授权时为 false）
     */
    suspend fun ensureUsageAccess(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (TrafficUsage.hasUsageAccess(context)) return@withContext true
        val hasChannel = PrivilegeRouter.isRootGranted() ||
                PrivilegeRouter.isShizukuGranted() ||
                PrivilegeRouter.isServerAlive()
        if (!hasChannel) return@withContext false
        runCatching { TrafficUsage.grantUsageAccess(context) }.getOrDefault(false)
    }
}