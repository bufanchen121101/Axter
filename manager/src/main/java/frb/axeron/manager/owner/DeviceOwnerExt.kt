package frb.axeron.manager.owner

import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.app.admin.DnsEvent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.VersionedPackage
import android.os.Build
import android.os.Process
import android.os.UserManager
import android.util.Log
import frb.axeron.manager.netmon.DomainStore
import frb.axeron.manager.util.registerReceiverNotExportedCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 设备所有者（DO）**自身身份**能做的几件事，全部直连系统 API，不经过 shell。
 *
 * 这里的每一个实现都对应一份读过的参考源码：
 *  - 权限授予/撤销：[DevicePolicyManager.setPermissionGrantState]
 *    （OwnDroid `AppDetailsViewModel.setPermission` 就是这么做的，DO 天然可用）；
 *  - 清数据：[DevicePolicyManager.clearApplicationUserData]
 *    （OwnDroid `AppDetailsViewModel.clearData`）；
 *  - 卸载：`PackageInstaller.uninstall` + 处理 `STATUS_PENDING_USER_ACTION`
 *    （OwnDroid `uninstallPackage`；InstallerX 的特权路径同样只走 PackageInstaller，
 *     它没有额外的「DO 卸载」API，DO 能用的就是这条）；
 *  - 域名记录：`setNetworkLoggingEnabled` + `retrieveNetworkLogs` 取 `DnsEvent`
 *    （OwnDroid `retrieveNetworkLogs`）——**不用 VPN，后台也能持续记录**，
 *    这正是「不需要一直开着软件、不需要建 VPN」的那条路。
 *
 * 只处理「本应用自己就是 Owner」的情况；第三方经 Dhizuku 授权的调用仍走
 * [DeviceOwnerPrivilege.execute]。
 */
object DeviceOwnerExt {

    private const val TAG = "DeviceOwnerExt"

    /** 与 [frb.axeron.manager.netmon.NetworkMonitorSettings] 共用同一个 prefs 文件。 */
    private const val PREFS = "axter_netmon"
    private const val KEY_TOKEN = "network_log_token"

    private const val UNINSTALL_ACTION = "frb.axeron.manager.action.DO_UNINSTALL_RESULT"

    /**
     * `PackageInstaller.DELETE_SYSTEM_APP`（隐藏常量，值是 0x4，公开 SDK 未导出）。
     *
     * 语义：**把系统应用标记为「仅对当前用户卸载」**。这是软件包安装程序、系统更新
     * 这类核心组件唯一摘得掉的方式；不带这个 flag，系统对系统应用直接拒绝。
     * 对照 InstallerX `UninstallFlags.DELETE_SYSTEM_APP` 与它的
     * `IPackageInstaller.uninstall(versionedPackage, caller, flags, receiver, userId)` 调用。
     */
    private const val UNINSTALL_FLAG_DELETE_SYSTEM_APP = 0x00000004

    /** 当前进程的用户序号（多用户/分身下不能写死 0）。 */
    fun userSerial(context: Context): Long = runCatching {
        val um = context.getSystemService(Context.USER_SERVICE) as UserManager
        um.getSerialNumberForUser(Process.myUserHandle())
    }.getOrDefault(0L)

    /** 本应用当前用户 id（`--user` 用的那种）。 */
    fun userId(): Int = Process.myUid() / 100_000

    private fun dpm(context: Context): DevicePolicyManager? =
        runCatching {
            context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        }.getOrNull()

    /** 本应用自己的设备管理组件。 */
    fun admin(): ComponentName = DeviceOwnerState.admin

    /** 本应用此刻是不是设备所有者 / 资料所有者（直接问系统，不看缓存）。 */
    fun isSelfOwner(context: Context): Boolean = runCatching {
        val d = dpm(context) ?: return false
        d.isDeviceOwnerApp(context.packageName) || d.isProfileOwnerApp(context.packageName)
    }.getOrDefault(false)

    /** 目标包在当前用户下是否仍然安装着。 */
    fun isInstalled(context: Context, pkg: String): Boolean = runCatching {
        context.packageManager.getPackageInfo(pkg, 0)
        true
    }.getOrDefault(false)

    // ======================================================================
    // ① 权限
    // ======================================================================

    /**
     * DO 直接设置运行时权限状态（静默，不需要 ADB）。
     *
     * @return Pair(成功否, 说明)
     */
    fun setPermission(
        context: Context,
        pkg: String,
        permission: String,
        granted: Boolean,
    ): Pair<Boolean, String> = setPermissionState(
        context,
        pkg,
        permission,
        if (granted) {
            DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
        } else {
            DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED
        },
    )

    /**
     * DO 直接设置运行时权限的**三态**（静默，不需要 ADB）。
     *
     * [state] 取 `DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED / DENIED / DEFAULT`，
     * 其中 `DEFAULT` 表示「撤销人为设定、回到系统默认（等同用户从未选择）」。
     *
     * @return Pair(成功否, 说明)
     */
    fun setPermissionState(
        context: Context,
        pkg: String,
        permission: String,
        state: Int,
    ): Pair<Boolean, String> {
        val d = dpm(context) ?: return false to "设备策略服务不可用"
        if (!isSelfOwner(context)) return false to "当前不是设备所有者"
        return runCatching {
            val ok = d.setPermissionGrantState(admin(), pkg, permission, state)
            ok to if (ok) "Success" else "系统拒绝修改该权限（可能不是可授予的运行时权限）"
        }.getOrElse { t ->
            Log.w(TAG, "setPermissionState failed", t)
            false to (t.message ?: t.javaClass.simpleName)
        }
    }

    /** DO 视角下的权限状态：0=默认，1=已授予，2=已拒绝。 */
    fun permissionState(context: Context, pkg: String, permission: String): Int = runCatching {
        dpm(context)?.getPermissionGrantState(admin(), pkg, permission)
            ?: DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT
    }.getOrDefault(DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT)

    // ======================================================================
    // ② 清除应用数据（DO 唯一能清的方式，会连登录态一起清掉）
    // ======================================================================

    suspend fun clearData(context: Context, pkg: String): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val d = dpm(context) ?: return@withContext false to "设备策略服务不可用"
            if (!isSelfOwner(context)) return@withContext false to "当前不是设备所有者"
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                return@withContext false to "系统版本过低，设备所有者无法清除应用数据"
            }
            val ok = withTimeoutOrNull(45_000L) {
                suspendCancellableCoroutine { cont ->
                    runCatching {
                        d.clearApplicationUserData(admin(), pkg, context.mainExecutor) { _, succeeded ->
                            if (cont.isActive) cont.resume(succeeded)
                        }
                    }.onFailure { if (cont.isActive) cont.resume(false) }
                }
            } ?: false
            ok to if (ok) "Success" else "系统拒绝清除数据"
        }

    // ======================================================================
    // ③ 卸载（PackageInstaller，需要时由系统弹确认；不再伪造 deletePackageAsUser）
    // ======================================================================

    /**
     * 以 DO 身份请求卸载一个包。
     *
     * @param deleteSystemApp 是否带 `DELETE_SYSTEM_APP` flag。为 `true` 时系统会把
     *   **系统应用标记为「仅对当前用户卸载」**——软件包安装程序、系统更新这类核心组件
     *   只有这样才能摘掉（InstallerX 设备所有者模式的做法）；为 `false` 时是普通卸载，
     *   系统对系统应用会直接拒绝。
     *
     * 与参考实现一致：调用后**以「包是否还在」为准**判断结果，不看命令输出文本。
     * 若系统弹出确认框（`STATUS_PENDING_USER_ACTION`），这里会把确认界面直接拉起，
     * 并在返回的说明里告诉用户需要点一下确定。
     */
    suspend fun uninstall(
        context: Context,
        pkg: String,
        deleteSystemApp: Boolean = false,
    ): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            if (!isSelfOwner(context)) return@withContext false to "当前不是设备所有者"
            if (!isInstalled(context, pkg)) return@withContext true to "Success"
            if (deleteSystemApp && Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                return@withContext false to "Android 8.x 不支持「仅当前用户卸载系统应用」"
            }

            var status = -100
            var message = ""
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    val s = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -100)
                    if (s == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                        @Suppress("DEPRECATION")
                        val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                        runCatching {
                            confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(confirm)
                        }
                    } else {
                        status = s
                        message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                    }
                }
            }
            // 【v1.6.5 修复】与 Downloader.kt 同源：API ≤ 32 上 ContextCompat 的「不导出」
            // 依赖「<包名>.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION」这条 signature 权限，
            // 本工程清单曾把它 tools:node="remove" 剔除 → Android 12 上注册即抛
            // RuntimeException（Permission ... is required by your application ...）。
            // 改用安全封装：优先「不导出」，失败降级，不让「DO 卸载应用」这条链路闪退。
            context.registerReceiverNotExportedCompat(
                receiver,
                IntentFilter(UNINSTALL_ACTION),
                tag = TAG,
            )
            try {
                val intent = Intent(UNINSTALL_ACTION).setPackage(context.packageName)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                val sender = PendingIntent
                    .getBroadcast(context, pkg.hashCode() and 0xffff, intent, flags)
                    .intentSender
                val installer = context.packageManager.packageInstaller
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    // 显式传 VersionedPackage + flags：`DELETE_SYSTEM_APP` 就是「仅当前用户」
                    // 的那一位，`userId` 由 PackageInstaller 内部填当前用户（与 InstallerX 的
                    // `currentUserId` 取值一致）。
                    val versioned = VersionedPackage(pkg, PackageManager.VERSION_CODE_HIGHEST.toLong())
                    installer.uninstall(
                        versioned,
                        if (deleteSystemApp) UNINSTALL_FLAG_DELETE_SYSTEM_APP else 0,
                        sender,
                    )
                } else {
                    installer.uninstall(pkg, sender)
                }

                // 系统应用（尤其 core app）卸载比普通应用慢，多给一点时间。
                val deadline = System.currentTimeMillis() + if (deleteSystemApp) 30_000L else 10_000L
                while (System.currentTimeMillis() < deadline) {
                    if (!isInstalled(context, pkg)) return@withContext true to "Success"
                    if (status != -100 && status != PackageInstaller.STATUS_PENDING_USER_ACTION) break
                    delay(400L)
                }
                if (!isInstalled(context, pkg)) {
                    true to "Success"
                } else {
                    false to message.ifBlank {
                        "已向系统提交卸载请求；若出现确认弹窗请点「确定」后再回来刷新"
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "uninstall failed (deleteSystemApp=$deleteSystemApp)", t)
                false to (t.message ?: t.javaClass.simpleName)
            } finally {
                runCatching { context.unregisterReceiver(receiver) }
            }
        }

    // ======================================================================
    // ④ 域名记录：系统网络日志（无需 VPN）
    // ======================================================================

    /** 系统是否支持「网络日志」这条路（需要 DO 才可能成立）。 */
    fun networkLoggingSupported(context: Context): Boolean =
        isSelfOwner(context) && dpm(context) != null

    /** 当前网络日志是否已开启。 */
    fun isNetworkLoggingEnabled(context: Context): Boolean = runCatching {
        dpm(context)?.isNetworkLoggingEnabled(admin()) ?: false
    }.getOrDefault(false)

    /** 开启 / 关闭系统网络日志。 */
    fun setNetworkLogging(context: Context, enabled: Boolean): Pair<Boolean, String> {
        val d = dpm(context) ?: return false to "设备策略服务不可用"
        if (!isSelfOwner(context)) return false to "当前不是设备所有者"
        return runCatching {
            d.setNetworkLoggingEnabled(admin(), enabled)
            val now = runCatching { d.isNetworkLoggingEnabled(admin()) }.getOrDefault(false)
            if (now == enabled) {
                true to "Success"
            } else {
                false to "系统未接受网络日志开关（部分机型固件不支持）"
            }
        }.getOrElse { t ->
            Log.w(TAG, "setNetworkLogging failed", t)
            false to (t.message ?: t.javaClass.simpleName)
        }
    }

    /** 系统回调里拿到的批次 token，存起来供 [pullDnsEvents] 使用。 */
    fun saveToken(context: Context, token: Long) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_TOKEN, token)
                .apply()
        }
    }

    fun hasToken(context: Context): Boolean = runCatching {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_TOKEN, -1L) >= 0L
    }.getOrDefault(false)

    /**
     * 把系统攒着的网络日志取出来，DNS 事件写进 [DomainStore]。
     *
     * token 是一次性的：取过一次系统就把该批丢弃，因此这里取完立刻清除。
     *
     * @return 新写入的 DNS 记录条数
     */
    fun pullDnsEvents(context: Context): Int {
        val d = dpm(context) ?: return 0
        if (!isSelfOwner(context)) return 0
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val token = prefs.getLong(KEY_TOKEN, -1L)
        if (token < 0L) return 0
        val events = runCatching { d.retrieveNetworkLogs(admin(), token) }.getOrNull() ?: return 0
        prefs.edit().remove(KEY_TOKEN).apply()
        var written = 0
        DomainStore.attach(context)
        for (event in events) {
            if (event !is DnsEvent) continue
            val pkg = event.packageName ?: continue
            val uid = runCatching { context.packageManager.getPackageUid(pkg, 0) }.getOrDefault(-1)
            if (uid < 0) continue
            val host = event.hostname ?: continue
            val answers = runCatching {
                event.inetAddresses?.mapNotNull { it?.hostAddress }.orEmpty()
            }.getOrDefault(emptyList())
            DomainStore.record(uid, host, event.timestamp, answers)
            written++
        }
        DomainStore.flush(context)
        return written
    }

    /**
     * 主动向系统索取一批日志：`retrieveNetworkLogs` 需要批次 token，
     * 而 token 只在 `onNetworkLogsAvailable` 回调里给。若此刻还没有 token，
     * 说明系统还没攒满一批（或刚清空），等回调即可。
     */
    suspend fun syncDnsEvents(context: Context): Int = withContext(Dispatchers.IO) {
        pullDnsEvents(context)
    }
}
