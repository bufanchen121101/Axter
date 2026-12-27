package frb.axeron.manager.ui.screen

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.dropUnlessResumed
import com.fox2code.androidansi.ktx.parseAsAnsiAnnotatedString
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import frb.axeron.api.Axeron
import frb.axeron.api.AxeronPluginService
import frb.axeron.api.core.AxeronSettings
import frb.axeron.api.utils.AnsiFilter
import frb.axeron.manager.R
import frb.axeron.manager.features.ModuleExecEnv
import frb.axeron.manager.ui.component.AxSnackBarHost
import frb.axeron.manager.ui.component.KeyEventBlocker
import frb.axeron.manager.ui.util.LocalSnackbarHost
import frb.axeron.server.PluginInfo
import frb.axeron.shared.AxeronApiConstant
import frb.axeron.shared.PathHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Destination<RootGraph>
@Composable
fun ExecutePluginActionScreen(
    navigator: DestinationsNavigator,
    plugin: PluginInfo
) {
    val developerOptionsEnabled = AxeronSettings.getEnableDeveloperOptions()

    // 是否正在运行
    var isActionRunning by rememberSaveable { mutableStateOf(false) }

    val view = LocalView.current
    DisposableEffect(isActionRunning) {
        view.keepScreenOn = isActionRunning
        onDispose {
            view.keepScreenOn = false
        }
    }

    BackHandler(enabled = isActionRunning) {
        // Disable back button if action is running
    }

    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf("") }
    val logContent = rememberSaveable { StringBuilder() }

    LaunchedEffect(Unit) {
        if (text.isNotEmpty()) {
            return@LaunchedEffect
        }
        isActionRunning = true
        launch(Dispatchers.IO) {
            try {
                val pluginPath =
                    File(
                        PathHelper.getWorkingPath(
                            Axeron.getAxeronInfo().isRoot(),
                            AxeronApiConstant.folder.PARENT_PLUGIN
                        ), plugin.dirId
                    )
                val pluginBin = "${pluginPath.absolutePath}/system/bin"
                // 【v1.5.7】真实运行段同样用 `sh -vx`：`-v` 是写失败时唯一还能拿到
                // 命令原文（`echo 0 > /sys/...`）的通道，采集侧靠它还原被拒的写入。
                val cmd =
                    "export PATH=\$PATH:$pluginBin; cd \"$pluginPath\"; sh -vx ./action.sh; RES=\$?; cd /; exit \$RES"
                // 【v5.9】统一模块运行环境：挂载层（ShimMount 优先，否则 LinkMount）→ 安全层。
                // 与安装期 customize.sh / Igniter 常驻脚本同一套；开关都没开时返回空串，行为不变。
                val envPrefix = runCatching {
                    ModuleExecEnv.prefix(view.context, plugin.dirId)
                }.getOrDefault("")
                val runCmd = if (envPrefix.isEmpty()) cmd else envPrefix + cmd
                frb.axeron.manager.ai.RuntimeCommandTracer.begin()
                // 【v1.5.7】真实运行段同样跨分片缓存：onStderr 给的是 4096 字节原始分片，
                // 分片边界会把 `+ >/sys/...` 的前半个 `+ ` 切掉、或把 `+ echo x` 切成两条，
                // 半行被当成假指令、真正那条反而丢掉（与抓取段同一个坑）。
                val runErrBuf = StringBuilder()
                fun feedRunLine(line: String) {
                    if (!frb.axeron.manager.ai.RuntimeCommandTracer.enabled) return
                    // 【v1.5.0 后果优先】真实运行段同样按「后果」记录：
                    // 这样界面展示的是「这次运行真的改了哪些文件」，而不是一堆脚手架。
                    frb.axeron.manager.ai.RuntimeCommandTracer.noteXtrace(line)
                    if (frb.axeron.manager.ai.RuntimeCommandTracer.isTraceLine(line)) {
                        frb.axeron.manager.ai.RuntimeCommandTracer.addTrace(line)
                    } else {
                        // 【v1.4.8】同上：非 trace 行打断重定向与命令的相邻关系
                        frb.axeron.manager.ai.RuntimeCommandTracer.onInterleavedStderrLine(line)
                    }
                }
                AxeronPluginService.execWithIO(
                    // 【v5.9】runCmd 带统一运行环境前缀；execWithIO 外层是 sh -c "…"，
                    // 必须整体转义，否则前缀里的 $PATH 与 action 的 $?/$RES 会被外层提前展开。
                    cmd = ModuleExecEnv.forExecWithIO(runCmd),
                    onStdout = {
                        if (AnsiFilter.isScreenControl(it)) { // clear command
                            launch(Dispatchers.Main) {
                                text = AnsiFilter.stripAnsi(it) + "\n"
                            }
                        } else {
                            launch(Dispatchers.Main) {
                                text += "$it\n"
                            }
                        }
                        logContent.append(it).append("\n")
                    },
                    onStderr = {
                        // 【v1.5.7】stderr 里的 `+ ` 开头行就是 xtrace 真实执行指令，逐条喂给采集器。
                        // 跨分片缓存未完成的行（分片边界会把一行切成两半）—— 与抓取段同一个坑。
                        synchronized(runErrBuf) {
                            runErrBuf.append(it)
                            var idx = runErrBuf.indexOf("\n")
                            while (idx >= 0) {
                                feedRunLine(runErrBuf.substring(0, idx))
                                runErrBuf.delete(0, idx + 1)
                                idx = runErrBuf.indexOf("\n")
                            }
                        }
                        logContent.append(it).append("\n")
                    }
                )
                frb.axeron.manager.ai.RuntimeCommandTracer.end()

                // ============ 【v1.9.1】总开关关闭时也要落盘 ============
                // 真实运行段（cmd 本身带 `sh -x`）刚刚抓完整段执行，无论本次是否
                // 走过「拦截分析」，都把它写进「卸载恢复名单」：
                //   filesDir/rollback/{dirId}/{name}.axd_log
                // 这样即使用户把总开关关掉（默认关闭），卸载时依然有恢复依据。
                // 注意：此处不挂沙箱 —— 开关关闭时抓的就是**真实运行**这一次。
                val runSnapshot = frb.axeron.manager.ai.RuntimeCommandTracer.snapshot()
                val persistedCommands = runSnapshot
                if (persistedCommands.isNotEmpty()) {
                    try {
                        frb.axeron.manager.ai.UninstallRollback.persistLog(
                            view.context,
                            plugin,
                            persistedCommands
                        )
                    } catch (t: Throwable) {
                        android.util.Log.e("AIEngine", "卸载回滚日志落盘失败(真实运行段)", t)
                    }
                }
                // 【v6.1 · Bug4】运行后不再调用任何 AI：原 runtimeTraceBlock /
                // updateRuntimeTrace / analyzeRuntimeTrace 已移除（本模块运行不再产生 AI 请求）。
            } finally {
                // 【v1.4.8 修复 · 「卡在运行中」兜底】
                // 任何路径（正常结束 / 协程内部抛异常）
                // 都必须解锁界面：否则返回键被 BackHandler 吞掉、关闭按钮不渲染，
                // 用户只能停在「运行中」界面。
                isActionRunning = false
                frb.axeron.manager.ai.RuntimeCommandTracer.end()
            }
        }
    }

    val snackBarHost = LocalSnackbarHost.current
    val scrollState = rememberScrollState()

    val logSaved = stringResource(R.string.log_saved_to)
    val logFailed = stringResource(R.string.failed_to_save_log)

    Scaffold(
        topBar = {
            TopBar(
                isActionRunning = isActionRunning,
                onBack = dropUnlessResumed {
                    navigator.popBackStack()
                },
                onSave = {
                    if (!isActionRunning) {
                        scope.launch {
                            val format =
                                SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.getDefault())
                            val date = format.format(Date())

                            val baseDir = PathHelper.getPath(AxeronApiConstant.folder.PARENT_LOG)
                            if (!baseDir.exists()) {
                                baseDir.mkdirs()
                            }

                            val file = File(baseDir, "AxManager_action_log_${date}.log")

                            try {
                                val fos = Axeron.newFileService()
                                    .getStreamSession(file.absolutePath, true, false).outputStream
                                fos.write("$logContent\n".toByteArray())
                                fos.flush()

                                snackBarHost.showSnackbar(logSaved.format(file.absolutePath))
                            } catch (e: Exception) {
                                snackBarHost.showSnackbar(logFailed.format(e.message))
                            }
                        }
                    }
                }
            )
        },
        floatingActionButton = {
            if (!isActionRunning) {
                ExtendedFloatingActionButton(
                    text = { Text(text = stringResource(R.string.close)) },
                    icon = { Icon(Icons.Filled.Close, contentDescription = null) },
                    onClick = {
                        navigator.popBackStack()
                    }
                )
            }
        },
        snackbarHost = { AxSnackBarHost(snackBarHost) }
    ) { innerPadding ->
        KeyEventBlocker {
            it.key == Key.VolumeDown || it.key == Key.VolumeUp
        }
        Column(
            modifier = Modifier
                .fillMaxSize(1f)
                .padding(innerPadding)
                .verticalScroll(scrollState),
        ) {
            LaunchedEffect(text) {
                scrollState.animateScrollTo(scrollState.maxValue)
            }

            text = if (developerOptionsEnabled) logContent.toString() else text

            BasicText(
                modifier = Modifier.padding(8.dp),
                text = text.parseAsAnsiAnnotatedString(),
                style = MaterialTheme.typography.bodySmall.copy(
                    lineHeight = MaterialTheme.typography.bodyMedium.fontSize, // samain dengan fontSize
                    lineHeightStyle = LineHeightStyle(
                        alignment = LineHeightStyle.Alignment.Center,
                        trim = LineHeightStyle.Trim.Both
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace
                ),
                softWrap = true,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TopBar(
    isActionRunning: Boolean,
    onBack: () -> Unit = {},
    onSave: () -> Unit = {},
) {
    TopAppBar(
        title = {
            Text(
                text = stringResource(R.string.action),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
        },
        navigationIcon = {
            IconButton(
                onClick = onBack,
                enabled = !isActionRunning
            ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null) }
        },
        actions = {
            IconButton(
                onClick = onSave,
                enabled = !isActionRunning
            ) {
                Icon(
                    imageVector = Icons.Filled.Save,
                    contentDescription = null,
                )
            }
        },
    )
}
