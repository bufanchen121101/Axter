package frb.axeron.manager.owner

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import org.json.JSONArray
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * 【v1.6.0 · DO API 授权】外部调用 Device Owner API 的统一守卫 + 执行器。
 *
 * 两种 api id：
 * - `cmd:<命令名>`   → 走 [DeviceOwnerPrivilege.execute]（hide / suspend / ... 命令表）
 * - `dpm:<方法名>(<参数类型逗号分隔>)` → 直接反射调用 [DevicePolicyManager] 的方法（含 @hide 隐藏方法）
 *
 * 守卫 [check] 规则（仅在外部入口调用，Axter 自己内部直调不走这里）：
 * 1. 本应用不是 Device Owner → `403 to "Axter is not Device Owner"`
 * 2. api id 命中 [DoApiDenyStore] 的禁止集合 → `403 to "DO API forbidden: <apiId>"`
 *
 * 返回码沿用 DeviceOwnerPrivilege 约定：0 成功 / 1 用法或未激活 / 2 未知 API / 3 SecurityException / 4 其它异常 / 403 被守卫拒绝。
 */
object DoApiInvoker {

    const val CODE_FORBIDDEN = 403

    /** 授权弹窗里的一条可勾选 API。 */
    data class ApiItem(val id: String, val group: String)

    // ------------------------------------------------------------------
    // 发现：弹窗列表数据源（cmd 命令表 + DPM 反射方法，含隐藏）
    // ------------------------------------------------------------------

    /**
     * 动态发现全部可调用 API。
     * `cmd:` 部分取自 [DeviceOwnerPrivilege.COMMAND_NAMES]；
     * `dpm:` 部分来自 `DevicePolicyManager::class.java.declaredMethods` 反射，
     * 运行期类含 @hide 方法，因此隐藏 API 同样会出现在列表里。
     */
    fun discoverApis(): List<ApiItem> {
        val out = ArrayList<ApiItem>()
        DeviceOwnerPrivilege.COMMAND_NAMES.forEach { out.add(ApiItem("cmd:$it", "cmd")) }
        val dpmIds = LinkedHashSet<String>()
        runCatching {
            DevicePolicyManager::class.java.declaredMethods.forEach { m ->
                dpmIds.add(methodId(m))
            }
        }
        // 【v1.6.5 · Dhizuku 自带的 DPM 方法】`setDelegatedScopes` / `getDelegatedScopes`
        // 在 Dhizuku 走 IDhizuku 自有方法（不进 remote_transact），但同样按 `dpm:<方法名>` 管。
        // 若反射没枚举到（不同 SDK 可见性差异）也固定补进来，保证名单里一定看得到。
        dpmIds.add(DELEGATED_SCOPES_GET)
        dpmIds.add(DELEGATED_SCOPES_SET)
        dpmIds.sorted().forEach { out.add(ApiItem(it, "dpm")) }
        return out
    }

    /** `dpm:getDelegatedScopes(android.content.ComponentName,java.lang.String)`。 */
    const val DELEGATED_SCOPES_GET =
        "dpm:getDelegatedScopes(android.content.ComponentName,java.lang.String)"

    /** `dpm:setDelegatedScopes(android.content.ComponentName,java.lang.String,java.util.List)`。 */
    const val DELEGATED_SCOPES_SET =
        "dpm:setDelegatedScopes(android.content.ComponentName,java.lang.String,java.util.List)"

    /** `dpm:<方法名>(<参数类型逗号分隔>)`。 */
    fun methodId(m: Method): String =
        "dpm:${m.name}(" + m.parameterTypes.joinToString(",") { it.name } + ")"

    // ------------------------------------------------------------------
    // 调用方识别
    // ------------------------------------------------------------------
    /**
     * 【v1.6.2 · 按软件】【v1.6.3 · 多包】把一个 uid 解析成**全部**包名集合。
     *
     * 共享 uid（同 uid 多包，如系统应用、多包同一签名）时，名单匹配要「任一包命中即拒」，
     * 不能只取 firstOrNull（那会漏掉真正的调用方包名）。
     */
    fun packagesOfUid(context: Context, uid: Int): Set<String> = runCatching {
        context.applicationContext
            ?.packageManager
            ?.getPackagesForUid(uid)
            ?.filterNotNull()
            ?.filter { it.isNotBlank() }
            ?.toSet()
            ?: emptySet()
    }.getOrDefault(emptySet())

    /** 兼容旧调用：多包时取第一个（只用于日志展示，判定请用 [packagesOfUid]）。 */
    fun packageOfUid(context: Context, uid: Int): String? =
        packagesOfUid(context, uid).firstOrNull()

    // ------------------------------------------------------------------
    // 统一判定模型
    // ------------------------------------------------------------------

    /**
     * 【v1.6.3】DO API 调用方身份。
     *
     * 名单按「作用域」存（全局键 `denied` + `pkg:<作用域>`），各类调用方映射：
     *  - [App]     直接 Binder 调用（DoApiService / Provider 且 uid 可解析出包名）→ 该 uid 的**全部**包名；
     *  - [Module]  模块脚本 → `module:<模块 id>`；
     *  - [Shell]   shell/ADB 路径（uid 2000）→ 目前无包名归属，只用全局名单（方案 B）；
     *  - [Unknown] 身份不明 → 只用全局名单。
     */
    sealed class DoCaller {
        data class App(val uid: Int, val packages: Set<String>) : DoCaller()
        data class Module(val id: String) : DoCaller()
        data class Shell(val origin: String?) : DoCaller()
        object Unknown : DoCaller()

        /** 用于名单查询的作用域集合。 */
        fun scopes(): Set<String> = when (this) {
            is App -> packages
            is Module -> setOf(if (id.startsWith("module:")) id else "module:$id")
            is Shell -> {
                val o = origin?.takeIf { it.isNotBlank() }
                if (o == null) emptySet() else setOf(o)
            }
            Unknown -> emptySet()
        }
    }

    // ------------------------------------------------------------------
    // 守卫
    // ------------------------------------------------------------------

    /**
     * 【v1.6.3】统一判定顺序：isSelfDo → API 合法 → 全局 → App 包名名单 → Module 名单。
     *
     * 返回 null = 放行；否则返回拒绝原因。
     * 规则：
     *  - 与调用方有关的所有名单**任一命中即拒绝**（全局 / 按包 / 按模块 / 通配）；
     *  - **无法确定 API 身份时 fail-closed**：只要调用方（或全局）存在任何禁止项就拒绝。
     *  - [methodName] 非空时（Dhizuku 转发层只有方法名）额外按 `dpm:<方法名>` 维度判定。
     */
    fun denyReason(
        context: Context,
        caller: DoCaller,
        apiId: String,
        methodName: String? = null
    ): String? {
        val ctx = context.applicationContext ?: context
        val scopes = caller.scopes()

        // 1) API 身份合法性：只认 cmd:/dpm: 两种前缀。
        val known = apiId.startsWith("cmd:") || apiId.startsWith("dpm:")

        // 2) 全局名单。
        if (apiId.isNotBlank() && DoApiDenyStore.isDeniedAny(ctx, apiId, null)) {
            return "DO API forbidden (global): $apiId"
        }
        // 3) 调用方名单（App 全部包名 / Module / Shell 归属）。
        if (scopes.isNotEmpty() && apiId.isNotBlank() &&
            DoApiDenyStore.isDeniedAny(ctx, apiId, scopes)
        ) {
            return "DO API forbidden: $apiId"
        }
        // 4) 方法名维度（Dhizuku 转发层）。
        if (!methodName.isNullOrBlank()) {
            if (DoApiDenyStore.isDpmMethodDeniedAny(ctx, null, methodName)) {
                return "DO API forbidden (global): dpm:$methodName"
            }
            if (scopes.isNotEmpty() && DoApiDenyStore.isDpmMethodDeniedAny(ctx, scopes, methodName)) {
                return "DO API forbidden: dpm:$methodName"
            }
        }
        // 5) 身份无法确定 / API 非法 → fail-closed。
        if ((apiId.isBlank() || !known) && DoApiDenyStore.hasAnyRule(ctx, scopes)) {
            return "DO API forbidden: unknown API '$apiId' (fail-closed)"
        }
        return null
    }

    /**
     * 返回 null 表示放行；否则返回 (403, 原因)。
     */
    fun check(context: Context, apiId: String, caller: DoCaller): Pair<Int, String>? {
        val ctx = context.applicationContext ?: context
        val dpm = runCatching {
            ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        }.getOrNull()
        val isOwner = runCatching { dpm?.isDeviceOwnerApp(ctx.packageName) == true }.getOrDefault(false)
        if (!isOwner) return CODE_FORBIDDEN to "Axter is not Device Owner"
        denyReason(ctx, caller, apiId)?.let { return CODE_FORBIDDEN to it }
        return null
    }

    /** 兼容旧签名：只给包名时等价于一个只含该包的 App 调用方（null = 只按全局名单判）。 */
    fun check(context: Context, apiId: String, callerPackage: String?): Pair<Int, String>? {
        val caller = if (callerPackage.isNullOrBlank()) {
            DoCaller.Unknown
        } else {
            DoCaller.App(-1, setOf(callerPackage))
        }
        return check(context, apiId, caller)
    }

    // ------------------------------------------------------------------
    // 执行
    // ------------------------------------------------------------------

    /** 先过守卫再执行（给所有外部入口用）。 */
    fun invokeChecked(
        context: Context,
        apiId: String,
        args: List<String>,
        caller: DoCaller
    ): Pair<Int, String> {
        check(context, apiId, caller)?.let { return it }
        return invoke(context, apiId, args)
    }

    /** 兼容旧签名：只带包名（或 null）。 */
    fun invokeChecked(
        context: Context,
        apiId: String,
        args: List<String>,
        callerPackage: String?
    ): Pair<Int, String> {
        val caller = if (callerPackage.isNullOrBlank()) {
            DoCaller.Unknown
        } else {
            DoCaller.App(-1, setOf(callerPackage))
        }
        return invokeChecked(context, apiId, args, caller)
    }

    /**
     * 旧入口（`args[0]` 直接写命令名，如 `suspend com.x`）的兼容封包：
     * 转成 `cmd:<name>` 后同样先过守卫再执行。
     */
    fun invokeLegacy(context: Context, args: List<String>, caller: DoCaller): Pair<Int, String> {
        if (args.isEmpty()) return 1 to "Error: no api given"
        val name = args[0].removePrefix("cmd:")
        return invokeChecked(context, "cmd:$name", args.drop(1), caller)
    }

    /** 兼容旧签名（无调用方信息 → shell/未知路径，只按全局名单判）。 */
    fun invokeLegacy(
        context: Context,
        args: List<String>,
        callerPackage: String? = null
    ): Pair<Int, String> {
        val caller = if (callerPackage.isNullOrBlank()) {
            DoCaller.Shell(null)
        } else {
            DoCaller.App(-1, setOf(callerPackage))
        }
        return invokeLegacy(context, args, caller)
    }

    /** 不过守卫，直接执行（内部调用 / invokeChecked 通过后使用）。 */
    fun invoke(context: Context, apiId: String, args: List<String>): Pair<Int, String> = when {
        apiId.startsWith("cmd:") ->
            DeviceOwnerPrivilege.execute(context, listOf(apiId.removePrefix("cmd:")) + args)
        apiId.startsWith("dpm:") -> invokeDpmMethod(context, apiId, args)
        else -> 2 to "unknown api: $apiId"
    }

    /**
     * 调用 `dpm:<name>(<p1,p2,...>)`。
     *
     * 参数按声明的参数类型从字符串转换：String/CharSequence 原样；int/long/short/byte/boolean/float/double
     * 解析；ComponentName 用 `pkg/cls`；数组用 JSON 数组；枚举按名；其它类型报错。
     */
    private fun invokeDpmMethod(context: Context, apiId: String, args: List<String>): Pair<Int, String> {
        val body = apiId.removePrefix("dpm:")
        val lp = body.indexOf('(')
        if (lp < 0 || !body.endsWith(")")) return 1 to "Error: bad dpm api id '$apiId'"
        val name = body.substring(0, lp)
        val paramPart = body.substring(lp + 1, body.length - 1).trim()
        val paramTypes = if (paramPart.isEmpty()) emptyList() else paramPart.split(',').map { it.trim() }

        val method = runCatching {
            DevicePolicyManager::class.java.declaredMethods.firstOrNull { m ->
                m.name == name && m.parameterTypes.joinToString(",") { it.name } == paramPart
            }
        }.getOrNull() ?: return 2 to "Error: no DPM method matching '$apiId'"

        if (args.size != paramTypes.size) {
            return 1 to "Error: $apiId expects ${paramTypes.size} arg(s), got ${args.size}"
        }

        val converted = ArrayList<Any?>(args.size)
        for (i in paramTypes.indices) {
            val r = runCatching { convertArg(paramTypes[i], method.parameterTypes[i], args[i]) }
            converted.add(r.getOrElse { t ->
                return 1 to "Error: arg#$i (${paramTypes[i]}) invalid: ${t.message ?: t.javaClass.simpleName}"
            })
        }

        val dpm = DeviceOwnerPrivilege.getDeviceOwnerDpm(context)
            ?: return 1 to "Error: Device Owner not active"

        return try {
            runCatching { method.isAccessible = true }
            val result = method.invoke(dpm, *converted.toTypedArray())
            val text = when {
                result == null -> "Success (void)"
                result is Array<*> -> "Success: ${result.joinToString(",") { it.toString() }}"
                else -> "Success: $result"
            }
            0 to text
        } catch (e: InvocationTargetException) {
            val cause = e.targetException ?: e
            when (cause) {
                is SecurityException -> 3 to "Error: SecurityException (${cause.message ?: "permission denied"})"
                else -> 4 to "Error: ${cause.message ?: cause.javaClass.simpleName}"
            }
        } catch (e: SecurityException) {
            3 to "Error: SecurityException (${e.message ?: "permission denied"})"
        } catch (t: Throwable) {
            4 to "Error: ${t.message ?: t.javaClass.simpleName}"
        }
    }

    private fun convertArg(typeName: String, type: Class<*>, raw: String): Any? = when {
        type == String::class.java -> raw
        type == CharSequence::class.java -> raw
        type == Int::class.javaPrimitiveType || type == java.lang.Integer::class.java ->
            raw.trim().toIntOrNull() ?: error("not an int: $raw")
        type == Long::class.javaPrimitiveType || type == java.lang.Long::class.java ->
            raw.trim().toLongOrNull() ?: error("not a long: $raw")
        type == Short::class.javaPrimitiveType || type == java.lang.Short::class.java ->
            raw.trim().toShortOrNull() ?: error("not a short: $raw")
        type == Byte::class.javaPrimitiveType || type == java.lang.Byte::class.java ->
            raw.trim().toByteOrNull() ?: error("not a byte: $raw")
        type == Boolean::class.javaPrimitiveType || type == java.lang.Boolean::class.java -> when (raw.trim().lowercase()) {
            "true", "1", "on", "yes" -> true
            "false", "0", "off", "no" -> false
            else -> error("not a boolean: $raw")
        }
        type == Float::class.javaPrimitiveType || type == java.lang.Float::class.java ->
            raw.trim().toFloatOrNull() ?: error("not a float: $raw")
        type == Double::class.javaPrimitiveType || type == java.lang.Double::class.java ->
            raw.trim().toDoubleOrNull() ?: error("not a double: $raw")
        type == ComponentName::class.java -> {
            val idx = raw.indexOf('/')
            if (idx <= 0 || idx >= raw.length - 1) error("ComponentName must be pkg/cls: $raw")
            ComponentName(raw.substring(0, idx), raw.substring(idx + 1))
        }
        type.isArray -> convertArray(type.componentType, raw)
        type.isEnum -> {
            val values = type.enumConstants ?: error("enum has no constants")
            @Suppress("UNCHECKED_CAST")
            (values as Array<Enum<*>>).firstOrNull { it.name == raw }
                ?: error("no enum constant '$raw' in ${type.name}")
        }
        else -> error("unsupported param type $typeName")
    }

    /** 数组参数用 JSON 数组字符串表示，元素按 componentType 递归转换。 */
    private fun convertArray(componentType: Class<*>, raw: String): Any {
        val json = JSONArray(raw)
        val arr = java.lang.reflect.Array.newInstance(componentType, json.length())
        for (i in 0 until json.length()) {
            val v: Any? = when {
                componentType == String::class.java -> json.getString(i)
                componentType == Int::class.javaPrimitiveType || componentType == java.lang.Integer::class.java -> json.getInt(i)
                componentType == Long::class.javaPrimitiveType || componentType == java.lang.Long::class.java -> json.getLong(i)
                componentType == Boolean::class.javaPrimitiveType || componentType == java.lang.Boolean::class.java -> json.getBoolean(i)
                componentType == Double::class.javaPrimitiveType || componentType == java.lang.Double::class.java -> json.getDouble(i)
                componentType.isEnum ->
                    @Suppress("UNCHECKED_CAST")
                    (componentType.enumConstants as Array<Enum<*>>).firstOrNull { it.name == json.getString(i) }
                        ?: error("no enum constant '${json.getString(i)}'")
                else -> error("unsupported array component type ${componentType.name}")
            }
            java.lang.reflect.Array.set(arr, i, v)
        }
        return arr
    }
}