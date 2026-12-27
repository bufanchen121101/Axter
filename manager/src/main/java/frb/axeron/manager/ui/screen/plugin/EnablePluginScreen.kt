package frb.axeron.manager.ui.screen.plugin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import frb.axeron.manager.R
import frb.axeron.manager.ui.component.AxSnackBarHost
import frb.axeron.manager.ui.component.KeyEventBlocker
import frb.axeron.manager.ui.util.LocalSnackbarHost
import frb.axeron.manager.ui.viewmodel.ViewModelGlobal
import frb.axeron.server.PluginInfo
import frb.axeron.shared.AxeronApiConstant
import frb.axeron.shared.PathHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 启用模块界面。
 *
 * 【R1】启用模块不再做运行前拦截分析：进入页面直接 togglePlugin 启用 + ignite，
 * 保留启用过程的进度提示与输出。
 */
@Destination<RootGraph>
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnablePluginScreen(
    navigator: DestinationsNavigator,
    plugin: PluginInfo,
    viewModelGlobal: ViewModelGlobal,
) {
    val pluginViewModel = viewModelGlobal.pluginViewModel

    var isRunning by remember { mutableStateOf(true) }

    var stage by remember { mutableStateOf("正在准备启用…") }

    val view = LocalView.current
    DisposableEffect(isRunning) {
        view.keepScreenOn = isRunning
        onDispose {
            view.keepScreenOn = false
        }
    }

    // 【v1.4.0 修复⑥】分析 / 抓取 / 等待决策期间按返回 = 中止本次启用并退出界面。
    //
    // 旧实现是空实现（`BackHandler(enabled = isRunning) { /* 分析中禁止返回 */ }`），
    // 会**吞掉返回键**。用户在「抓取指令完成后直接返回、没有点底部按钮」时，返回被吞、
    // isRunning 恒为 true，界面就一直停在「正在分析模块」——看起来永久卡死，只能杀掉
    // 进程重进。
    //
    // 现在：直接结束运行态并返回上一页；LaunchedEffect 协程会随组合销毁自动取消。
    BackHandler(enabled = isRunning) {
        isRunning = false
        navigator.popBackStack()
    }

    val scope = rememberCoroutineScope()

    // 注意：必须用 remember（非 rememberSaveable）。若用 rememberSaveable，用户在
    // 卡住/返回后再次进入时，text 会被恢复成非"正在初始化…"的旧值，导致下面 guard
    // 判定成立直接 return，整个分析流程永不启动 → 永久卡在"正在准备分析…"。
    // 用 remember：每次导航真实进入都是全新组合，text 恒为初始值，协程必然启动。
    var text by remember { mutableStateOf("正在初始化…") }

    suspend fun dbg(msg: String) {
        try {
            frb.axeron.api.AxeronPluginService.execProcessSafe(
                cmd = arrayOf("/system/bin/sh", "-c", "echo \"${System.currentTimeMillis()} EnableScreen: $msg\" >> /data/local/tmp/ax_trace_debug.log 2>/dev/null"),
                env = frb.axeron.api.Axeron.getEnvironment()
            )
        } catch (_: Throwable) { }
    }

    LaunchedEffect(Unit) {
        dbg("== EnablePluginScreen LaunchedEffect 进入 ==")
        // LaunchedEffect(Unit) 只在组合首次进入时执行一次，无需 text guard。
        // 原 guard（if text!="正在初始化…" return）配合 rememberSaveable 是致命 bug 来源，
        // 已删除。
        launch(Dispatchers.IO) {
            // 【v6.1 · Bug3】原「启用脚本探测（existingScripts）」已移除：仅用于 AI 分析提示，无实际用途。

            // 真正启用：写标记 + 触发 ignite 让 Igniter 执行 service.sh 注册
            //
            // 【v1.4.4 修复】整段包 try/catch：旧实现没有兜底，togglePlugin 一旦抛异常
            // （Shizuku 断开、目录不可写等），协程直接崩在这个 launch 里，
            // isRunning 永远停在 true ⇒「正在启用模块」弹窗永不消失、界面卡死，
            // 用户只能退回列表重来。现在异常也会走正常收尾并给出可读原因。
            suspend fun doEnable() {
                try {
                    stage = "正在启用模块…"
                    dbg("doEnable 开始: togglePlugin")
                    val ok = AxeronPluginService.togglePlugin(plugin.dirId, true, plugin.backup)
                    dbg("doEnable togglePlugin ok=$ok")
                    if (ok) {
                        runCatching { AxeronPluginService.igniteSuspendService() }
                        dbg("doEnable ignite 完成")
                    }
                    pluginViewModel.markNeedRefresh()
                    launch(Dispatchers.Main) {
                        text = if (ok) "✅ 模块已启用\n\n${plugin.prop.name} 已成功启用。" else "❌ 启用失败"
                    }
                } catch (t: Throwable) {
                    dbg("doEnable 异常: ${t.message}")
                    launch(Dispatchers.Main) {
                        text = "❌ 启用失败\n\n${t.message ?: t.toString()}"
                    }
                } finally {
                    isRunning = false
                    dbg("doEnable 完成 isRunning=false")
                }
            }

            // 【R1】启用模块不再做拦截抓取 / 规则分析 / 决策弹窗：直接启用
            dbg("直接启用 dirId=${plugin.dirId}")
            doEnable()
        }
    }

    val snackBarHost = LocalSnackbarHost.current
    val scrollState = rememberScrollState()

    val logSaved = stringResource(R.string.log_saved_to)
    val logFailed = stringResource(R.string.failed_to_save_log)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "启用 ${plugin.prop.name}",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = dropUnlessResumed { navigator.popBackStack() },
                            enabled = !isRunning
                        ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null) }
                        // 【v6.1 · Bug3】原「AI 分析」按钮已移除（R1 后文本已无指令可分析）。
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            if (!isRunning) {
                                scope.launch {
                                    val format = SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.getDefault())
                                    val date = format.format(Date())
                                    val baseDir = PathHelper.getPath(AxeronApiConstant.folder.PARENT_LOG)
                                    if (!baseDir.exists()) baseDir.mkdirs()
                                    val file = File(baseDir, "AxManager_enable_log_${date}.log")
                                    try {
                                        val fos = Axeron.newFileService()
                                            .getStreamSession(file.absolutePath, true, false).outputStream
                                        fos.write(text.toByteArray())
                                        fos.flush()
                                        snackBarHost.showSnackbar(logSaved.format(file.absolutePath))
                                    } catch (e: Exception) {
                                        snackBarHost.showSnackbar(logFailed.format(e.message))
                                    }
                                }
                            }
                        },
                        enabled = !isRunning
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Save,
                            contentDescription = null,
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            if (!isRunning) {
                ExtendedFloatingActionButton(
                    text = { Text(text = stringResource(R.string.close)) },
                    icon = { Icon(Icons.Filled.Close, contentDescription = null) },
                    onClick = { navigator.popBackStack() }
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

            // 【v1.4.4 修复】这里原有一行
            //   text = if (developerOptionsEnabled) logContent.toString() else text
            // 是「点启用后看不到任何输出」的根因：
            //   · logContent 在全文件中从未被 append 过（只有声明/导出/读取三处），恒为空串；
            //   · 只要开了「开发者模式」，每次重组都会把 state 里的 text 覆盖成 ""，
            //     连 doEnable() 写入的「✅ 模块已启用」也会被立刻清掉；
            //   · 它还是渲染期副作用（在 Composition 里给 state 赋值）。
            // 现已删除，下面直接显示 text 本身。

            BasicText(
                modifier = Modifier.padding(8.dp),
                text = text.parseAsAnsiAnnotatedString(),
                style = MaterialTheme.typography.bodySmall.copy(
                    lineHeight = MaterialTheme.typography.bodyMedium.fontSize,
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

    if (isRunning) {
        AlertDialog(
            onDismissRequest = { /* 分析中不允许关闭 */ },
            confirmButton = {},
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(text = "正在启用模块", style = MaterialTheme.typography.titleMedium)
                }
            },
            text = {
                Text(text = stage, style = MaterialTheme.typography.bodyMedium)
            }
        )
    }

}
