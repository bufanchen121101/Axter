package frb.axeron.manager.netmon

import android.content.Context
import android.os.Build
import android.util.Base64
import frb.axeron.manager.util.PrivilegeRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 「每个连接到底传了多少字节」——基于 Perfetto 的 `android.network_packets` 数据源。
 *
 * ## 为什么需要它
 *
 * [TrafficUsage] 只能给出**按应用合计**的上传/下载（系统 NetworkStatsManager 的口径），
 * 拿不到「这个域名 / 这条连接分别用了多少」。而内核 `/proc/net` 的 socket 表里
 * **只有状态没有字节数**，靠它永远算不出 per 连接流量。
 *
 * Perfetto 的 `android.network_packets` 数据源（Android 14 起提供）在包级别记录
 * 「方向、长度、uid、协议、本地端口、对端端口」，不含任何报文内容。
 * 有了 (uid, 协议, 本地端口) 就能与 [ConnectionProbe] 读到的远端地址对上，
 * 进而把字节数归到具体地址、再由 [DomainStore] 归到域名。
 *
 * ## 与参考项目的关系（Jiumi）
 *
 * 采集方式与 proto 字段号**完全照搬** Jiumi 的实现：
 *  - `PerfettoTracer.kt`：`perfetto --txt -c <cfg> -o <file>`、`poll_ms: 1000`、
 *    `aggregation_threshold: 8`、`intern_limit: 0`、缓冲区独立；
 *  - `NetworkPackets.kt`：`TracePacket.timestamp = 8` / `network_packet = 88` /
 *    `network_packet_bundle = 92`；`NetworkPacketEvent: direction 1, length 3, uid 4,
 *    ip_proto 6, local_port 8, remote_port 9`；`Bundle: ctx 2, packet_lengths 4,
 *    total_length 7`；`ip_proto 6 = tcp`、`17 = udp`；`direction 1 = 收到、2 = 发出`。
 *
 * ## 与 Jiumi 的差别（本项目是「按需采样」，不是常驻守护）
 *
 * Jiumi 用后台线程连续开 30 秒一轮的会话；Axter 只在**用户打开网络活动页**时
 * 采一小段（默认 2.5 秒），采完立刻删掉临时文件。因此这里拿到的是
 * 「本次采样窗口内的字节」，页面上会明确标注为采样值，不冒充累计值。
 *
 * ## 局限（如实说明）
 *  - 需要 Android 14+ 且该 ROM 注册了 `android.network_packets` 数据源，
 *    缺一不可；不满足时 [isSupported] 返回 false，页面自动退回按应用合计；
 *  - 太短的连接可能不在任何一次采样窗口里，属正常漏采。
 */
object PacketTrace {

    /** 一条「本地端口 → 对端端口」的字节流（uid 已带在 key 里）。 */
    data class Flow(
        val uid: Int,
        val proto: String,
        val localPort: Int,
        val remotePort: Int,
    )

    /** 一条流的收发字节。 */
    class Bytes {
        var sent: Long = 0L
        var received: Long = 0L
    }

    /** 一次采样的结果。 */
    data class Capture(val flows: Map<Flow, Bytes>)

    /** perfetto 的数据源名（也是能力探测的判据）。 */
    private const val SOURCE = "android.network_packets"

    private const val DIR = "/data/local/tmp"
    private const val CFG = "$DIR/axter_netmon.cfg"

    /** trace 落在了本应用的私有目录里（见 [capture]）。 */
    private const val NAME = "axter_netmon.pftrace"

    /** 能力探测结果缓存（`perfetto --query` 有点慢，一次进程只问一次）。 */
    @Volatile
    private var supported: Boolean? = null

    /**
     * 本机能不能用包级采样。
     *
     * 判据与 Jiumi 的 `packetSourceRegistered` 一致：`perfetto --query` 的输出里
     * 有没有 `android.network_packets`。Android 14 以下直接判否。
     */
    suspend fun isSupported(): Boolean {
        supported?.let { return it }
        if (Build.VERSION.SDK_INT < 34) {
            supported = false
            return false
        }
        val ok = runCatching {
            val r = PrivilegeRouter.exec(
                "perfetto --query 2>/dev/null | grep -c $SOURCE || true",
                timeoutMs = 15_000L,
            )
            val count = r.out.lineSequence()
                .mapNotNull { it.trim().toIntOrNull() }
                .firstOrNull() ?: 0
            count > 0
        }.getOrDefault(false)
        supported = ok
        return ok
    }

    /**
     * 采一小段包级数据。
     *
     * ## 为什么不把 trace 用 base64 打印回来
     *
     * [PrivilegeRouter] 的 root 通道把命令输出截断在 8192 字符（读流时的硬上限），
     * 一段几秒的 trace 动辄几十 KB，base64 后必然被截断 —— 拿半截数据算出来的字节
     * 是错的，比不显示更糟。所以改成**写文件**：perfetto 直接把 trace 落在本应用的
     * 外部私有目录（shell 与 root 都能写，App 自己能读，不依赖任何存储权限），
     * 命令自身只输出一行 OK，跑完两边文件都删掉。
     *
     * @param durationMs 采样窗口长度（默认 2.5 秒，够覆盖一次页面刷新）
     * @return 采到内容才返回结果；不支持 / 无权限 / 文件读不到时返回 null
     */
    suspend fun capture(context: Context, durationMs: Int = 2_500): Capture? =
        withContext(Dispatchers.IO) {
            if (!isSupported()) return@withContext null

            // 配置里有引号，直接拼进 shell 会破坏引号配对；用 base64 传，
            // 全程只出现字母数字与 +/=，不含任何 shell 元字符。
            val configB64 = Base64.encodeToString(config(durationMs).toByteArray(), Base64.NO_WRAP)

            // 落文件的两条路，按「谁能写」排序：
            //  ① 外部私有目录 /sdcard/Android/data/<pkg>/files —— root 与 shell(2000) 都能写；
            //  ② 内部 filesDir —— 只有 root 能写，作为 shell 写不进外部目录时的退路。
            val dirs = listOfNotNull(context.getExternalFilesDir(null), context.filesDir).distinct()

            var bytes: ByteArray? = null
            for (dir in dirs) {
                bytes = attempt(dir, configB64, durationMs)
                if (bytes != null) break
            }
            if (bytes == null) return@withContext null

            val flows = parse(bytes)
            if (flows.isEmpty()) null else Capture(flows)
        }

    /**
     * 在 [dir] 下落一份 trace 并读回。
     *
     * 不看 exit code：perfetto 在部分 ROM 上即使写出了文件也会返回非 0，
     * 能不能用统一以「文件里到底有没有内容」为准。
     */
    private suspend fun attempt(dir: File, configB64: String, durationMs: Int): ByteArray? {
        val local = File(dir, NAME)
        runCatching { local.delete() }
        val target = local.absolutePath

        val command = buildString {
            append("echo ").append(configB64).append(" | base64 -d > ").append(CFG)
            append(" 2>/dev/null; ")
            append("rm -f ").append(target).append("; ")
            append("perfetto --txt -c ").append(CFG)
            append(" -o ").append(target).append(" >/dev/null 2>&1; ")
            // 644：App 与 shell 都能读，且不会把文件留给别人写。
            append("chmod 644 ").append(target).append(" 2>/dev/null; ")
            append("rm -f ").append(CFG)
        }
        runCatching { PrivilegeRouter.exec(command, timeoutMs = durationMs + 25_000L) }

        val bytes = runCatching {
            if (local.isFile && local.length() > 0L) local.readBytes() else null
        }.getOrNull()
        runCatching { local.delete() }
        return bytes?.takeIf { it.isNotEmpty() }
    }

    /** trace 配置：照 Jiumi `PerfettoTracer.config()` 的包采集部分。 */
    private fun config(durationMs: Int): String = buildString {
        // 包采集单独一个缓冲区：其它数据源的事件会把包 bundle 挤出环形缓冲。
        appendLine("buffers { size_kb: 256 fill_policy: RING_BUFFER }")
        // intern_limit: 0 = 关闭 interning，让每个包的上下文内联（解析更简单）；
        // aggregation_threshold: 8 = 同一个流的包聚合成 bundle，减小体积。
        appendLine(
            "data_sources { config { name: \"$SOURCE\" target_buffer: 0 " +
                    "network_packet_trace_config { poll_ms: 1000 " +
                    "aggregation_threshold: 8 intern_limit: 0 } } }"
        )
        appendLine("duration_ms: $durationMs")
    }

    /**
     * 解析 trace 里的包事件（字段号见类注释）。
     *
     * 与 Jiumi `NetworkPackets.parse` 的差别只有一处：Jiumi 需要 watermark 续采，
     * 本项目每次都是一次性采样，直接全量累加。
     */
    internal fun parse(trace: ByteArray): Map<Flow, Bytes> {
        val flows = HashMap<Flow, Bytes>()
        val packets = ProtoCursor(trace, 0, trace.size)
        while (packets.next()) {
            if (packets.field != 1 || !packets.isMessage) continue
            val packet = packets.child()
            var event: ProtoCursor? = null
            var bundle: ProtoCursor? = null
            while (packet.next()) {
                when (packet.field) {
                    88 -> if (packet.isMessage) event = packet.child()
                    92 -> if (packet.isMessage) bundle = packet.child()
                }
            }
            if (event != null) {
                add(flows, readEvent(event) ?: continue, length = -1L)
            } else if (bundle != null) {
                var packet: Packet? = null
                var total = -1L
                var lengths = 0L
                while (bundle.next()) {
                    when (bundle.field) {
                        2 -> if (bundle.isMessage) packet = readEvent(bundle.child())
                        4 -> if (bundle.isMessage) lengths = bundle.sumPacked() else lengths += bundle.value
                        7 -> total = bundle.value
                    }
                }
                add(flows, packet ?: continue, length = if (total >= 0L) total else lengths)
            }
        }
        return flows
    }

    /**
     * 一个包事件（方向、归属 uid、长度、端口）。
     *
     * 名字特意不叫 `Context` —— 那会遮蔽 `android.content.Context`，
     * 导致 [capture] 的参数类型解析成本类（编译期直接报错）。
     */
    private class Packet(val flow: Flow, val outgoing: Boolean, val length: Long)

    private fun readEvent(c: ProtoCursor): Packet? {
        var direction = 0L
        var length = 0L
        var uid = -1L
        var proto = 0L
        var local = 0L
        var remote = 0L
        while (c.next()) {
            when (c.field) {
                1 -> direction = c.value
                3 -> length = c.value
                4 -> uid = c.value
                6 -> proto = c.value
                8 -> local = c.value
                9 -> remote = c.value
            }
        }
        val name = when (proto) {
            6L -> "tcp"
            17L -> "udp"
            else -> return null
        }
        if (uid < 0L || direction !in 1L..2L) return null
        return Packet(
            Flow(uid.toInt(), name, local.toInt(), remote.toInt()),
            outgoing = direction == 2L,
            length = length,
        )
    }

    private fun add(flows: HashMap<Flow, Bytes>, packet: Packet, length: Long) {
        val bytes = flows.getOrPut(packet.flow) { Bytes() }
        val n = if (length >= 0L) length else packet.length
        if (packet.outgoing) bytes.sent += n else bytes.received += n
    }

    /**
     * 只前进、不回头地读一个 protobuf 消息。
     *
     * 与 Jiumi `ProtoCursor` 同一实现（我们只用到 varint 与 length-delimited 两种 wire type）。
     */
    internal class ProtoCursor(private val data: ByteArray, from: Int, private val to: Int) {
        private var position = from

        var field = 0
            private set

        var isMessage = false
            private set

        /** 当前 varint 字段的值。 */
        var value = 0L
            private set

        private var start = 0
        private var end = 0

        fun next(): Boolean {
            if (position >= to) return false
            val key = varint()
            field = (key ushr 3).toInt()
            val type = (key and 7L).toInt()
            isMessage = type == 2
            when (type) {
                0 -> value = varint()
                1 -> position += 8
                5 -> position += 4
                2 -> {
                    val length = varint().toInt()
                    start = position
                    end = position + length
                    if (length < 0 || end > to) return false
                    position = end
                }

                else -> return false
            }
            return true
        }

        fun child() = ProtoCursor(data, start, end)

        /** packed repeated varint 字段的求和。 */
        fun sumPacked(): Long {
            val saved = position
            position = start
            var sum = 0L
            while (position < end) sum += varint()
            position = saved
            return sum
        }

        private fun varint(): Long {
            var result = 0L
            var shift = 0
            while (position < data.size) {
                val b = data[position++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b < 0x80) return result
                shift += 7
                if (shift > 63) return result
            }
            return result
        }
    }
}