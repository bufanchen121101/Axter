package frb.axeron.server.shellapi

/**
 * 【v1.6.4 · Shell API 授权管理】【v1.6.5 · 动态枚举】客户端可调用的 shell API 目录。
 *
 * API id = `shell:<func>`，`<func>` 就是服务端 `enforceCallingPermission("<func>")`
 * 里的那个字符串（与 AIDL 方法名一一对应）。
 *
 * 约定：
 *  - [CLIENT_APIS] 是「外部客户端（第三方 App）」能调到的全部入口，**从 AIDL 接口反射枚举**，
 *    不再手写固定列表：
 *      · `frb.axeron.server.IAxeronService`  —— Axeron 网关（IAxeronService 全部方法）；
 *      · `moe.shizuku.server.IShizukuService` —— `getShizukuService()` 拿到的二级 Binder，
 *        它对外可调的方法（getVersion / getUid / getSELinuxContext …）同样要列入目录；
 *    AIDL 里新增方法会自动出现在目录里，不会再「漏项」。
 *  - [MANAGER_ONLY] 是只有管理器 / 服务自身能调的入口（由 `enforceManagerPermission` 保护），
 *    不进客户端目录，避免误判为「目录缺失」。
 *  - [NEGOTIATION] 是授权协商 / 自检类 API：软件还没拿到授权时也必须能调，
 *    否则它永远走不到「申请权限」这一步（attachApplication → checkSelfPermission →
 *    requestPermission → 管理端弹窗；Shizuku 客户端还会先问 getVersion / getUid）。
 */
object ShellApiCatalog {

    /** 授权协商 / 自检类 API：未授权时也必须放行（只受显式禁止名单约束）。 */
    val NEGOTIATION: Set<String> = setOf(
        // 授权申请流程（Shizuku / Axeron 客户端都先走这几步）
        "attachApplication",
        "requestPermission",
        "checkSelfPermission",
        "shouldShowRequestPermissionRationale",
        // 客户端在 attach 之前就要问的服务端身份信息（只读、无副作用）
        "getVersion",
        "getUid",
        "getSELinuxContext",
    )

    /** 只有管理器能调用的入口（由 enforceManagerPermission 保护）。 */
    val MANAGER_ONLY: Set<String> = setOf(
        "attachUserService",
        "exit",
        "dispatchPermissionConfirmationResult",
        "getFlagsForUid",
        "updateFlagsForUid",
        "dispatchPackageChanged",
        "isHidden",
        "setShellClientPolicy",
        "getShellClientPolicy",
        "getShellClientPolicies",
    )

    /**
     * 不是 AIDL 声明方法、但同样是客户端可调用的网关入口：
     *  - `transactRemote`：`onTransact` 里的自定义事务（Binder 转发）；
     *  - `getApplications`：Shizuku 兼容的自定义事务（列应用）。
     */
    private val EXTRA_CLIENT: List<String> = listOf("transactRemote", "getApplications")

    /** 反射枚举的 AIDL 接口（一级网关 + Shizuku 兼容二级 Binder）。 */
    private val INTERFACES: List<String> = listOf(
        "frb.axeron.server.IAxeronService",
        "moe.shizuku.server.IShizukuService",
    )

    /** AIDL / IInterface 自带的内部方法，不是客户端 API。 */
    private val INTERNAL: Set<String> = setOf(
        "asBinder",
        "getInterfaceVersion",
        "getInterfaceHash",
    )

    /** 反射整体不可用时的兜底目录（保持与旧版手写列表一致，避免目录为空 → 全部 fail-closed）。 */
    private val FALLBACK_CLIENT: List<String> = listOf(
        "getFileService",
        "getServerInfo",
        "getPackages",
        "getPlugins",
        "getPluginById",
        "isFirstInit",
        "getShizukuService",
        "enableShizukuService",
        "getEnvironment",
        "setNewEnvironment",
        "getSystemProperty",
        "setSystemProperty",
        "addUserService",
        "removeUserService",
        "newProcess",
        "checkPermission",
    )

    /** 客户端（第三方软件）可调用的 API 全量目录（反射枚举 + 固定补充项，已去重排序）。 */
    val CLIENT_APIS: List<String> = buildClientApis()

    /** 客户端 API 集合（判定用）。 */
    val ALL: Set<String> = LinkedHashSet(CLIENT_APIS)

    /** API id 前缀。 */
    const val API_PREFIX = "shell:"

    /** 目录里是否有这个方法。 */
    fun isKnown(func: String): Boolean = ALL.contains(func)

    /** 反射枚举一个 AIDL 接口声明的方法名（类找不到 / 反射失败返回空集合）。 */
    private fun declaredMethods(className: String): List<String> {
        val clazz = runCatching { Class.forName(className) }.getOrNull() ?: return emptyList()
        val out = ArrayList<String>()
        for (m in clazz.declaredMethods) {
            val name = m.getName()
            if (name.contains("$")) continue
            if (INTERNAL.contains(name)) continue
            if (java.lang.reflect.Modifier.isStatic(m.modifiers)) continue
            out.add(name)
        }
        return out
    }

    private fun buildClientApis(): List<String> {
        val out = LinkedHashSet<String>()
        out.addAll(EXTRA_CLIENT)
        val interfaces = INTERFACES
        for (i in interfaces) {
            for (name in declaredMethods(i)) {
                if (MANAGER_ONLY.contains(name)) continue
                out.add(name)
            }
        }
        // 反射一个都没枚举到（极端情况）→ 退回旧版手写列表。
        if (out.size <= EXTRA_CLIENT.size) out.addAll(FALLBACK_CLIENT)
        out.addAll(NEGOTIATION)
        return out.sorted()
    }

    /**
     * 完整性自检：枚举两个 AIDL 接口的全部方法，返回**既不在客户端目录、也不在
     * MANAGER_ONLY 里**的方法名（正常应为空；非空说明新增 AIDL 方法后漏了归类）。
     *
     * 用途：服务端启动即打日志暴露问题；有策略时 [ShellPolicyEnforcer] 对目录外 API
     * 走 fail-closed 拒绝，不会放行。
     */
    @JvmStatic
    fun missingFromCatalog(): List<String> {
        val out = ArrayList<String>()
        for (i in INTERFACES) {
            for (name in declaredMethods(i)) {
                if (ALL.contains(name) || MANAGER_ONLY.contains(name)) continue
                if (!out.contains(name)) out.add(name)
            }
        }
        return out
    }

    /** `shell:<func>` → 带前缀的 API id。 */
    fun apiId(func: String): String = API_PREFIX + func

    /** 带前缀的 API id → func（不是 shell: 前缀就原样返回）。 */
    fun funcOf(apiId: String): String = apiId.removePrefix(API_PREFIX)
}
