package frb.axeron.manager.owner

/**
 * 【v1.6.5 · DO API 名单】`cmd:` 命令与 `dpm:` 方法的等价别名表。
 *
 * 背景：`cmd:`（[DeviceOwnerPrivilege] 命令表）与 `dpm:`（直接反射 DevicePolicyManager 方法）
 * 是两套独立 api id，同一能力会有两个 id：
 *  - 禁 `cmd:suspend` 却挡不住 Dhizuku 的 `dpm:setPackagesSuspended(...)`；
 *  - 禁 `dpm:setApplicationHidden(...)` 却挡不住 `axeron-dpm hide`。
 *
 * 这里把「命令实际调用的 DPM 方法」登记下来，[DoApiDenyStore] 判定时双向展开：
 *  - 勾了 `cmd:xxx` → 等价的 `dpm:` 方法一并被禁；
 *  - 勾了 `dpm:xxx(...)` → 等价的 `cmd:` 命令一并被禁。
 *
 * 没有 DPM 等价物的命令（force-stop / uninstall / mount / chmod / chown / insmod / rmmod）
 * 不在此表里，只按 `cmd:` 自身判定。
 */
object DoCommandAliases {

    /** cmd 名 → 它实际调用的 DPM 方法名集合（可多个，如 restore 同时用两个接口）。 */
    private val CMD_TO_DPM: Map<String, Set<String>> = mapOf(
        "hide" to setOf("setApplicationHidden"),
        "unhide" to setOf("setApplicationHidden"),
        "suspend" to setOf("setPackagesSuspended"),
        "unsuspend" to setOf("setPackagesSuspended"),
        "unsuspend_unhide_enable" to setOf("setPackagesSuspended", "setApplicationHidden"),
        "set-anim" to setOf("setGlobalSetting"),
        "set-global" to setOf("setGlobalSetting"),
        "set-secure" to setOf("setSecureSetting"),
        "cleardata" to setOf("clearApplicationUserData"),
        "grant" to setOf("setPermissionGrantState"),
        "deny" to setOf("setPermissionGrantState"),
        "block-uninstall" to setOf("setUninstallBlocked"),
        "unblock-uninstall" to setOf("setUninstallBlocked"),
        "reboot" to setOf("reboot"),
        "locknow" to setOf("lockNow"),
        "org-name" to setOf("setOrganizationName"),
        "lock-task" to setOf("setLockTaskPackages"),
        "camera" to setOf("setCameraDisabled"),
        "keyguard" to setOf("setKeyguardDisabled"),
        "statusbar" to setOf("setStatusBarDisabled"),
        "user-restrict" to setOf("addUserRestriction"),
        "clear-user-restrict" to setOf("clearUserRestriction"),
        "install-apps" to setOf("addUserRestriction", "clearUserRestriction"),
        "wipe" to setOf("wipeData"),
    )

    /** DPM 方法名 → 调用它的 cmd 命令集合（反向表，构造时生成）。 */
    private val DPM_TO_CMD: Map<String, Set<String>> = run {
        val out = HashMap<String, MutableSet<String>>()
        for ((cmd, methods) in CMD_TO_DPM) {
            for (m in methods) {
                var set = out[m]
                if (set == null) {
                    set = LinkedHashSet()
                    out[m] = set
                }
                set.add(cmd)
            }
        }
        out
    }

    /** 全部有 DPM 等价物的 cmd 名。 */
    val ALL_CMDS: Set<String> = CMD_TO_DPM.keys

    /** `cmd:xxx` 对应的 DPM 方法名（没有等价物返回空集合）。 */
    fun dpmMethodsOfCmd(cmd: String): Set<String> =
        CMD_TO_DPM[cmd.removePrefix("cmd:")] ?: emptySet()

    /** DPM 方法名对应的 cmd 名（没有对应命令返回空集合）。 */
    fun cmdsOfDpmMethod(method: String): Set<String> =
        DPM_TO_CMD[method.rmPrefix()] ?: emptySet()

    private fun String.rmPrefix(): String = substringBefore('(')
}
