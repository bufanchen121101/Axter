package frb.axeron.manager.shellapi

import android.content.Context
import android.content.SharedPreferences
import frb.axeron.api.Axeron
import frb.axeron.server.shellapi.ShellClientPolicy

/**
 * 【v1.6.4 · Shell API 授权管理】Manager 侧的**权威**策略存储 + 推送。
 *
 * 职责分工（见方案 §4）：
 *  - Manager 是策略的唯一权威：`deniedApis` / `execUid` / `deniedCommands` / `allowRawShell`
 *    存在本应用的私有 SharedPreferences 里（按 uid 一条，JSON）；
 *  - `granted` 不在这里另存一份：它始终等于「特权用户」授权
 *    （server 侧的 `FLAG_ALLOWED`，由 [Axeron.updateFlagsForUid] 维护），
 *    读取时实时取，避免两处状态不一致；
 *  - 每次保存后立刻 [push] 给当前 server；启动 / 绑定新 server / 切换工作模式 / server 重启
 *    都通过 [pushAll] 全量重推（server 侧有自己的配置镜像，Manager 还没启动时先用镜像）。
 *
 * 没配置过（空）的语义与 DO API 名单一致：不限制任何 API，行为与旧版相同。
 */
object ShellPolicyStore {

    private const val PREFS_NAME = "axter_shell_policy"
    private const val KEY_UID_PREFIX = "uid:"
    private const val TAG = "ShellPolicyStore"
    private const val FLAG_ALLOWED = 1 shl 1
    private const val FLAG_DENIED = 1 shl 2
    private const val MASK_PERMISSION = FLAG_ALLOWED or FLAG_DENIED

    private fun prefs(context: Context): SharedPreferences {
        val ctx = context.applicationContext ?: context
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun keyOf(uid: Int): String = KEY_UID_PREFIX + uid

    /** 该 uid 当前的「特权用户」授权（读 server 的 flags，实时值）。 */
    private fun grantedNow(uid: Int): Boolean = runCatching {
        (Axeron.getFlagsForUid(uid, MASK_PERMISSION) and FLAG_ALLOWED) == FLAG_ALLOWED
    }.getOrDefault(false)

    /** 读取某 uid 的策略；从没配置过返回 null。`granted` 取实时值。 */
    fun get(context: Context, uid: Int): ShellClientPolicy? {
        val raw = runCatching { prefs(context).getString(keyOf(uid), null) }.getOrNull()
            ?: return null
        val stored = ShellClientPolicy.fromJson(raw) ?: return null
        return stored.copy(uid = uid, granted = grantedNow(uid))
    }

    /** 读出策略；没配置过就给一份默认值（不落盘）。 */
    fun getOrDefault(context: Context, uid: Int, packages: Set<String> = emptySet()): ShellClientPolicy =
        get(context, uid) ?: ShellClientPolicy(
            uid = uid,
            packages = packages,
            granted = grantedNow(uid),
        )

    /** 该 uid 是否配置过策略（有额外限制）。 */
    fun isConfigured(context: Context, uid: Int): Boolean = get(context, uid) != null

    /** 覆盖保存策略，并立刻推送给当前 server。 */
    fun save(context: Context, policy: ShellClientPolicy) {
        val stored = policy.copy(granted = grantedNow(policy.uid))
        runCatching {
            prefs(context).edit().putString(keyOf(stored.uid), stored.toJson()).apply()
        }.onFailure { android.util.Log.w(TAG, "save failed", it) }
        push(context, stored.uid)
    }

    /** 把某个 uid 的策略推给当前 server（没配置过就不推，避免凭空造记录）。 */
    fun push(context: Context, uid: Int) {
        val policy = get(context, uid) ?: return
        runCatching { Axeron.setShellClientPolicy(policy.toJson()) }
            .onFailure { android.util.Log.w(TAG, "push uid=$uid failed", it) }
    }

    /**
     * 全量重推（启动 / 绑定到新的 server / 工作模式切换 / server 重启后）。
     * 单条失败不影响其它条。
     */
    fun pushAll(context: Context) {
        val keys = runCatching { prefs(context).all.keys }.getOrNull() ?: return
        for (k in keys) {
            if (!k.startsWith(KEY_UID_PREFIX)) continue
            val uid = k.removePrefix(KEY_UID_PREFIX).toIntOrNull() ?: continue
            push(context, uid)
        }
    }
}
