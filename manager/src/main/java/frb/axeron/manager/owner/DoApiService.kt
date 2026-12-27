package frb.axeron.manager.owner

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import frb.axeron.doapi.IAxeronDoApi
import frb.axeron.server.util.Logger

/**
 * 【v1.6.0 · DO API 授权】第三方 App 的导出 Binder 入口。
 *
 * 第三方 App 绑定本 Service（action = [ACTION]，显式 intent 或 setPackage 均可），
 * 拿到 [IAxeronDoApi] 后调用 `execute(apiId, args)`。
 *
 * 安全语义（与 `AxManagerProvider.callExecDpm`、`axeron-dpm` 脚本一致）：
 * 1. 本应用不是 Device Owner → `code=403`；
 * 2. apiId 命中禁止集合 → `code=403`；
 * 3. 否则按 apiId 执行（`cmd:` → DeviceOwnerPrivilege.execute，`dpm:` → 反射调用 DPM 方法）。
 *
 * 返回 Bundle：`code`(Int) / `output`(String，明文，便于第三方直接读取)。
 */
class DoApiService : Service() {

    companion object {
        const val ACTION = "frb.axeron.manager.action.EXEC_DO_API"
        const val EXTRA_CODE = "code"
        const val EXTRA_OUTPUT = "output"
        private val LOGGER = Logger("DoApiService")
    }

    private val binder = object : IAxeronDoApi.Stub() {
        override fun execute(apiId: String?, args: MutableList<String>?): Bundle? {
            val id = apiId.orEmpty()
            val list: List<String> = args?.filterNotNull() ?: emptyList()
            val (code, output) = try {
                // 【v1.6.3 · 统一判定模型】用 uid 的**全部**包名集合构造调用方身份
                // （共享 uid 多包时任一包命中规则即拒），再走统一守卫。
                val uid = Binder.getCallingUid()
                val caller = if (uid == 2000 || uid == 0) {
                    // shell / root 身份：无包名归属 → 只按全局名单判（方案 B）
                    DoApiInvoker.DoCaller.Shell(null)
                } else {
                    DoApiInvoker.DoCaller.App(
                        uid,
                        DoApiInvoker.packagesOfUid(applicationContext, uid)
                    )
                }
                val result = DoApiInvoker.invokeChecked(applicationContext, id, list, caller)
                if (result.first == DoApiInvoker.CODE_FORBIDDEN) {
                    LOGGER.w("execute denied uid=$uid caller=$caller api=$id reason=${result.second}")
                }
                result
            } catch (t: Throwable) {
                LOGGER.w("execute failed: $id", t)
                4 to "Error: ${t.message ?: t.javaClass.simpleName}"
            }
            return Bundle().apply {
                putInt(EXTRA_CODE, code)
                putString(EXTRA_OUTPUT, output)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = binder
}