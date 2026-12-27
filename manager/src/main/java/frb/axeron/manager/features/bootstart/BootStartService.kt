package frb.axeron.manager.features.bootstart

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.lifecycle.Observer
import frb.axeron.adb.AdbMdns
import frb.axeron.adb.util.AdbEnvironment
import frb.axeron.api.Axeron
import frb.axeron.api.core.AxeronSettings
import frb.axeron.manager.R
import frb.axeron.manager.adb.AdbStateInfo
import frb.axeron.manager.adb.AdbStarter
import frb.axeron.manager.owner.DeviceOwnerAdbActivator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 「开机自动启动（无线调试预热）」前台服务。
 *
 * 设计参考 Stellar 的 `AdbStartWorker` + `SelfStarterService`，但用前台服务替代
 * WorkManager（本工程未引入 WorkManager 依赖，且前台服务在国产 ROM 上更容易被
 * 放行 —— 与既有的 [frb.axeron.manager.features.keepalive.KeepAliveService] 同一套路）。
 *
 * 为什么需要它（v1.6.0 实测结论）：
 *   Device Owner 已能在开机时成功把 `adb_enabled` / `adb_wifi_enabled` 打开
 *   （用户实测「开机自动打开了无线调试」），但后续「绑 TCP + 回连」失败。
 *   原因是既有路径 [AdbStarter.startAdbWireless] 被两道门控卡住：
 *     · WifiReadyGate —— 要求 Wi-Fi 链路已连接；
 *     · AdbWifiGate  —— 要求本应用持有 WRITE_SECURE_SETTINGS。
 *   DO 场景下（开机早期无 Wi-Fi、普通应用无 WRITE_SECURE_SETTINGS）两道门都过不去，
 *   于是永远拿不到无线调试的随机端口。
 *
 * Stellar 的做法是**完全绕开这两道门**，直接：
 *   ① 以特权身份写 ADB 全局设置；
 *   ② 端口发现走 SystemProperties（service.adb.tcp.port / persist.adb.tcp.port），
 *      拿不到再用 AdbMdns 发现 `_adb-tls-connect._tcp`（无线调试的随机 TLS 端口）；
 *   ③ 用本机保存的 ADB 私钥回连 127.0.0.1:<port> 完成 ADB 握手并执行内部启动命令。
 *
 * 本服务实现同一套流程，并在成功后把 `adb_wifi_enabled` 置 0（收紧暴露面）。
 */
class BootStartService : Service() {

    companion object {
        private const val TAG = "BootStartService"

        private const val CHANNEL_ID = "axmanager_boot_start"
        private const val NOTIFICATION_ID = 0x7A12

        private const val ACTION_START = "frb.axeron.manager.action.BOOT_START"
        private const val ACTION_CANCEL = "frb.axeron.manager.action.BOOT_START_CANCEL"

        /** mDNS 端口发现的总超时（无线调试端口是随机的，只能靠发现）。 */
        private const val PORT_DISCOVERY_TIMEOUT_MS = 45_000L

        /** 端口已知情况下，回连前的就绪等待。 */
        private const val CONNECT_TIMEOUT_MS = 25_000L

        /** 整体重试轮数（每轮之间退避，应对开机早期 adbd 尚未就绪）。 */
        private const val MAX_ROUNDS = 3

        /** 固定端口绑定后，轮询等待 adbd 真正监听的参数（开机早期 adbd 启动有延迟）。 */
        private const val PROBE_ATTEMPTS = 16
        private const val PROBE_INTERVAL_MS = 500L

/** 【v5.4】开机后等「已连接且已验证」Wi-Fi 的上限；超时就放弃写 adb_wifi_enabled（避免 1→0 抖动）。 */
        private const val WIFI_WAIT_TIMEOUT_MS = 180_000L

        /** 【v5.4】写 adb_wifi_enabled=1 后读回验证前的等待（AOSP 会在这个窗口内决定是否把值清回 0）。 */
        private const val WIFI_VERIFY_DELAY_MS = 1_500L

        /**
         * SystemProperties 残留端口的快速探测参数。
         *
         * `service.adb.tcp.port` 是非持久属性，但「关闭无线调试 / 重启 adbd」后它的值
         * 不会自动清空，很容易读到「有值却没人监听」的端口（真机实测残留 7134）。
         * 这种情况必须快速失败并回落到 mDNS，不能把 45s 的发现窗口耗在死端口上。
         */
        private const val SYSTEM_PORT_PROBE_ATTEMPTS = 3
        private const val SYSTEM_PORT_PROBE_INTERVAL_MS = 300L

        /** 启动服务（幂等：重复调用不会产生多个实例）。 */
        fun start(context: Context) {
            val intent = Intent(context, BootStartService::class.java).apply {
                action = ACTION_START
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure {
                Log.e(TAG, "start failed", it)
            }
        }

        fun cancel(context: Context) {
            val intent = Intent(context, BootStartService::class.java).apply {
                action = ACTION_CANCEL
            }
            runCatching { context.stopService(intent) }
        }
    }

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)

    private var adbMdns: AdbMdns? = null

    /** 【v5.4】最近一次 ensureAdbEnabled 的失败原因码：no_wifi / wifi_not_trusted / 空。 */
    @Volatile
    private var adbFailReason: String = ""

    private val handler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val notification = buildNotification(getString(R.string.boot_start_enabling_adb))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // 【v1.4.9 闪退修复】类型必须与 AndroidManifest 中本 service 的
            // android:foregroundServiceType 一致（现为 specialUse）。
            // 原为 DATA_SYNC，而 Android 14+ 对 dataSync 有 6 小时/天硬配额，
            // 耗尽后 startForeground 抛 ForegroundServiceStartNotAllowedException，
            // 进程进而被 ForegroundServiceDidNotStopInTimeException 干掉。
            startForeground(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        // 已经处于运行中（Axeron 已激活）则无需重复启动。
        if (Axeron.pingBinder()) {
            Log.i(TAG, "Axeron already running, skip boot start")
            runCatching { AxeronSettings.setLastBootResult("ok") }
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) {
            Log.i(TAG, "boot start already in progress")
            return START_NOT_STICKY
        }
        running = true
        serviceScope.launch { runBootStart() }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        runCatching { adbMdns?.stop() }
        runCatching { serviceScope.cancel() }
        super.onDestroy()
    }

    // ---------------------------------------------------------------- 主流程

    private suspend fun runBootStart() {
        var lastError = ""
        for (round in 1..MAX_ROUNDS) {
            Log.i(TAG, "boot start round $round/$MAX_ROUNDS")

            // ① 以特权身份打开 ADB（DO 场景）或尽力用 WRITE_SECURE_SETTINGS（Root/ADB 场景）
            if (!ensureAdbEnabled()) {
                lastError = "enable adb failed" +
                        (if (adbFailReason.isNotBlank()) " (${adbFailReason})" else "")
                Log.w(TAG, "round $round: $lastError")
                // 【v5.4】没 Wi-Fi：Android 13 的原生无线调试无法启用，再等 3 轮也只是空等
                // → 直接结束，由 onFailure 写出「没有 Wi-Fi」提示。
                if (adbFailReason == "no_wifi") break
            } else {
                // ② 端口发现：SystemProperties → mDNS（绕开 WifiReadyGate / AdbWifiGate）
                updateNotification(getString(R.string.boot_start_discovering_port))
                val port = discoverPort()
                if (port > 0) {
                    Log.i(TAG, "round $round: discovered port $port")

                    // ③ 回连 127.0.0.1:<port>，由 AdbClient 完成 TLS + 密钥握手并执行内部命令
                    updateNotification(getString(R.string.boot_start_connecting))
                    val result = connectAndStart(port)
                    if (result is AdbStateInfo.Success) {
                        Log.i(TAG, "boot start succeeded on round $round")
                        onSuccess()
                        return
                    }
                    lastError = (result as? AdbStateInfo.Failed)?.message ?: "connect failed"
                } else {
                    lastError = "no adb port discovered"
                }
            }

            Log.w(TAG, "round $round failed: $lastError")
            if (round < MAX_ROUNDS) {
                updateNotification(getString(R.string.boot_start_retrying))
                delay(5_000L * round)
            }
        }

        Log.e(TAG, "boot start gave up: $lastError")
        onFailure()
    }

    /**
     * 打开 ADB 相关全局设置。
     *
     * 优先级：
     *   ① Device Owner —— 通过 DevicePolicyManager.setGlobalSetting（v1.6.0 已验证可用）；
     *   ② WRITE_SECURE_SETTINGS —— Root / ADB 激活场景下的常规写法。
     *
     * 【v5.4 · 根因修复】`adb_wifi_enabled` 必须等 Wi-Fi「已连接且已验证」之后再写：
     * AOSP（Android 11–13）的 AdbDebuggingManager 监听 `ADB_WIFI_ENABLED`，写入 1 时
     * 若当前没连 Wi-Fi / 该网络未被信任，会**立刻把设置清回 0**。开机广播早于 Wi-Fi
     * 就绪是常态，所以旧实现（收到广播就无条件写 1）每次都被清零，无线调试从未真正
     * 开起来。现在：
     *   ① 先写 `adb_enabled=1` 与 `adb_allowed_connection_time`（不受 Wi-Fi 门控）；
     *   ② 用 ConnectivityManager 等「VALIDATED 的 Wi-Fi」，超时（无 Wi-Fi）就不写 1；
     *   ③ 写 `adb_wifi_enabled=1` 后等 1.5s 读回：仍为 1 才继续；变 0 → 判定「此网络
     *      未允许无线调试」并提示用户去允许一次。
     */
    private suspend fun ensureAdbEnabled(): Boolean {
        adbFailReason = ""

        // ① Device Owner 路径。
        // 【开机自启动修复】DPM 的 setGlobalSetting 只放行白名单内的键：`adb_enabled`
        // 在名单内，而**无线调试开关 `adb_wifi_enabled` 不在**。旧实现在 `adb_enabled`
        // 写成功时就 `return true`，于是永远不会执行下面的 ② —— 实测后果正是
        // `adb_enabled=1` 但 `adb_wifi_enabled=0`：开机后 adbd 不监听任何 TCP 端口
        // （`service.adb.tcp.port` 是非持久属性，重启即失效），端口发现必然全失败，
        // 「开机自动打开无线调试并回连」整条链路就此断掉。这里只记录结果，不再提前返回。
        var doOk = false
        if (DeviceOwnerAdbActivator.isOwner(this)) {
            val r = DeviceOwnerAdbActivator.enableAdb(this)
            Log.i(TAG, "enableAdb via DeviceOwner: success=${r.first} ${r.second ?: ""}")
            doOk = r.first
        }

        // ② WRITE_SECURE_SETTINGS 路径。
        // 【关键】本应用通过 DP Role 持有该权限（实测 granted=true），它是唯一能把
        // `adb_wifi_enabled` / `adb_allowed_connection_time` 真正写进去的通道，
        // 所以 DO 场景下**同样必须执行**，不能因为 ① 成功就跳过。
        val granted = checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) {
            val cr = contentResolver
            // ②.a 先写不受 Wi-Fi 门控的键：adb_enabled + 关闭自动断开
            //（必须是 MAX_VALUE；0 = 沿用系统默认超时，见 DeviceOwnerAdbActivator.enableAdb）。
            val baseWrote = runCatching {
                Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1)
                Settings.Global.putLong(cr, "adb_allowed_connection_time", Int.MAX_VALUE.toLong())
                true
            }.getOrElse {
                Log.e(TAG, "putGlobal base failed", it)
                false
            }

            // ②.b 【v5.4】等「已连接且已验证」的 Wi-Fi，再写 adb_wifi_enabled=1
            updateNotification(getString(R.string.boot_start_waiting_wifi))
            if (!waitForValidatedWifi(WIFI_WAIT_TIMEOUT_MS)) {
                Log.w(TAG, "no validated wifi in ${WIFI_WAIT_TIMEOUT_MS}ms; skip adb_wifi_enabled")
                adbFailReason = "no_wifi"
                return doOk || DeviceOwnerAdbActivator.getAdbTcpPort() > 0
            }

            val wrote = runCatching {
                Settings.Global.putInt(cr, "adb_wifi_enabled", 1)
                true
            }.getOrElse {
                Log.e(TAG, "putGlobal adb_wifi_enabled failed", it)
                false
            }
            // ②.c 【v5.4】写后等 1.5s 读回：仍为 1 才算成功；被系统清回 0 = 此网络未被信任。
            var wifiOn = false
            if (wrote) {
                delay(WIFI_VERIFY_DELAY_MS)
                wifiOn = runCatching {
                    Settings.Global.getInt(cr, "adb_wifi_enabled", 0) == 1
                }.getOrDefault(false)
            }
            Log.i(
                TAG,
                "enableAdb via WRITE_SECURE_SETTINGS: baseWrote=$baseWrote wrote=$wrote wifiOn=$wifiOn"
            )
            if (wifiOn) return true

            // ②.d 写 1 又被清回 0 → AOSP 判定「此 Wi-Fi 未被允许无线调试」。
            // 引导用户在 开发者选项 → 无线调试 里允许一次（信任列表是持久化的，
            // 之后该 Wi-Fi 每次开机都能直接成功）。
            Log.w(TAG, "adb_wifi_enabled reverted to 0: network not trusted for wireless debugging")
            adbFailReason = "wifi_not_trusted"
            updateNotification(getString(R.string.boot_start_wifi_not_trusted))
            // 用户可能刚好在系统弹窗里点了「允许」：稍等再读一次，成功就直接继续。
            delay(3_000L)
            if (runCatching {
                    Settings.Global.getInt(cr, "adb_wifi_enabled", 0) == 1
                }.getOrDefault(false)
            ) return true
        } else {
            Log.w(TAG, "WRITE_SECURE_SETTINGS not granted")
        }

        // ③ 兜底：DO 路径已写成功（adb_enabled=1），或端口本来就是活的。
        if (doOk) return true
        return DeviceOwnerAdbActivator.getAdbTcpPort() > 0
    }

    /**
     * 【v5.4】等待「已连接且已验证（NET_CAPABILITY_VALIDATED）」的 Wi-Fi。
     *
     * - 先看当前默认网络：已经是 VALIDATED 的 Wi-Fi → 立刻返回 true（开机后多数很快满足）；
     * - 否则注册 default network callback，等到满足条件的网络出现 / 能力变化；
     * - 超时（没有 Wi-Fi / 一直没验证通过）返回 false —— 调用方据此**不写**
     *   `adb_wifi_enabled`，避免出现 1→0 的抖动。
     */
    private suspend fun waitForValidatedWifi(timeoutMs: Long): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return false

        // 快路径：当前默认网络已经满足条件
        val active = runCatching { cm.activeNetwork }.getOrNull()
        if (active != null) {
            val caps = runCatching { cm.getNetworkCapabilities(active) }.getOrNull()
            if (caps != null &&
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            ) {
                Log.i(TAG, "validated wifi already active")
                return true
            }
        }

        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Boolean> { cont ->
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onCapabilitiesChanged(
                        network: Network,
                        caps: NetworkCapabilities
                    ) {
                        if (cont.isActive &&
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                        ) {
                            Log.i(TAG, "validated wifi available")
                            runCatching { cm.unregisterNetworkCallback(this) }
                            cont.resume(true)
                        }
                    }

                    override fun onAvailable(network: Network) {
                        val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
                            ?: return
                        onCapabilitiesChanged(network, caps)
                    }
                }
                cont.invokeOnCancellation { runCatching { cm.unregisterNetworkCallback(cb) } }
                runCatching { cm.registerDefaultNetworkCallback(cb) }.onFailure {
                    Log.w(TAG, "registerDefaultNetworkCallback failed: ${it.message}")
                    if (cont.isActive) cont.resume(false)
                }
            }
        } ?: false
    }

    /**
     * 【v1.6.3 根因修复】把 adbd 主动钉到用户设定的固定端口，并等待其就绪。
     *
     * 为什么必须这么做（实测 + 联网查证结论）：
     *   · 原生「无线调试」的端口由系统随机分配（TLS 端口），**重启后必然变化**；
     *   · [AdbMdns] 走 `_adb-tls-connect._tcp` 发现，且 [AdbMdns.onServiceResolved]
     *     会先用 bind 判断端口是否「在本机可 bind」（即未被占用）才回调 ——
     *     开机早期 adbd 尚未注册服务，45s 超时内找不到端口是常态；
     *   · 结论：开机自启动**不能靠「发现随机端口」**，只能靠「自己把端口钉死」。
     *
     * 做法（与既有 [DeviceOwnerAdbActivator.bindAdbTcp] 同源，且在 DO 场景走
     * `setprop` + 重启 adbd，不依赖任何已有 ADB 连接）：
     *   ① 读用户持久化的固定端口（[AxeronSettings.getBootStartPort]，Settings 里
     *      打开「开机自启动」开关时由 [PortHelper.generateSafeRandomPort] 生成）；
     *   ② 已是该端口且可连 → 直接返回；
     *   ③ 否则 setprop service.adb.tcp.port + 重启 adbd，轮询等待端口可连。
     *
     * @return 就绪的端口号；非 DO / 未配置 / 失败时返回 -1（调用方继续走后面的兜底逻辑）。
     */
    private suspend fun ensureFixedPortBound(): Int {
        if (!DeviceOwnerAdbActivator.isOwner(this)) return -1

        val fixedPort = runCatching { AxeronSettings.getBootStartPort() }.getOrDefault(-1)
        if (fixedPort !in 1..65535) return -1

        // ① 已经是目标端口并且真的可连 → 不必重启 adbd（省一次开机早期的抖动）
        if (DeviceOwnerAdbActivator.getAdbTcpPort() == fixedPort &&
            probeLocalPort(fixedPort)
        ) {
            Log.i(TAG, "fixed port $fixedPort already live")
            return fixedPort
        }

        // ①.5 【1.5.0 修复】没有 shell/root 身份时**不要**去 setprop。
        //
        // 原因：本应用即便是 Device Owner，进程 uid 仍是普通应用 uid、SELinux 域是
        // untrusted_app，`setprop service.adb.tcp.port` 与 `ctl.restart adbd` 都会被
        // 直接拒绝。[DeviceOwnerAdbActivator.bindAdbTcp] 内部用的是
        // `Runtime.exec("sh -c ...")`，它**不会自动提权**，所以在纯 DO 场景下必然失败。
        //
        // 旧实现无条件盲试，代价是每轮白等
        // [PROBE_ATTEMPTS] × [PROBE_INTERVAL_MS] = 16 × 500ms ≈ 8 秒，
        // 3 轮就是 24 秒；而后面的 mDNS 发现窗口只有 45 秒，被挤掉大半，
        // 于是「无线调试明明已经打开、端口也在监听」却总是来不及发现。
        //
        // 现在：只有真正具备 root 时才尝试钉端口；否则立刻回落到 ② SystemProperties / ③ mDNS。
        val hasShell = runCatching {
            frb.axeron.manager.util.RootManager.isGrantedCached() ||
                    frb.axeron.manager.util.RootManager.isGrantedRemembered()
        }.getOrDefault(false)
        if (!hasShell) {
            Log.i(
                TAG,
                "fixed port $fixedPort configured but no shell/root identity, " +
                        "skip setprop and fall through to discovery"
            )
            return -1
        }

        // ② setprop + 重启 adbd，把 adbd 钉到固定端口
        val (bound, err) = DeviceOwnerAdbActivator.bindAdbTcp(fixedPort)
        Log.i(TAG, "bindAdbTcp($fixedPort) bound=$bound ${err ?: ""}")
        if (bound) return fixedPort

        // ③ 即便 bind 报告失败，也再探一次：部分 ROM 上 adbd 起来比探测慢
        return if (probeLocalPort(fixedPort)) fixedPort else -1
    }

    /**
     * 探测 127.0.0.1:port 是否可连（adbd 是否真的在监听）。
     *
     * @param attempts 轮询次数（默认沿用固定端口场景的 [PROBE_ATTEMPTS]）
     * @param intervalMs 轮询间隔（默认沿用 [PROBE_INTERVAL_MS]）
     */
    private suspend fun probeLocalPort(
        port: Int,
        attempts: Int = PROBE_ATTEMPTS,
        intervalMs: Long = PROBE_INTERVAL_MS
    ): Boolean {
        repeat(attempts) { i ->
            val ok = runCatching {
                java.net.Socket().use { s ->
                    s.connect(java.net.InetSocketAddress("127.0.0.1", port), 250)
                }
                true
            }.getOrDefault(false)
            if (ok) return true
            if (i < attempts - 1) delay(intervalMs)
        }
        return false
    }

    /**
     * 端口发现。
     *
     * 顺序（v1.6.3 起）：
     *   ① **固定端口**（Device Owner 专属）—— 见 [ensureFixedPortBound]。
     *      原生无线调试的端口是**随机 TLS 端口**且重启后变化，开机早期 mDNS 往往
     *      还没注册完成，靠「发现」在开机时刻基本必失败。因此这里改为
     *      「主动把 adbd 钉在固定端口上，再回连这个已知端口」。
     *   ② SystemProperties（有线 TCP 模式一定命中）；
     *   ③ mDNS 兜底。
     *
     * **这里刻意不复用 [AdbStarter.startAdbWireless]**，因为那条路径的
     * WifiReadyGate / AdbWifiGate 在开机早期（无 Wi-Fi / 无 WRITE_SECURE_SETTINGS）
     * 必定失败 —— 这正是 v1.6.0 实测卡住的原因。
     */
    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun discoverPort(): Int {
        // ① 固定端口：DO 场景主动把 adbd 钉到已知端口（开机自启动的关键）
        val fixed = ensureFixedPortBound()
        if (fixed > 0) {
            Log.i(TAG, "port bound from fixed boot-start port: $fixed")
            return fixed
        }

        // ② SystemProperties（service.adb.tcp.port → persist.adb.tcp.port）
        // 【开机自启动修复】该属性是非持久属性，但「关闭无线调试 / 重启 adbd」后它的
        // 值不会自动清空，很容易读到一个「有值却没人监听」的残留端口（真机实测残留
        // 7134）。旧实现读到 >0 就直接采用，于是每次都拿死端口去回连，失败后 ③ 的
        // mDNS 兜底永远轮不到 —— 无线调试开着也发现不了真正的端口。
        // 这里必须**先探测可达**再采用。
        val sysPort = AdbEnvironment.getAdbTcpPort()
        if (sysPort > 0) {
            if (probeLocalPort(sysPort, SYSTEM_PORT_PROBE_ATTEMPTS, SYSTEM_PORT_PROBE_INTERVAL_MS)) {
                Log.i(TAG, "port from SystemProperties (verified): $sysPort")
                return sysPort
            }
            Log.w(TAG, "SystemProperties port $sysPort not reachable, fallback to mDNS")
        }

        // ②.5 【1.5.0 新增】无线调试的 TLS 端口。
        //
        // adbd 以 TLS 模式（无线调试）监听时会把端口写进 `service.adb.tls.port`。
        // 这是**本地属性**，不依赖网络就绪；而 ③ 的 mDNS 发现依赖 NsdManager，
        // 开机早期 Wi-Fi 往往还没连上，45 秒窗口基本白等 —— 这正是「无线调试已经
        // 打开、却始终发现不到端口」的常见原因。这里先读这条属性，读到且探测可达
        // 就直接用；读不到（部分 ROM 不写它）就照旧回落到 mDNS，无副作用。
        val tlsPort = runCatching {
            android.os.SystemProperties.getInt("service.adb.tls.port", -1)
        }.getOrDefault(-1)
        if (tlsPort > 0) {
            if (probeLocalPort(tlsPort, SYSTEM_PORT_PROBE_ATTEMPTS, SYSTEM_PORT_PROBE_INTERVAL_MS)) {
                Log.i(TAG, "port from service.adb.tls.port (verified): $tlsPort")
                return tlsPort
            }
            Log.w(TAG, "service.adb.tls.port $tlsPort not reachable, fallback to mDNS")
        }

        // ③ mDNS 发现无线调试端口（_adb-tls-connect._tcp）
        Log.i(TAG, "SystemProperties has no port, fallback to mDNS discovery")
        return withTimeoutOrNull(PORT_DISCOVERY_TIMEOUT_MS) {
            val channel = Channel<Int>(1)

            // AdbMdns 通过 Observer<Int> 回调发现的端口；这里直接把回调桥接到 Channel。
            val observer = Observer<Int> { p ->
                Log.d(TAG, "mDNS discovered port: $p")
                if (p in 1..65535) {
                    channel.trySend(p)
                }
            }

            val mdns = AdbMdns(this@BootStartService, AdbMdns.TLS_CONNECT, observer)
            adbMdns = mdns
            // 无限刷新：无线调试端口是随机的，且开机早期可能尚未注册完成。
            mdns.indefinite = true
            runCatching { mdns.start() }.onFailure {
                Log.e(TAG, "mDNS start failed", it)
            }

            val result = runCatching { channel.receive() }.getOrNull() ?: -1

            runCatching { mdns.stop() }
            adbMdns = null
            result
        } ?: -1
    }

    /** 回连本机 ADB 端口，复用既有 AdbStarter 的握手 + 内部命令执行。 */
    private suspend fun connectAndStart(port: Int): AdbStateInfo {
        val channel = Channel<AdbStateInfo>(1)
        val job = serviceScope.launch {
            runCatching {
                // 【开机自启动修复】必须显式指定 forceTcpPort = port：
                // startAdbClient 在 forceTcpPort == null 时会回落到全局 TCP 设置
                // （`getTcpMode()` 默认 true、端口取 `getTcpPort()`），于是「发现到的
                // 端口 != 全局端口」几乎恒成立，它会先连上再执行 `tcpip:<全局端口>`
                // 强制切换，**切换失败即 return**，把本来可用的连接也一并放弃 ——
                // 开机自启动因此必失败。这里告知「目标端口就是发现到的这个」，
                // 让它跳过切换、直接在该端口完成握手。
                AdbStarter.startAdbClient(this@BootStartService, port, forceTcpPort = port) { state ->
                    Log.d(TAG, "startAdbClient state: ${state.message}")
                    channel.trySend(state)
                }
            }.onFailure {
                Log.e(TAG, "startAdbClient threw", it)
                channel.trySend(AdbStateInfo.Failed(it.message ?: "unknown"))
            }
        }
        val result = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { channel.receive() }
            ?: AdbStateInfo.Failed("timeout waiting for adb handshake")
        job.cancel()
        return result
    }

    private fun onSuccess() {
        // 【v5.4】写回最近一次开机自启动结果（设置页诊断展示用）。
        runCatching { AxeronSettings.setLastBootResult("ok") }
        // 记录启动方式，保证下次重启仍走「无线调试预热」分支。
        // 注意：必须是 DEVICE_OWNER —— [AdbStarter.startAdbClient] 握手成功后会把它
        // 覆写成 ADB，这里显式改回来，否则下次开机不会进 DEVICE_OWNER 分支。
        runCatching {
            AxeronSettings.setLastLaunchMode(AxeronSettings.LaunchMethod.DEVICE_OWNER)
        }.onFailure { Log.w(TAG, "setLastLaunchMode failed", it) }

        // 【v1.6.3 修复】只有在「没有固定端口」时才关无线调试。
        // 旧实现在这里无条件关掉 adb_wifi_enabled —— 而固定端口恰恰依附于无线调试
        // 打开状态，关掉它等同于把下次开机的连接路径一起掐断（这正是「只有开机自启
        // 生效、无线调试无法真正自启」的直接原因之一）。
        val keepFixedPort = runCatching { AxeronSettings.getBootStartPort() }.getOrDefault(-1)
        if (keepFixedPort in 1..65535) {
            Log.i(TAG, "fixed port $keepFixedPort configured, keep adb_wifi_enabled")
        } else {
            // 未配置固定端口（非 DO / 老用户）→ 维持原有的收紧暴露面行为。
            runCatching {
                if (checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    Settings.Global.putInt(contentResolver, "adb_wifi_enabled", 0)
                } else if (DeviceOwnerAdbActivator.isOwner(this)) {
                    DeviceOwnerAdbActivator.setGlobal(this, "adb_wifi_enabled", "0")
                }
            }.onFailure { Log.w(TAG, "disable adb_wifi_enabled failed", it) }
        }

        updateNotification(getString(R.string.boot_start_success))
        handler.postDelayed({ stopSelf() }, 3_000L)
    }

    private fun onFailure() {
        // 【v5.4】写回失败原因（no_wifi / wifi_not_trusted / failed），设置页据此显示诊断。
        runCatching {
            AxeronSettings.setLastBootResult(adbFailReason.ifBlank { "failed" })
        }
        updateNotification(getString(R.string.boot_start_failed))
        handler.postDelayed({ stopSelf() }, 5_000L)
    }

    // ---------------------------------------------------------------- 通知

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.boot_start_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.boot_start_channel_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val cancelIntent = Intent(this, BootStartService::class.java).apply {
            action = ACTION_CANCEL
        }
        val cancelPi = PendingIntent.getService(
            this, 1, cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(R.drawable.ic_axeron)
            .setContentTitle(getString(R.string.boot_start_notification_title))
            .setContentText(text)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    getString(R.string.cancel),
                    cancelPi
                ).build()
            )
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(NOTIFICATION_ID, buildNotification(text)) }
    }

    @Volatile
    private var running = false
}