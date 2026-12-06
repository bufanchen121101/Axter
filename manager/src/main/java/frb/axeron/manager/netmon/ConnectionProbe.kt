package frb.axeron.manager.netmon

import frb.axeron.manager.util.PrivilegeRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 「网络活动」的连接探测（Root / ADB 数据源）。
 *
 * 设备所有者路径（`DnsEvent`）只能看到**域名查询**，看不到「连到哪个地址」，
 * 且非 DO 时完全没数据。这里补上内核 socket 表这条线：
 *
 *  - 以 root(uid 0) 或 shell(uid 2000) 身份读 `/proc/net/{tcp,tcp6,udp,udp6}`；
 *  - 每行带 **uid**、远端地址、远端端口、**本地端口**、协议、连接状态；
 *  - 按 uid 过滤，就是「这个应用当前连到了哪些地址」。
 *
 * ## 解析口径（照搬 Jiumi 的 `ProcNet`）
 *
 *  | 项 | 规则 |
 *  |---|---|
 *  | TCP 状态 | 只保留 `01,02,04,05,08,09,0B`（有主、有对端的那些；`06 TIME_WAIT` 无主、`0A LISTEN` 无对端，全部丢弃） |
 *  | UDP 状态 | 只保留 `01`（连到单一对端） |
 *  | inode | 为 0 的 socket 已被应用关闭、只是内核还在收尾，丢弃（否则会被算成 root 的连接） |
 *  | 本机地址 | `0.0.0.0` / `127.*` / `::` / `::1` / `fe80:*` 不算「访问了外部」 |
 *  | 地址解码 | 内核按 32 位字的小端打印；IPv4-mapped IPv6 归一成 IPv4；IPv6 做 `::` 压缩 |
 *
 * 保留 **本地端口** 是为了和新加的 [PacketTrace] 对上：perfetto 给的包级字节是
 * `(uid, 协议, 本地端口)` 的流，只有本类提供了本地端口，才能把字节归到远端地址。
 *
 * 局限（如实说明）：内核 socket 表只反映**当前存活**的连接，不保留历史；
 * 页面停留期间按轮询累积。域名由 [DomainStore] 的 DNS 记录按「同 uid + 同地址」反向关联。
 */
object ConnectionProbe {

    /** 一条内核连接。 */
    data class Connection(
        val proto: String,
        val remoteAddress: String,
        val remotePort: Int,
        /** 本端端口：与 perfetto 的包级流对账用。 */
        val localPort: Int,
        val uid: Int,
        val state: String,
        /** socket inode：同一 (uid, 地址, 端口) 下用它区分不同的 socket。 */
        val inode: Long,
    )

    /** 当前是否有可用的提权通道（root / Shizuku / Axeron server）。 */
    fun hasChannel(): Boolean =
        PrivilegeRouter.isRootGranted() ||
                PrivilegeRouter.isShizukuGranted() ||
                PrivilegeRouter.isServerAlive()

    /**
     * 抓一次内核 socket 表快照。
     *
     * @return 解析到的连接；无通道 / 命令失败 / 无权限读取时返回空表
     */
    suspend fun snapshot(): List<Connection> = withContext(Dispatchers.IO) {
        if (!hasChannel()) return@withContext emptyList()
        val result = runCatching {
            PrivilegeRouter.exec(
                "for f in tcp tcp6 udp udp6; do echo \"##\$f\"; cat /proc/net/\$f 2>/dev/null; done",
                timeoutMs = 15_000L,
            )
        }.getOrNull() ?: return@withContext emptyList()
        if (!result.ok || result.out.isBlank()) return@withContext emptyList()
        parse(result.out)
    }

    private val STATE_NAMES = mapOf(
        "01" to "ESTABLISHED",
        "02" to "SYN_SENT",
        "03" to "SYN_RECV",
        "04" to "FIN_WAIT1",
        "05" to "FIN_WAIT2",
        "06" to "TIME_WAIT",
        "07" to "CLOSE",
        "08" to "CLOSE_WAIT",
        "09" to "LAST_ACK",
        "0A" to "LISTEN",
        "0B" to "CLOSING",
    )

    /** 有主且已有对端的 TCP 状态（Jiumi `ProcNet.OWNED_TCP_STATES`）。 */
    private val OWNED_TCP_STATES = setOf(0x01, 0x02, 0x04, 0x05, 0x08, 0x09, 0x0B)

    /** 解析 `##tcp` 分段 + 每行 10 个字段的 /proc/net 输出。 */
    internal fun parse(raw: String): List<Connection> {
        val out = ArrayList<Connection>()
        var proto = "tcp"
        raw.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("##")) {
                proto = trimmed.removePrefix("##")
                return@forEach
            }
            // 第一行是表头（`sl  local_address rem_address ...`）
            if (trimmed.isEmpty() || trimmed.startsWith("sl")) return@forEach
            val f = trimmed.split(WHITESPACE)
            if (f.size < 10) return@forEach

            val tcp = proto == "tcp"
            val stateValue = f[3].toIntOrNull(16) ?: return@forEach
            if (tcp && stateValue !in OWNED_TCP_STATES) return@forEach
            if (!tcp && stateValue != 1) return@forEach

            val localPort = f[1].substringAfterLast(':').toIntOrNull(16) ?: return@forEach

            val remote = f[2]
            val colon = remote.indexOf(':')
            if (colon < 0) return@forEach
            val remotePort = remote.substring(colon + 1).toIntOrNull(16) ?: return@forEach
            val address = address(remote.substring(0, colon)) ?: return@forEach
            if (remotePort == 0 || isLocal(address)) return@forEach

            val uid = f[7].toIntOrNull() ?: return@forEach
            val inode = f[9].toLongOrNull() ?: return@forEach
            if (inode == 0L) return@forEach

            out += Connection(
                proto = proto,
                remoteAddress = address,
                remotePort = remotePort,
                localPort = localPort,
                uid = uid,
                state = STATE_NAMES[f[3].uppercase()] ?: f[3].uppercase(),
                inode = inode,
            )
        }
        return out
    }

    /**
     * 内核地址解码：每个 32 位字按主机序（小端）打印，字节序要倒过来读。
     *
     * 与 Jiumi `ProcNet.address` 同一实现：IPv4-mapped 的 IPv6 归一成 IPv4，
     * 其余 IPv6 压缩成 `::` 形式（便于与 DNS 记录里的地址做字符串比对）。
     */
    internal fun address(hex: String): String? {
        if (hex.length != 8 && hex.length != 32) return null
        val bytes = ByteArray(hex.length / 2)
        for (word in 0 until hex.length / 8) {
            for (i in 0 until 4) {
                val pos = word * 8 + (3 - i) * 2
                bytes[word * 4 + i] =
                    hex.substring(pos, pos + 2).toIntOrNull(16)?.toByte() ?: return null
            }
        }
        if (bytes.size == 4) return v4(bytes, 0)
        val mapped = (0 until 10).all { bytes[it] == 0.toByte() } &&
                bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte()
        if (mapped) return v4(bytes, 12)
        return (0 until 8).joinToString(":") { i ->
            Integer.toHexString(((bytes[i * 2].toInt() and 0xFF) shl 8) or (bytes[i * 2 + 1].toInt() and 0xFF))
        }.let(::compressV6)
    }

    private fun v4(b: ByteArray, at: Int) =
        (at until at + 4).joinToString(".") { (b[it].toInt() and 0xFF).toString() }

    /** 把最长的一段零压缩成 `::`。 */
    private fun compressV6(full: String): String {
        val groups = full.split(':')
        var bestStart = -1
        var bestLen = 0
        var start = -1
        for (i in 0..groups.size) {
            if (i < groups.size && groups[i] == "0") {
                if (start < 0) start = i
                continue
            }
            if (start >= 0 && i - start > bestLen && i - start > 1) {
                bestStart = start
                bestLen = i - start
            }
            start = -1
        }
        if (bestStart < 0) return full
        return groups.take(bestStart).joinToString(":") + "::" +
                groups.drop(bestStart + bestLen).joinToString(":")
    }

    private fun isLocal(address: String): Boolean =
        address == "0.0.0.0" || address.startsWith("127.") || address == "::" ||
                address == "::1" || address.startsWith("fe80:")

    private val WHITESPACE = Regex("\\s+")
}