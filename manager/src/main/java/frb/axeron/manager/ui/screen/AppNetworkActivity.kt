package frb.axeron.manager.ui.screen

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import frb.axeron.manager.netmon.ConnectionProbe
import frb.axeron.manager.netmon.DomainStore
import frb.axeron.manager.netmon.NetworkMonitorSettings
import frb.axeron.manager.netmon.PacketTrace
import frb.axeron.manager.netmon.TrafficSources
import frb.axeron.manager.netmon.TrafficUsage
import frb.axeron.manager.owner.DeviceOwnerExt
import frb.axeron.manager.ui.component.ElevatedCard
import frb.axeron.manager.ui.viewmodel.AppsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 「网络活动」页：某个应用**访问过哪些域名 / 连到哪些地址**、**上传下载了多少数据**。
 *
 * ## 数据来源（三条通道，按当前权限自动选，不需要 VPN）
 *
 *  1. **域名（设备所有者）**：`setNetworkLoggingEnabled` + `retrieveNetworkLogs` 的
 *     `DnsEvent`，系统在后台记录，本应用定期取回落库（参考 OwnDroid）。
 *  2. **连接（Root / ADB）**：以 root(uid 0) 或 shell(uid 2000) 读
 *     `/proc/net/{tcp,tcp6,udp,udp6}`，得到该 uid 当前连到的地址与端口（见
 *     [ConnectionProbe]）。没有 DO 也能用；只覆盖存活连接，页面停留期间累积。
 *  3. **流量**：系统 [TrafficUsage]（NetworkStatsManager，需要「使用情况访问」）。
 *
 * 域名与连接会按「同 uid + 同解析地址」反向关联，因此连接列表尽量显示域名而不是裸 IP。
 *
 * 上一版把整页做成「两张大卡 + 每条记录一张卡」，视觉很碎；本版统一为：
 * 概览卡 → 数据来源卡 → 连接卡（一张卡包住整段列表）→ 域名卡（同）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppNetworkActivityScreen(
    app: AppsViewModel.AppInfo,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uid = app.uid
    val pkg = app.packageName

    BackHandler(enabled = true) { onBack() }

    var records by remember { mutableStateOf<List<DomainStore.Entry>>(emptyList()) }
    var today by remember { mutableStateOf<TrafficUsage.Traffic?>(null) }
    var week by remember { mutableStateOf<TrafficUsage.Traffic?>(null) }
    var month by remember { mutableStateOf<TrafficUsage.Traffic?>(null) }
    var usageAllowed by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }

    // 数据来源与字节精度（见 TrafficSources：EXACT 才能按连接/域名给字节）
    var sources by remember { mutableStateOf<TrafficSources.Snapshot?>(null) }
    var precision by remember { mutableStateOf(TrafficSources.Precision.NONE) }

    // 设备所有者系统网络日志
    val owner = remember { DeviceOwnerExt.isSelfOwner(context) }
    var loggingEnabled by remember { mutableStateOf(DeviceOwnerExt.isNetworkLoggingEnabled(context)) }
    var hasBatch by remember { mutableStateOf(DeviceOwnerExt.hasToken(context)) }
    var busy by remember { mutableStateOf(false) }

    // 内核连接采集（Root / ADB）
    val hasChannel = remember { ConnectionProbe.hasChannel() }
    var connections by remember { mutableStateOf<List<SeenConnection>>(emptyList()) }
    var lastProbeCount by remember { mutableStateOf(0) }

    /**
     * 包级采样结果：key = "协议|本地端口"，value = 发出 to 收到。
     *
     * 只累计**本次页面停留期间**的采样窗口（每次窗口约 2.5 秒），
     * 所以连接行标注「采样」，不是这条连接的完整寿命流量。
     */
    var flowBytes by remember { mutableStateOf<Map<String, Pair<Long, Long>>>(emptyMap()) }

    suspend fun loadAll() {
        DomainStore.attach(context)
        val now = System.currentTimeMillis()
        usageAllowed = TrafficUsage.hasUsageAccess(context)
        if (usageAllowed) {
            val dayStart = startOfToday()
            today = TrafficUsage.query(context, uid, dayStart, now)
            week = TrafficUsage.query(context, uid, now - 7L * 24 * 3600 * 1000, now)
            month = TrafficUsage.query(context, uid, now - 30L * 24 * 3600 * 1000, now)
        }
        records = withContext(Dispatchers.IO) { DomainStore.query(context, uid) }
        hasBatch = DeviceOwnerExt.hasToken(context)
        val snap = withContext(Dispatchers.IO) {
            TrafficSources.snapshot(context, owner, loggingEnabled)
        }
        sources = snap
        precision = snap.precision
    }

    /**
     * 把一次 `/proc/net` 快照并入「观察到的连接」，并按 DNS 记录把 IP 反查成域名。
     *
     * 连接的去重 key 仍是「协议 + 远端地址:端口」，但每条记录额外带上**本地端口** ——
     * 这是后面把 perfetto 的包级字节挂到这条连接上的唯一钥匙。
     */
    fun mergeSnapshot(snapshot: List<ConnectionProbe.Connection>) {
        val mine = snapshot.filter { it.uid == uid }
        if (mine.isEmpty()) {
            lastProbeCount = 0
            return
        }
        val now = System.currentTimeMillis()
        val merged = LinkedHashMap<String, SeenConnection>()
        connections.forEach { merged[it.key] = it }
        mine.forEach { conn ->
            // 同一 uid 下，用 DNS 记录里出现过的解析地址反查域名（取最近的一条）。
            val name = records.firstOrNull { entry ->
                entry.addresses.split(',').any { it.trim() == conn.remoteAddress }
            }?.name
            val key = "${conn.proto} ${conn.remoteAddress}:${conn.remotePort}"
            val old = merged[key]
            merged[key] = if (old == null) {
                SeenConnection(
                    key = key,
                    label = name ?: conn.remoteAddress,
                    address = conn.remoteAddress,
                    port = conn.remotePort,
                    localPort = conn.localPort,
                    proto = conn.proto,
                    count = 1,
                    lastSeen = now,
                )
            } else {
                old.copy(
                    label = name ?: old.label,
                    localPort = conn.localPort,
                    count = old.count + 1,
                    lastSeen = now,
                )
            }
        }
        connections = merged.values.sortedByDescending { it.lastSeen }.take(200)
        lastProbeCount = mine.size
    }

    suspend fun probeOnce() {
        if (!hasChannel) return
        val snapshot = ConnectionProbe.snapshot()
        mergeSnapshot(snapshot)
    }

    /**
     * 把一次包级采样并入页面。
     *
     * 两段对账：
     *  1. `(协议 + 本地端口)` → 内核连接：拿到这条流的**远端地址**；
     *  2. 远端地址 → DNS 记录：拿到**域名**。
     *
     * 只有 [TrafficSources.Precision.EXACT] 才会走到这里，因此不会出现
     * 「拿按应用合计的字节冒充某个域名用量」的情况。
     */
    fun absorb(capture: PacketTrace.Capture) {
        val mine = capture.flows.filterKeys { it.uid == uid }
        if (mine.isEmpty()) return

        // 索引值用页面自己的 SeenConnection：它同样带远端地址，且就是列表里那一份，
        // 不依赖 ConnectionProbe.Connection 的生命周期（内核给的是瞬时连接）。
        val byPort = HashMap<String, SeenConnection>()
        connections.forEach { byPort[flowKey(it.proto, it.localPort)] = it }

        val next = HashMap(flowBytes)
        val perDomain = HashMap<String, LongArray>()
        mine.forEach { (flow, bytes) ->
            val key = flowKey(flow.proto, flow.localPort)
            val old = next[key] ?: (0L to 0L)
            next[key] = (old.first + bytes.sent) to (old.second + bytes.received)

            // 对不上连接的流不归到域名：宁可少显示，也不能把字节算到别的站点头上。
            val conn = byPort[key] ?: return@forEach
            val name = records.firstOrNull { entry ->
                entry.addresses.split(',').any { it.trim() == conn.address }
            }?.name ?: return@forEach
            val acc = perDomain.getOrPut(name) { LongArray(2) }
            acc[0] += bytes.sent
            acc[1] += bytes.received
        }
        flowBytes = next
        if (perDomain.isEmpty()) return

        // 立刻反映到列表（下一步的轮询会用库里的值覆盖，不会重复累加）。
        records = records.map { entry ->
            val acc = perDomain[entry.name] ?: return@map entry
            entry.copy(sent = entry.sent + acc[0], received = entry.received + acc[1])
        }
        perDomain.forEach { (name, acc) ->
            DomainStore.addBytes(context, uid, name, acc[0], acc[1])
        }
    }

    /** 采一小段包级字节（只在 EXACT 档做，避免白跑 perfetto）。 */
    suspend fun sampleOnce() {
        if (precision != TrafficSources.Precision.EXACT) return
        val capture = PacketTrace.capture(context) ?: return
        absorb(capture)
    }

    LaunchedEffect(Unit) {
        // 打开页面时先把系统已经交过来的那批日志拉下来（如果回调给过 token）。
        withContext(Dispatchers.IO) { if (hasBatch) DeviceOwnerExt.pullDnsEvents(context) }
        loadAll()
        probeOnce()
    }

    // 页面停留期间定期刷新：取系统日志、刷新本页数据、采样一次连接。
    LaunchedEffect(Unit) {
        var tick = 0
        while (true) {
            delay(4000)
            withContext(Dispatchers.IO) {
                if (DeviceOwnerExt.hasToken(context)) DeviceOwnerExt.pullDnsEvents(context)
            }
            records = withContext(Dispatchers.IO) { DomainStore.query(context, uid) }
            hasBatch = DeviceOwnerExt.hasToken(context)
            probeOnce()
            // 包级采样每 8 秒一次：一次窗口 2.5 秒，挤在 4 秒里会与连接采样抢通道。
            // 先采样连接再采字节，才能用「本地端口」把字节挂到远端地址上。
            tick++
            if (tick % 2 == 0) sampleOnce()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "网络活动",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = app.label,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    IconButton(onClick = {
                        scope.launch {
                            loadAll()
                            probeOnce()
                        }
                    }) {
                        Icon(Icons.Filled.Refresh, contentDescription = null)
                    }
                },
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // ================= ① 流量概览 =================
            item(key = "traffic") {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        SectionTitle("流量概览", "系统统计口径（非抓包）")
                        if (!usageAllowed) {
                            Text(
                                text = "需要「使用情况访问」权限才能读取系统流量统计。" +
                                        "有 Root / ADB 时可直接点下方按钮授权。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = {
                                    scope.launch {
                                        // 有 root / Shizuku / Axeron server 任一身份时直接给自己
                                        // 开 GET_USAGE_STATS，用户不用离开页面去系统设置里勾。
                                        val ok = TrafficSources.ensureUsageAccess(context)
                                        if (ok) {
                                            notice = "已获得使用情况访问权限"
                                            loadAll()
                                        } else {
                                            notice = "自动授权失败，请在系统设置里手动允许"
                                            runCatching {
                                                context.startActivity(
                                                    Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                )
                                            }
                                        }
                                    }
                                }) { Text("授权读取") }
                                TextButton(onClick = { scope.launch { loadAll() } }) { Text("重新检测") }
                            }
                        } else {
                            Row(modifier = Modifier.fillMaxWidth()) {
                                TrafficCell("下载", today?.rx ?: 0L, Modifier.weight(1f))
                                TrafficCell("上传", today?.tx ?: 0L, Modifier.weight(1f))
                                TrafficCell("合计", today?.total ?: 0L, Modifier.weight(1f))
                            }
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                            )
                            Text(
                                text = "今天 · 近 7 天 ${TrafficUsage.format(week?.total ?: 0L)}" +
                                        " · 近 30 天 ${TrafficUsage.format(month?.total ?: 0L)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // ================= ② 数据来源与开关 =================
            item(key = "sources") {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        SectionTitle("记录来源", "按当前权限自动选择，不需要 VPN")
                        val snap = sources
                        if (snap != null) {
                            SourceRow(
                                name = snap.domain.name,
                                badge = if (snap.domain.available) "可用" else "不可用",
                                active = snap.domain.available,
                                detail = snap.domain.detail,
                            )
                            SourceRow(
                                name = snap.connection.name,
                                badge = if (snap.connection.available) "可用" else "不可用",
                                active = snap.connection.available,
                                detail = snap.connection.detail,
                            )
                            SourceRow(
                                name = snap.bytes.name,
                                badge = if (snap.bytes.available) "可用" else "不可用",
                                active = snap.bytes.available,
                                detail = snap.bytes.detail,
                            )
                            Text(
                                text = "字节精度：" + when (snap.precision) {
                                    TrafficSources.Precision.EXACT ->
                                        "包级采样，可归到每条连接和域名"

                                    TrafficSources.Precision.PER_UID ->
                                        "只有按应用合计，连接与域名不显示字节"

                                    TrafficSources.Precision.NONE ->
                                        "未知，显示「—」而不是 0"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            SourceRow(
                                name = "系统网络日志（域名）",
                                badge = when {
                                    !owner -> "不可用"
                                    loggingEnabled -> "已开启"
                                    else -> "未开启"
                                },
                                active = owner && loggingEnabled,
                                detail = if (owner) {
                                    "设备所有者的 DnsEvent，系统后台记录，进程被杀也照记"
                                } else {
                                    "当前不是设备所有者；域名只能靠已记录的历史或连接反查"
                                },
                            )
                            SourceRow(
                                name = "内核连接（Root / ADB）",
                                badge = if (hasChannel) "可用" else "不可用",
                                active = hasChannel,
                                detail = if (hasChannel) {
                                    "读 /proc/net 的 socket 表，按 uid 归属；只覆盖存活连接"
                                } else {
                                    "需要 Root 或 ADB（Shizuku / Axeron server）身份"
                                },
                            )
                        }
                        if (owner) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Switch(
                                    checked = loggingEnabled,
                                    enabled = !busy,
                                    onCheckedChange = { next ->
                                        busy = true
                                        val (ok, msg) = DeviceOwnerExt.setNetworkLogging(context, next)
                                        busy = false
                                        loggingEnabled = DeviceOwnerExt.isNetworkLoggingEnabled(context)
                                        NetworkMonitorSettings.setEnabled(context, loggingEnabled)
                                        notice = if (ok) {
                                            if (next) "已开启系统网络日志" else "已关闭系统网络日志"
                                        } else {
                                            "切换失败：$msg"
                                        }
                                        // 来源卡的状态要跟着开关变，否则会一直显示旧的「未开启」。
                                        scope.launch { loadAll() }
                                    },
                                )
                                Text(
                                    text = "系统网络日志",
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    enabled = loggingEnabled && !busy,
                                    onClick = {
                                        scope.launch {
                                            busy = true
                                            val n = withContext(Dispatchers.IO) {
                                                DeviceOwnerExt.pullDnsEvents(context)
                                            }
                                            busy = false
                                            notice = when {
                                                n > 0 -> "已取回 $n 条 DNS 记录"
                                                DeviceOwnerExt.hasToken(context) -> "已取回（无新 DNS 记录）"
                                                else -> "系统还没攒好下一批，稍等再试"
                                            }
                                            loadAll()
                                        }
                                    },
                                ) { Text("立即取回") }
                                TextButton(onClick = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { DomainStore.clear(context, uid) }
                                        connections = emptyList()
                                        notice = "已清空该应用的记录"
                                        loadAll()
                                    }
                                }) { Text("清空记录") }
                            }
                        }
                    }
                }
            }

            // ================= ③ 连接观察 =================
            item(key = "connections") {
                val exact = precision == TrafficSources.Precision.EXACT
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(vertical = 18.dp)) {
                        Column(modifier = Modifier.padding(horizontal = 18.dp)) {
                            SectionTitle(
                                title = "连接观察（${connections.size}）",
                                subtitle = if (hasChannel) {
                                    "当前存活 ${lastProbeCount} 条 · 每 4 秒采样" + if (exact) {
                                        " · 字节每 8 秒采样一次"
                                    } else {
                                        ""
                                    }
                                } else {
                                    null
                                },
                            )
                        }
                        if (connections.isEmpty()) {
                            Hint(
                                text = if (!hasChannel) {
                                    "需要 Root 或 ADB（Shizuku）身份才能读取连接。" +
                                            "有任一通道时本页会自动使用，无需额外设置。"
                                } else {
                                    "还没有采样到连接。内核只保留存活连接，" +
                                            "应用发起新请求后这里才会出现（页面停留期间累积）。"
                                }
                            )
                        } else {
                            connections.forEachIndexed { index, item ->
                                if (index > 0) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(horizontal = 18.dp),
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                    )
                                }
                                ConnectionRow(
                                    item = item,
                                    bytes = flowBytes[flowKey(item.proto, item.localPort)],
                                    exact = exact,
                                )
                            }
                        }
                    }
                }
            }

            // ================= ④ 域名记录 =================
            item(key = "domains") {
                val exact = precision == TrafficSources.Precision.EXACT
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(vertical = 18.dp)) {
                        Column(modifier = Modifier.padding(horizontal = 18.dp)) {
                            SectionTitle(
                                title = "域名记录（${records.size}）",
                                subtitle = if (owner && loggingEnabled) "来自系统网络日志" else null,
                            )
                        }
                        if (records.isEmpty()) {
                            Hint(
                                text = when {
                                    !owner -> "当前不是设备所有者，拿不到系统 DNS 记录。" +
                                            "连接观察仍会显示该应用连到的地址（能反查到已记录的域名时会显示域名）。"
                                    !loggingEnabled -> "系统网络日志没开，先打开上面的开关。"
                                    else -> "还没有记录。网络日志是一批一批交给应用的，" +
                                            "系统攒够一批后这里才会出现内容，过一会儿再回来看看。"
                                }
                            )
                        } else {
                            records.forEachIndexed { index, entry ->
                                if (index > 0) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(horizontal = 18.dp),
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                    )
                                }
                                DomainRow(entry = entry, exact = exact)
                            }
                        }
                    }
                }
            }

            notice?.let { text ->
                item(key = "notice") {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }

            item(key = "pkg") {
                Text(
                    text = pkg,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
    }
}

/** 页面内累积的一条连接观察（内核给的是瞬时连接，这里按 key 合并计数）。 */
private data class SeenConnection(
    val key: String,
    val label: String,
    val address: String,
    val port: Int,
    val proto: String,
    /** 本端端口：与 perfetto 的包级流对账用（见 [flowKey]）。 */
    val localPort: Int = 0,
    val count: Int,
    val lastSeen: Long,
)

/** 连接与 perfetto 流的对账钥匙：协议 + 本地端口。 */
private fun flowKey(proto: String, localPort: Int) = "$proto|$localPort"

/** 字节缺失时显示「—」，绝不显示 0（0 会让人以为真的没流量）。 */
private fun byteText(value: Long?): String = if (value == null) "—" else TrafficUsage.format(value)

@Composable
private fun SectionTitle(title: String, subtitle: String? = null) {
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SourceRow(
    name: String,
    badge: String,
    active: Boolean,
    detail: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(text = name, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = detail,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Surface(
            color = if (active) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            shape = MaterialTheme.shapes.small,
        ) {
            Text(
                text = badge,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
    )
}

@Composable
private fun ConnectionRow(
    item: SeenConnection,
    bytes: Pair<Long, Long>?,
    exact: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = item.label,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = buildString {
                    append(item.proto)
                    append(" · ${item.address}:${item.port}")
                    append(" · ${item.count} 次")
                    append(" · ${timeText(item.lastSeen)}")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (exact) {
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "↑ ${byteText(bytes?.first)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "↓ ${byteText(bytes?.second)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
        }
    }
}

@Composable
private fun DomainRow(entry: DomainStore.Entry, exact: Boolean) {
    val hasBytes = entry.sent > 0L || entry.received > 0L
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = entry.name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = buildString {
                    append("${entry.count} 次 · ${timeText(entry.lastTs)}")
                    if (entry.addresses.isNotBlank()) {
                        append(" · ${entry.addresses.substringBefore(',')}")
                    }
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // 有采样数据就显示；没有时只在「本来能采到」的设备上显示「—」，
        // 避免在不支持包级采样的机器上摆一排无意义的横线。
        if (hasBytes || exact) {
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "↑ " + if (hasBytes) TrafficUsage.format(entry.sent) else "—",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "↓ " + if (hasBytes) TrafficUsage.format(entry.received) else "—",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
        }
    }
}

@Composable
private fun TrafficCell(label: String, bytes: Long, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = TrafficUsage.format(bytes),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

private fun startOfToday(): Long = Calendar.getInstance().apply {
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
}.timeInMillis

private fun timeText(ts: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ts))