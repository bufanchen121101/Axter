package frb.axeron.manager.ui.screen.plugin

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fox2code.androidansi.ktx.parseAsAnsiAnnotatedString
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import frb.axeron.manager.features.script.ScriptModule
import frb.axeron.manager.features.script.ScriptRunner
import frb.axeron.manager.features.script.ScriptStore

/**
 * 点「运行」后打开的**全屏运行页**（需求 5）。
 *
 * 上一版把输出塞在脚本卡片里（`heightIn(max=220.dp)` 的小框），与 shell 模块的
 * 全屏终端界面完全不是一套东西。这里改为：
 *  - 独立 Destination，进场即运行一次；
 *  - 输出区占满剩余高度，逐行 ANSI 解析 + 等宽字体 + 自动滚到底；
 *  - 底部固定状态条（运行中 / 退出码 / 耗时 / 执行身份），与 shell 的执行回显口径一致。
 *
 * 参数由 [ScriptRunRequest] 在导航前暂存（Compose Destinations 的参数通道只传 id，
 * 参数值里可能有空格 / 引号 / 中文，不适合拼进路由）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Destination<RootGraph>
@Composable
fun ScriptRunScreen(
    navigator: DestinationsNavigator,
    moduleId: String,
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()

    val module: ScriptModule? = remember(moduleId) {
        ScriptStore.list(context).firstOrNull { it.id == moduleId }
    }

    val logs = remember(moduleId) { mutableStateListOf<String>() }
    var running by remember(moduleId) { mutableStateOf(false) }
    var status by remember(moduleId) { mutableStateOf("准备运行…") }
    var runKey by remember(moduleId) { mutableIntStateOf(0) }

    LaunchedEffect(module?.id, runKey) {
        val target = module ?: run {
            status = "脚本不存在（可能已被卸载）"
            return@LaunchedEffect
        }
        running = true
        status = "运行中…"
        logs.clear()
        val params = ScriptRunRequest.take(target.id)
        // 一次性拿最终结果再逐行渲染：onLine 回调发生在 IO 线程且是批量末尾回调，
        // 与主线程的 logs 读写存在竞态（会出现重复行 / 顺序错乱），这里不用它。
        val result = ScriptRunner.run(context, target, params)
        result.output.ifBlank { "（无输出）" }.split('\n').forEach { logs.add(it) }
        logs.add("")
        logs.add("# 身份 ${result.identity}  退出码 ${result.code}  耗时 ${result.durationMs}ms")
        status = if (result.ok) "运行完成" else "运行失败（退出码 ${result.code}）"
        running = false
    }

    // 有新输出就滚到底（与 shell 模块一致）。
    LaunchedEffect(logs.size) {
        if (logs.isNotEmpty()) listState.animateScrollToItem(logs.lastIndex)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = module?.name ?: "脚本运行",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = module?.let { permissionText(it.permission) } ?: moduleId,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { navigator.navigateUp() }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(
                        enabled = !running && module != null,
                        onClick = { runKey++ },
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "重新运行")
                    }
                },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (running) {
                        CircularProgressIndicator(
                            modifier = Modifier.width(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(
                            text = "运行中…",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(start = 10.dp),
                        )
                    } else {
                        Text(
                            text = status,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                    Button(
                        enabled = !running && module != null,
                        onClick = { runKey++ },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = null,
                        )
                        Text(text = "重新运行", modifier = Modifier.padding(start = 6.dp))
                    }
                }
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        ) {
            if (logs.isEmpty() && !running) {
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(14.dp),
                )
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(14.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                items(logs.size) { index ->
                    val line = logs[index]
                    BasicText(
                        text = line.parseAsAnsiAnnotatedString(),
                        style = MaterialTheme.typography.bodySmall.copy(
                            lineHeight = MaterialTheme.typography.bodyMedium.fontSize,
                            lineHeightStyle = LineHeightStyle(
                                alignment = LineHeightStyle.Alignment.Center,
                                trim = LineHeightStyle.Trim.Both,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            fontFamily = FontFamily.Monospace,
                        ),
                        softWrap = true,
                    )
                }
            }
        }
    }
}

private fun permissionText(permission: frb.axeron.manager.features.script.ScriptPermission): String =
    when (permission) {
        frb.axeron.manager.features.script.ScriptPermission.ROOT -> "root (uid 0)"
        frb.axeron.manager.features.script.ScriptPermission.SHELL -> "shell (uid 2000)"
        frb.axeron.manager.features.script.ScriptPermission.APP -> "app (sandbox)"
    }

/**
 * 导航前暂存的「本次运行参数」。
 *
 * 只用于把参数框里选好的值交给运行页，运行页 `take()` 后立即清空，
 * 不落盘、不跨脚本复用。
 */
object ScriptRunRequest {
    private var pendingId: String? = null
    private var pendingParams: Map<String, String> = emptyMap()

    @Synchronized
    fun put(moduleId: String, params: Map<String, String>) {
        pendingId = moduleId
        pendingParams = params
    }

    @Synchronized
    fun take(moduleId: String): Map<String, String> {
        if (pendingId != moduleId) return emptyMap()
        val value = pendingParams
        pendingId = null
        pendingParams = emptyMap()
        return value
    }
}
