package frb.axeron.manager.appmgr

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import frb.axeron.api.AxeronRuntimeLog
import frb.axeron.manager.util.PrivilegeRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 「恢复」功能的**执行层**：把一条 [RestoreEntry] 真正还原回去。
 *
 * 条目来源有两类（合并逻辑在 [AppRestoreViewModel]）：
 *  - 系统实时扫描到的「当前用户已卸载 / 被隐藏」应用（[UninstalledApps]），
 *    kind 为 [RestoreKind.UNRECORDED]，或继承历史记录里的方式；
 *  - 记录里那些系统里彻底看不见的挂载型条目（[RestoreKind.ROOT_MOUNT]）。
 *
 * ## 分派口径（用户定稿，严格按主页身份）
 *
 * | 当前身份 | 用户级（ADB_USER / DO_USER / ROOT_USER / UNRECORDED） | 挂载级（ROOT_MOUNT） |
 * |---|---|---|
 * | [PrivilegeRouter.Identity.ADB] | uid 2000 执行 `pm unhide/enable/unsuspend` + `pm install-existing` | **拒绝**：uid 2000 读不到 `/data/adb`，提示切 root |
 * | [PrivilegeRouter.Identity.ROOT] | `su -c` 同一串命令 | `su -c` 删除模块内屏蔽条目 |
 * | [PrivilegeRouter.Identity.ROOT_SHELL] | server（root）执行，必要时 `su` 兜底 | 同上 |
 *
 * ## 为什么用户级恢复是一串命令
 *
 * 「ADB + 当前用户」「DO + 特殊接口 + 当前用户」「root + 当前用户」这三种卸载，
 * 系统里留下的状态是同一个：**包仍存在，只是对当前用户处于未安装**；
 * `pm hide` 留下的是「不可见」，包同样查得到。Scene 的「应用找回」
 * （`ActivityAppRetrieve#u / #v`）对两者统一用四步恢复：
 * `pm unhide` → `pm enable` → `pm unsuspend` → `pm install-existing`，本实现逐步照抄。
 *
 *  - 真正把包装回的是最后一条：AOSP `PackageManagerShellCommand#runInstallExisting`
 *    （android15-release，1972-2030 行）→ `installExistingPackageAsUser(...)`，
 *    成功返回 0；包真的不存在时返回 1 并打印 `Package ... doesn't exist`；
 *  - 前三条解除隐藏 / 停用 / 挂起，对普通卸载是空操作。它们需要 MANAGE_USERS，
 *    shell(2000) 在部分 ROM 上拿不到，因此输出全部丢弃、失败不影响装回；
 *  - 三个子命令都支持 `--user`（AOSP 帮助文本：`unhide [--user USER_ID] PACKAGE_OR_COMPONENT`、
 *    `suspend/unsuspend [--user USER_ID] PACKAGE...`、`install-existing ... [--user USER_ID]`）。
 *
 * ## 为什么挂载级恢复必须重启
 *
 * Magisk magic mount / KernelSU·APatch 的 overlayfs 都在开机阶段建立，
 * 三家都**没有运行期卸载单个模块条目**的可靠接口（前一轮已逐源码确认）。
 * 因此这里只删除屏蔽条目并明确告知「重启后生效」，不假装立刻恢复。
 */
object AppRestoreOps {

    /** 一次恢复的结果。 */
    data class Outcome(
        val ok: Boolean,
        val message: String,
        /** 挂载级恢复需要重启才生效。 */
        val needReboot: Boolean = false,
    )

    /** 当前恢复模式（给弹窗与页面顶部展示）。 */
    fun modeLabel(): String = when (PrivilegeRouter.selectedIdentity()) {
        PrivilegeRouter.Identity.ADB -> "ADB 模式 · shell(uid 2000)"
        PrivilegeRouter.Identity.ROOT -> "Root 模式 · su(uid 0)"
        PrivilegeRouter.Identity.ROOT_SHELL -> "Root-shell 模式 · server root(uid 0)"
    }

    /** 该模式会用什么命令恢复（弹窗里如实告知用户）。 */
    fun modeDetail(): String = when (PrivilegeRouter.selectedIdentity()) {
        PrivilegeRouter.Identity.ADB ->
            "以 uid 2000 执行 pm install-existing（不会借用 root）"
        PrivilegeRouter.Identity.ROOT ->
            "以 su 取得 uid 0 执行；系统挂载型会删除模块内屏蔽条目"
        PrivilegeRouter.Identity.ROOT_SHELL ->
            "交给由 root 拉起的 server 执行；server 不是 root 时回落 su"
    }

    /**
     * 这条记录在当前身份下能否恢复。
     *
     * @return 第一个值=可行，第二个值=不可行时的原因（可行时为空串）
     */
    fun canRestore(entry: RestoreEntry): Pair<Boolean, String> {
        if (!entry.pkg.matches(Regex("[A-Za-z0-9_.]+"))) {
            return false to "包名不合法"
        }
        if (entry.kind != RestoreKind.ROOT_MOUNT) return true to ""
        // 挂载型：必须真的能拿到 root 身份（server 是 root，或本机已授权 root）
        val identity = PrivilegeRouter.selectedIdentity()
        if (identity == PrivilegeRouter.Identity.ADB) {
            return false to "系统挂载型需要在 Root / Root-shell 模式下恢复（ADB 无权访问 /data/adb/modules）"
        }
        val rootReady = PrivilegeRouter.isServerRoot() || PrivilegeRouter.isRootGranted()
        if (!rootReady) {
            return false to "系统挂载型需要 root 权限，当前既没有 root server 也没有已授权的 su"
        }
        if (entry.modulePath.isNullOrBlank()) {
            return false to "记录缺少模块路径，无法定位屏蔽条目"
        }
        return true to ""
    }

    /**
     * 该应用**当前用户**是否已经装回（决定恢复是否成功、以及卡片是否标「已恢复」）。
     *
     * 不能用 [frb.axeron.manager.util.InstalledApps.isInstalled]：那个口径是
     * 「APK 文件还在就算装」，对「用户级卸载」仍返回 true（它的用途是识别被 hide 的包）。
     * 这里要的是 `ApplicationInfo.FLAG_INSTALLED`（对该用户已安装）这一位。
     */
    fun isInstalledForUser(context: Context, pkg: String): Boolean = runCatching {
        val info = context.packageManager
            .getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
        (info.flags and ApplicationInfo.FLAG_INSTALLED) != 0
    }.getOrDefault(false)

    /** 执行恢复。 */
    suspend fun restore(context: Context, entry: RestoreEntry): Outcome =
        withContext(Dispatchers.IO) {
            val allowed = canRestore(entry)
            if (!allowed.first) return@withContext Outcome(false, allowed.second)
            AxeronRuntimeLog.i(
                "Restore",
                "begin pkg=${entry.pkg} kind=${entry.kind} mode=${modeLabel()}",
            )
            val outcome = when (entry.kind) {
                RestoreKind.ROOT_MOUNT -> restoreMount(context, entry)
                else -> restoreUser(context, entry)
            }
            AxeronRuntimeLog.i(
                "Restore",
                "end pkg=${entry.pkg} ok=${outcome.ok} msg=${outcome.message}",
            )
            outcome
        }

    // ======================================================================
    // ① 用户级：pm install-existing
    // ======================================================================

    private suspend fun restoreUser(context: Context, entry: RestoreEntry): Outcome {
        val serial = entry.userSerial
        // 命令顺序照 Scene 的「应用找回」（ActivityAppRetrieve#u / #v）：
        //   先解除隐藏 / 停用 / 挂起，再 install-existing 装回。
        // 对「本来就没被 hide / suspend」的普通卸载，前三条是空操作；
        // 它们需要 MANAGE_USERS，而 shell(2000) 在部分 ROM 上拿不到 ——
        // 所以一律把输出丢掉，失败不影响最后一条真正的恢复动作。
        val cmd = buildString {
            append("pm unhide --user $serial ${entry.pkg} >/dev/null 2>&1; ")
            append("pm enable --user $serial ${entry.pkg} >/dev/null 2>&1; ")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                append("pm unsuspend --user $serial ${entry.pkg} >/dev/null 2>&1; ")
            }
            append("pm install-existing --user $serial ${entry.pkg}")
        }
        val r = when (PrivilegeRouter.selectedIdentity()) {
            // ADB 模式：强制真实 uid 2000（execAsShell 内部保证，不借用 root server）
            PrivilegeRouter.Identity.ADB -> PrivilegeRouter.execAsShell(cmd, 60_000L)
            PrivilegeRouter.Identity.ROOT -> PrivilegeRouter.execAsRoot(cmd, 60_000L)
            // root-shell：server 是 root 就由它执行；否则 exec 内部回落 su
            PrivilegeRouter.Identity.ROOT_SHELL -> PrivilegeRouter.exec(cmd, 60_000L)
        }

        // 回读校验：install-existing 是异步的，给它最多 1.2 秒
        var installed = isInstalledForUser(context, entry.pkg)
        var tries = 0
        while (!installed && tries < 4) {
            delay(300L)
            installed = isInstalledForUser(context, entry.pkg)
            tries++
        }

        if (installed) {
            AppRestoreStore.remove(context, entry.pkg)
            return Outcome(true, "已恢复「${entry.label}」")
        }

        val text = (r.out + "\n" + r.err).lineSequence()
            .firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val reason = text.ifBlank { "系统无输出（exit=${r.code}）" }
        // AOSP 在包真的不存在时给的原文，翻译成人话
        val friendly = if (reason.contains("doesn't exist") || reason.contains("not exist")) {
            "系统里已找不到这个包（可能已被彻底卸载或系统版本已变），无法恢复"
        } else {
            "恢复失败（${modeLabel()}）：$reason"
        }
        return Outcome(false, friendly)
    }

    // ======================================================================
    // ② 挂载级：删除 systemless 模块里的屏蔽条目
    // ======================================================================

    private suspend fun restoreMount(context: Context, entry: RestoreEntry): Outcome {
        val rel = entry.modulePath.orEmpty()
        // 只允许「/system/...」这种模块内相对路径，且不许出现 ..
        if (!rel.startsWith("/system/") || rel.contains("..")) {
            return Outcome(false, "模块路径异常：$rel")
        }
        val moduleRoot = "/data/adb/modules/${AppExtraOps.DEBLOAT_MODULE_ID}"
        val target = moduleRoot + rel

        val cmd = buildString {
            append("rm -f \"$target\" 2>/dev/null; ")
            // 逐级清掉因此变空的父目录（最多向上 3 层，避免误删 system/product 这类骨架）
            append("for i in 1 2 3; do ")
            append("d=\$(dirname \"$target\"); ")
            append("[ -d \"\$d\" ] || break; ")
            append("if [ -z \"\$(ls -A \"\$d\" 2>/dev/null)\" ]; then rmdir \"\$d\" 2>/dev/null; ")
            append("target=\"\$d\"; else break; fi; done; ")
            // 模块里已无任何挂载文件 → 整个模块目录删除（下次开机不再建立挂载）
            append("if [ -d \"$moduleRoot\" ]; then ")
            append("n=\$(find \"$moduleRoot/system\" -type f 2>/dev/null | wc -l); ")
            append("if [ \"\$n\" = \"0\" ]; then rm -rf \"$moduleRoot\"; fi; fi; ")
            // 顺手把「当前用户装回 + 解除禁用」也做了。屏蔽还在生效时 pm 看不到这个包，
            // 这一步会失败（无副作用）；重启后如果真的仍缺失，用户可以再点一次恢复。
            append("pm install-existing --user ${entry.userSerial} ${entry.pkg} >/dev/null 2>&1; ")
            append("pm enable --user ${entry.userSerial} ${entry.pkg} >/dev/null 2>&1; ")
            append("echo AXT_RESTORE_DONE")
        }

        val r = when (PrivilegeRouter.selectedIdentity()) {
            PrivilegeRouter.Identity.ADB ->
                return Outcome(false, "系统挂载型需要在 Root / Root-shell 模式下恢复")
            PrivilegeRouter.Identity.ROOT -> PrivilegeRouter.execAsRoot(cmd, 60_000L)
            PrivilegeRouter.Identity.ROOT_SHELL -> PrivilegeRouter.exec(cmd, 60_000L)
        }

        if (!r.out.contains("AXT_RESTORE_DONE")) {
            val text = (r.out + "\n" + r.err).lineSequence()
                .firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            return Outcome(
                false,
                "删除屏蔽条目失败（${modeLabel()}）：" +
                        text.ifBlank { "系统无输出（exit=${r.code}）" },
            )
        }

        // 删除条目后，包要等重启才会重新出现在系统里；记录可以立刻清掉
        AppRestoreStore.remove(context, entry.pkg)
        return Outcome(
            ok = true,
            message = "已移除「${entry.label}」的系统挂载屏蔽，重启后恢复",
            needReboot = true,
        )
    }
}