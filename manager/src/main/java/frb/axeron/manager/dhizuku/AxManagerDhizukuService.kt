package frb.axeron.manager.dhizuku

import android.content.ComponentName
import android.content.Context
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import com.rosan.dhizuku.aidl.IDhizukuClient
import com.rosan.dhizuku.server_api.DhizukuService
import frb.axeron.manager.owner.DeviceOwnerState
import frb.axeron.manager.owner.DoApiDenyStore
import frb.axeron.manager.owner.DoApiInvoker
import frb.axeron.manager.owner.DoDpmCodes
import frb.axeron.server.util.Logger

/**
 * AxManagerD 的 Dhizuku 兼容 Daemon 服务实现。
 *
 * 授权校验逻辑（[checkCallingPermission]）与官方 MyDhizukuService 对齐：
 * 1. AxManagerD 必须是 Device/Profile Owner（否则拒绝所有调用）。
 * 2. 调用方 uid 必须在授权存储中有记录。
 * 3. 记录必须 allowApi=true 且 blocked=false。
 * 4. 【v1.6.2 · 按软件 API 授权】该软件若在「特权页 → 软件详情 → 所有者权限下方 →
 *    管理授权 API」里勾选了禁止项，则对应能力在转发层被拒：
 *      · `dpm:*` 通配 → 拒绝 `remote_transact`（所有 DPM 转发都走这条）；
 *      · `cmd:*` 通配 → 拒绝 `remote_process`（远端 shell 进程，等价于全部命令）；
 *      · 具体 `dpm:<方法名>(...)` → 在 [onRemoteTransact] 里按事务码解出方法名后逐一拦截。
 *
 * 注意：官方 Dhizuku 不做签名校验（只按 uid + allowApi 判断）。此前此处额外加了
 * 「当前签名 vs 授权时签名」严格比对，导致 InstallerX 等用 split APK / V2+V3 多签名的
 * 安装器在授权成功后仍因签名不一致而被拒（表现为 remote_transact not allowed），
 * 故移除该步以与官方行为一致。
 */
class AxManagerDhizukuService(
    context: Context,
    admin: ComponentName?,
    client: IDhizukuClient?,
) : DhizukuService(context, admin, client) {

    private val LOGGER = Logger("AxManagerDhizukuService")

    companion object {
        /**
         * 【v1.6.3 · fail-closed】【v1.6.5 · 静态兜底】事务码 → DPM 方法名映射（带完整性校验）。
         *
         * 来源（按优先级）：
         *  1. 反射设备的 `android.app.admin.IDevicePolicyManager$Stub` 的 `TRANSACTION_*` 常量
         *     —— 这是设备真实映射（能覆盖 OEM 自行增改的方法）；
         *  2. 反射整体不可用（隐藏 API 被限制 / 有字段取不到）时，落到 [DoDpmCodes] 静态内置的
         *     AOSP 码表（按 SDK 版本）—— 旧实现此处直接判为不可信，导致有规则时全部拒绝。
         *
         * [ready] 仍表示「映射可信」：两者都拿不到才为 false，此时调用方/全局若有任何 dpm 规则
         * → 一律拒绝（fail-closed）。
         */
        private object MethodMap {
            /** 映射是否可信。 */
            var ready: Boolean = false
                private set

            /** 映射来源（日志用）：reflected / static / none。 */
            var source: String = "none"
                private set

            val byCode: Map<Int, String> = build()

            private fun build(): Map<Int, String> {
                val sdk = android.os.Build.VERSION.SDK_INT
                val reflected = buildReflected()
                if (reflected != null) {
                    ready = true
                    source = "reflected"
                    return reflected
                }
                val statics = DoDpmCodes.mapFor(sdk)
                if (statics.isNotEmpty()) {
                    ready = true
                    source = "static(sdk=$sdk)"
                    return statics
                }
                ready = false
                source = "none(sdk=$sdk)"
                return emptyMap()
            }

            /** 反射设备真实码表；条目为空或**有任何**字段读取失败时返回 null（视为不可信）。 */
            private fun buildReflected(): Map<Int, String>? {
                val stub = runCatching {
                    Class.forName("android.app.admin.IDevicePolicyManager\$Stub")
                }.getOrNull() ?: return null
                val out = HashMap<Int, String>()
                var failed = 0
                for (f in stub.declaredFields) {
                    if (!f.name.startsWith("TRANSACTION_")) continue
                    val code = runCatching { f.isAccessible = true; f.getInt(null) }.getOrNull()
                    if (code == null) {
                        failed++
                        continue
                    }
                    out.putIfAbsent(code, f.name.removePrefix("TRANSACTION_"))
                }
                return if (out.isNotEmpty() && failed == 0) out else null
            }
        }

        /**
         * 预加载方法映射（在 AxeronApplication 的 HiddenApiBypass 生效后调用一次），
         * 返回映射是否可信。
         */
        @JvmStatic
        fun preloadMethodMap(): Boolean = runCatching {
            MethodMap.byCode
            MethodMap.ready
        }.getOrDefault(false)

        /** 方法映射是否可信（供日志/调试）。 */
        @JvmStatic
        fun isMethodMapReady(): Boolean = runCatching { MethodMap.ready }.getOrDefault(false)
    }

    override fun checkCallingPermission(func: String?, callingUid: Int, callingPid: Int): Boolean {
        // 1. 必须是 Owner，否则不提供特权。
        //    注意：不依赖可能过期的静态缓存 DeviceOwnerState.isOwner（它在进程重启后若
        //    sync() 未被调用会停留在 false，导致 `axeron-dpm` 这类「激活后直接调用」的
        //    场景被判 not owner）。这里实时查 DPM 判断 Owner 身份，与官方 Dhizuku 一致。
        if (!isOwnerNow()) {
            LOGGER.w("checkCallingPermission: not owner, deny uid=$callingUid func=$func")
            return false
        }
        // 2. 授权记录必须存在。
        val entity = DhizukuAuthStore.get(mContext, callingUid)
        if (entity == null) {
            return false
        }
        // 3. allowApi 且未 blocked。
        if (!entity.allowApi || entity.blocked) {
            return false
        }
        // 4. 【v1.6.2 · 按软件 API 授权】【v1.6.3 · 多包】通道级粗筛（通配项命中即整类拒绝）。
        //    只做「整类通配」粗筛：具体 `dpm:<方法>` 由 [onRemoteTransact] 逐方法拦截，
        //    映射不可信时那里会 fail-closed，因此这里不再要求字面量 `dpm:*`。
        val pkgs = DoApiInvoker.packagesOfUid(mContext, callingUid)
        if (pkgs.isNotEmpty()) {
            val blocked = when (func) {
                // 任意 binder 转发（DPM 调用都走这条）→ 由 `dpm:*` 通配拒绝。
                "remote_transact" -> DoApiDenyStore.isDeniedAny(mContext, "dpm:*", pkgs)
                // 远端 shell 进程 → 等价于全部 cmd: 命令。
                "remote_process" -> DoApiDenyStore.isDeniedAny(mContext, "cmd:*", pkgs)
                else -> false
            }
            if (blocked) {
                LOGGER.w("checkCallingPermission: api forbidden by rule, pkgs=$pkgs func=$func")
                return false
            }
        }
        return true
    }

    /**
     * 【v1.6.2 · 按软件 API 授权】【v1.6.3 · fail-closed + 白名单】转发层逐一方法拦截。
     *
     * 第三方 App 的「设备所有者权限」调用走 Dhizuku 的 binder 转发（`remote_transact`），
     * 转发层能拿到事务码与接口描述符：
     *  1. 目标服务是 DPM → 用 [MethodMap] 解出方法名，按 `dpm:<方法名>` 判定，命中即抛
     *     SecurityException（与「无权限」表现一致）；
     *  2. 目标服务是 DPM、但方法名解析不出来（映射不可信 / 未知事务码）→ 只要调用方或全局
     *     存在任何 `dpm:` 规则就**拒绝**（旧实现在这里放行，是 fail-open 漏洞）；
     *  3. 目标服务不是 DPM（用 binderWrapper 转发任意系统服务）→ 只要调用方或全局存在任何
     *     DO API 规则就拒绝，避免绕开 DPM 名单；
     *  4. 描述符都拿不到（无法判断身份）→ 存在任何规则即拒绝（fail-closed）。
     */
    override fun onRemoteTransact(binder: IBinder?, code: Int, data: Parcel?, reply: Parcel?, flags: Int): Boolean {
        try {
            val uid = Binder.getCallingUid()
            if (uid != android.os.Process.myUid()) {
                val scopes = DoApiInvoker.packagesOfUid(mContext, uid)
                val desc = descriptorOf(binder, data)
                val isDpm: Boolean? = when {
                    desc == null -> null
                    else -> desc.contains("IDevicePolicyManager")
                }
                when (isDpm) {
                    true -> guardDpmCode(uid, scopes, code)
                    // 目标服务不是 DPM：binderWrapper 转发任意系统服务 → 有规则时直接拒。
                    false -> if (DoApiDenyStore.hasAnyRule(mContext, scopes)) {
                        LOGGER.w("onRemoteTransact: non-DPM binder forwarded by restricted caller uid=$uid scopes=$scopes")
                        throw SecurityException(
                            "Permission Denial: non-DevicePolicyManager binder forwarding is forbidden for restricted callers"
                        )
                    }
                    // 身份无法判断 → fail-closed。
                    null -> if (DoApiDenyStore.hasAnyRule(mContext, scopes)) {
                        LOGGER.w("onRemoteTransact: cannot determine target service, restricted caller uid=$uid scopes=$scopes")
                        throw SecurityException(
                            "Permission Denial: Device Owner API call denied (target service unresolved)"
                        )
                    }
                }
            }
        } catch (e: SecurityException) {
            throw e
        } catch (t: Throwable) {
            LOGGER.w("onRemoteTransact guard failed: ${t.message}")
        }
        return super.onRemoteTransact(binder, code, data, reply, flags)
    }

    /** DPM 转发：按方法名逐一判定；方法名解析不出时 fail-closed。 */
    private fun guardDpmCode(uid: Int, scopes: Set<String>, code: Int) {
        val method = if (isMethodMapReady()) MethodMap.byCode[code] else null
        if (method != null) {
            if (DoApiDenyStore.isDpmMethodDeniedAny(mContext, scopes, method)) {
                LOGGER.w("onRemoteTransact: dpm:$method forbidden for uid=$uid scopes=$scopes")
                throw SecurityException(
                    "Permission Denial: Device Owner API '$method' is forbidden"
                )
            }
            return
        }
        // 映射不可信 / 未知事务码：只要有 dpm 规则就拒绝（fail-closed）。
        if (DoApiDenyStore.hasAnyDpmRule(mContext, scopes)) {
            LOGGER.w(
                "onRemoteTransact: cannot resolve dpm method for code=$code " +
                        "(methodMapReady=${isMethodMapReady()}) → fail-closed, uid=$uid scopes=$scopes"
            )
            throw SecurityException(
                "Permission Denial: Device Owner API call denied (method unresolved)"
            )
        }
    }

    /**
     * 【v1.6.5 · delegated scopes 直连通道】第三方 App 除了走 binder 转发，还可以直接调用
     * Dhizuku 的 `setDelegatedScopes` / `getDelegatedScopes`，这条路径**不经过**
     * [onRemoteTransact]，因此必须在这里单独过 `dpm:setDelegatedScopes` /
     * `dpm:getDelegatedScopes` 的名单判定（此前完全不检查）。
     */
    override fun setDelegatedScopes(packageName: String?, scopes: Array<String>?) {
        enforceDelegatedScopes("setDelegatedScopes", packageName)
        super.setDelegatedScopes(packageName, scopes)
    }

    override fun getDelegatedScopes(packageName: String?): Array<String>? {
        enforceDelegatedScopes("getDelegatedScopes", packageName)
        return super.getDelegatedScopes(packageName)
    }

    /**
     * delegated scopes 判定：调用方的全部作用域 + 被操作的受管包名，任一命中 `dpm:<方法>` 规则即拒绝。
     */
    private fun enforceDelegatedScopes(method: String, packageName: String?) {
        val uid = Binder.getCallingUid()
        // 自身调用（owner 自身管理界面）放行。
        if (uid == android.os.Process.myUid()) return
        val scopes = DoApiInvoker.packagesOfUid(mContext, uid)
        if (DoApiDenyStore.isDpmMethodDeniedAny(mContext, scopes, method)) {
            LOGGER.w("enforceDelegatedScopes: dpm:$method forbidden for uid=$uid scopes=$scopes")
            throw SecurityException(
                "Permission Denial: Device Owner API '$method' is forbidden"
            )
        }
        if (!packageName.isNullOrBlank() &&
            DoApiDenyStore.isDpmMethodDenied(mContext, packageName, method)
        ) {
            LOGGER.w("enforceDelegatedScopes: dpm:$method forbidden for target package=$packageName")
            throw SecurityException(
                "Permission Denial: Device Owner API '$method' is forbidden"
            )
        }
    }

    /**
     * 取本次转发的目标服务描述符：先看 binder 自报的描述符，再退到参数 Parcel 的接口 token。
     * 两者都拿不到返回 null（调用方据此 fail-closed）。
     */
    private fun descriptorOf(binder: IBinder?, data: Parcel?): String? {
        val byBinder = runCatching { binder?.interfaceDescriptor }.getOrNull()
        if (!byBinder.isNullOrBlank()) return byBinder
        if (data != null) {
            val pos = data.dataPosition()
            // `Parcel.readInterfaceToken()` 是 @hide（编译期不可见），
            // 但它的帧格式就是「先一个接口描述符字符串」，公开 API 的 readString() 等价。
            val desc = runCatching { data.readString() }.getOrNull()
            runCatching { data.setDataPosition(pos) }
            if (!desc.isNullOrBlank()) return desc
        }
        return null
    }

    /**
     * 实时判断本进程是否为 Device Owner / Profile Owner（不依赖静态缓存）。
     */
    private fun isOwnerNow(): Boolean {
        return try {
            val dpm = mContext.getSystemService(Context.DEVICE_POLICY_SERVICE)
                as? android.app.admin.DevicePolicyManager ?: return false
            val admin = mAdmin ?: DeviceOwnerState.admin
            dpm.isDeviceOwnerApp(admin.packageName) || dpm.isProfileOwnerApp(admin.packageName)
        } catch (t: Throwable) {
            LOGGER.w("isOwnerNow failed: ${t.message}")
            // 兜底：回落到静态缓存判断。
            DeviceOwnerState.isOwner
        }
    }
}