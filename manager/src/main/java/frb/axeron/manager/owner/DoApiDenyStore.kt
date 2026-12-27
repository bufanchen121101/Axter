package frb.axeron.manager.owner

import android.content.Context
import android.content.SharedPreferences

/**
 * 【v1.6.0 · DO API 授权】「禁止调用」名单的持久化仓库。
 *
 * 语义：
 * - 默认是**空集合** = 不限制任何 API（与旧版行为完全一致）；
 * - 勾选 = 禁止调用（写进集合），未勾选 = 允许；
 * - 支持前缀通配：`cmd:*` 表示禁止全部 `cmd:` 命令，`dpm:*` 同理（也支持 `dpm:setPackagesSuspended*` 这类部分通配）。
 *
 * 【v1.6.2 · 按软件】名单分两个作用域：
 * - 全局（`packageName = null`，键 `denied`）：对所有外部调用方生效（旧行为，保留兼容）；
 * - 单软件（键 `pkg:<packageName>`）：只对该包名生效。入口在
 *   特权页 → 软件详情 → 「所有者权限」开关正下方（管理授权 API）。
 * 判定时取两者并集：命中任意一方即禁止。
 *
 * 存储：SharedPreferences（应用私有 prefs），全局键 `denied`，单软件键 `pkg:<pkg>`。
 */
object DoApiDenyStore {
    private const val PREFS_NAME = "axter_do_api_deny"
    private const val KEY_DENIED = "denied"
    private const val KEY_PKG_PREFIX = "pkg:"

    private fun prefs(context: Context): SharedPreferences {
        val ctx = context.applicationContext ?: context
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun keyOf(packageName: String?): String =
        if (packageName.isNullOrBlank()) KEY_DENIED else KEY_PKG_PREFIX + packageName

    /**
     * 读取某个作用域的禁止集合（返回副本，避免外部误改）。
     * [packageName] 传 null / 空 = 全局名单。
     */
    fun denied(context: Context, packageName: String? = null): Set<String> {
        val raw = runCatching { prefs(context).getStringSet(keyOf(packageName), emptySet()) }
            .getOrNull() ?: emptySet()
        return raw.filter { it.isNotBlank() }.toSet()
    }

    /** 覆盖保存某个作用域的禁止集合；传空集合即「不限制」。[packageName] 为 null = 全局。 */
    fun setDenied(context: Context, apis: Set<String>, packageName: String? = null) {
        val cleaned = apis.filter { it.isNotBlank() }.toSet()
        runCatching {
            prefs(context).edit().putStringSet(keyOf(packageName), HashSet(cleaned)).apply()
        }
    }

    /** 该软件是否单独配置过禁止名单（非空）。 */
    fun hasPackageRule(context: Context, packageName: String): Boolean =
        denied(context, packageName).isNotEmpty()

    /**
     * 该 api id 是否被禁止（全局名单 + 该软件名单，命中任一即禁止）。
     *
     * 命中规则：精确匹配，或命中以 `*` 结尾的通配项前缀。
     * 例：`cmd:suspend` 命中 `cmd:suspend`；`cmd:hide` 命中 `cmd:*`。
     */
    fun isDenied(context: Context, apiId: String, packageName: String? = null): Boolean {
        if (apiId.isBlank()) return false
        if (hitApi(denied(context), apiId)) return true
        if (!packageName.isNullOrBlank() && hitApi(denied(context, packageName), apiId)) return true
        return false
    }

    /**
     * 【v1.6.3 · 按 uid 多包 / 模块作用域】全局名单 + 调用方的**全部**作用域，任一命中即禁止。
     *
     * [scopes]：调用方作用域集合（同一 uid 的多个包名、或 `module:<id>`）。
     * 传 null / 空集合时只按全局名单判（shell / 未知身份路径即此形态）。
     */
    fun isDeniedAny(context: Context, apiId: String, scopes: Collection<String>? = null): Boolean {
        if (apiId.isBlank()) return false
        if (hitApi(denied(context), apiId)) return true
        if (scopes != null) {
            for (s in scopes) {
                if (s.isNotBlank() && hitApi(denied(context, s), apiId)) return true
            }
        }
        return false
    }

    /** 调用方（或全局）是否配置过**任何**禁止项（fail-closed 判据用）。 */
    fun hasAnyRule(context: Context, scopes: Collection<String>? = null): Boolean {
        if (denied(context).isNotEmpty()) return true
        if (scopes != null) {
            for (s in scopes) {
                if (s.isNotBlank() && denied(context, s).isNotEmpty()) return true
            }
        }
        return false
    }

    /** 调用方（或全局）是否配置过**任何** `dpm:` 规则（Dhizuku 转发层 fail-closed 判据）。 */
    fun hasAnyDpmRule(context: Context, scopes: Collection<String>? = null): Boolean {
        if (setHasDpmRule(denied(context))) return true
        if (scopes != null) {
            for (s in scopes) {
                if (s.isBlank()) continue
                if (setHasDpmRule(denied(context, s))) return true
            }
        }
        return false
    }

    /**
     * 【v1.6.5】某份名单里是否有「会作用到 DPM 方法」的规则：
     *  - 任何 `dpm:` 前缀（含 `dpm:*`）；
     *  - 全通配 `*`；
     *  - `cmd:` 规则里能对应到 DPM 方法的命令（[DoCommandAliases]），含 `cmd:*` 这类通配。
     */
    private fun setHasDpmRule(set: Set<String>): Boolean {
        if (set.isEmpty()) return false
        for (raw in set) {
            if (raw == "*") return true
            if (raw.startsWith("dpm:")) return true
            if (raw.endsWith("*")) {
                // 通配规则（如 `cmd:*` / `cmd:set-*`）：只要覆盖到任一有 DPM 等价物的命令就算。
                for (c in DoCommandAliases.ALL_CMDS) {
                    if (hit(set, "cmd:$c")) return true
                }
                continue
            }
            if (DoCommandAliases.dpmMethodsOfCmd(raw).isNotEmpty()) return true
        }
        return false
    }

    private fun hit(set: Set<String>, apiId: String): Boolean {
        if (set.isEmpty()) return false
        // 全通配 `*`：禁止全部 API。
        if (set.contains("*")) return true
        if (set.contains(apiId)) return true
        for (item in set) {
            if (!item.endsWith("*")) continue
            val prefix = item.substring(0, item.length - 1)
            if (apiId.startsWith(prefix)) return true
        }
        return false
    }

    /**
     * 【v1.6.5 · cmd↔dpm 互通】带别名的命中判定：
     *  - 查 `cmd:xxx` 时，等价的 `dpm:<方法>` 规则同样命中；
     *  - 查 `dpm:<方法>(...)` 时，等价的 `cmd:xxx` 规则同样命中。
     */
    private fun hitApi(set: Set<String>, apiId: String): Boolean {
        if (hit(set, apiId)) return true
        if (apiId.startsWith("cmd:")) {
            for (m in DoCommandAliases.dpmMethodsOfCmd(apiId)) {
                if (hitDpmMethod(set, m)) return true
            }
            return false
        }
        if (apiId.startsWith("dpm:")) {
            val method = apiId.removePrefix("dpm:").substringBefore('(')
            for (c in DoCommandAliases.cmdsOfDpmMethod(method)) {
                if (hit(set, "cmd:$c")) return true
            }
            return false
        }
        return false
    }

    /**
     * 【v1.6.2 · Dhizuku 通道】某个 DPM 方法名是否被该软件禁止。
     *
     * Dhizuku 转发层只能拿到「事务码 → 方法名」，拿不到完整参数签名，
     * 因此这里按方法名比对名单里的 `dpm:<方法名>(...)` 条目：
     *  - `dpm:*` / `dpm:<方法名>*` → 命中；
     *  - `dpm:<方法名>(...)` → 只比方法名，命中即禁止（同名重载一并禁止，偏严格更安全）。
     */
    fun isDpmMethodDenied(context: Context, packageName: String?, methodName: String): Boolean {
        if (methodName.isBlank()) return false
        if (hitDpmMethod(denied(context), methodName)) return true
        if (!packageName.isNullOrBlank() && hitDpmMethod(denied(context, packageName), methodName)) {
            return true
        }
        return false
    }

    /**
     * 【v1.6.3 · 多包】按方法名判定时把调用方的**全部**作用域都纳入（任一命中即禁止）。
     */
    fun isDpmMethodDeniedAny(
        context: Context,
        scopes: Collection<String>?,
        methodName: String
    ): Boolean {
        if (methodName.isBlank()) return false
        if (hitDpmMethod(denied(context), methodName)) return true
        if (scopes != null) {
            for (s in scopes) {
                if (s.isBlank()) continue
                if (hitDpmMethod(denied(context, s), methodName)) return true
            }
        }
        return false
    }

    private fun hitDpmMethod(set: Set<String>, methodName: String): Boolean {
        val bare = methodName.substringBefore('(')
        for (raw in set) {
            if (!raw.startsWith("dpm:")) continue
            val name = raw.removePrefix("dpm:").substringBefore('(')
            if (name.isEmpty()) continue
            if (name == "*") return true
            if (name == bare) return true
            if (name.endsWith("*") && bare.startsWith(name.dropLast(1))) return true
        }
        // 【v1.6.5 · cmd↔dpm 互通】等价的 cmd 规则（如 `cmd:suspend`）同样命中。
        for (c in DoCommandAliases.cmdsOfDpmMethod(bare)) {
            if (hit(set, "cmd:$c")) return true
        }
        return false
    }
}
