package frb.axeron.manager.util

import android.content.Context
import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 【v2.0.0 · Root 接入】统一的 Root 管理器识别 / 状态检测 / 权限申请层。
 *
 * ## 为什么要单独一层
 *
 * 旧实现只有 [RootLauncher.isRootAvailable]，判据是 `su -c id` 能否跑通 ——
 * 它同时承担了「检测」与「申请」两件事：只要调用就必然触发管理器的授权弹窗，
 * 于是「设备根本没有 root」与「有 root 但用户拒绝授权」两种完全不同的情况
 * 在 UI 上无法区分，激活页的「通过 Root 激活」按钮只能一律报失败。
 *
 * 本类把两者拆开：
 *  - [probe]   **无副作用**检测：只查管理器包名 / su 二进制 / 数据目录，不会弹窗；
 *  - [request] **有副作用**申请：真正执行 `su -c id`，由管理器弹窗，用户同意才返回 GRANTED。
 *
 * ## 三方案的识别依据（对照各自源码）
 *
 * | 方案 | 管理器包名 | 数据目录 | `su -v` 版本串 |
 * |---|---|---|---|
 * | Magisk | `com.topjohnwu.magisk` | `/data/adb/magisk` | 形如 `27.0:MAGISK:R` |
 * | KernelSU | `me.weishu.kernelsu` | `/data/adb/ksu` | 形如 `KernelSU:0.9.5` |
 * | APatch | `me.bmax.apatch` | `/data/adb/ap` | 形如 `APATCH:0.10.7` |
 *
 * Magisk 有「隐藏应用」功能（随机包名），KernelSU/APatch 也可改包名，
 * 因此包名只作为**辅助**判据，主判据是 `su -v` 输出里的关键字。
 *
 * ## 约束
 *
 * - 全部方法都要在 IO 线程调用（内部有落盘与进程等待），不要在组合期同步调用；
 * - 任何一步失败都只降级、不抛异常，保证激活页不会因 Root 探测而崩溃。
 */
object RootManager {

    private const val TAG = "RootManager"

    /** 一次 `su` 探测的最长等待时间，避免管理器弹窗卡住不返回时界面一直转圈。 */
    private const val TIMEOUT_SEC = 15L

    /**
     * 【v1.5.0 修复 ·「选了 root 却走 DO」】root 授权结论的**跨进程**记录。
     *
     * 旧实现只有 [grantedCache]（进程内存）：进程被系统回收后，
     * `PrivilegeRouter.isRootGranted()` 的三条判据会同时变假 →
     * 主页把用户上次选的 root / root-shell 身份回落成 ADB →
     * 软件管理日志出现 `privilege(root=false,...)`，挂起/卸载退回设备所有者通道。
     *
     * 这里用**独立的小 prefs** 保存「上次 su 已成功授权」，不改
     * [frb.axeron.api.core.AxeronSettings] 的既有键 —— 尤其是 `lastLaunchMode`，
     * 它还承担开机自启的分支选择，不能被 root 授权污染。
     */
    private const val PREF_NAME = "axter_root_state"
    private const val KEY_GRANTED = "granted"

    /**
     * 【Root 接入 · 通道判定支持】本次进程内是否**已确认**拿到 root。
     *
     * 为什么需要缓存：判断「该不该走 root 通道」的调用点很多（软件管理挂起、shell 构建等），
     * 每次都执行 `su -c id` 会不断唤醒管理器、拖慢界面；而 `probe()` 只查文件与包名，
     * 拿不到「已授权」这个结论。所以由真正执行过 `su` 的地方（[request] / 激活流程）
     * 把结论记在这里，其余地方只读缓存 —— **零副作用**。
     */
    @Volatile
    private var grantedCache: Boolean = false

    /**
     * 只读查询：本次进程内是否已确认获得 root（不会执行 `su`）。
     */
    fun isGrantedCached(): Boolean = grantedCache

    /**
     * 只读查询：**跨进程**记录里是否确认过 root。
     *
     * 只读 prefs，零副作用（不会执行 `su`、不会弹授权窗）。
     * 与 [isGrantedCached] 的区别：前者进程重启即失效，本方法用于「用户上次
     * 已经授权过 root」的冷启动场景，避免主页把 root 选择静默改回 ADB。
     */
    fun isGrantedRemembered(): Boolean = runCatching {
        AxAppContextHolder.context
            ?.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            ?.getBoolean(KEY_GRANTED, false) == true
    }.getOrDefault(false)

    /** 写入跨进程记录（只在真正执行过 `su` 并得到结论时调用）。 */
    private fun rememberGranted(granted: Boolean) {
        runCatching {
            AxAppContextHolder.context
                ?.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                ?.edit()
                ?.putBoolean(KEY_GRANTED, granted)
                ?.apply()
        }
    }

    /** 由执行过 `su` 的调用方写入结论（激活成功 / 申请成功时置 true）。 */
    fun markGranted(granted: Boolean = true) {
        grantedCache = granted
        rememberGranted(granted)
    }

    /** Root 实现方案。 */
    enum class Kind(val displayName: String, val packageName: String?, val dataDir: String?) {
        NONE("未检测到", null, null),
        MAGISK("Magisk", "com.topjohnwu.magisk", "/data/adb/magisk"),
        KERNELSU("KernelSU", "me.weishu.kernelsu", "/data/adb/ksu"),
        APATCH("APatch", "me.bmax.apatch", "/data/adb/ap"),
        OTHER("未知管理器", null, null),
    }

    /**
     * Root 的**工作模式**（与 [Kind] 正交：Kind 是「哪家管理器」，模式是「它怎么起作用」）。
     *
     * | 方案 | 模式 | 依据 |
     * |---|---|---|
     * | Magisk | [MAGIC_MOUNT] | Magisk 的模块挂载机制就是 magic mount（bind/overlay 到 /system） |
     * | APatch | [KERNEL_PATCH] | APatch 基于 KernelPatch 打内核补丁 |
     * | KernelSU | [LKM] / [GKI] | LKM=以可加载内核模块挂载（`/sys/module/kernelsu`）；GKI=内核镜像内置 |
     * | 漏洞临时 root | [TEMPORARY] | 没有管理器数据目录，su 落在 /data/local/tmp 等临时位置 |
     */
    enum class WorkMode(val tag: String) {
        /** 无法判断（未授权 / 未检测）。 */
        NONE(""),

        /** Magisk 传统 boot 修补 + magic mount。 */
        MAGIC_MOUNT("Magic Mount"),

        /** APatch 内核二进制修改（KernelPatch）。 */
        KERNEL_PATCH("KernelPatch"),

        /** KernelSU 以可加载内核模块运行。 */
        LKM("LKM"),

        /** KernelSU 内核镜像内置（GKI）。 */
        GKI("GKI"),

        /** 漏洞利用得到的临时 root（重启即失效）。 */
        TEMPORARY("TEMP"),
    }

    /** Root 权限状态。 */
    enum class State {
        /** 尚未检测过。 */
        UNKNOWN,

        /** 设备上找不到任何 root 痕迹（没有 su 二进制、也没有管理器）。 */
        NO_ROOT,

        /** 设备有 root，但本应用还没有被授权（或用户拒绝过）。 */
        NOT_GRANTED,

        /** 已拿到 root（`su -c id` 返回 uid=0）。 */
        GRANTED,
    }

    /**
     * 一次检测的完整结果。
     *
     * @param state   权限状态
     * @param kind    root 实现方案
     * @param version 管理器版本（拿不到就是空串）
     * @param detail  失败原因 / 原始输出片段，仅用于日志与排错
     */
    data class Status(
        val state: State = State.UNKNOWN,
        val kind: Kind = Kind.NONE,
        val version: String = "",
        val detail: String = "",
        val mode: WorkMode = WorkMode.NONE,
    ) {
        val isGranted: Boolean get() = state == State.GRANTED
        val hasRoot: Boolean get() = state == State.GRANTED || state == State.NOT_GRANTED
    }

    /**
     * 最近一次检测结果的缓存（**零副作用**，不执行 `su`）。
     *
     * 供主页身份选择条在组合期读取「root(Magic Mount)」这类展示文案：
     * 组合期不能跑进程，只能读缓存；缓存由 [probe] / [request] 刷新。
     */
    @Volatile
    private var lastStatus: Status = Status()

    fun cachedStatus(): Status = lastStatus

    /**
     * **无副作用**检测：不执行 `su`，因此不会触发管理器弹窗。
     *
     * 判定顺序：
     *  1. 已安装的管理器包名（PackageManager，无需权限）；
     *  2. `su` 二进制的常见落点（`/system/bin`、`/system/xbin`、`/sbin`、`/debug_ramdisk`、
     *     `/data/adb/ksu/bin`、`/data/adb/ap/bin`）—— KernelSU / APatch 的 su 不在系统分区；
     *  3. 管理器数据目录（部分设备当前 uid 读不到，读不到不算失败）。
     *
     * 只要任一命中就认为「设备有 root 能力」，状态给 [State.NOT_GRANTED]；
     * 一个都没命中才给 [State.NO_ROOT]。
     */
    fun probe(context: Context?): Status {
        val installedKind = detectKindByPackage(context)
        val suPath = findSuBinary()
        val dataKind = detectKindByDataDir()

        val kind = installedKind
            .takeIf { it != Kind.NONE }
            ?: dataKind.takeIf { it != Kind.NONE }
            ?: if (suPath != null) Kind.OTHER else Kind.NONE

        return if (suPath == null && kind == Kind.NONE) {
            Status(State.NO_ROOT, Kind.NONE, "", "未找到 su 可执行文件，也未安装任何 root 管理器")
                .also { lastStatus = it }
        } else {
            Status(
                state = State.NOT_GRANTED,
                kind = kind,
                version = "",
                detail = buildString {
                    if (suPath != null) append("su=").append(suPath).append(' ')
                    if (installedKind != Kind.NONE) append("pkg=").append(installedKind.packageName)
                }.trim(),
                mode = detectWorkMode(kind, "", suPath),
            ).also { lastStatus = it }
        }
    }

    /**
     * **有副作用**申请：执行 `su -c id`，由 root 管理器决定是否弹窗。
     *
     * - 成功（输出含 `uid=0`）→ [State.GRANTED]，并顺带取版本与方案；
     * - 进程能起来但退出码非 0 / 输出不含 uid=0 → [State.NOT_GRANTED]（用户拒绝或被策略拦截）；
     * - 进程根本起不来（IOException）→ [State.NO_ROOT]。
     *
     * 注意：多数管理器对「已授权」的应用会直接放行、不再弹窗，
     * 因此本方法可以安全地作为「刷新状态」使用。
     */
    fun request(): Status {
        val exec = execSu("id")
            ?: return Status(State.NO_ROOT, Kind.NONE, "", "无法启动 su 进程（设备可能没有 root）")
                .also {
                    markGranted(false)
                    lastStatus = it
                }

        val ok = exec.exitCode == 0 && exec.output.contains("uid=0")
        if (!ok) {
            // su 可执行但没授权：可能是用户点了拒绝，也可能是超时。
            markGranted(false)
            val kind = detectKindByPackage(AxAppContextHolder.context)
                .takeIf { it != Kind.NONE } ?: detectKindByDataDir()
            return Status(
                state = State.NOT_GRANTED,
                kind = if (kind == Kind.NONE) Kind.OTHER else kind,
                version = "",
                detail = "exit=${exec.exitCode} out=${exec.output.take(200)}",
                mode = detectWorkMode(
                    if (kind == Kind.NONE) Kind.OTHER else kind, "", findSuBinary()
                ),
            ).also { lastStatus = it }
        }

        // 已授权：再取一次版本串，用于在界面上展示「Magisk 27.0」这类信息。
        markGranted(true)
        val versionRaw = execSu("su -v")?.output?.trim().orEmpty()
        val kind = parseKind(versionRaw).takeIf { it != Kind.NONE }
            ?: detectKindByPackage(AxAppContextHolder.context).takeIf { it != Kind.NONE }
            ?: detectKindByDataDir().takeIf { it != Kind.NONE }
            ?: Kind.OTHER

        return Status(
            state = State.GRANTED,
            kind = kind,
            version = parseVersion(versionRaw),
            detail = versionRaw.take(120),
            mode = detectWorkMode(kind, versionRaw, findSuBinary()),
        ).also { lastStatus = it }
    }

    /**
     * 判断 root 的**工作方式**。
     *
     * @param kind       管理器类型
     * @param versionRaw `su -v` 的原始输出（拿不到就传空串）
     * @param suPath     su 二进制路径（拿不到就传 null）
     */
    private fun detectWorkMode(kind: Kind, versionRaw: String, suPath: String?): WorkMode {
        val upper = versionRaw.uppercase()
        return when (kind) {
            // Magisk 挂载模块用的就是 magic mount
            Kind.MAGISK -> WorkMode.MAGIC_MOUNT
            // APatch = 内核补丁（KernelPatch）
            Kind.APATCH -> WorkMode.KERNEL_PATCH
            Kind.KERNELSU -> {
                // 顺序原则：【先找 LKM 的正向证据，找不到正向证据才谈 GKI】。
                //
                // 旧实现是反的 —— 「LKM 证据没命中就兜底成 GKI」，于是临时 root
                // （ko 动态加载、没有持久化安装、/sys/module 条目常常读不到）必然被
                // 误标成 root(GKI)。临时 root 的实际形态就是可加载内核模块，应显示 LKM。
                when {
                    // ① 版本串里自带运行方式，直接采信
                    upper.contains("LKM") -> WorkMode.LKM
                    upper.contains("GKI") -> WorkMode.GKI
                    // ② /sys/module 条目、/data/adb/ksu/lib/*.ko
                    isKernelModulePresent() -> WorkMode.LKM
                    // ③ /proc/modules 里有 kernelsu —— 模块已加载（临时 root 的典型特征）
                    isModuleLoadedInProc() -> WorkMode.LKM
                    // ④ 没有持久化安装目录：只可能是动态/临时加载
                    !hasKsuInstallDir() -> WorkMode.LKM
                    // ⑤ 有持久化安装且完全没有 LKM 证据，才判内核内置
                    else -> WorkMode.GKI
                }
            }
            // 未知管理器：没有管理器数据目录、su 又落在临时目录 → 视为漏洞临时 root
            Kind.OTHER -> if (looksTemporaryRoot(suPath)) WorkMode.TEMPORARY else WorkMode.NONE
            Kind.NONE -> WorkMode.NONE
        }
    }

    /** KernelSU 是否以「可加载内核模块」方式运行。 */
    private fun isKernelModulePresent(): Boolean {
        val markers = listOf(
            "/sys/module/kernelsu",
            "/data/adb/ksu/lib/kernelsu.ko",
            "/data/adb/ksu/lib/kernelsu_kernelsu.ko",
        )
        return markers.any { runCatching { File(it).exists() }.getOrDefault(false) }
    }

    /**
     * `/proc/modules` 里是否已加载 kernelsu 模块。
     *
     * 临时 root（ko 动态加载）不会留下持久化的管理目录，但模块一旦加载，
     * 内核会把它列在 `/proc/modules` 里 —— 这是判 LKM 最直接的证据。
     */
    private fun isModuleLoadedInProc(): Boolean = runCatching {
        File("/proc/modules").readText().contains("kernelsu", ignoreCase = true)
    }.getOrDefault(false)

    /** KernelSU 是否有持久化安装目录（有 = 可能写进内核镜像；没有 = 只可能是动态加载）。 */
    private fun hasKsuInstallDir(): Boolean =
        runCatching { File("/data/adb/ksu").exists() }.getOrDefault(false)

    /** 临时 root 的痕迹：su 落在临时目录，且没有任何管理器数据目录。 */
    private fun looksTemporaryRoot(suPath: String?): Boolean {
        val tempPaths = listOf("/data/local/tmp/", "/data/local/bin/", "/dev/", "/cache/")
        val inTemp = suPath != null && tempPaths.any { suPath.startsWith(it) }
        // su 由进程 PATH 提供（probe 找不到落点）时，若也没有任何管理器目录，同样按临时处理
        val noManagerDir = detectKindByDataDir() == Kind.NONE
        return inTemp || (suPath == null && noManagerDir)
    }

    /** 直接从 `su -v` 里解析方案关键字；拿不到版本串时由调用方回退到包名/目录判断。 */
    private fun parseKind(raw: String): Kind {
        val upper = raw.uppercase()
        return when {
            upper.contains("KERNELSU") || upper.contains("KSU") -> Kind.KERNELSU
            upper.contains("APATCH") || upper.contains("A-PATCH") -> Kind.APATCH
            upper.contains("MAGISK") -> Kind.MAGISK
            else -> Kind.NONE
        }
    }

    /**
     * 从 `su -v` 的原始输出里抠版本号。
     *
     * 三种方案的格式各不相同，这里取「第一个看起来像版本号的片段」：
     *  - Magisk   `27.0:MAGISK:R`      → 27.0
     *  - KernelSU `KernelSU:0.9.5`     → 0.9.5
     *  - APatch   `APATCH:0.10.7`      → 0.10.7
     */
    private fun parseVersion(raw: String): String {
        if (raw.isBlank()) return ""
        Regex("""\d+(?:\.\d+)+""").find(raw)?.let { return it.value }
        // Magisk 也可能只给一个整数版本码（如 27000），保留首位数字串
        Regex("""\b\d{4,6}\b""").find(raw)?.let { return it.value }
        return raw.lineSequence().firstOrNull()?.take(24).orEmpty()
    }

    /** 通过 PackageManager 找已安装的管理器。隐藏包名的场景会返回 [Kind.NONE]。 */
    private fun detectKindByPackage(context: Context?): Kind {
        val ctx = context ?: AxAppContextHolder.context ?: return Kind.NONE
        val pm = ctx.packageManager ?: return Kind.NONE
        for (kind in listOf(Kind.MAGISK, Kind.KERNELSU, Kind.APATCH)) {
            val pkg = kind.packageName ?: continue
            val found = runCatching {
                pm.getPackageInfo(pkg, 0)
                true
            }.getOrElse { false }
            if (!found) {
                // API 33 起 getPackageInfo 对不存在包抛 NameNotFoundException，
                // 但个别 ROM 会返回 null 而不抛，这里再兜一次。
                val viaAll = runCatching {
                    pm.getInstalledPackages(0).any { it.packageName == pkg }
                }.getOrDefault(false)
                if (viaAll) return kind
            } else {
                return kind
            }
        }
        return Kind.NONE
    }

    /** 找 `su` 可执行文件的落点。 */
    private fun findSuBinary(): String? {
        val candidates = listOf(
            // 系统分区（SuperSU / 老版 Magisk / 部分移植）
            "/system/bin/su",
            "/system/xbin/su",
            "/system/sbin/su",
            "/sbin/su",
            "/su/bin/su",
            // Magisk（较新版本已不在这些目录放 su，靠 PATH 注入）
            "/debug_ramdisk/su",
            // KernelSU
            "/data/adb/ksu/bin/su",
            // APatch
            "/data/adb/ap/bin/su",
        )
        for (path in candidates) {
            if (runCatching { File(path).exists() }.getOrDefault(false)) return path
        }
        return null
    }

    /** 通过数据目录反推方案（读不到目录权限时静默跳过）。 */
    private fun detectKindByDataDir(): Kind {
        for (kind in listOf(Kind.MAGISK, Kind.KERNELSU, Kind.APATCH)) {
            val dir = kind.dataDir ?: continue
            if (runCatching { File(dir).exists() }.getOrDefault(false)) return kind
        }
        return Kind.NONE
    }

    /** 执行结果：输出内容 + 退出码。 */
    private data class ExecResult(val output: String, val exitCode: Int)

    /**
     * 以 `su -c <cmd>` 执行一条命令。
     *
     * 必须把 stdout 读干净再 waitFor：管道写满后子进程会阻塞，导致 waitFor 永远等不到
     * （这是旧 [RootLauncher] 注释里记过的同一个坑）。
     *
     * @return 进程无法启动时返回 null（注意：与「进程启动但失败」不同）
     */
    private fun execSu(cmd: String): ExecResult? {
        return try {
            val process = ProcessBuilder("su", "-c", cmd)
                .redirectErrorStream(true)
                .start()
            val output = StringBuilder()

            // 【稳定性】读流必须与 waitFor 并行：管理器弹窗未决时 su 不写数据也不退出，
            // 若先在当前线程读到 EOF 再 waitFor，会永久阻塞，超时形同虚设。
            val reader = Thread {
                runCatching {
                    process.inputStream.bufferedReader().use { br ->
                        val buffer = CharArray(1024)
                        while (true) {
                            val n = br.read(buffer)
                            if (n <= 0) break
                            synchronized(output) {
                                if (output.length < 4096) {
                                    output.append(buffer, 0, minOf(n, 4096 - output.length))
                                }
                            }
                        }
                    }
                }
            }
            reader.isDaemon = true
            reader.start()

            val finished = process.waitFor(TIMEOUT_SEC, TimeUnit.SECONDS)
            if (!finished) {
                runCatching { process.destroyForcibly() }
                reader.join(300)
                Log.w(TAG, "su -c $cmd 超时（${TIMEOUT_SEC}s）")
                ExecResult(synchronized(output) { output.toString() }, Int.MIN_VALUE)
            } else {
                reader.join(500)
                ExecResult(synchronized(output) { output.toString() }, process.exitValue())
            }
        } catch (t: Throwable) {
            Log.w(TAG, "su -c $cmd 启动失败: ${t.message}")
            null
        }
    }
}

/**
 * 在没有 Activity/Composable 上下文的地方（如 [RootManager.probe] 内部）拿 Application。
 *
 * 为什么不用 [frb.axeron.manager.AxeronApplication.axeronApp]：
 * 这里刻意不直接依赖 Application 类，避免 util 层反向依赖 app 层导致循环引用；
 * 由 [frb.axeron.manager.AxeronApplication.onCreate] 在启动时把实例塞进来即可。
 */
object AxAppContextHolder {
    @Volatile
    var context: Context? = null
        private set

    fun install(context: Context) {
        this.context = context.applicationContext
    }
}
