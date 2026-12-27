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
 *  - [probe]   **无副作用**检测：只查 su 二进制 / root 痕迹，不会弹窗；
 *  - [request] **有副作用**申请：真正执行 `su`，由管理器弹窗，用户同意才返回 GRANTED。
 *
 * ## 【1.6.0 修复】不再用包名 / 数据目录判定 Kind
 *
 * 管理器可以改包名（Magisk 隐藏应用、KernelSU/APatch 改包名），并且普通 App uid
 * 读 `/data/adb` 会失败，因此「未授权时的 Kind / WorkMode」不可信，一律留空：
 *  - [probe] 只回答「有没有 su 二进制 / 有没有 root 痕迹」，Kind = [Kind.NONE]、
 *    mode = [WorkMode.NONE]；
 *  - 授权成功（`su` 返回 uid=0）后，在**同一条 su 命令**里一次性采集完整指纹
 *    （`su -v` / `su -V`、su 路径、`/proc/modules`、`/sys/module/kernelsu`、
 *    `/data/adb/ksu/lib` 下的 ko 文件、`/data/adb/{ksu,ap,magisk}` 以及
 *    `$APATCH/$KERNELPATCH/$KSU/$KSU_VER/$KSU_LATE_LOAD`），见 [fingerprint]。
 *  - 指纹结果缓存到内存（[cachedStatus]）与 SharedPreferences（[rememberedStatus]），
 *    进程重启后仍能显示「KernelSU · LKM」这类结论。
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
     * 这里用**独立的小 prefs** 保存「上次 su 已成功授权」+ 指纹结论，不改
     * [frb.axeron.api.core.AxeronSettings] 的既有键 —— 尤其是 `lastLaunchMode`，
     * 它还承担开机自启的分支选择，不能被 root 授权污染。
     */
    private const val PREF_NAME = "axter_root_state"
    private const val KEY_GRANTED = "granted"
    private const val KEY_KIND = "kind"
    private const val KEY_VERSION = "version"
    private const val KEY_MODE = "mode"

    /**
     * 【Root 接入 · 通道判定支持】本次进程内是否**已确认**拿到 root。
     *
     * 为什么需要缓存：判断「该不该走 root 通道」的调用点很多（软件管理挂起、shell 构建等），
     * 每次都执行 `su -c id` 会不断唤醒管理器、拖慢界面；而 `probe()` 只查文件，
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
        prefs()?.getBoolean(KEY_GRANTED, false) == true
    }.getOrDefault(false)

    private fun prefs() = AxAppContextHolder.context
        ?.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    /** 写入跨进程记录（只在真正执行过 `su` 并得到结论时调用）。 */
    private fun rememberGranted(granted: Boolean) {
        runCatching {
            prefs()?.edit()?.putBoolean(KEY_GRANTED, granted)?.apply()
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

        /** 设备上找不到任何 root 痕迹（没有 su 二进制、也没有 root 痕迹）。 */
        NO_ROOT,

        /** 设备有 root，但本应用还没有被授权（或用户拒绝过）。 */
        NOT_GRANTED,

        /** 已拿到 root（`su` 返回 uid=0）。 */
        GRANTED,
    }

    /**
     * 一次检测的完整结果。
     *
     * @param state   权限状态
     * @param kind    root 实现方案（仅授权后才有值）
     * @param version 管理器版本（拿不到就是空串）
     * @param detail  失败原因 / 原始输出片段，仅用于日志与排错
     * @param mode    工作模式（仅授权后才有值）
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
     * 从 SharedPreferences 读回上次的**已授权指纹**（零副作用）。
     *
     * 审批通过以后才会写这里；没授权过返回默认 [Status]。
     */
    fun rememberedStatus(): Status {
        val sp = prefs() ?: return Status()
        return runCatching {
            if (!sp.getBoolean(KEY_GRANTED, false)) return@runCatching Status()
            val kind = runCatching {
                Kind.valueOf(sp.getString(KEY_KIND, Kind.NONE.name) ?: Kind.NONE.name)
            }.getOrDefault(Kind.NONE)
            val mode = runCatching {
                WorkMode.valueOf(sp.getString(KEY_MODE, WorkMode.NONE.name) ?: WorkMode.NONE.name)
            }.getOrDefault(WorkMode.NONE)
            Status(
                state = State.GRANTED,
                kind = kind,
                version = sp.getString(KEY_VERSION, "").orEmpty(),
                detail = "remembered",
                mode = mode,
            )
        }.getOrDefault(Status())
    }

    /**
     * 用缓存指纹补齐 GRANTED 状态的 kind / version / mode。
     *
     * 冷启动时 [probe] 只给「有 root 痕迹」，指纹要从 SharedPreferences 找回，
     * 否则身份条会退化成没有模式的「root」。
     */
    fun mergeFingerprint(base: Status): Status {
        if (base.state != State.GRANTED) return base
        if (base.kind != Kind.NONE && base.mode != WorkMode.NONE) return base
        val r = rememberedStatus()
        if (r.state != State.GRANTED) return base
        return base.copy(
            kind = if (base.kind != Kind.NONE) base.kind else r.kind,
            version = if (base.version.isNotBlank()) base.version else r.version,
            mode = if (base.mode != WorkMode.NONE) base.mode else r.mode,
        )
    }

    /**
     * **无副作用**检测：不执行 `su`，因此不会触发管理器弹窗。
     *
     * 【1.6.0】本方法**只回答「有没有 su 二进制 / 有没有 root 痕迹」**：
     *  - 找到 su 二进制、或存在管理器包名、或存在管理器数据目录 → [State.NOT_GRANTED]；
     *  - 三者都没有 → [State.NO_ROOT]。
     *
     * **Kind / version / mode 一律留空**（[Kind.NONE] / [WorkMode.NONE]）：
     * 包名可被隐藏、普通 uid 读不到 `/data/adb`，未授权前给出的结论不可信，
     * 真正的结论由 [request] / [fingerprint] 在 root 身份下采集。
     */
    fun probe(context: Context?): Status {
        val suPath = findSuBinary()
        val pkgTrace = detectManagerPackage(context) != Kind.NONE
        val dirTrace = detectKindByDataDir() != Kind.NONE

        val status = if (suPath == null && !pkgTrace && !dirTrace) {
            Status(
                state = State.NO_ROOT,
                kind = Kind.NONE,
                version = "",
                detail = "未找到 su 可执行文件，也未检测到任何 root 痕迹",
            )
        } else {
            Status(
                state = State.NOT_GRANTED,
                kind = Kind.NONE,
                version = "",
                detail = buildString {
                    if (suPath != null) append("su=").append(suPath)
                    if (pkgTrace) append(" pkg-trace=1")
                    if (dirTrace) append(" dir-trace=1")
                }.trim(),
                mode = WorkMode.NONE,
            )
        }
        lastStatus = status
        return status
    }

    /**
     * **有副作用**申请：执行一次 `su` 批处理，由 root 管理器决定是否弹窗。
     *
     * 同一条 `su -c` 里先跑 `id`，再一次性采集完整指纹（§二.1）：
     *  - `id` 输出含 `uid=0` → [State.GRANTED] 并带上 Kind / Version / WorkMode；
     *  - 进程能起来但输出不含 `uid=0` → [State.NOT_GRANTED]（用户拒绝或被策略拦截）；
     *  - 进程根本起不来（IOException）→ [State.NO_ROOT]。
     *
     * 失败路径不落假结果：[markGranted] 只在真正 `uid=0` 时才写。
     */
    fun request(): Status {
        val exec = execSu(FINGERPRINT_SCRIPT)
            ?: return Status(State.NO_ROOT, Kind.NONE, "", "无法启动 su 进程（设备可能没有 root）")
                .also {
                    markGranted(false)
                    lastStatus = it
                }

        val fields = parseFingerprint(exec.output)
        val idOut = fields["ID"].orEmpty()
        val ok = exec.exitCode == 0 && idOut.contains("uid=0")
        if (!ok) {
            markGranted(false)
            val status = Status(
                state = State.NOT_GRANTED,
                kind = Kind.NONE,
                version = "",
                detail = "exit=${exec.exitCode} id=${idOut.take(120)}",
                mode = WorkMode.NONE,
            )
            lastStatus = status
            return status
        }

        markGranted(true)
        val status = statusFromFingerprint(fields)
        lastStatus = status
        persistFingerprint(status)
        return status
    }

    /**
     * 只采指纹（已授权后调用）：不会再次触发管理器弹窗（已授权时管理器静默放行）。
     */
    fun fingerprint(): Status {
        val exec = execSu(FINGERPRINT_SCRIPT) ?: return lastStatus
        val fields = parseFingerprint(exec.output)
        if (!fields["ID"].orEmpty().contains("uid=0")) return lastStatus
        val status = statusFromFingerprint(fields)
        lastStatus = status
        persistFingerprint(status)
        return status
    }

    private fun persistFingerprint(status: Status) {
        runCatching {
            prefs()?.edit()
                ?.putString(KEY_KIND, status.kind.name)
                ?.putString(KEY_VERSION, status.version)
                ?.putString(KEY_MODE, status.mode.name)
                ?.apply()
        }
    }

    // ==================================================================================
    // 指纹采集
    // ==================================================================================

    /**
     * 一次性采集 root 指纹的 shell 片段（整段作为 `su -c` 的一条命令执行）。
     *
     * 每行以 `@@KEY=value` 输出，由 [parseFingerprint] 解析。覆盖：
     *  - `su -v` / `su -V`（三家统一「版本:后缀」：`MAGISKSU` / `KernelSU` / `APatch`）；
     *  - `command -v su` / `readlink -f`（su 落点）；
     *  - `/proc/modules` 里的 kernelsu 计数、`/sys/module/kernelsu`、`ksu/lib 下的 ko`；
     *  - `/data/adb/{ksu,ap,magisk}` 与 `/data/adb/ap/modules.img`；
     *  - `$APATCH $KERNELPATCH $KSU $KSU_VER $KSU_LATE_LOAD`。
     */
    private val FINGERPRINT_SCRIPT: String = """
        echo "@@ID=$(id 2>/dev/null)"
        echo "@@SU_V=$(su -v 2>/dev/null | tr '\n' ' ')"
        echo "@@SU_V_CODE=$(su -V 2>/dev/null | tr '\n' ' ')"
        echo "@@SU_PATH=$(command -v su 2>/dev/null)"
        echo "@@SU_REAL=$(readlink -f "$(command -v su 2>/dev/null)" 2>/dev/null)"
        echo "@@KSU_SYS=$([ -e /sys/module/kernelsu ] && echo 1 || echo 0)"
        echo "@@KSU_PROC=$(grep -c kernelsu /proc/modules 2>/dev/null)"
        echo "@@KSU_KO=$(ls /data/adb/ksu/lib/*.ko 2>/dev/null | tr '\n' ' ')"
        echo "@@KSU_DIR=$([ -d /data/adb/ksu ] && echo 1 || echo 0)"
        echo "@@AP_DIR=$([ -d /data/adb/ap ] && echo 1 || echo 0)"
        echo "@@AP_IMG=$([ -e /data/adb/ap/modules.img ] && echo 1 || echo 0)"
        echo "@@MG_DIR=$([ -d /data/adb/magisk ] && echo 1 || echo 0)"
        echo "@@ENV_APATCH=${'$'}{APATCH:-}"
        echo "@@ENV_KERNELPATCH=${'$'}{KERNELPATCH:-}"
        echo "@@ENV_KSU=${'$'}{KSU:-}"
        echo "@@ENV_KSU_VER=${'$'}{KSU_VER:-}"
        echo "@@ENV_KSU_LATE=${'$'}{KSU_LATE_LOAD:-}"
    """.trimIndent()

    /** 把 `@@KEY=value` 形式的输出解析成 Map（非 `@@` 行忽略）。 */
    private fun parseFingerprint(raw: String): Map<String, String> {
        val out = HashMap<String, String>()
        raw.lineSequence().forEach { line ->
            val i = line.indexOf("@@")
            if (i < 0) return@forEach
            val body = line.substring(i + 2)
            val eq = body.indexOf('=')
            if (eq <= 0) return@forEach
            out[body.substring(0, eq).trim()] = body.substring(eq + 1).trim()
        }
        return out
    }

    /**
     * 按 §二.2 的顺序从指纹里判定 Kind / WorkMode / Version：
     *
     *  1. `su -v` 后缀含 `MAGISKSU` → Magisk → [WorkMode.MAGIC_MOUNT]；
     *  2. 含 `KernelSU` → KernelSU → 再分 LKM / GKI（正向证据优先：
     *     `/proc/modules` 有 kernelsu、`/sys/module/kernelsu`、`ksu/lib 下的 ko`、
     *     `KSU_LATE_LOAD=1` → LKM；有 `/data/adb/ksu` 又无 LKM 证据 → GKI）；
     *  3. 含 `APatch` → APatch → [WorkMode.KERNEL_PATCH]；
     *  4. 都没有 → 降级：`APATCH/KERNELPATCH` 环境变量 → 数据目录 → su 路径 →
     *     最后 OTHER（临时目录里的 su → TEMPORARY）。
     */
    private fun statusFromFingerprint(f: Map<String, String>): Status {
        val suV = f["SU_V"].orEmpty().trim()
        val upper = suV.uppercase()
        val ksuLate = f["ENV_KSU_LATE"].orEmpty().trim()
            .let { it == "1" || it.equals("true", ignoreCase = true) }
        val ksuLkmEvidence = ksuLate ||
                f["KSU_SYS"] == "1" ||
                (f["KSU_PROC"].orEmpty().toIntOrNull() ?: 0) > 0 ||
                f["KSU_KO"].orEmpty().isNotBlank()
        val ksuMode = when {
            ksuLkmEvidence -> WorkMode.LKM
            f["KSU_DIR"] == "1" -> WorkMode.GKI
            else -> WorkMode.LKM
        }
        val suPath = f["SU_PATH"].orEmpty().ifBlank { f["SU_REAL"].orEmpty() }
            .ifBlank { findSuBinary().orEmpty() }
        val envApatch = f["ENV_APATCH"].orEmpty().isNotBlank() ||
                f["ENV_KERNELPATCH"].orEmpty().isNotBlank()

        val kind: Kind
        val mode: WorkMode
        when {
            upper.contains("MAGISKSU") || upper.contains("MAGISK") -> {
                kind = Kind.MAGISK
                mode = WorkMode.MAGIC_MOUNT
            }
            upper.contains("KERNELSU") || upper.contains("KSU") -> {
                kind = Kind.KERNELSU
                mode = ksuMode
            }
            upper.contains("APATCH") -> {
                kind = Kind.APATCH
                mode = WorkMode.KERNEL_PATCH
            }
            envApatch -> {
                kind = Kind.APATCH
                mode = WorkMode.KERNEL_PATCH
            }
            f["MG_DIR"] == "1" -> {
                kind = Kind.MAGISK
                mode = WorkMode.MAGIC_MOUNT
            }
            f["KSU_DIR"] == "1" || ksuLkmEvidence -> {
                kind = Kind.KERNELSU
                mode = ksuMode
            }
            f["AP_DIR"] == "1" || f["AP_IMG"] == "1" -> {
                kind = Kind.APATCH
                mode = WorkMode.KERNEL_PATCH
            }
            suPath.contains("/data/adb/ksu") -> {
                kind = Kind.KERNELSU
                mode = ksuMode
            }
            suPath.contains("/data/adb/ap") -> {
                kind = Kind.APATCH
                mode = WorkMode.KERNEL_PATCH
            }
            suPath.contains("/data/adb/magisk") || suPath.contains("/debug_ramdisk") -> {
                kind = Kind.MAGISK
                mode = WorkMode.MAGIC_MOUNT
            }
            else -> {
                kind = Kind.OTHER
                mode = if (looksTemporaryRoot(suPath.ifBlank { null })) {
                    WorkMode.TEMPORARY
                } else {
                    WorkMode.NONE
                }
            }
        }
        return Status(
            state = State.GRANTED,
            kind = kind,
            version = parseVersion(suV),
            detail = suV.take(160),
            mode = mode,
        )
    }

    /** 临时 root 的痕迹：su 落在临时目录，且没有任何管理器数据目录。 */
    private fun looksTemporaryRoot(suPath: String?): Boolean {
        val tempPaths = listOf("/data/local/tmp/", "/data/local/bin/", "/dev/", "/cache/")
        val inTemp = suPath != null && tempPaths.any { suPath.startsWith(it) }
        // su 由进程 PATH 提供（找不到落点）时，若也没有任何管理器目录，同样按临时处理
        val noManagerDir = detectKindByDataDir() == Kind.NONE
        return inTemp || (suPath == null && noManagerDir)
    }

    /**
     * 从 `su -v` 的原始输出里抠版本号。
     *
     * 三种方案的格式各不相同，这里取「第一个看起来像版本号的片段」：
     *  - Magisk   `27.0:MAGISKSU`      → 27.0
     *  - KernelSU `0.9.5:KernelSU`     → 0.9.5
     *  - APatch   `0.10.7:APatch`      → 0.10.7
     */
    private fun parseVersion(raw: String): String {
        if (raw.isBlank()) return ""
        Regex("""\d+(?:\.\d+)+""").find(raw)?.let { return it.value }
        // Magisk 也可能只给一个整数版本码（如 27000），保留首位数字串
        Regex("""\b\d{4,6}\b""").find(raw)?.let { return it.value }
        return raw.lineSequence().firstOrNull()?.take(24).orEmpty()
    }

    /**
     * 仅作为「root 痕迹」用的包名探测：**不再用于判定 Kind**（隐藏包名会失效）。
     */
    private fun detectManagerPackage(context: Context?): Kind {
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

    /**
     * 数据目录是否存在（**只作 root 痕迹**，不用于判定 Kind；读不到静默跳过）。
     */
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
