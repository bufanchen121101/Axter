package frb.axeron.manager.appmgr

import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import frb.axeron.api.AxeronRuntimeLog
import frb.axeron.manager.owner.DeviceOwnerExt
import frb.axeron.manager.util.PrivilegeRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 特权页「应用详情」里的三项能力：**清理缓存 / 卸载（含系统应用）/ 权限管理**。
 *
 * ## 通道顺序（按用户口径，强 → 弱）
 *
 * **root → ADB(shell) → 设备所有者(DO)**。
 *
 * 三者能力并不重叠，参考项目也是这么分工的：
 *  - Scene（反编译 `com.omarea.vtools`）的卸载/清理只有一条路：把 `pm ...` 交给
 *    root 或 rish(Shizuku) 的守护进程执行，命令形如
 *    `pm uninstall --user <userSerial> <pkg>`、`pm clear --user <userSerial> <pkg>`；
 *  - OwnDroid 在 DO 身份下做权限与清数据走 DPM 原生接口
 *    （`setPermissionGrantState` / `clearApplicationUserData`）；
 *  - 卸载：InstallerX 的特权路径最终也只有 `PackageInstaller.uninstall`，
 *    DO 没有「静默删除任意包」的 API，所以 DO 只能兜底。
 *
 * ## 判定成功的口径（上一版「明明成功却报失败」的根因）
 *
 * **不看命令输出文本**，改看事后状态：包还在不在、权限实际是不是授予了。
 * Scene 与 Jiumi 都这么做（Jiumi `MonitorController.changeAsRoot` 命令跑完
 * 再读 `packageState` 校验 `installed/enabled`）。
 */
object AppExtraOps {

    /** 一次操作的结果：`ok` 为假时 [message] 就是给用户看的原因。 */
    data class Outcome(val ok: Boolean, val message: String)

    /**
     * 本应用创建的 systemless 屏蔽模块的目录名（`/data/adb/modules/<本常量>`）。
     *
     * 单独抽成常量是因为它有三处使用方：写入（[systemlessBlock]）、
     * 卸载提示文案、以及「恢复」页删除屏蔽条目（[AppRestoreOps.restoreMount]）。
     * 之前三处各写一份字符串字面量，改一处就会漏另外两处。
     */
    const val DEBLOAT_MODULE_ID = "axter_debloat"

    /**
     * 权限的**授予机制分类**（不是我们自己编的标签，来自
     * `PermissionInfo.protectionLevel` 的 base 位与 flag 位）。
     *
     * | 分类 | 判据 | 谁能改 |
     * |---|---|---|
     * | [DANGEROUS] | base=1（危险/运行时） | root/ADB 的 `pm grant`；设备所有者 `setPermissionGrantState` |
     * | [DEVELOPMENT] | 带 `development` 标志位 | 只有 root/ADB 的 `pm grant`（DO 改不了） |
     * | [APPOPS] | 带 `appop` 标志位（能用 `permissionToOp` 换到 op 名） | root/ADB 的 `appops set` |
     * | [NORMAL] | base=0（普通权限） | **安装时由系统自动授予**，不在授权表里，谁都不能改 |
     * | [SYSTEM] | 其余（signature / privileged） | **谁都不能**：权限检查看签名与 priv-app 位置，不查授权表 |
     *
     * 依据：`PackageManagerService.grantRuntimePermission` 只接受 danger 与 development，
     * `AppOpsService` 只接受持有 `MANAGE_APP_OPS_MODES` 的调用方（shell 持有，普通 DO 不持有），
     * normal 权限在安装时直接进 `grantedPermissions`，没有任何 setter。
     */
    enum class PermissionKind {
        DANGEROUS,
        DEVELOPMENT,
        APPOPS,
        NORMAL,
        SYSTEM,
    }

    /**
     * 一项权限**当前的状态**，同时也就是弹窗里可选的目标值。
     *
     * 三种可写状态与系统的对应关系：
     *  - [ALLOWED]：运行时 → `PERMISSION_GRANT_STATE_GRANTED`；appops → `MODE_ALLOWED`（allow）
     *  - [IGNORED]：appops 专有 → `MODE_IGNORED`（ignore：授权仍在，但拿到的是空数据 / 操作不执行）
     *  - [DENIED]：运行时 → `PERMISSION_GRANT_STATE_DENIED`；appops → `MODE_ERRORED`（deny）
     *  - [DEFAULT]：撤销所有人为设定，回到系统默认（运行时 → `PERMISSION_GRANT_STATE_DEFAULT`；
     *    appops → `MODE_DEFAULT`）
     */
    enum class PermissionState(val label: String) {
        ALLOWED("允许"),
        IGNORED("忽略"),
        DENIED("拒绝"),
        DEFAULT("默认"),
    }

    /** 权限列表的一项。 */
    data class PermissionItem(
        val name: String,
        /** 可读中文名（见 [PermissionLabels]），不再是 `android.permission.XXX` 原样。 */
        val label: String,
        /** 当前状态，卡片上直接显示，也是弹窗里被选中的那一项。 */
        val state: PermissionState,
        /** 授予机制分类，决定用哪条通道、以及能不能改。 */
        val kind: PermissionKind,
        /** appops 的 op 名字（`AppOpsManager.permissionToOp` 的结果，或 [AppOpsCatalog] 的 op）。 */
        val appOp: String? = null,
        /** 分组标题：App Ops 项按 [AppOpsCatalog] 的分组显示；运行时权限为 null。 */
        val group: String? = null,
        /**
         * 是否属于「底层权限」（[DoPermissionCatalog]，由设备所有者管理三态）。
         *
         * 这一批与「应用申请了哪些权限」无关 —— 系统里每个应用都有这些状态，
         * 所以哪怕应用完全没申请，也会列出并可用 DO 改。
         */
        val doManaged: Boolean = false,
    ) {
        /** 是否已完全允许（详情页摘要与排序用）。 */
        val granted: Boolean get() = state == PermissionState.ALLOWED

        /** 不是系统签名权限、也不是普通权限 —— 至少理论上存在可用的通道。 */
        val modifiable: Boolean
            get() = kind == PermissionKind.DANGEROUS ||
                    kind == PermissionKind.DEVELOPMENT ||
                    kind == PermissionKind.APPOPS

        /** 弹窗里可选的项：按授予机制给出，系统签名权限一个都没有。 */
        val options: List<PermissionState>
            get() = when (kind) {
                PermissionKind.DANGEROUS -> listOf(
                    PermissionState.ALLOWED,
                    PermissionState.DENIED,
                    PermissionState.DEFAULT,
                )

                PermissionKind.APPOPS -> listOf(
                    PermissionState.ALLOWED,
                    PermissionState.IGNORED,
                    PermissionState.DENIED,
                    PermissionState.DEFAULT,
                )

                PermissionKind.DEVELOPMENT -> listOf(
                    PermissionState.ALLOWED,
                    PermissionState.DENIED,
                    // 开发权限没有「用户拒绝」的记忆，撤销即回到未授予（默认）
                    PermissionState.DEFAULT,
                )

                PermissionKind.SYSTEM -> emptyList()
                PermissionKind.NORMAL -> emptyList()
            }
    }

    // ==========================================================================
    // 共用小工具
    // ==========================================================================

    /** 当前通道的中文名（真实通道，不再硬编码「ADB」）。 */
    fun channelName(channel: PrivilegeRouter.Channel = PrivilegeRouter.channel()): String =
        when (channel) {
            PrivilegeRouter.Channel.ROOT -> "Root"
            PrivilegeRouter.Channel.SHELL -> "ADB"
            PrivilegeRouter.Channel.NONE -> "设备所有者"
        }

    /** 当前进程的用户序号：`pm --user` 用的是序号而不是 userId。 */
    private fun userSerial(context: Context): Long = DeviceOwnerExt.userSerial(context)

    private suspend fun shell(command: String, timeoutMs: Long): PrivilegeRouter.ExecResult =
        PrivilegeRouter.exec(command, timeoutMs = timeoutMs)

    private fun firstLine(text: String): String =
        text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()

    /**
     * 当前进程所属用户 ID：走公开 API 的 uid 换算（userId * 100000 + appId）。
     *
     * 不用 `Context.userId` / `UserHandle.getUserId(int)` —— 两者都是 @hide，
     * 在公开 android.jar 里编译不过（历史 CI 已实测）。
     */
    private fun userIdOf(): Int = runCatching {
        android.os.Process.myUid() / 100_000
    }.getOrDefault(0)

    /** 清缓存的有界等待：系统在这个时间内不回调就如实报告，绝不拖住界面。 */
    private const val CLEAR_CACHE_TIMEOUT_MS = 4_000L

    /** 是否仍安装（当前用户视角）。 */
    private fun installed(context: Context, pkg: String): Boolean =
        DeviceOwnerExt.isInstalled(context, pkg)

    /** 是否已被禁用（用 ApplicationInfo.enabled 判定，不解析命令输出）。 */
    private fun disabled(context: Context, pkg: String): Boolean = runCatching {
        val info = context.packageManager.getApplicationInfo(pkg, 0)
        !info.enabled
    }.getOrDefault(false)

    // ==========================================================================
    // 「可恢复的卸载」：卸载前快照 + 记录写入
    // ==========================================================================

    /**
     * 卸载前的应用信息快照。
     *
     * 为什么必须提前取：`pm uninstall --user` 之后私有应用对当前用户就不可见了，
     * 应用名与「是否系统应用」这两项事后未必还读得到，而卡片上要显示它们。
     */
    private data class Snap(
        val pkg: String,
        val label: String,
        val systemApp: Boolean,
    )

    private fun snapshot(context: Context, pkg: String): Snap {
        val pm = context.packageManager
        val info = runCatching {
            pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
        }.getOrNull()
        val label = info?.let {
            runCatching { pm.getApplicationLabel(it).toString() }.getOrNull()
        }?.takeIf { it.isNotBlank() } ?: pkg
        val systemApp = info != null && (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        return Snap(pkg = pkg, label = label, systemApp = systemApp)
    }

    /**
     * 登记一条「可恢复的卸载」记录（供「恢复已卸载应用」页使用）。
     *
     * 只记**用户级**与**挂载级**两种卸载 —— 它们系统里都还留有可还原的实体；
     * 全用户真删除（ADB `pm uninstall` 不带 `--user`、DO 不带 DELETE_SYSTEM_APP）
     * 无法恢复，不写记录，否则页面上会出现永远失败的按钮。
     *
     * 写失败（磁盘满 / 序列化异常）只打日志，绝不影响卸载本身的结果。
     */
    private fun recordUninstall(
        context: Context,
        snap: Snap,
        kind: RestoreKind,
        serial: Long,
        modulePath: String? = null,
    ) {
        runCatching {
            AppRestoreStore.add(
                context,
                RestoreEntry(
                    pkg = snap.pkg,
                    label = snap.label,
                    kind = kind,
                    userSerial = serial,
                    modulePath = modulePath,
                    systemApp = snap.systemApp,
                ),
            )
        }.onFailure {
            AxeronRuntimeLog.i(
                "Restore",
                "record failed pkg=${snap.pkg} kind=$kind err=${it.message}",
            )
        }
    }

    // ==========================================================================
    // 权限分类与 appops 通道（本轮新增：让「灰掉的权限」有真实通道或真实原因）
    // ==========================================================================

    /** 当前是否有 root / ADB（shell）通道 —— development 与 appops 两类权限只能靠它。 */
    fun hasShellChannel(): Boolean =
        PrivilegeRouter.channel() != PrivilegeRouter.Channel.NONE

    /**
     * 把权限换成 appops 名称；换不到说明它不受 appops 控制。
     *
     * `AppOpsManager.permissionToOp` 是 API29 的公开静态方法，低版本用反射（同一方法，
     * 老版本上是 @hide）。本应用启动时已做 `HiddenApiBypass` 全量豁免，反射可用。
     */
    private fun appOpOf(permission: String): String? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            AppOpsManager.permissionToOp(permission)
        } else {
            val method = AppOpsManager::class.java
                .getMethod("permissionToOp", String::class.java)
            method.invoke(null, permission) as? String
        }
    }.getOrNull()

    /** 读 appops 的原始 mode；取不到返回 null（包名无效 / op 在本 ROM 上不存在）。 */
    private fun appOpMode(context: Context, pkg: String, op: String): Int? =
        appOpMode(context, pkg, appOpUid(context, pkg), op)

    /** 目标包的 uid（一次列表读 97 项，只查一次）。 */
    private fun appOpUid(context: Context, pkg: String): Int = runCatching {
        context.packageManager.getApplicationInfo(pkg, 0).uid
    }.getOrDefault(-1)

    /** 同上，但复用外部算好的 uid。 */
    private fun appOpMode(context: Context, pkg: String, uid: Int, op: String): Int? {
        if (uid < 0) return null
        val aom = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
            ?: return null
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                aom.unsafeCheckOpNoThrow(op, uid, pkg)
            } else {
                @Suppress("DEPRECATION")
                aom.checkOpNoThrow(op, uid, pkg)
            }
        }.getOrNull()
    }

    /**
     * `AppOpsManager` 的 mode 映射成四态。
     *
     * `MODE_FOREGROUND`（仅前台允许）等其余取值统一按「允许」展示 —— 它对用户来说
     * 就是「能用」，只是带条件。
     */
    private fun modeToState(mode: Int): PermissionState = when (mode) {
        AppOpsManager.MODE_ALLOWED -> PermissionState.ALLOWED
        AppOpsManager.MODE_IGNORED -> PermissionState.IGNORED
        AppOpsManager.MODE_ERRORED -> PermissionState.DENIED
        AppOpsManager.MODE_DEFAULT -> PermissionState.DEFAULT
        else -> PermissionState.ALLOWED
    }
    /** 读 appops 当前状态（四态）。 */
    private fun appOpState(context: Context, pkg: String, op: String): PermissionState =
        appOpMode(context, pkg, op)?.let { modeToState(it) } ?: PermissionState.DEFAULT

    /**
     * 设备所有者的三态（`getPermissionGrantState` 的返回值）映射成四态。
     *
     * 与 OwnDroid 的 `AppDetailsViewModel.getPermissions()` 读的是同一个接口：
     * 0 = 默认、1 = 已授予、2 = 已拒绝。
     */
    private fun doStateToPermission(state: Int): PermissionState = when (state) {
        DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED -> PermissionState.ALLOWED
        DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED -> PermissionState.DENIED
        else -> PermissionState.DEFAULT
    }

    /**
     * 本机 appops 表里**确实有记录**的 op（op 名 → 当前状态）。
     *
     * 为什么走 shell：`AppOpsManager.getOpsForPackage()` 需要 `GET_APP_OPS_STATS`，
     * 普通应用和设备所有者都没有这个签名权限，只有 shell 有；`appops get --uid <pkg>`
     * 的输出正是「该应用在 appops 表里的全部记录」，这也是 App Ops 9.0.7 的
     * `remote/b.java` (`getOpsForPackage`) 拿到的同一份数据的命令行形态。
     *
     * **只列有记录的项**，就是为了不再出现「软件根本没申请、却显示成一堆允许」。
     *
     * @return 无 shell 通道时返回 null（调用方退化为逐项读取）；命令失败也返回 null。
     */
    private suspend fun recordedOps(pkg: String): Map<String, PermissionState>? {
        val r = shell("appops get --uid $pkg", 30_000L)
        if (!r.ok) return null
        val map = LinkedHashMap<String, PermissionState>()
        r.out.lineSequence().forEach { raw ->
            var line = raw.trim()
            if (line.isEmpty()) return@forEach
            if (line.startsWith("Uid mode: ")) line = line.removePrefix("Uid mode: ").trim()
            val sep = line.indexOf(':')
            if (sep <= 0) return@forEach
            val name = line.substring(0, sep).trim()
            if (name.isEmpty() || name.any { it.isWhitespace() }) return@forEach
            val rest = line.substring(sep + 1).trim()
            // 形如 `allow; time=...`、`deny; rejectTime=...`、`default`、`allow (running)`
            val word = rest.substringBefore(';').trim().substringBefore(' ').lowercase()
            val state = when (word) {
                "allow", "foreground" -> PermissionState.ALLOWED
                "ignore", "ignored" -> PermissionState.IGNORED
                "deny", "denied", "errored" -> PermissionState.DENIED
                "default" -> PermissionState.DEFAULT
                else -> return@forEach
            }
            // 同一个 op 可能出现两次（`Uid mode:` 一次、包级记录一次）：优先非「默认」的那条
            val old = map[name]
            if (old == null || old == PermissionState.DEFAULT) map[name] = state
        }
        return map
    }


    /** 四态换 `appops set` 的取值。 */
    private fun PermissionState.appOpValue(): String = when (this) {
        PermissionState.ALLOWED -> "allow"
        PermissionState.IGNORED -> "ignore"
        PermissionState.DENIED -> "deny"
        PermissionState.DEFAULT -> "default"
    }

    /** 四态换 `DevicePolicyManager` 的 grant state。 */
    private fun PermissionState.doState(): Int = when (this) {
        PermissionState.ALLOWED -> DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
        PermissionState.DENIED -> DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED
        // 忽略在运行时权限里没有对应值，按拒绝处理（不会走到，options 里已排除）
        PermissionState.IGNORED -> DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED
        PermissionState.DEFAULT -> DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT
    }

    /** 按 `protectionLevel` 判定授予机制。 */
    private fun kindOf(protectionLevel: Int, appOp: String?): PermissionKind {
        val base = protectionLevel and PROTECTION_MASK_BASE
        val development = protectionLevel and PROTECTION_FLAG_DEVELOPMENT != 0
        return when {
            base == PERMISSION_DANGEROUS -> PermissionKind.DANGEROUS
            // development：`pm grant` 能直接授予（WRITE_SECURE_SETTINGS 就是这一类）
            development -> PermissionKind.DEVELOPMENT
            // appop 支撑的特殊访问：真正的开关在 appops 表里，不在授权表里
            // （MANAGE_EXTERNAL_STORAGE、SYSTEM_ALERT_WINDOW、PACKAGE_USAGE_STATS…）
            appOp != null -> PermissionKind.APPOPS
            // base=0 的普通权限（INTERNET、QUERY_ALL_PACKAGES、RECEIVE_BOOT_COMPLETED…）：
            // 安装时系统直接放进 grantedPermissions，没有 setter，也没有「拒绝」这回事
            base == PERMISSION_NORMAL -> PermissionKind.NORMAL
            // 剩下的 signature / privileged：连 shell 都授不了，只能如实说明
            else -> PermissionKind.SYSTEM
        }
    }

    // ==========================================================================
    // ① 清理缓存
    // ==========================================================================

    /**
     * 只清缓存、不动用户数据（删 `cache` / `code_cache` 目录里的内容）。
     *
     * ## 为什么不再用 `pm clear --cache-only`
     *
     * 本机（vivo A13）实测：这条命令**无条件挂死** —— 普通应用、系统应用、先
     * `am force-stop` 再清，全部 40 秒以上无返回；而同一台机器上 `pm trim-caches`
     * **秒回 `rc=0`**，说明 installd 正常、也没有锁被占住。结论：服务端早就干完了，
     * 挂住的是一次性 `pm` 进程在等 `IPackageDataObserver` 回调。
     *
     * ## 现在的做法（强 → 弱）
     *
     *  1. **root 身份 / root-shell 身份**：直接删该应用当前用户的 `cache` 与
     *     `code_cache` 目录内容（CE 与 DE 两处）**以及外部缓存**，删完回读文件数
     *     判定，不解析命令文案。
     *  2. **ADB / Shizuku**：在常驻进程里调
     *     `IPackageManager.deleteApplicationCacheFilesAsUser`（AppManager 的
     *     `ClearCacheAction` 就是这条路，见 [ShellCacheCleaner]），4 秒有界等待；
     *     拿不到结果时退到「只清外部缓存」并如实说明少了哪部分。
     *  3. **仅设备所有者**：系统没有「只清缓存」接口，如实说明。
     *
     * 全程**不会**改用 `su` 代跑（那会让 ADB 身份变成 uid 0）。
     */
    suspend fun clearCache(context: Context, pkg: String): Outcome = withContext(Dispatchers.IO) {
        val channel = PrivilegeRouter.channel()
        AxeronRuntimeLog.i("ClearCache", "begin pkg=$pkg channel=$channel")

        // 【v1.5.1】按主页身份判定：ADB 身份必须走 uid 2000，绝不再偷偷改用 su
        // （否则用户把身份切到 ADB，清缓存仍会以 uid 0 执行）。
        val rootCapable = when (PrivilegeRouter.selectedIdentity()) {
            PrivilegeRouter.Identity.ADB -> false
            PrivilegeRouter.Identity.ROOT -> true
            PrivilegeRouter.Identity.ROOT_SHELL ->
                PrivilegeRouter.isServerRoot() || PrivilegeRouter.isRootGranted()
        }

        // 包名只允许系统合法字符：这条命令是拼给 shell 的，先挡住异常输入。
        if (!pkg.matches(Regex("[A-Za-z0-9_.]+"))) {
            return@withContext Outcome(false, "包名不合法：$pkg")
        }

        // 【v1.5.1 ·需求②】ADB / Shizuku 档不再直接放弃（旧版等于功能失效）：
        // 改走「常驻进程里调 binder」这条路（原理与源码依据见 ShellCacheCleaner
        // 的类注释），只有拿不到结果时才退到外部缓存，并如实说明清掉了哪部分。
        if (!rootCapable) {
            if (ShellCacheCleaner.isAvailable()) {
                val r = ShellCacheCleaner.clear(pkg, userIdOf(), CLEAR_CACHE_TIMEOUT_MS)
                AxeronRuntimeLog.i("ClearCache", "binder ok=${r.ok} detail=${r.detail}")
                if (r.ok) {
                    return@withContext Outcome(true, "已清理缓存（ADB）")
                }
                val ext = clearExternalCache(pkg)
                return@withContext Outcome(
                    false,
                    "内部缓存没清掉（${r.detail}）；" +
                            (
                                    if (ext) {
                                        "已清理外部缓存。彻底清理请改用 Root 模式。"
                                    } else {
                                        "外部缓存也没有可清的内容。彻底清理请改用 Root 模式。"
                                    }
                                    ),
                )
            }
            // 既没有 root、也没有可用的 Shizuku：只剩「外部缓存」这一条 shell 有权限的路。
            val ext = clearExternalCache(pkg)
            val reason = if (ext) {
                "已清理外部缓存；内部缓存需要 Root 或已授权的 Shizuku" +
                        "（仅设备所有者没有「只清缓存」的接口）"
            } else {
                "清理缓存需要 Root 或已授权的 Shizuku" +
                        "（仅设备所有者没有「只清缓存」的接口）"
            }
            AxeronRuntimeLog.i("ClearCache", "end ok=false channel=$channel reason=no-channel")
            return@withContext Outcome(false, reason)
        }

        // 取当前进程所属用户 ID（实现与注释见 userIdOf）。
        val userId = userIdOf()
        // 只删目录内容、保留目录本身：目录的属主与 SELinux 标签由系统创建，删掉重建容易踩坑。
        // 通配符在空目录下会原样保留，2>/dev/null 把这类噪声吞掉。
        // 成功判据：命令 exit=0，且剩余文件数为 0（或比清理前更少，兼容应用立刻重建缓存）。
        // 【v1.5.1 ·需求②】root 档连外部缓存一起清，与系统「应用信息 → 存储 →
        // 清除缓存」的口径一致（内部 cache/code_cache + 外部 cache）。
        val externalCache = "/storage/emulated/0/Android/data/$pkg/cache"
        val paths = "/data/user/$userId/$pkg/cache " +
                "/data/user/$userId/$pkg/code_cache " +
                "/data/user_de/$userId/$pkg/cache " +
                "/data/user_de/$userId/$pkg/code_cache " +
                externalCache
        val cmd = buildString {
            append("before=\$(find $paths -type f 2>/dev/null | wc -l); ")
            append("for b in /data/user /data/user_de; do ")
            append("for s in cache code_cache; do ")
            append("d=\"\$b/$userId/$pkg/\$s\"; ")
            append("if [ -d \"\$d\" ]; then rm -rf \"\$d\"/* \"\$d\"/.[!.]* \"\$d\"/..?* 2>/dev/null; fi; ")
            append("done; done; ")
            // 外部缓存按目录整体清（root 可写 /storage/emulated/0/Android/data）。
            append("d=\"$externalCache\"; ")
            append("if [ -d \"\$d\" ]; then rm -rf \"\$d\"/* \"\$d\"/.[!.]* \"\$d\"/..?* 2>/dev/null; fi; ")
            append("after=\$(find $paths -type f 2>/dev/null | wc -l); ")
            append("echo \"CACHE_BEFORE=\$before CACHE_AFTER=\$after\"")
        }
        // 只有 root / root-shell 身份会走到这里（ADB 已按 uid 2000 口径在前面返回）。
        // channel 为 ROOT 时 shell() 就是 su；server 自身是 root 时经 server 也等价 root。
        // 其余情况显式用 su 执行 —— 这两个身份的语义本来就允许 uid 0。
        val viaRootChannel = channel == PrivilegeRouter.Channel.ROOT ||
                (channel == PrivilegeRouter.Channel.SHELL && PrivilegeRouter.isServerRoot())
        val r = if (viaRootChannel) {
            shell(cmd, 15_000L)
        } else {
            PrivilegeRouter.execAsRoot(cmd, 15_000L)
        }
        val text = (r.out + "\n" + r.err).trim()
        val before = Regex("CACHE_BEFORE=(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull()
        val after = Regex("CACHE_AFTER=(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull()
        val ok = r.ok && after != null && (after == 0 || (before != null && after < before))
        AxeronRuntimeLog.i(
            "ClearCache",
            "end ok=$ok code=${r.code} before=${before ?: -1} after=${after ?: -1} out=${firstLine(text)}"
        )
        if (ok) {
            Outcome(true, "已清理缓存（${channelName(channel)}）")
        } else {
            Outcome(
                false,
                "清理缓存失败（${channelName(channel)}）：" +
                        firstLine(text).ifBlank { "系统无输出，exit=${r.code}" },
            )
        }
    }

    /**
     * 只清**外部缓存** `/storage/emulated/0/Android/data/<pkg>/cache`。
     *
     * 为什么单独留这一条：内部缓存（`/data/data/<pkg>/cache`）只有 root 或系统
     * 进程能动，shell(uid 2000) 连读都会 `Permission denied`；而外部缓存在
     * Android 11+ 仍然对 shell 可写，是 ADB 档唯一**确定能做到**的一部分。
     *
     * @return 是否真的删掉了内容（删除前统计到 > 0 个文件且命令成功）
     */
    private suspend fun clearExternalCache(pkg: String): Boolean {
        val dir = "/storage/emulated/0/Android/data/$pkg/cache"
        val cmd = "d=\"$dir\"; " +
                "n=\$(find \"\$d\" -type f 2>/dev/null | wc -l); " +
                "if [ -d \"\$d\" ]; then rm -rf \"\$d\"/* \"\$d\"/.[!.]* \"\$d\"/..?* 2>/dev/null; fi; " +
                "echo \"EXT_BEFORE=\$n\""
        val r = shell(cmd, 10_000L)
        val text = (r.out + "\n" + r.err).trim()
        val n = Regex("EXT_BEFORE=(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull()
        val ok = r.ok && n != null && n > 0
        AxeronRuntimeLog.i("ClearCache", "external pkg=$pkg files=${n ?: -1} ok=$ok")
        return ok
    }

    // ==========================================================================
    // ② 卸载（默认 / 系统应用）
    // ==========================================================================

    /**
     * 卸载一个应用。
     *
     * 顺序（每一步都以「包是否还在」判定成功）：
     *  0. 有 root / ADB 时先走**默认方案**：
     *     `pm uninstall --user <serial>` → `pm uninstall -k --user <serial>`；
     *     打开「卸载系统应用」开关时再补一条 `pm disable-user --user <serial>`
     *     （等效从该用户空间摘除，Scene 对系统应用的兜底）。
     *  1. 没有 shell 或上面全失败 → **设备所有者默认方案**：普通
     *     `PackageInstaller.uninstall`（系统应用会被系统拒绝，这是正常的）。
     *  2. 打开「卸载系统应用」开关时 → **设备所有者的系统应用方案**：
     *     带 `DELETE_SYSTEM_APP` flag 调 `PackageInstaller.uninstall(VersionedPackage, flags, …)`，
     *     系统会把系统应用标记为**仅对当前用户卸载**。软件包安装程序、系统更新这类
     *     核心组件只有这一条路（对照 InstallerX 设备所有者模式的
     *     `UninstallFlags.DELETE_SYSTEM_APP` + `currentUserId`）。
     */
    suspend fun uninstall(
        context: Context,
        pkg: String,
        systemMode: Boolean,
    ): Outcome = withContext(Dispatchers.IO) {
        val channel = PrivilegeRouter.channel()
        val tried = ArrayList<String>()
        val serial = userSerial(context)

        // 卸载前先快照应用名与「是否系统应用」：卸载之后就未必还读得到。
        val snap = snapshot(context, pkg)

        /**
         * 成功出口。
         *
         * @param kind 本次卸载**可恢复**时记录的类型；传 null 表示这次不是「可恢复的卸载」
         *             （例如按全用户真删除、或只是把应用禁用代替卸载）。
         */
        fun done(
            label: String,
            kind: RestoreKind? = null,
            modulePath: String? = null,
        ): Outcome {
            if (kind != null) recordUninstall(context, snap, kind, serial, modulePath)
            return Outcome(
                true,
                if (systemMode) "已从该用户空间移除（$label）" else "已卸载（$label）",
            )
        }

        // 【v1.5.1 修复 ·「用 root 卸载系统应用却只做了当前用户移除」】
        //
        // 旧实现无论身份都只发 `pm uninstall --user`，root 的额外能力完全没用上。
        // 现已按 GitHub 上成熟项目的实现核对过（AOSP `DeletePackageHelper`、
        // Scene/vtools、App Manager、De-Bloater、Magisk `module.rs`）：
        // `PackageManager` **没有**物理删除系统分区 APK 的接口（root 也一样），
        // 真正能让预装应用“整个消失”的做法是 **systemless 屏蔽模块**（需重启）。
        // 因此 root + 「卸载系统应用」开关走专门的彻底移除链路。
        //
        // 【v1.9.2 修复 · root-shell 身份进不了彻底移除链路】
        //
        // 旧判据是 `channel() == Channel.ROOT`，但 `PrivilegeRouter.channel()` 在
        // 「身份 = ROOT_SHELL 且 server 本身以 root 运行」时返回的是 **SHELL**（源码
        // PrivilegeRouter.kt 的 channel() 实现），于是 root-shell 用户即使勾了
        // 「卸载系统应用」也永远走通用链路，只做了 `pm uninstall --user`。
        // 现在改为判断「本次执行是否真的以 uid 0 落地」，与 clearCache() 同口径。
        val rootMode = when (PrivilegeRouter.selectedIdentity()) {
            PrivilegeRouter.Identity.ADB -> false
            PrivilegeRouter.Identity.ROOT -> true
            PrivilegeRouter.Identity.ROOT_SHELL ->
                PrivilegeRouter.isServerRoot() || PrivilegeRouter.isRootGranted()
        }
        if (rootMode && systemMode) {
            return@withContext rootPurgeSystemApp(context, pkg, serial, snap)
        }

        if (channel != PrivilegeRouter.Channel.NONE) {
            val name = channelName(channel)
            // 真正执行这条命令的身份：走 su / root server 记 Root，走 uid 2000 记 ADB。
            // 「恢复」页据此标注卸载方式，用户级恢复本身两条通道都用同一句
            // `pm install-existing`，所以记录类型不影响能否恢复。
            val viaRoot = channel == PrivilegeRouter.Channel.ROOT ||
                    (channel == PrivilegeRouter.Channel.SHELL && PrivilegeRouter.isServerRoot())
            val userKind = if (viaRoot) RestoreKind.ROOT_USER else RestoreKind.ADB_USER

            val r1 = shell("pm uninstall --user $serial $pkg", 120_000L)
            if (!installed(context, pkg)) return@withContext done(name, userKind)
            val t1 = (r1.out + "\n" + r1.err).trim()
            if (t1.isNotBlank()) tried += "卸载：${firstLine(t1)}"

            val r2 = shell("pm uninstall -k --user $serial $pkg", 120_000L)
            if (!installed(context, pkg)) return@withContext done("$name，保留数据", userKind)
            val t2 = (r2.out + "\n" + r2.err).trim()
            if (t2.isNotBlank()) tried += "保留数据卸载：${firstLine(t2)}"

            if (systemMode) {
                shell("pm disable-user --user $serial $pkg", 60_000L)
                // 真被移除了才算「可恢复的卸载」；只是被禁用则不写记录
                // （应用还在列表里，用软件管理的「恢复」开关取消禁用即可）。
                if (!installed(context, pkg)) {
                    return@withContext done("$name，已禁用代替卸载", userKind)
                }
                if (disabled(context, pkg)) {
                    return@withContext done("$name，已禁用代替卸载")
                }
                tried += "禁用：系统拒绝"
            }
        }

        if (DeviceOwnerExt.isSelfOwner(context)) {
            // ① 默认方案：普通卸载（对普通应用有效，对系统应用系统会拒绝）
            //    这一路是**全用户真删除**（PackageInstaller 不带 DELETE_SYSTEM_APP），
            //    系统里不会留下可恢复的包，所以不写恢复记录。
            val (ok, msg) = DeviceOwnerExt.uninstall(context, pkg)
            if (ok) return@withContext done("设备所有者")
            tried += "设备所有者：${msg.trim()}"

            // ② 「卸载系统应用」开关打开 → 仅对当前用户卸载（核心系统组件唯一可行的路）
            //    这一路只摘掉当前用户的安装记录，包本体还在系统里，
            //    因此可以 `pm install-existing` 装回 → 写恢复记录。
            if (systemMode) {
                val (ok2, msg2) = DeviceOwnerExt.uninstall(context, pkg, deleteSystemApp = true)
                if (ok2) {
                    return@withContext done("设备所有者，仅当前用户", RestoreKind.DO_USER)
                }
                tried += "设备所有者（仅当前用户）：${msg2.trim()}"
            }
        }

        if (!systemMode) {
            Outcome(
                false,
                "卸载失败。" +
                        (if (installed(context, pkg)) "目标仍存在；" else "") +
                        "若是系统应用，请打开「卸载系统应用」开关后重试。" +
                        tried.joinToString("；"),
            )
        } else {
            Outcome(false, "系统应用卸载失败。" + tried.joinToString("；"))
        }
    }

    /**
     * 【v1.5.1 · Root 档「彻底移除」】
     *
     * 依据（GitHub 已拉取源码核对）：
     *  - AOSP `PackageManagerShellCommand#runUninstall`：对系统应用带 `--user` 时，
     *    系统会**自动**补 `PackageManager.DELETE_SYSTEM_APP`；
     *  - AOSP `DeletePackageHelper#mayDeletePackageLocked`：系统应用若没有更新包，
     *    只有「带 DELETE_SYSTEM_APP 且不是 ALL_USERS」才放行 —— PackageManager
     *    层**不存在**物理删除系统分区 APK 的接口，root 也一样；
     *  - Scene(vtools) `ActivityFreezeApps#removeAndUninstall`：root 下同样是
     *    `pm uninstall --user <id> <pkg>`；
     *  - De-Bloater：真正让预装应用消失的做法是写 Magisk/KernelSU 模块，
     *    在模块目录放一个与 APK 同路径的**空文件**，开机由挂载层覆盖；
     *  - Magisk `native/src/core/module.rs`：`FsNode::Whiteout` / tmpfs 覆盖实现。
     *
     * 顺序：系统 APK 定位 → 当前用户移除 → 清残留 → 全用户禁用 →
     * systemless 屏蔽（需重启）→ 回读校验。
     */
    private suspend fun rootPurgeSystemApp(
        context: Context,
        pkg: String,
        serial: Long,
        snap: Snap,
    ): Outcome {
        if (!pkg.matches(Regex("[A-Za-z0-9_.]+"))) {
            return Outcome(false, "包名不合法：$pkg")
        }

        // 先取系统分区里的 APK 位置：卸载之后 PMS 就不再提供路径了。
        val systemApk = resolveSystemApkPath(pkg)

        // 标准语义：从当前用户移除（PackageManager 对系统应用只能做到这一层）。
        shell("pm uninstall --user $serial $pkg", 120_000L)
        if (installed(context, pkg)) {
            shell("pm uninstall -k --user $serial $pkg", 120_000L)
        }
        if (installed(context, pkg)) {
            return Outcome(false, "彻底卸载失败：系统仍报告该包已安装")
        }

        // 清残留：CE / DE 数据、外部数据与 obb、profile。
        shell(
            "rm -rf /data/data/$pkg /data/user/$serial/$pkg /data/user_de/$serial/$pkg " +
                    "/data/media/0/Android/data/$pkg /data/media/0/Android/obb/$pkg " +
                    "/data/misc/profiles/cur/$serial/$pkg /data/misc/profiles/ref/$pkg " +
                    "2>/dev/null; echo DONE",
            60_000L,
        )

        // 全用户禁用兜底：部分 ROM 上 --user 卸载后，预装版本仍会对其它用户可见。
        shell("pm disable --user all $pkg 2>/dev/null; true", 30_000L)

        // systemless 屏蔽：让预装 APK 在开机后从挂载层消失的唯一可行手段。
        val moduleEnv = hasModuleEnv()
        val blocked = if (moduleEnv) systemApk?.let { systemlessBlock(it) } else null

        // 写恢复记录：
        //  - 挂进了屏蔽模块 → 记「系统挂载」型（恢复 = 删模块条目 + 重启）；
        //  - 没挂（无模块环境 / 分区不能映射 / 找不到系统 APK）→ 实际只做了
        //    「当前用户移除 + 全用户禁用」，记用户级（恢复 = install-existing + enable）。
        if (blocked != null) {
            val rel = blocked.removePrefix("/data/adb/modules/$DEBLOAT_MODULE_ID")
            recordUninstall(context, snap, RestoreKind.ROOT_MOUNT, serial, rel)
        } else {
            recordUninstall(context, snap, RestoreKind.ROOT_USER, serial)
        }

        return Outcome(
            true,
            buildString {
                append("已彻底移除（Root）")
                when {
                    blocked != null ->
                        append("：已写入 systemless 屏蔽模块，重启后生效（依赖设备已启用 Magisk/KernelSU 模块挂载；撤销：删除 /data/adb/modules/$DEBLOAT_MODULE_ID 后重启，或到「恢复已卸载应用」页一键恢复）")
                    systemApk != null && !moduleEnv ->
                        append("：预装 APK 位于只读分区（$systemApk），设备未检测到 Magisk/KernelSU 模块环境，未写 systemless 屏蔽；已从所有用户移除并禁用")
                    systemApk != null ->
                        append("：预装 APK（$systemApk）所在分区无法映射到 systemless 挂载点（如 /odm、厂商私有分区），已从所有用户移除并禁用")
                    else ->
                        append("：已从所有用户移除并清除数据")
                }
            },
        )
    }

    /** 是否存在 Magisk / KernelSU / APatch 的模块目录（systemless 屏蔽的前提）。 */
    private suspend fun hasModuleEnv(): Boolean {
        val r = shell(
            "for d in /data/adb/magisk /data/adb/ksu /data/adb/ap /data/adb/modules; do " +
                    "[ -e \"\$d\" ] && echo HIT; done",
            15_000L,
        )
        return r.out.contains("HIT")
    }

    /** 读取**系统分区**里的 APK 绝对路径（跳过 `/data/app` 的更新包与 `/apex`）。 */
    private suspend fun resolveSystemApkPath(pkg: String): String? {
        val dump = shell("dumpsys package $pkg 2>/dev/null", 30_000L).out

        fun pick(prefix: String): String? = dump.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith(prefix) }
            ?.removePrefix(prefix)
            ?.substringBefore(' ')
            // resourcePath 可能是多个 split APK 的 ':' 分隔列表，只取主 APK。
            ?.substringBefore(':')
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.contains("/data/") && !it.contains("/apex/") }

        val candidate = pick("resourcePath=") ?: pick("codePath=") ?: return null
        if (candidate.endsWith(".apk")) return candidate
        val listed = shell("ls $candidate/*.apk 2>/dev/null | head -n1", 15_000L).out
        return listed.lineSequence().firstOrNull()?.trim()?.takeIf { it.endsWith(".apk") }
    }

    /**
     * 写一个 Magisk / KernelSU 通用模块，在模块目录里放一个**与 APK 同路径的空文件**。
     *
     * 开机时 magic mount / overlayfs 会把该 APK 覆盖成空文件 → PMS 扫描不到 →
     * 应用从整个系统消失（等效「直接卸载」，删除模块即可恢复）。
     * 参考：sunilpaulmathew/De-Bloater 的 `PackageTasks#setToDelete`。
     *
     * @return 写入的模块内路径；分区无法映射到 `/system`（如 `/odm`、`/oem`、
     *         厂商私有分区）或没有模块环境时返回 null。
     */
    private suspend fun systemlessBlock(systemApk: String): String? {
        // 只处理能被 Magisk 的 `system/` 覆盖到的分区。
        // 注意：这里给出的是「模块内相对路径」（必须以 /system 开头），
        // 因为模块目录是 $MODPATH/system/...，Magisk 只把 system 子目录挂到 /system。
        val modulePath = when {
            systemApk.startsWith("/system/") -> systemApk
            systemApk.startsWith("/product/") ->
                "/system/product/" + systemApk.removePrefix("/product/")
            systemApk.startsWith("/system_ext/") ->
                "/system/system_ext/" + systemApk.removePrefix("/system_ext/")
            systemApk.startsWith("/vendor/") ->
                "/system/vendor/" + systemApk.removePrefix("/vendor/")
            else -> return null
        }

        val root = "/data/adb/modules/$DEBLOAT_MODULE_ID"
        val target = "$root$modulePath"
        val parent = target.substringBeforeLast('/')
        val cmd = buildString {
            append("mkdir -p \"$parent\" 2>/dev/null; ")
            append(": > \"$target\" 2>/dev/null; ")
            // 【v1.9.2】清掉模块目录里的 disable / remove 标记。
            // 这两个空文件的含义是「本模块不加载」/「本模块待删除」（Magisk 的
            // module.rs 与 KernelSU 同契约）：一旦存在，写进去的屏蔽条目开机不会被挂载，
            // 用户看到的现象就是「卸载了但重启后应用还在」。这里写入时一并清掉。
            append("rm -f \"$root/disable\" \"$root/remove\" 2>/dev/null; ")
            append("echo 'id=$DEBLOAT_MODULE_ID' > \"$root/module.prop\" 2>/dev/null; ")
            append("echo 'name=Axter systemless remove' >> \"$root/module.prop\" 2>/dev/null; ")
            append("echo 'version=v1.5.1' >> \"$root/module.prop\" 2>/dev/null; ")
            append("echo 'versionCode=1' >> \"$root/module.prop\" 2>/dev/null; ")
            append("echo 'author=Axter' >> \"$root/module.prop\" 2>/dev/null; ")
            append("echo 'description=Systemless removal created by Axter' >> \"$root/module.prop\" 2>/dev/null; ")
            append("if [ -f \"$target\" ] && [ -f \"$root/module.prop\" ]; then echo DONE; fi")
        }
        val r = shell(cmd, 60_000L)
        return if (r.out.contains("DONE")) target else null
    }

    // ==========================================================================
    // ③ 权限管理
    // ==========================================================================

    /**
     * 读某个应用**申请的全部权限**，并为每一项算出：
     * 授予机制分类（[PermissionKind]）、当前四态（[PermissionState]）、对应 appops 名、
     * 以及可读中文名（[PermissionLabels]）。
     *
     * 状态的真值不在同一个地方，按分类分开读：
     *  - 危险权限：DO 的 `getPermissionGrantState` 三态优先，其次 `checkPermission`
     *  - appop 类：`AppOpsManager` 的 mode（MODE_ALLOWED / IGNORED / ERRORED / DEFAULT）
     *    （`checkPermission` 对这一类没有意义）
     *  - 开发权限 / 系统签名权限：只能看 `checkPermission`，为真即「允许」，
     *    否则记作「默认」（它们没有用户层的拒绝记忆）
     */
    suspend fun listPermissions(context: Context, pkg: String): List<PermissionItem> =
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val info = runCatching {
                pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS)
            }.getOrNull() ?: return@withContext emptyList()

            // 只留系统权限：第三方自定义权限（例如 Shizuku 的
            // `moe.shizuku.manager.permission.API_V23`）不在系统授权表里，
            // 任何身份都写不了，按口径不显示在这里。
            val requested = info?.requestedPermissions.orEmpty()
                .filter { it.startsWith("android.permission.") }
            val owner = DeviceOwnerExt.isSelfOwner(context)
            val uid = appOpUid(context, pkg)
            // 「底层权限」（[DoPermissionCatalog]）单独一区、由设备所有者管理三态，
            // 所以软件权限区把它们剔掉，避免同一项在两处重复。
            val softRequested = requested.filterNot { DoPermissionCatalog.contains(it) }
            // ── 软件权限：应用自己申请的权限（App Ops 方式管理）──
            val declared = softRequested.mapNotNull { name ->
                runCatching {
                    val permissionInfo = pm.getPermissionInfo(name, 0)
                    // 无条件尝试换取 appops 名：有值时说明这项的开关在 appops 表里。
                    // （危险权限同样能换到 op，但下面 `kindOf` 里 base=dangerous 先命中，
                    //   不会被误判成 APPOPS。）
                    val appOp = appOpOf(name)
                    val kind = kindOf(permissionInfo.protectionLevel, appOp)

                    val bySystem =
                        pm.checkPermission(name, pkg) == PackageManager.PERMISSION_GRANTED
                    val ownerState = if (owner && kind == PermissionKind.DANGEROUS) {
                        DeviceOwnerExt.permissionState(context, pkg, name)
                    } else {
                        DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT
                    }

                    val state = when (kind) {
                        PermissionKind.APPOPS ->
                            appOp?.let { appOpState(context, pkg, it) } ?: PermissionState.DEFAULT

                        PermissionKind.DANGEROUS -> when {
                            ownerState == DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED ->
                                PermissionState.ALLOWED

                            ownerState == DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED ->
                                PermissionState.DENIED

                            bySystem -> PermissionState.ALLOWED
                            else -> PermissionState.DEFAULT
                        }

                        PermissionKind.DEVELOPMENT,
                        PermissionKind.NORMAL,
                        PermissionKind.SYSTEM,
                        -> if (bySystem) PermissionState.ALLOWED else PermissionState.DEFAULT
                    }

                    val raw = runCatching { permissionInfo.loadLabel(pm).toString() }
                        .getOrDefault("")
                    PermissionItem(
                        name = name,
                        label = PermissionLabels.of(name, raw),
                        state = state,
                        kind = kind,
                        appOp = appOp,
                    )
                }.getOrNull()
            }

            // ── 软件权限②：appops 表里**真实有记录**的 op（App Ops 方式管理）──
            // 判据与 App Ops 9.0.7 一致：`getOpsForPackage`（这里是同一份数据的
            // `appops get --uid` 形态）返回的记录项才算数。
            // 没有任何记录的 op 一律不显示 —— 否则就会出现「软件压根没申请，
            // 却列出一大堆、还默认显示为允许」的假象。
            // 与已申请权限同义的 op（相机的 android:camera 等）由 `covered` 去重，
            // 因为它们已经在「底层权限」里由设备所有者管理。
            val covered = requested.mapNotNull { appOpOf(it) }.toHashSet()
            val ops = ArrayList<PermissionItem>()
            val recorded = if (hasShellChannel()) recordedOps(pkg) else null
            if (recorded != null) {
                recorded.forEach { (rawName, state) ->
                    val def = AppOpsCatalog.of(rawName)
                    val opStr = def?.opStr ?: ("android:" + rawName.lowercase())
                    if (opStr in covered) return@forEach
                    ops += PermissionItem(
                        name = opStr,
                        label = def?.label ?: AppOpsCatalog.labelOf(opStr),
                        state = state,
                        kind = PermissionKind.APPOPS,
                        appOp = opStr,
                        group = def?.group ?: AppOpsCatalog.G_OTHER,
                    )
                }
            } else {
                // 没有 shell 通道：只能逐项读，且只保留「有设定」的项
                // （MODE_DEFAULT 等同于没记录，不显示）
                AppOpsCatalog.ALL.forEach { def ->
                    if (def.opStr in covered) return@forEach
                    val mode = appOpMode(context, pkg, uid, def.opStr) ?: return@forEach
                    if (mode == AppOpsManager.MODE_DEFAULT) return@forEach
                    ops += PermissionItem(
                        name = def.opStr,
                        label = def.label,
                        state = modeToState(mode),
                        kind = PermissionKind.APPOPS,
                        appOp = def.opStr,
                        group = def.group,
                    )
                }
            }
            ops.sortWith(
                compareBy({ AppOpsCatalog.orderOf(it.group) }, { it.label }),
            )
            // ── 底层权限：完全照 OwnDroid 的 33 项，由设备所有者管理三态 ──
            // 与「应用申请了哪些权限」无关：系统里每个应用都有这些权限的状态，
            // 所以每个软件都会列出这一整份清单（这才是「安装就有的底层权限」）。
            val bottom = DoPermissionCatalog.ALL.map { def ->
                PermissionItem(
                    name = def.name,
                    label = def.label,
                    state = doStateToPermission(
                        if (owner) DeviceOwnerExt.permissionState(context, pkg, def.name)
                        else DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT,
                    ),
                    kind = PermissionKind.DANGEROUS,
                    appOp = appOpOf(def.name),
                    doManaged = true,
                )
            }
            // 顺序：软件权限（能改 → 锁死折叠区 → appops 记录）→ 底层权限（DO 三态）
            val (editableDeclared, lockedDeclared) = declared.partition {
                it.kind != PermissionKind.NORMAL && it.kind != PermissionKind.SYSTEM
            }
            editableDeclared.sortedWith(
                compareBy<PermissionItem> { it.kind != PermissionKind.DANGEROUS }
                    .thenByDescending { it.granted }
                    .thenBy { it.label },
            ) + lockedDeclared.sortedBy { it.label } + ops + bottom
        }

    /**
     * 把一项权限设成 [target]，按它的**授予机制**选通道：
     *
     * - [PermissionKind.APPOPS]：`appops set --uid <pkg> <op> allow|ignore|deny|default`。
     *   这类权限的开关在 appops 表里（`MANAGE_EXTERNAL_STORAGE`、`SYSTEM_ALERT_WINDOW`…），
     *   `pm grant` 与 DO 都改不动它；只有 `MANAGE_APP_OPS_MODES`（shell 持有）能写。
     *   **「忽略」是这一类的专属状态**：授权记录仍在，但调用方拿到空数据 / 操作被静默跳过，
     *   与 App Ops 的「忽略」完全一致。
     * - [PermissionKind.DANGEROUS]：设备所有者在场时以 DO 的 `setPermissionGrantState` 为准
     *   （能写 GRANTED / DENIED / DEFAULT 三态，且它一旦设定，shell 侧也覆盖不了）；
     *   没有 DO 时退到 `pm grant|revoke`。
     * - [PermissionKind.DEVELOPMENT]：只有 `pm grant|revoke` 一条路（`WRITE_SECURE_SETTINGS`
     *   这类）。DO 的 `setPermissionGrantState` 对非运行时权限无效，不浪费一次调用。
     * - [PermissionKind.SYSTEM]：如实拒绝，并说明为什么任何身份都改不了。
     *
     * 每一步都**回读真实状态**校验，而不是看命令是否 exit 0。
     */
    suspend fun setPermission(
        context: Context,
        pkg: String,
        permission: String,
        target: PermissionState,
        kind: PermissionKind,
        appOp: String? = null,
        doManaged: Boolean = false,
    ): Outcome = withContext(Dispatchers.IO) {
        val channel = PrivilegeRouter.channel()
        val readable = PermissionLabels.of(permission, "")

        fun nowGranted(): Boolean =
            context.packageManager.checkPermission(permission, pkg) == PackageManager.PERMISSION_GRANTED

        fun ownerState(): Int = DeviceOwnerExt.permissionState(context, pkg, permission)

        /** 回读校验：目标状态是否真的落地。 */
        fun matches(): Boolean = when (target) {
            PermissionState.ALLOWED ->
                nowGranted() || ownerState() == DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED

            PermissionState.DENIED ->
                !nowGranted() || ownerState() == DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED

            PermissionState.DEFAULT ->
                ownerState() == DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT

            PermissionState.IGNORED -> false
        }

        // ── 普通权限：安装时自动授予，没有可写入口 ──────────────────────────────
        if (kind == PermissionKind.NORMAL) {
            return@withContext Outcome(
                false,
                "「$readable」是普通权限，安装时由系统自动授予，" +
                        "不在授权表里，任何身份都改不了（它本来就一直是允许的）",
            )
        }

        // ── 系统签名 / 特权权限：没有通道，直接说清楚 ─────────────────────────
        if (kind == PermissionKind.SYSTEM) {
            return@withContext Outcome(
                false,
                "「$readable」是系统签名/特权权限，" +
                        "它的判定依据是签名与 system 分区位置，不查授权表 —— " +
                        "Root、ADB、设备所有者都没有可写入口",
            )
        }

        // ── 底层权限：设备所有者唯一通道（与 OwnDroid 的 setPermissionGrantState 一致）──
        if (doManaged) {
            if (!DeviceOwnerExt.isSelfOwner(context)) {
                return@withContext Outcome(
                    false,
                    "「$readable」是底层权限，只有设备所有者能改；当前没有设备所有者",
                )
            }
            val (ok, msg) = DeviceOwnerExt.setPermissionState(
                context, pkg, permission, target.doState(),
            )
            val now = doStateToPermission(
                DeviceOwnerExt.permissionState(context, pkg, permission),
            )
            return@withContext if (ok && now == target) {
                Outcome(true, "已设为「${target.label}」（设备所有者）")
            } else {
                Outcome(
                    false,
                    "设备所有者没能改这项权限" +
                            if (msg.isBlank() || ok) "：系统状态仍是「${now.label}」"
                            else "：$msg",
                )
            }
        }
        // ── appop 类特殊访问：只有 shell 能写 appops ─────────────────────────
        if (kind == PermissionKind.APPOPS) {
            if (channel == PrivilegeRouter.Channel.NONE) {
                return@withContext Outcome(
                    false,
                    "「$readable」属于 appops 特殊访问，需要 Root 或 ADB；" +
                            "设备所有者没有 MANAGE_APP_OPS_MODES，改不了 appops 表",
                )
            }
            val op = appOp
                ?: return@withContext Outcome(false, "没取到「$readable」对应的 appops 名称")
            val name = channelName(channel)
            val r = shell("appops set --uid $pkg $op ${target.appOpValue()}", 45_000L)
            val actual = appOpState(context, pkg, op)
            if (actual == target) {
                return@withContext Outcome(true, "已设为「${target.label}」（$name · appops）")
            }
            val failText = firstLine((r.out + "\n" + r.err).trim())
            return@withContext Outcome(
                false,
                "appops 变更失败（$name）：现在读到的是「${actual.label}」；" +
                        failText.ifBlank { "系统拒绝写 appops（$op）" },
            )
        }

        // ── 开发权限：只有 shell 的 pm grant 能授予 ──────────────────────────
        if (kind == PermissionKind.DEVELOPMENT) {
            if (channel == PrivilegeRouter.Channel.NONE) {
                return@withContext Outcome(
                    false,
                    "「$readable」是 development 权限（只有 ADB/root 的 pm grant 能授予），" +
                            "设备所有者的 setPermissionGrantState 对它无效",
                )
            }
            val name = channelName(channel)
            val wantGrant = target == PermissionState.ALLOWED
            val r = shell(
                "pm ${if (wantGrant) "grant" else "revoke"} $pkg $permission",
                45_000L,
            )
            if (nowGranted() == wantGrant) {
                return@withContext Outcome(
                    true,
                    if (wantGrant) "已授予（$name）" else "已撤销（$name）",
                )
            }
            val failText = firstLine((r.out + "\n" + r.err).trim())
            return@withContext Outcome(
                false,
                "权限变更失败（$name）：" + failText.ifBlank { "系统拒绝该权限变更" },
            )
        }

        // ── 运行时权限：DO 在场时以 DO 为准（它能写三态），失败再用 App Ops / shell ──
        // 这一条是「点了没反应」的根治点：DO 一旦拒绝（部分 ROM 对第三方包的限制、
        // 或 admin 组件与真实 owner 不一致），立刻改用同义的 appops，而不是直接返回失败。
        var doError: String? = null
        if (DeviceOwnerExt.isSelfOwner(context)) {
            val (ok, msg) = DeviceOwnerExt.setPermissionState(
                context, pkg, permission, target.doState(),
            )
            if (ok) {
                if (matches() || target == PermissionState.DEFAULT) {
                    return@withContext Outcome(
                        true,
                        "已设为「${target.label}」（设备所有者）",
                    )
                }
                doError = "设备所有者已受理，但系统状态未变化（现在读到的是「" +
                        "${stateLabel(nowGranted(), ownerState())}」）"
            } else {
                doError = "设备所有者通道失败：$msg"
            }
        }

        // ── App Ops 兜底：危险权限同样有对应 op（android:camera 等）──
        val sameOp = appOp
        if (channel != PrivilegeRouter.Channel.NONE && sameOp != null) {
            val name = channelName(channel)
            shell("appops set --uid $pkg $sameOp ${target.appOpValue()}", 45_000L)
            val actual = appOpState(context, pkg, sameOp)
            if (actual == target || (target == PermissionState.DEFAULT && actual == PermissionState.DEFAULT)) {
                return@withContext Outcome(
                    true,
                    "已设为「${target.label}」（$name · App Ops）",
                )
            }
        }

        if (channel != PrivilegeRouter.Channel.NONE) {
            val name = channelName(channel)
            // DEFAULT 在 shell 侧没有独立命令：撤销人为设定即回到「默认」
            val wantGrant = target == PermissionState.ALLOWED
            val r = shell(
                "pm ${if (wantGrant) "grant" else "revoke"} $pkg $permission",
                45_000L,
            )
            if (wantGrant == nowGranted()) {
                return@withContext Outcome(
                    true,
                    "已设为「${target.label}」（$name）",
                )
            }
            val failText = firstLine((r.out + "\n" + r.err).trim())
            return@withContext Outcome(
                false,
                "权限变更失败（$name）：" + failText.ifBlank { "系统拒绝该权限变更" },
            )
        }

        Outcome(false, doError ?: "没有可用的权限通道：需要 Root / ADB，或设备所有者")
    }

    /** 运行时权限的现状，用四态的说法描述（回读失败时给用户看）。 */
    private fun stateLabel(bySystem: Boolean, ownerState: Int): String = when {
        ownerState == DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED -> "拒绝"
        ownerState == DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED -> "允许"
        bySystem -> "允许"
        else -> "默认"
    }

    /** 目标是不是系统应用（决定详情页是否提示「可能要开系统应用开关」）。 */
    fun isSystemApp(context: Context, pkg: String): Boolean = runCatching {
        val info = context.packageManager.getApplicationInfo(pkg, 0)
        (info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
    }.getOrDefault(false)

    /** 当前是否具备任何一种可改权限的身份。 */
    fun canControlPermissions(context: Context): Boolean =
        PrivilegeRouter.channel() != PrivilegeRouter.Channel.NONE ||
                DeviceOwnerExt.isSelfOwner(context)

    private const val PERMISSION_NORMAL = 0
    private const val PERMISSION_DANGEROUS = 1
    private const val PROTECTION_MASK_BASE = 0xf

    /** `protectionLevel` 的 flag 位（`PackageManager.PROTECTION_FLAG_*`，公开 SDK 里未导出）。 */
    private const val PROTECTION_FLAG_DEVELOPMENT = 0x20
}