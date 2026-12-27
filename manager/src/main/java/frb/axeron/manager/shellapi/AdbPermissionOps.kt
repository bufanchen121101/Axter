package frb.axeron.manager.shellapi

import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import frb.axeron.manager.util.PrivilegeRouter

/**
 * 【v1.6.6】ADB 权限的读取与设置。
 *
 * 通道规则：
 *  - ADB 身份：PrivilegeRouter.exec() 走 ADB（uid 2000）；
 *  - ROOT / ROOT_SHELL：走 root 通道（su 或由 root 拉起的 server）。
 * 系统保护级别是否会接受这次变更由服务端决定；失败时如实返回，不假装成功。
 */
object AdbPermissionOps {

    data class Outcome(val ok: Boolean, val message: String)

    fun isGranted(context: Context, pkg: String, item: AdbPermissionCatalog.Item): Boolean {
        if (item.appOp != null) {
            val mode = runCatching {
                val uid = context.packageManager.getPackageUid(pkg, 0)
                val op = appOpOf(item.permission) ?: return@runCatching AppOpsManager.MODE_DEFAULT
                val am = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
                    ?: return@runCatching AppOpsManager.MODE_DEFAULT
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    am.unsafeCheckOpNoThrow(op, uid, pkg)
                } else {
                    @Suppress("DEPRECATION")
                    am.checkOpNoThrow(op, uid, pkg)
                }
            }.getOrDefault(AppOpsManager.MODE_DEFAULT)
            return mode == AppOpsManager.MODE_ALLOWED
        }
        return runCatching {
            context.packageManager.checkPermission(item.permission, pkg) ==
                    PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    /**
     * 授予/撤销一条权限。无论命令 exit code 如何，都回读真实状态后判定 ok。
     */
    suspend fun set(
        context: Context,
        pkg: String,
        item: AdbPermissionCatalog.Item,
        grant: Boolean
    ): Outcome {
        val channel = PrivilegeRouter.channel()
        if (channel == PrivilegeRouter.Channel.NONE) {
            return Outcome(false, "${item.shortName}：没有可用的 ADB/Root 通道")
        }
        val command = if (item.appOp != null) {
            "appops set --uid ${quote(pkg)} ${item.appOp} ${if (grant) "allow" else "default"}"
        } else {
            "pm ${if (grant) "grant" else "revoke"} ${quote(pkg)} ${item.permission}"
        }
        val r = PrivilegeRouter.exec(command, timeoutMs = 45_000L)
        val actual = isGranted(context, pkg, item)
        if (actual == grant) {
            val name = PrivilegeRouter.channelLabel(channel)
            return Outcome(true, "${item.shortName}：已${if (grant) "授予" else "撤销"}（$name）")
        }
        val first = (r.err + "\n" + r.out).lineSequence()
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            .orEmpty()
        return Outcome(
            false,
            "${item.shortName}：可能无法生效" + if (first.isBlank()) "" else "（$first）"
        )
    }

    private fun appOpOf(permission: String): String? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            AppOpsManager.permissionToOp(permission)
        } else {
            val method = AppOpsManager::class.java
                .getMethod("permissionToOp", String::class.java)
            method.invoke(null, permission) as? String
        }
    }.getOrNull()

    private fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}
