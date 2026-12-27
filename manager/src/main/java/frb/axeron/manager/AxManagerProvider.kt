package frb.axeron.manager

import android.os.Build
import android.os.Bundle
import androidx.core.os.bundleOf
import frb.axeron.api.Axeron
import frb.axeron.api.core.AxeronSettings
import frb.axeron.ktx.workerHandler
import frb.axeron.provider.AxeronProvider
import frb.axeron.server.util.Logger
import frb.axeron.shared.ShizukuApiConstant.USER_SERVICE_ARG_PGID
import frb.axeron.shared.ShizukuApiConstant.USER_SERVICE_ARG_TOKEN
import frb.axeron.manager.owner.DeviceOwnerPrivilege
import frb.axeron.manager.owner.DoApiInvoker
import moe.shizuku.api.BinderContainer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

class AxManagerProvider : AxeronProvider() {

    companion object {
        private const val EXTRA_BINDER = "moe.shizuku.privileged.api.intent.extra.BINDER"
        private const val METHOD_SEND_USER_SERVICE = "sendUserService"
        private const val METHOD_EXEC_DPM = "execDpm"
        private const val EXTRA_ARGS = "args"
        private const val EXTRA_CODE = "code"
        private const val EXTRA_OUTPUT = "output"
        private val LOGGER = Logger("AxManagerProvider")
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method == METHOD_EXEC_DPM) {
            return callExecDpm(extras)
        }
        if (extras == null) return null

        return if (method == METHOD_SEND_USER_SERVICE) {
            LOGGER.d("sendUserService")
            try {
                extras.classLoader = BinderContainer::class.java.classLoader

                val token = extras.getString(USER_SERVICE_ARG_TOKEN) ?: return null
                val pgid = extras.getInt(USER_SERVICE_ARG_PGID)
                val binder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    extras.getParcelable(EXTRA_BINDER,  BinderContainer::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    extras.getParcelable(EXTRA_BINDER)
                }?.binder ?: return null
//                val binder = extras.getParcelableCompat(EXTRA_BINDER, BinderContainer::class.java)?.binder ?: return null

                val countDownLatch = CountDownLatch(1)
                var reply: Bundle? = Bundle()

                val listener = object : Axeron.OnBinderReceivedListener {

                    override fun onBinderReceived() {
                        try {
                            Axeron.attachUserService(binder, bundleOf(
                                USER_SERVICE_ARG_TOKEN to token,
                                USER_SERVICE_ARG_PGID to pgid
                            )
                            )
                            reply!!.putParcelable(EXTRA_BINDER,
                                BinderContainer(Axeron.getShizukuService().asBinder())
                            )
                        } catch (e: Throwable) {
                            LOGGER.e(e, "attachUserService $token")
                            reply = null
                        }

                        Axeron.removeBinderReceivedListener(this)

                        countDownLatch.countDown()
                    }
                }

                Axeron.addBinderReceivedListenerSticky(listener, workerHandler)

                return try {
                    countDownLatch.await(5, TimeUnit.SECONDS)
                    reply
                } catch (e: TimeoutException) {
                    LOGGER.e(e, "Binder not received in 5s")
                    null
                }
            } catch (e: Throwable) {
                LOGGER.e(e, "sendUserService")
                null
            }
        } else {
            super.call(method, arg, extras)
        }
    }

    /**
     * `axeron-dpm` 命令的 ContentProvider 同步回传入口。
     *
     * 背景（结果文件路径的权限死局）：
     *   模块 action.sh 在 Axeron server 派生的 shell 子进程（uid=2000、无 root）里执行，
     *   而 DPM 特权命令必须在 manager app 进程（uid 正确、Dhizuku 已授权）里执行。
     *   结果回传若走「文件 + 脚本轮询」，会撞上 Android 11+ scoped storage 限制：
     *   - app 的 external files dir（/sdcard/Android/data/...）app 能写、shell(uid2000) 读不到；
     *   - /data/local/tmp（shell_data_file）shell 能写、app 进程（untrusted_app）被 SELinux 拒绝。
     *   两者无交集，导致结果文件永远无法双向可达，脚本最终报 rc=3。
     *
     * 解决：
     *   改用 ContentProvider 的 call() 同步回传。脚本用系统自带 `content call` 命令
     *   （uid 2000 可调用 exported provider）触发本 method，命令在 app 进程内执行
     *   [DeviceOwnerPrivilege.execute]，结果直接塞进返回 Bundle 由脚本读回，
     *   彻底绕开文件路径权限问题。
     *
     * 线程模型说明：本方法在 binder 线程执行，与 DpmCommandService.onStartCommand 一致，
     *   [DeviceOwnerPrivilege.execute] 内部的 Dhizuku.init（走 ContentResolver.call 请求 binder）
     *   线程安全，因此可在此直接同步执行。
     */
    private fun callExecDpm(extras: Bundle?): Bundle {
        val appContext = context ?: return Bundle().apply {
            putInt(EXTRA_CODE, 4)
            putString(EXTRA_OUTPUT, "Error: provider context unavailable")
        }
        val appCtx = appContext.applicationContext ?: appContext

        // 命令参数：脚本通过 --extra args:s:<a,b,c> 传入，逗号分隔。
        val argsStr = extras?.getString(EXTRA_ARGS)
        // 【v1.6.0 · DO API 授权】解析 apiId 与参数。
        // 兼容两种写法：
        //   旧写法  args=suspend,com.x          → apiId="cmd:suspend"，参数=[com.x]
        //   新写法  args=cmd:suspend,com.x      → 同上
        //   新写法  args=dpm:setPackagesSuspended(android.content.ComponentName,...),com.x
        //          ↑ dpm 签名自身含逗号，必须先按 '(' … ')' 完整截出 apiId 再切参数
        val apiId: String
        val args: List<String>
        val parsed = parseExecArgs(argsStr)
        apiId = parsed.first
        args = parsed.second

        // 【主页 DO 闸门】模块通道开关（默认关闭）。
        // 只拦这一条：模块脚本经 `content call --method execDpm` 借 Axter 的 DO 身份。
        // 软件自身的授权 / 挂起 / 隐藏等操作走 DeviceOwnerPrivilege.execute 直调，不受影响。
        // 读失败时按「放行」处理，避免开关异常导致整条模块通道不可用。
        val doAllowed = runCatching { AxeronSettings.getModuleDoEnabled() }.getOrDefault(true)
        if (!doAllowed) {
            val denied = "Error: Device Owner access for modules is disabled. " +
                    "Switch on the DO button on Axter's home page first."
            return Bundle().apply {
                putInt(EXTRA_CODE, 6)
                putString(
                    EXTRA_OUTPUT,
                    android.util.Base64.encodeToString(
                        denied.toByteArray(Charsets.UTF_8),
                        android.util.Base64.NO_WRAP
                    )
                )
            }
        }

        // 【v1.6.0 · DO API 授权】外部入口统一走 DoApiInvoker.invokeChecked：
        // 先守卫（非 DO → 403 / 命中禁止名单 → 403）再执行，不再直接调 DeviceOwnerPrivilege。
        val (code, output) = try {
            if (apiId.isEmpty()) {
                // 无参数：保持旧行为（execute 返回用法说明，code=1）
                DeviceOwnerPrivilege.execute(appCtx, args)
            } else {
                // 【v1.6.3 · 统一判定模型】识别调用方身份：
                //  - shell(2000) / root(0) 走 `content call`（axeron-dpm、模块脚本）时拿不到包名，
                //    只能按全局名单判（方案 B）；
                //  - 其它 uid 解析出**全部**包名集合后按软件名单判。
                val callerUid = runCatching { android.os.Binder.getCallingUid() }.getOrDefault(-1)
                val caller = if (callerUid == 2000 || callerUid == 0) {
                    DoApiInvoker.DoCaller.Shell(null)
                } else if (callerUid > 0) {
                    DoApiInvoker.DoCaller.App(
                        callerUid,
                        DoApiInvoker.packagesOfUid(appCtx, callerUid)
                    )
                } else {
                    DoApiInvoker.DoCaller.Unknown
                }
                val result = DoApiInvoker.invokeChecked(appCtx, apiId, args, caller)
                if (result.first == DoApiInvoker.CODE_FORBIDDEN) {
                    LOGGER.w("execDpm denied uid=$callerUid caller=$caller api=$apiId reason=${result.second}")
                }
                result
            }
        } catch (t: Throwable) {
            LOGGER.w("execDpm execute failed", t)
            4 to "Error: ${t.message ?: t.javaClass.simpleName}"
        }

        // output 可能来自任意模块/命令，内容可含 `}`、换行、中文等，直接塞进 Bundle 会让
        // 脚本侧 `content call` 的文本解析（sed 抽取 output=...}）因括号不匹配而失败。
        // 因此这里对 output 做 Base64 编码，仅返回纯 ASCII，脚本侧再解码还原。
        val encoded = android.util.Base64.encodeToString(
            output.toByteArray(Charsets.UTF_8),
            android.util.Base64.NO_WRAP
        )

        return Bundle().apply {
            putInt(EXTRA_CODE, code)
            putString(EXTRA_OUTPUT, encoded)
        }
    }

    /**
     * 【v1.6.0 · DO API 授权】把脚本传入的 `args:s:<a,b,c>` 解析成 `(apiId, 参数表)`。
     *
     * 规则：
     * - 空串 → `("", emptyList())`
     * - 以 `dpm:` 开头 → 先按第一个 `)` 完整截出签名（签名内部本身含逗号），剩余部分按逗号切参数
     * - 其余（含 `cmd:` 前缀与只写命令名的旧写法）→ 第一段是命令名，去掉可选的 `cmd:` 前缀
     */
    private fun parseExecArgs(argsStr: String?): Pair<String, List<String>> {
        if (argsStr.isNullOrEmpty()) return "" to emptyList()
        if (argsStr.startsWith("dpm:")) {
            val end = argsStr.indexOf(')')
            if (end > 0) {
                val id = argsStr.substring(0, end + 1)
                val rest = if (end + 1 < argsStr.length && argsStr[end + 1] == ',') {
                    argsStr.substring(end + 2)
                } else {
                    ""
                }
                return id to if (rest.isEmpty()) emptyList() else rest.split(',')
            }
        }
        val parts = argsStr.split(',')
        val first = parts[0].removePrefix("cmd:")
        return "cmd:$first" to parts.drop(1)
    }
}