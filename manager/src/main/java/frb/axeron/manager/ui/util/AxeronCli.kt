package frb.axeron.manager.ui.util

import android.util.Log
import com.topjohnwu.superuser.Shell
import frb.axeron.Axerish
import frb.axeron.manager.util.PrivilegeRouter

private const val TAG = "AxeronCli"

/** `sh <axrun>`：交给 Axeron server 执行，身份 = server 身份（由拉起它的进程决定）。 */
private fun axrunCommand(): String = "sh ${Axerish.axrun_path.absolutePath}"

/** `su [--mount-master]`：uid 0 直接执行。 */
private fun suCommand(globalMnt: Boolean): String = buildString {
    append("su")
    if (globalMnt) append(" --mount-master")
}

/**
 * 构建 libsu 的默认 shell。
 *
 * 【Root 接入 · 按权限选通道】
 *  - **root 身份**：直接 `su`，所有经 libsu 执行的命令都是 uid 0
 *    （与 KernelSU / Magisk 官方 app 的做法一致：授予了 root 就用 root 跑，
 *    而不是先去试一次未必有特权的通道）；
 *  - **root-shell 身份**：交给 axrun（server 本身是 root，等价 uid 0）；
 *    server 不是 root 或不可用时退回 `su`；
 *  - **ADB 身份**：**只允许真实 uid 2000 的通道** —— 走 axrun（server 为 shell 时
 *    才是 2000）。不再拼 `|| su` 兜底：那条兜底会在 axrun 起不来时静默变成 uid 0，
 *    与「ADB 身份必须是 shell」冲突。server 本身是 root 时 axrun 也会是 uid 0，
 *    因此这种情况改用 `sh`（本应用 uid），宁可让命令因权限不足如实失败。
 *
 * 之所以要区分，是因为 `axrun` 只要跑得起来就永远不会落到 `su`：
 * 在「既装 Shizuku 又有 root」的设备上，旧写法会一直拿到 uid 2000，
 * 表现为「用 root 激活了，但命令还是 shell 在跑」。
 */
fun createShellBuilder(globalMnt: Boolean = false): Shell.Builder {
    return Shell.Builder.create().run {
        val cmd = when {
            // ① root：su 直接执行（原行为）
            PrivilegeRouter.selectedIdentity() == PrivilegeRouter.Identity.ROOT &&
                    PrivilegeRouter.isRootGranted() -> suCommand(globalMnt)

            // ② root-shell：server 是 root 就交给它；否则退回 su
            PrivilegeRouter.selectedIdentity() == PrivilegeRouter.Identity.ROOT_SHELL ->
                if (PrivilegeRouter.isServerRoot()) axrunCommand()
                else if (PrivilegeRouter.isRootGranted()) suCommand(globalMnt)
                else axrunCommand()

            // ③ ADB：只走 uid 2000。server 是 root 时 axrun 不可用，退到本应用 uid。
            else -> if (PrivilegeRouter.isServerRoot()) "sh" else axrunCommand()
        }
        setCommands("sh", "-c", cmd)
    }
}

fun createShell(globalMnt: Boolean = false): Shell {
    return runCatching {
        createShellBuilder(globalMnt).build()
    }.getOrElse { e ->
        Log.w(TAG, "su failed: ", e)
        // 【v1.5.1】ADB 身份不允许回退到 su —— 那会把身份从 shell 变成 uid 0。
        if (PrivilegeRouter.selectedIdentity() == PrivilegeRouter.Identity.ADB) {
            val cmd = if (PrivilegeRouter.isServerRoot()) "sh" else axrunCommand()
            Shell.Builder.create().apply {
                if (globalMnt) setFlags(Shell.FLAG_MOUNT_MASTER)
                setCommands("sh", "-c", cmd)
            }.build()
        } else {
            // 【修复 · 兜底分支会二次弹 root，且 build() 失败会直接抛穿】
            // 旧实现这里用的是「默认 builder」= 又去执行一次 su。root 不可用时
            // libsu 的 build() 会抛 IOException，异常从 createShell 传出去，
            // 调用方没有 try/catch，表现为直接崩溃。
            // 兜底改成「本应用 uid 的 sh」：一定起得来，最差只是权限不足。
            val shBuilder = Shell.Builder.create().apply {
                if (globalMnt) setFlags(Shell.FLAG_MOUNT_MASTER)
                setCommands("sh")
            }
            runCatching { shBuilder.build() }.getOrElse { t ->
                Log.w(TAG, "fallback sh shell failed: ", t)
                Shell.Builder.create().setCommands("sh").build()
            }
        }
    }
}

inline fun <T> withNewShell(
    globalMnt: Boolean = false,
    block: Shell.() -> T
): T {
    return createShell(globalMnt).use(block)
}