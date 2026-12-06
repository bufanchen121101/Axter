package frb.axeron.manager.appmgr

import android.content.Context
import android.content.Intent
import android.util.Log
import frb.axeron.manager.util.PrivilegeRouter

/**
 * 从一个包名**打开这个应用**。
 *
 * 三级链路，逐级降级（前一级失败才走下一级，避免无谓地占特权通道）：
 *
 * 1. **本机直启**：`getLaunchIntentForPackage` + `startActivity`。
 *    这是最正常、最快的一条路，不需要任何权限。
 * 2. **特权 `am start`**：先用 `cmd package resolve-activity --brief <pkg>`
 *    问出真正的入口组件，再 `am start -n <组件>`。
 *    走 [PrivilegeRouter.exec]，所以**用户选 root 就是 root(uid 0)，
 *    选 ADB 就是 shell(2000)**——root 优先由路由自己保证，这里不写死身份。
 *    这一路能救回两类应用：被系统判为「不可见」的、以及跨用户/工作资料的。
 * 3. **特权 `monkey`**：最后兜底，只发一条 LAUNCHER 类别的随机事件。
 *
 * 全部失败时会返回「应用可能被冻结或隐藏」的提示——这是实际最常见的失败原因，
 * 比抛一个 `ActivityNotFoundException` 对用户有用得多。
 */
object AppQuickLaunch {

    private const val TAG = "AppQuickLaunch"

    /** 一次启动尝试的结果。 */
    data class Outcome(
        /** 是否真的启动成功。 */
        val ok: Boolean,
        /** 给用户看的一句话（成功带通道，失败带原因）。 */
        val message: String,
    )

    /**
     * 启动 [pkg]。
     *
     * 不抛异常：所有失败都折成 [Outcome.ok] = false 的可读文本，
     * 界面只需要弹一个小提示，不需要 try/catch。
     */
    suspend fun launch(context: Context, pkg: String): Outcome {
        if (pkg.isBlank()) return Outcome(false, "包名为空")

        // ① 本机直启
        val direct = runCatching {
            val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            if (intent == null) {
                false
            } else {
                intent.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                )
                context.startActivity(intent)
                true
            }
        }.getOrElse {
            Log.w(TAG, "direct launch failed: $pkg", it)
            false
        }
        if (direct) return Outcome(true, "已启动")

        // ② 特权 am start（先问入口组件）
        val resolved = resolveComponent(pkg)
        if (resolved != null) {
            val r = PrivilegeRouter.exec("am start -n $resolved", 20_000L)
            val text = (r.out + "\n" + r.err)
            val failed = !r.ok || text.contains("Error", ignoreCase = true) ||
                    text.contains("Exception", ignoreCase = true)
            if (!failed) {
                return Outcome(true, "已启动（${PrivilegeRouter.channelLabel()}）")
            }
            Log.w(TAG, "am start failed: $text")
        }

        // ③ monkey 兜底
        val monkey = PrivilegeRouter.exec(
            "monkey -p $pkg -c android.intent.category.LAUNCHER 1",
            20_000L,
        )
        if (monkey.ok && !monkey.err.contains("No activities found", ignoreCase = true)) {
            return Outcome(true, "已启动（${PrivilegeRouter.channelLabel()}）")
        }

        val detail = when {
            resolved == null -> "找不到启动入口"
            monkey.err.isNotBlank() -> monkey.err.trim().lineSequence().first()
            else -> "启动被系统拒绝"
        }
        return Outcome(false, "无法启动：$detail。若已冻结或隐藏，请先解冻再试")
    }

    /**
     * 问系统这个包的**入口组件**（形如 `com.example/.MainActivity`）。
     *
     * `resolve-activity --brief` 会把结果打在最后一行，前面是 `priority=0` 之类的噪声；
     * 因此这里只认「含 `/` 且不是日志行」的最后一行。取不到就返回 null。
     */
    private suspend fun resolveComponent(pkg: String): String? {
        val r = PrivilegeRouter.exec("cmd package resolve-activity --brief $pkg", 15_000L)
        if (r.out.isBlank()) return null
        return r.out.lineSequence()
            .map { it.trim() }
            .filter { it.contains('/') && !it.startsWith("package:", ignoreCase = true) }
            .lastOrNull()
    }
}
