package frb.axeron.server.shellapi

import frb.axeron.server.util.Logger

/**
 * 【v1.6.4 · Shell API 授权管理】统一强制点（挂在 server 侧）。
 *
 * 所有经 Axeron 服务网关的工作模式（ADB / root 服务）共用这一套判定：
 *
 *  1. 显式禁止永远生效：策略里列了 `shell:<func>`（精确 / 通配）→ 拒绝；
 *  2. 授权协商类（[ShellApiCatalog.NEGOTIATION]）→ 放行：软件还没被授权时必须能
 *     走完「申请权限」流程；
 *  3. 没有策略 / 策略未授权（granted=false）→ 拒绝（取代旧的
 *     `clientRecord == null → 放行`）；
 *  4. 目录外的 API 且该策略配置过名单 → fail-closed 拒绝（新增 API 漏加目录时不会放行）。
 *
 * 管理器自身与服务自身（uid 相同 / manager uid）在调用方（Service）里已经提前放行，
 * 不会走到这里。
 */
object ShellPolicyEnforcer {

    private val LOGGER = Logger("ShellPolicy")

    /**
     * @param func   与 `enforceCallingPermission("<func>")` 一致的 API 名
     * @param policy 该调用方 uid 的策略（null = 没有记录）
     * @throws SecurityException 判定为拒绝时抛出（与「无权限」表现一致）
     */
    @JvmStatic
    fun enforce(func: String, policy: ShellClientPolicy?) {
        val apiId = ShellApiCatalog.apiId(func)

        // 1) 显式禁止（即使已授权也生效）。
        if (policy != null && policy.isDenied(apiId)) {
            LOGGER.w("shell API forbidden: %s uid=%d", apiId, policy.uid)
            throw SecurityException(
                "Permission Denial: shell API '$func' is forbidden for uid ${policy.uid}"
            )
        }

        // 2) 授权协商类 API：不受 granted 约束。
        if (ShellApiCatalog.NEGOTIATION.contains(func)) {
            return
        }

        // 3) 未授权（无策略 / granted=false）→ 拒绝。
        if (policy == null || !policy.granted) {
            LOGGER.w(
                "shell API requires permission: %s uid=%d",
                apiId,
                policy?.uid ?: -1
            )
            throw SecurityException(
                "Permission Denial: shell API '$func' requires permission"
            )
        }

        // 3.5) transactRemote 是「任意 binder 转发」，能绕过其它逐 API 名单，
        //      默认禁止，必须由策略显式允许（allowBinderTransact）。
        if (func == "transactRemote" && !policy.allowBinderTransact) {
            LOGGER.w("shell API transactRemote not allowed by policy: uid=%d", policy.uid)
            throw SecurityException(
                "Permission Denial: shell API 'transactRemote' is disabled for uid ${policy.uid}"
            )
        }

        // 4) 目录外的 API：有策略时 fail-closed。
        if (!ShellApiCatalog.isKnown(func) && policy.deniedApis.isNotEmpty()) {
            LOGGER.w("uncovered shell API with policy: %s uid=%d", apiId, policy.uid)
            throw SecurityException(
                "Permission Denial: shell API '$func' is not covered by the catalog"
            )
        }
    }
}
