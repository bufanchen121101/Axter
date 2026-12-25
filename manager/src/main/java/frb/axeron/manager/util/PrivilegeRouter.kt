package frb.axeron.manager.util

import android.content.pm.PackageManager
import android.util.Log
import frb.axeron.api.Axeron
import frb.axeron.api.AxeronPluginService
import frb.axeron.api.core.AxeronSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.FileInputStream
import java.util.concurrent.TimeUnit

/**
 * 【Root 接入 · 按权限选通道】统一回答一个问题：
 * **此刻这条系统命令应该用哪个身份去跑？**
 *
 * ## 背景：本项目有两条真实能用的特权身份
 *
 * | 身份 | uid | 来源 | 典型能力 |
 * |---|---|---|---|
 * | root | 0 | `su -c`（Magisk / KernelSU / APatch 授予） | 全部 |
 * | shell | 2000 | Shizuku / ADB，或由它们拉起的 Axeron server | `pm` / `cmd` / `am` |
 *
 * 旧代码里这两条通道是**散落**的：有的地方写死走 Axeron server，
 * 有的地方写死走 `su`，于是出现「明明用 root 激活了，挂起/隐藏却还是 shell 在跑」。
 *
 * ## 判定顺序（强 → 弱）
 *
 * 1. [Channel.ROOT]：已获得 root —— 满足任一条即可
 *    - Axeron server 自身 uid == 0（[AxeronInfo.isRoot]，说明它就是 root 拉起来的）；
 *    - [RootManager] 已确认授权（本次进程内 `su -c id` 成功过）；
 *    - 上次启动方式记录为 `ROOT`（[AxeronSettings.LaunchMethod.ROOT]，跨进程/重启有效）。
 * 2. [Channel.SHELL]：Shizuku 已授权，或 Axeron server 在跑（server 身份即 shell/root）；
 * 3. [Channel.NONE]：都没有。
 *
 * ## 与「模块系统」的边界（重要，刻意不动）
 *
 * 模块进程由 **Axeron server 派生**，模块的执行身份**天然跟随 server 身份**：
 * server 由 root 拉起 → 模块就是 root(uid 0)；由 Shizuku 拉起 → 模块就是 shell(2000)。
 * 因此「模块也用 root 运行」不需要改任何模块代码，只需保证 server 以 root 启动
 * （见 [frb.axeron.manager.ui.viewmodel.ActivateViewModel.startRoot]）。
 * 本类**不参与**模块运行链路，避免污染既有模块逻辑。
 */
object PrivilegeRouter {

    private const val TAG = "PrivilegeRouter"

    /** 默认单条命令超时。 */
    private const val DEFAULT_TIMEOUT_MS = 30_000L

    /** 执行通道（按能力从强到弱）。 */
    enum class Channel {
        /** root（uid 0）：`su -c` 直接执行。 */
        ROOT,

        /** shell（uid 2000）：Axeron server 或 Shizuku。 */
        SHELL,

        /** 没有任何可用特权身份。 */
        NONE,
    }

    /** 一条命令的执行结果。 */
    data class ExecResult(
        val ok: Boolean,
        val code: Int,
        val out: String,
        val err: String,
    )

    // ==================================================================================
    // ① 身份判定
    // ==================================================================================

    /**
     * Axeron server 自己是不是 root。
     *
     * server 的 uid 是它**被拉起那一刻**的执行身份，因此这是「root 激活是否真的生效」
     * 最直接的证据——比任何本地缓存都准。
     */
    fun isServerRoot(): Boolean = runCatching {
        Axeron.pingBinder() && Axeron.getAxeronInfo().isRoot()
    }.getOrDefault(false)

    /** Axeron server 是否在跑（不论身份）。 */
    fun isServerAlive(): Boolean = runCatching { Axeron.pingBinder() }.getOrDefault(false)

    /** Shizuku 是否已获真实授权。 */
    fun isShizukuGranted(): Boolean = runCatching {
        Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /**
     * 当前是否**已获得 root**。
     *
     * 四条判据任一成立即可，**全部无副作用**（不执行 `su`，不会弹授权窗）：
     *  1. server 自身 uid == 0；
     *  2. [RootManager] 本次进程内确认过授权；
     *  3. [RootManager] 的**跨进程**记录里确认过授权（冷启动仍有效，v1.5.0 新增）；
     *  4. 记录的启动方式为 ROOT（上次 root 激活成功并持久化）。
     */
    fun isRootGranted(): Boolean {
        if (isServerRoot()) return true
        if (RootManager.isGrantedCached()) return true
        if (RootManager.isGrantedRemembered()) return true
        return runCatching {
            AxeronSettings.getLastLaunchMode() == AxeronSettings.LaunchMethod.ROOT
        }.getOrDefault(false)
    }

    /**
     * 当前应该使用的通道。
     *
     * 按主页身份选择分派（选择只影响「用哪个身份执行」，不改变 shell 链路本身）：
     *  - [Identity.ADB]        → 只走 shell（**必须是真实 uid 2000**）：server 本身是
     *                            shell 时用它，否则回退 Shizuku；server 是 root 时不用它
     *                            （详见 [execAsShell]）；
     *  - [Identity.ROOT]       → 已获 root 时走 root（`su -c`），否则退回 shell；
     *  - [Identity.ROOT_SHELL] → 优先交给「由 root 拉起的 server」；server 尚未以 root
     *                            运行时退回 `su`，再不行才降为 shell。
     */
    fun channel(): Channel {
        val shellReady = isShizukuGranted() || isServerAlive()
        return when (selectedIdentity()) {
            Identity.ADB -> if (shellReady) Channel.SHELL else Channel.NONE
            Identity.ROOT -> when {
                isRootGranted() -> Channel.ROOT
                shellReady -> Channel.SHELL
                else -> Channel.NONE
            }
            // root-shell：命令交给「由 root 拉起的 Axeron server」执行（server 身份即 root）。
            // server 还没以 root 跑、但本机确有 root 授权时退回 su 直执行，
            // 避免 root-shell 档被静默降权成 shell(2000)。
            Identity.ROOT_SHELL -> when {
                isServerRoot() -> Channel.SHELL
                isRootGranted() -> Channel.ROOT
                shellReady -> Channel.SHELL
                else -> Channel.NONE
            }
        }
    }

    /** 通道的展示名（纯技术标识，不参与文案定制）。 */
    fun channelLabel(target: Channel = channel()): String = when (target) {
        Channel.ROOT -> "root (uid 0)"
        Channel.SHELL -> "shell (uid 2000)"
        Channel.NONE -> "-"
    }

    // ==================================================================================
    // ①-b 身份选择（主页身份条）
    // ==================================================================================

    /**
     * 用户在主页身份条上选择的身份。
     *
     * 三者只是**选择哪种身份去执行**；SHELL 通道一律要求真实 uid 2000
     * （见 [execAsShell]）—— ADB 档不会再借用由 root 拉起的 server。
     */
    enum class Identity(val prefValue: Int) {
        /** ADB / Shizuku 得到的 shell(uid 2000)，原版行为。 */
        ADB(0),

        /** 每条命令 `su -c` 以 root(uid 0) 直接执行。 */
        ROOT(1),

        /** 由 root 拉起 Axeron server，命令走 server 的 root 身份。 */
        ROOT_SHELL(2),
        ;

        companion object {
            fun of(value: Int): Identity =
                values().firstOrNull { it.prefValue == value } ?: ADB
        }
    }

    /** 当前选择（持久化，默认 [Identity.ADB]）。 */
    fun selectedIdentity(): Identity = runCatching {
        Identity.of(AxeronSettings.getPrivilegeIdentity())
    }.getOrDefault(Identity.ADB)

    /** 写入选择。 */
    fun setIdentity(identity: Identity) {
        runCatching { AxeronSettings.setPrivilegeIdentity(identity.prefValue) }
    }

    /**
     * 同步写入选择，返回是否真正落盘。
     *
     * 切身份之后调用方会立刻杀进程重启，`apply()` 的异步写盘会丢，
     * 所以这条路径必须用 commit。
     */
    fun setIdentitySync(identity: Identity): Boolean = runCatching {
        AxeronSettings.setPrivilegeIdentitySync(identity.prefValue)
    }.getOrDefault(false)

    /** 设备上是否存在 root 能力（有 root 才显示 root / root-shell 两项）。 */
    fun hasRootCapability(): Boolean =
        isRootGranted() || RootManager.cachedStatus().hasRoot

    // ==================================================================================
    // ② 执行：按通道分派
    // ==================================================================================

    /**
     * 用**当前可用通道**执行一条命令。
     *
     * - [Channel.ROOT]  → `su -c <command>`；
     * - [Channel.SHELL] → 保证 uid 2000（详见 [execAsShell]）；
     * - [Channel.NONE]  → 直接返回失败，不抛异常。
     */
    suspend fun exec(command: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): ExecResult =
        when (channel()) {
            Channel.ROOT -> execAsRoot(command, timeoutMs)
            // 【v1.5.1】只有 root-shell 档、且 server 确实是 root 时，才允许把命令交给
            // server 执行（该档位语义就是「让由 root 拉起的 server 干活」）。
            // 其余 SHELL 一律强制 uid 2000 —— 判定在 [execAsShell] 的默认参数里，
            // 那里是唯一真源，避免调用点各写一份表达式。
            Channel.SHELL -> execAsShell(command, timeoutMs)
            Channel.NONE -> ExecResult(false, -1, "", "NO_PRIVILEGE_CHANNEL")
        }

    /**
     * 强制以 **root** 身份执行（调用方已确定要用 root 档，例如用户点了「root 激活」）。
     *
     * 与 [exec] 的区别：不做通道判定，root 不可用时如实返回失败。
     */
    suspend fun execAsRoot(
        command: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): ExecResult = withContext(Dispatchers.IO) {
        val exit = RootShell.exec(command, timeoutMs)
        if (exit == null) {
            ExecResult(false, -1, "", "无法启动 su 进程（未获 root 授权或管理器拒绝）")
        } else {
            ExecResult(
                ok = exit.exitCode == 0,
                code = exit.exitCode,
                out = exit.output,
                err = if (exit.exitCode == 0) "" else exit.output.ifBlank {
                    "命令执行失败 (exit=${exit.exitCode})"
                },
            )
        }
    }

    /**
     * 以 **shell(uid 2000)** 身份执行。
     *
     * 【v1.5.1 修复 ·「ADB 模式却拿到 uid 0」】
     * Axeron server 的身份取决于**谁拉起的它**：在 root 模式激活过的设备上，
     * server 本身就是 uid 0。旧实现无条件「server 优先」，于是用户在主页切到
     * ADB 模式后，命令依旧以 uid 0 执行（界面还标着 uid 2000），属于静默降权。
     *
     * 现在的口径（严格保证 shell 一定是 2000）：
     *  1. server 在跑**且不是 root** → 走 server（真实 uid 2000）；
     *  2. 否则 Shizuku 已授权 → 走 Shizuku（真实 uid 2000）；
     *  3. 两者都没有 → **如实失败**，绝不用 root server 冒充 shell。
     *
     * @param allowRootServer 默认按**当前身份**判定：只有 [Identity.ROOT_SHELL]
     *   且 server 确实是 root 时才为真（该档位语义就是「命令交给由 root 拉起的
     *   server」）。[Identity.ADB] / [Identity.ROOT] 一律为假 → 强制真实 uid 2000。
     *
     * @param stdin 可选：把字节写进 shell 进程的标准输入（写完即 EOF）。
     *   用于「App 读 assets/SAF → 经 stdin 交给 shell 落盘」，绕开
     *   Android 14+ 缺组 shell 读不到 `Android/data` 的问题。null = 旧行为。
     */
    suspend fun execAsShell(
        command: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        allowRootServer: Boolean =
            selectedIdentity() == Identity.ROOT_SHELL && isServerRoot(),
        stdin: ByteArray? = null,
    ): ExecResult = withContext(Dispatchers.IO) {
        // ① Axeron server —— 只有它本身是 shell(2000) 才算 shell 通道。
        val serverIsShell = isServerAlive() && (allowRootServer || !isServerRoot())
        if (serverIsShell) {
            val viaAxeron = runCatching {
                val env = runCatching { Axeron.getEnvironment() }.getOrNull()
                val r = AxeronPluginService.execProcessSafeWithTimeout(
                    cmd = arrayOf("sh", "-c", command),
                    env = env,
                    timeoutMs = timeoutMs,
                    stdin = stdin,
                )
                ExecResult(
                    ok = r.exitCode == 0,
                    code = r.exitCode,
                    out = r.stdout,
                    err = r.stderr,
                )
            }.getOrElse { t ->
                Log.w(TAG, "Axeron 通道执行失败：$command", t)
                null
            }
            if (viaAxeron != null) {
                // 【修复 · 同一条命令被执行两遍】
                // 旧写法只在 `viaAxeron.ok` 时才返回，命令**真实失败**（exitCode != 0）时也会
                // 继续往 Shizuku 再跑一遍：`pm uninstall` / `reboot` 这类非幂等命令会被执行两次，
                // 耗时也翻倍。正确口径是「通道不可用才回退」，命令本身失败要原样返回。
                if (viaAxeron.ok || !isChannelFailure(viaAxeron)) return@withContext viaAxeron
            }
        }

        // ② Shizuku binder（真实 uid 2000）
        if (isShizukuGranted()) {
            return@withContext execViaShizuku(command, timeoutMs, stdin)
        }

        // ③ 没有任何能提供 uid 2000 的通道：如实失败，不用 root server 冒充。
        ExecResult(
            ok = false,
            code = -1,
            out = "",
            err = "ADB 模式需要 uid 2000 的通道：Shizuku 未授权，且 Axeron server 以 root 运行" +
                    "（用它执行会变成 uid 0）。请授予 Shizuku，或把主页身份切到 root / root-shell。",
        )
    }

    /**
     * 判定一次失败是否属于「通道不可用」（值得换 Shizuku 重试），
     * 而不是「命令真的执行了但返回非 0」（绝不能重试）。
     */
    private fun isChannelFailure(r: ExecResult): Boolean {
        val text = (r.err + "\n" + r.out).lowercase()
        if (r.code == -1 && text.isBlank()) return true
        return text.contains("服务不可用") ||
                text.contains("binder") ||
                text.contains("deadobject") ||
                text.contains("not running") ||
                text.contains("未启动") ||
                (text.contains("transact") && text.contains("denied"))
    }

    /** Shizuku binder 直连执行（`Shizuku.newProcess` 是 private，走 AIDL 接口）。 */
    private fun execViaShizuku(command: String, timeoutMs: Long, stdin: ByteArray? = null): ExecResult = runCatching {
        if (!isShizukuGranted()) return@runCatching ExecResult(false, -1, "", "Shizuku 未运行或未授权")

        val binder = Shizuku.getBinder()
            ?: return@runCatching ExecResult(false, -1, "", "Shizuku binder 不可用")

        val service = moe.shizuku.server.IShizukuService.Stub.asInterface(
            rikka.shizuku.ShizukuBinderWrapper(binder)
        )
        val process = service.newProcess(
            arrayOf("/system/bin/sh", "-c", command),
            null,
            null,
        ) ?: return@runCatching ExecResult(false, -1, "", "Shizuku newProcess 返回 null")

        // 可选 stdin：后台线程喂字节，写完关闭（EOF）。必须与 waitForTimeout 并行，
        // 否则大数据写满管道会卡在 write() 上，超时形同虚设。
        val stdinThread = if (stdin != null) {
            Thread {
                runCatching {
                    val fd = process.getOutputStream()
                    android.os.ParcelFileDescriptor.AutoCloseOutputStream(fd).use { it.write(stdin) }
                }
            }.also { it.isDaemon = true; it.start() }
        } else null

        val finished = runCatching { process.waitForTimeout(timeoutMs, "ms") }.getOrDefault(false)
        if (stdinThread != null) runCatching { stdinThread.join(500L) }
        if (!finished) {
            runCatching { process.destroy() }
            return@runCatching ExecResult(false, -1, "", "命令超时（${timeoutMs}ms）已终止")
        }

        val code = runCatching { process.exitValue() }.getOrDefault(-1)
        val out = runCatching {
            process.inputStream.use { pfd ->
                FileInputStream(pfd.fileDescriptor).bufferedReader().use { it.readText() }
            }
        }.getOrDefault("")
        val err = runCatching {
            process.errorStream.use { pfd ->
                FileInputStream(pfd.fileDescriptor).bufferedReader().use { it.readText() }
            }
        }.getOrDefault("")

        ExecResult(ok = code == 0, code = code, out = out.trim(), err = err.trim())
    }.getOrElse { t ->
        Log.w(TAG, "Shizuku 执行失败：$command", t)
        ExecResult(false, -1, "", t.message ?: t.toString())
    }

    // ==================================================================================
    // ③ root 进程执行（内部工具）
    // ==================================================================================

    /** root 命令的执行结果。 */
    private data class RootExit(val output: String, val exitCode: Int)

    /**
     * `su -c <command>`：把输出读干净再 `waitFor`。
     *
     * 顺序不能反：su 的 stdout 管道写满后子进程会阻塞，先 `waitFor` 会永久等不到
     * （与 [RootLauncher] 注释里记的是同一个坑）。
     *
     * @return 进程无法启动时返回 null（与「启动但失败」区分）
     */
    private object RootShell {

        fun exec(command: String, timeoutMs: Long): RootExit? = runCatching {
            val process = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = StringBuilder()

            // 【稳定性】读流必须与 waitFor 并行。
            // 旧写法把 stdout 读到 EOF 之后才 waitFor：su 尚未授权时（管理器弹窗挂着）
            // 既不写数据也不退出，read() 会永久阻塞 —— 超时判断形同虚设，IO 线程被占死。
            val reader = Thread {
                runCatching {
                    process.inputStream.bufferedReader().use { br ->
                        val buffer = CharArray(1024)
                        while (true) {
                            val n = br.read(buffer)
                            if (n <= 0) break
                            synchronized(output) {
                                if (output.length < 8192) {
                                    output.append(buffer, 0, minOf(n, 8192 - output.length))
                                }
                            }
                        }
                    }
                }
            }
            reader.isDaemon = true
            reader.start()

            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { process.destroyForcibly() }
                reader.join(300)
                Log.w(TAG, "su 超时（${timeoutMs}ms）：$command")
                val partial = synchronized(output) { output.toString() }
                RootExit(partial.ifBlank { "命令超时（${timeoutMs}ms）已终止" }, -1)
            } else {
                reader.join(500)
                RootExit(synchronized(output) { output.toString() }.trim(), process.exitValue())
            }
        }.getOrElse { t ->
            Log.w(TAG, "su 启动失败：$command ${t.message}")
            null
        }
    }
}
