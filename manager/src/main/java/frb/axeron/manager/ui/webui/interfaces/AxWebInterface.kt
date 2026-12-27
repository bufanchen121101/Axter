package frb.axeron.manager.ui.webui.interfaces

import android.content.Context
import android.text.TextUtils
import android.webkit.JavascriptInterface
import android.widget.Toast
import com.google.gson.Gson
import frb.axeron.api.AxeronPluginService
import frb.axeron.manager.features.ModuleExecEnv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File

class AxWebInterface(
    val context: Context,
    val modDir: File
) {
    val PLUGINBIN: String
        get() = "${modDir}/system/bin"

    private fun processOptions(sb: StringBuilder, options: String?) {
        val opts = if (options == null) JSONObject() else {
            JSONObject(options)
        }

        val cwd = opts.optString("cwd")
        if (!TextUtils.isEmpty(cwd)) {
            sb.append("cd ${cwd};")
        }

        // 【v6.0 · Bug4】模块 system/bin 后置：安全 bin 与挂载 bin 保持在最前，
        // 模块自带的 settings/cmd 不能盖掉安全层包装器（与安装期 functions.sh 顺序一致）。
        sb.append("export PATH=\$PATH:$PLUGINBIN;")
        opts.optJSONObject("env")?.let { env ->
            env.keys().forEach { key ->
                sb.append("export ${key}=${env.getString(key)};")
            }
        }
    }

    @JavascriptInterface
    fun exec(command: String, options: String?): String {

        return runBlocking(Dispatchers.IO) {
            val finalCommand = StringBuilder()
            // 【v5.9】统一模块运行环境前缀（挂载层 → 安全层）放在最前；
            // 模块自己的 processOptions（cd / PATH=模块bin / env）与命令接在后面，
            // 整体再经 forExecWithIO 转义（execWithIO 外层有 sh -c "…"）。
            // 【v6.0 · Bug2】prefix 改为 suspend（要借 shell 通道读 marker / 关键文件），
            // 因此整段拼命令移进 runBlocking。
            finalCommand.append(
                runCatching { ModuleExecEnv.prefix(context, modDir.name) }.getOrDefault("")
            )
            processOptions(finalCommand, options)
            finalCommand.append(command)

            val result = AxeronPluginService.execWithIO(
                cmd = ModuleExecEnv.forExecWithIO(finalCommand.toString()),
                useBusybox = false,
                hideStderr = false,
                // 【v1.5.6 修复】WebUI 按钮命令不进入 AI 拦截分析（避免弹出上一次运行的拦截界面）
                skipAnalyzer = true,
            )
            Gson().toJson(result).toString()
        }
    }

    @JavascriptInterface
    fun toast(msg: String) {
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }
}
