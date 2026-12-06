package frb.axeron.manager.appmgr

import android.os.Build
import frb.axeron.manager.util.PrivilegeRouter

/**
 * 应用编译（ART / dex2oat）的 **6 种方式**。
 *
 * 来源与依据：
 *  - `speed` / `speed-profile` / `everything` / `verify` 四档来自 Scene（`to1.x()` /
 *    `CompileService.onHandleIntent()`）：命令形如
 *    `cmd package compile [-f] -m <mode> [ -p PRIORITY_INTERACTIVE_FAST ] <pkg>`，
 *    A15+ 额外带 `-p PRIORITY_INTERACTIVE_FAST` 让任务插到交互优先级队列（Scene 原话）。
 *  - [FAST]（quicken）取自 KBattery 的「DEX 编译」里那档「速度非常快」的编译：
 *    只做 quickening（把 dex 指令换成解释器更快的内部形态），不做完整 AOT，
 *    因此秒级~十几秒结束，效果介于「完全不编译」与 `speed` 之间。Android 12+ 才支持。
 *  - [SYSTEM] 取自 KBattery 的「系统编译」：不是针对单个应用，而是整机所有包，
 *    用 `cmd package compile -a` 一次性提交（KBattery 另有挂读 `system_server`
 *    标准输出的实时日志做法，本项目用命令回显代替，避免长期占住特权通道）。
 *
 * 说明：KBattery 把最终命令文本放进了 native 库（`utils/CmdVault.str()` →
 * `libguard.so` 的 `nativeUnveil()`），静态无法取出原文；这里按 AOSP
 * `PackageManagerShellCommand` 的标准参数表对齐，语义与其行为一致。
 */
enum class DexCompileMode(
    /** 界面上的名字。 */
    val title: String,
    /** 一句话说明（给用户看，讲效果与代价，不写实现细节）。 */
    val desc: String,
    /** 传给 `cmd package compile -m` 的模式名；[SYSTEM] 不走单包编译，故为 null。 */
    val artifactMode: String?,
    /** 需要的最低 SDK；低于此值在选择界面里置灰。 */
    val minSdk: Int = 0,
    /** 单次执行超时（毫秒）。everything / 系统编译给的余量最大。 */
    val timeoutMs: Long = 180_000L,
) {
    FAST(
        title = "DEX 快速",
        desc = "只做快速化（quicken），十几秒内结束；提升比不编译明显，但不如全量 AOT",
        artifactMode = "quicken",
        minSdk = 31,
        timeoutMs = 120_000L,
    ),
    SPEED(
        title = "Speed 模式",
        desc = "全量 AOT 编译，冷启动最快，占用空间也最大",
        artifactMode = "speed",
        timeoutMs = 240_000L,
    ),
    PROFILE(
        title = "Speed-profile",
        desc = "只编译基线/云配置里的热点方法，体积小、日常最划算",
        artifactMode = "speed-profile",
        timeoutMs = 180_000L,
    ),
    EVERYTHING(
        title = "Everything 模式",
        desc = "所有方法全部编译，最彻底，耗时可能数分钟",
        artifactMode = "everything",
        timeoutMs = 600_000L,
    ),
    VERIFY(
        title = "重置校验",
        desc = "清空已有编译产物，回到「仅校验」状态；编译后应用异常时可用来复原",
        artifactMode = "verify",
        timeoutMs = 120_000L,
    ),
    SYSTEM(
        title = "系统编译",
        desc = "对整个系统的全部应用提交一次编译（不是只编这一个），耗时很长",
        artifactMode = null,
        timeoutMs = 900_000L,
    ),
}

/**
 * 编译命令的拼装与执行。
 *
 * 一律通过 [PrivilegeRouter.exec] 下发，因此**通道由用户的身份选择决定**：
 * 选了 root 就是 root(uid 0)，选了 ADB 就是 shell(2000)——
 * `cmd package compile` 与 `pm delete-dexopt` 在 shell 身份下即可执行，不需要 root。
 */
object DexCompileOps {

    /** A15（SDK 35）起 AOSP 接受该优先级参数；更低的版本传了会被拒绝，故按版本拼。 */
    private const val PRIORITY_ARG = "-p PRIORITY_INTERACTIVE_FAST"

    private fun priorityArg(): String = if (Build.VERSION.SDK_INT > 34) PRIORITY_ARG else ""

    /** 该方式在当前系统版本上是否可用。 */
    fun available(mode: DexCompileMode): Boolean = Build.VERSION.SDK_INT >= mode.minSdk

    /**
     * 生成完整命令（同时用于「先展示再执行」，让用户能看见到底跑了什么）。
     *
     * @param force 勾选「强制重新编译」时为 true → 追加 `-f`（忽略已有产物）。
     */
    fun command(mode: DexCompileMode, pkg: String, force: Boolean): String {
        val forceArg = if (force) "-f " else ""
        val modeArg = mode.artifactMode
        return if (modeArg == null) {
            // 系统编译：整机所有包，只能按应用逐个编译的等价写法 **不支持** 加包名。
            "cmd package compile ${forceArg}-a -m speed"
        } else {
            val prio = priorityArg()
            val prioSuffix = if (prio.isEmpty()) "" else " $prio"
            "cmd package compile ${forceArg}-m $modeArg$prioSuffix $pkg"
        }
    }

    /** 一次编译的执行结果（含实际使用的通道，便于界面标注「用的是 root 还是 shell」）。 */
    data class Outcome(
        val command: String,
        val channel: String,
        val ok: Boolean,
        val code: Int,
        val output: String,
    )

    /**
     * 执行一次编译。
     *
     * 注意：这里**不抛异常**，所有失败都折成 [Outcome.ok] = false + 可读文本，
     * 让界面永远能把结果贴出来（编译类操作最常见的问题就是「点了没反应」）。
     */
    suspend fun run(mode: DexCompileMode, pkg: String, force: Boolean): Outcome {
        val cmd = command(mode, pkg, force)
        val channel = PrivilegeRouter.channelLabel()
        val result = PrivilegeRouter.exec(cmd, mode.timeoutMs)
        val text = buildString {
            if (result.out.isNotBlank()) append(result.out.trim())
            if (result.err.isNotBlank()) {
                if (isNotEmpty()) append('\n')
                append(result.err.trim())
            }
            if (isEmpty()) {
                append(
                    if (result.ok) "（命令已执行完成，系统未输出内容）"
                    else "（命令执行失败，exit=${result.code}）"
                )
            }
        }
        return Outcome(cmd, channel, result.ok, result.code, text)
    }
}
