package frb.axeron.server.shellapi

import org.json.JSONArray
import org.json.JSONObject

/**
 * 【v1.6.4 · Shell API 授权管理】某个客户端 uid 的 shell 策略。
 *
 * 与 DO API 的「禁止名单」同一套语义：名单为空 = 不限制（保持现状）。
 *
 * 字段：
 *  - [uid]             主体：客户端 uid（现有 Axeron 授权本来就是按 uid 的）；
 *  - [packages]        展示用（同一 uid 的多个包）；
 *  - [granted]         等价于现有的「特权用户」授权（= 配置里的 FLAG_ALLOWED）；
 *  - [deniedApis]      形如 `shell:newProcess` 的禁止项，支持 `shell:*` 与前缀通配；
 *  - [execUid]         该软件经本服务执行命令时的真实 uid：0 / 1000 / 2000；
 *  - [deniedCommands]  `newProcess` 的命令级禁止（如 `pm grant`、`settings put`）；
 *  - [allowRawShell]   是否允许无法安全解析的复杂 shell 命令；
 *  - [allowBinderTransact] 是否允许任意 Binder 转发（`transactRemote`）。
 *    默认 **false**：它能把事务转发到任意系统服务，绕过其它逐 API 的名单，
 *    因此必须显式允许，不能当普通 API 默认放行。
 *
 * 跨进程传输用 JSON 字符串（[toJson] / [fromJson]），避免再给 AIDL 加 Parcelable。
 */
data class ShellClientPolicy(
    val uid: Int,
    val packages: Set<String> = emptySet(),
    val granted: Boolean = false,
    val deniedApis: Set<String> = emptySet(),
    val execUid: Int = DEFAULT_EXEC_UID,
    val deniedCommands: Set<String> = emptySet(),
    val allowRawShell: Boolean = false,
    val allowBinderTransact: Boolean = false,
) {

    /** 该 API id 是否被禁止（精确 / 前缀通配 / 全通配 `*`）。 */
    fun isDenied(apiId: String): Boolean = hit(deniedApis, apiId)

    fun toJson(): String {
        val o = JSONObject()
        o.put("uid", uid)
        o.put("granted", granted)
        o.put("execUid", execUid)
        o.put("allowRawShell", allowRawShell)
        o.put("allowBinderTransact", allowBinderTransact)
        o.put("packages", JSONArray(packages.toList()))
        o.put("deniedApis", JSONArray(deniedApis.toList()))
        o.put("deniedCommands", JSONArray(deniedCommands.toList()))
        return o.toString()
    }

    companion object {
        const val DEFAULT_EXEC_UID = 2000

        /** 允许的 execUid 取值。 */
        val ALLOWED_EXEC_UIDS: Set<Int> = setOf(0, 1000, 2000)

        fun hit(set: Set<String>, apiId: String): Boolean {
            if (set.isEmpty() || apiId.isBlank()) return false
            if (set.contains("*")) return true
            if (set.contains(apiId)) return true
            for (item in set) {
                if (!item.endsWith("*")) continue
                val prefix = item.substring(0, item.length - 1)
                if (prefix.isNotEmpty() && apiId.startsWith(prefix)) return true
            }
            return false
        }

        private fun stringSet(arr: JSONArray?): Set<String> {
            if (arr == null) return emptySet()
            val out = LinkedHashSet<String>()
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "")
                if (s.isNotBlank()) out.add(s)
            }
            return out
        }

        /** 解析失败返回 null（调用方按「无策略」或拒绝处理）。 */
        fun fromJson(text: String?): ShellClientPolicy? {
            if (text.isNullOrBlank()) return null
            return runCatching {
                val o = JSONObject(text)
                val execUid = o.optInt("execUid", DEFAULT_EXEC_UID)
                ShellClientPolicy(
                    uid = o.optInt("uid", -1),
                    packages = stringSet(o.optJSONArray("packages")),
                    granted = o.optBoolean("granted", false),
                    deniedApis = stringSet(o.optJSONArray("deniedApis")),
                    // 非法 UID 取值回落到 shell(2000)，不静默降到 root
                    execUid = if (ALLOWED_EXEC_UIDS.contains(execUid)) execUid else DEFAULT_EXEC_UID,
                    deniedCommands = stringSet(o.optJSONArray("deniedCommands")),
                    allowRawShell = o.optBoolean("allowRawShell", false),
                    allowBinderTransact = o.optBoolean("allowBinderTransact", false),
                )
            }.getOrNull()
        }

        /** 策略列表 → JSON 数组字符串（给 getShellClientPolicies 用）。 */
        fun listToJson(list: List<ShellClientPolicy>): String {
            val arr = JSONArray()
            for (p in list) {
                runCatching { arr.put(JSONObject(p.toJson())) }
            }
            return arr.toString()
        }

        /** JSON 数组字符串 → 策略列表（解析失败的条目跳过）。 */
        fun listFromJson(text: String?): List<ShellClientPolicy> {
            if (text.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(text)
                val out = ArrayList<ShellClientPolicy>(arr.length())
                for (i in 0 until arr.length()) {
                    val p = fromJson(arr.optJSONObject(i)?.toString())
                    if (p != null && p.uid >= 0) out.add(p)
                }
                out
            }.getOrDefault(emptyList())
        }
    }
}
