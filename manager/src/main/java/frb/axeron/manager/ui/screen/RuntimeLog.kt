package frb.axeron.manager.ui.screen

import android.os.Build
import android.os.Environment
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import frb.axeron.api.AxeronPluginService
import frb.axeron.api.AxeronRuntimeLog
import frb.axeron.manager.AxeronApplication
import frb.axeron.manager.R
import frb.axeron.manager.owner.DeviceOwnerPrivilege
import frb.axeron.manager.owner.DeviceOwnerState
import frb.axeron.manager.ui.component.BottomInsetSnackbarHost
import frb.axeron.manager.ui.util.LocalSnackbarHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 运行日志页面（软件内抓取日志入口）。
 *
 * ## 布局（v1.5.0 收敛）
 * 页面只做一件事：**展示全部运行日志**。导出收进右上角的一个按钮，
 * 不再在正文上方堆刷新 / 复制 / 清空 / 快照 / logcat 等按钮条。
 *
 * ## 实现约束
 * - 只读 [AxeronRuntimeLog] 与系统公开 API，不改动任何既有功能；
 * - 显示上限 [MAX_DISPLAY_CHARS]，避免超长文本拖垮 Compose。
 */
private const val MAX_DISPLAY_CHARS = 120_000

@OptIn(ExperimentalMaterial3Api::class)
@Destination<RootGraph>
@Composable
fun RuntimeLogScreen(navigator: DestinationsNavigator) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackBarHost = LocalSnackbarHost.current
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(rememberTopAppBarState())

    var content by remember { mutableStateOf("") }
    var exporting by remember { mutableStateOf(false) }

    val failedText = stringResource(R.string.failed_to_save_log)

    fun refresh() {
        content = AxeronRuntimeLog.snapshot().takeLast(MAX_DISPLAY_CHARS)
    }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { AxeronRuntimeLog.init(context) }
        refresh()
    }

    /** 右上角导出：把日志 + 环境快照写到 Download，完成后提示路径。 */
    fun exportLog() {
        if (exporting) return
        exporting = true
        scope.launch {
            val path = withContext(Dispatchers.IO) { exportToDownload() }
            exporting = false
            refresh()
            snackBarHost.showSnackbar(path?.let { "已导出到：$it" } ?: failedText)
        }
    }

    Scaffold(
        topBar = {
            TopBar(
                onBack = { navigator.popBackStack() },
                onExport = { exportLog() },
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { BottomInsetSnackbarHost(snackBarHost) },
    ) { paddingValues ->
        SelectionContainer(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .verticalScroll(rememberScrollState())
                // 悬浮底栏：滚动内容底部留白（滚到底时最后一行不被玻璃栏遮住）
                .padding(bottom = 120.dp),
        ) {
            Text(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                text = content.ifBlank { stringResource(R.string.runtime_log_empty) },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 环境快照：把定位问题所需的关键状态一次性抓下来。
 *
 * 只使用公开 API + [AxeronPluginService] 的公开 getter，全部包在 runCatching 里，
 * 任何一项失败都不影响其余项的采集。
 */
private fun buildEnvSnapshot(context: android.content.Context): String {
    val sb = StringBuilder()
    fun line(k: String, v: Any?) = sb.append(k).append(" = ").append(v).append('\n')

    line("time", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
    line("device", Build.MANUFACTURER + " " + Build.MODEL)
    line("android", Build.VERSION.RELEASE + " (sdk " + Build.VERSION.SDK_INT + ")")
    line("abi", Build.SUPPORTED_ABIS.joinToString(","))
    runCatching {
        val pi = context.packageManager.getPackageInfo(context.packageName, 0)
        line("app", context.packageName + " " + pi.versionName + " (" + pi.longVersionCode + ")")
    }
    runCatching { line("root_mode", AxeronPluginService.ROOT_MODE) }
    runCatching { line("AXERONDIR", AxeronPluginService.AXERONDIR) }
    runCatching { line("AXERONBIN", AxeronPluginService.AXERONBIN) }
    runCatching { line("BUSYBOX", AxeronPluginService.BUSYBOX) }
    runCatching { line("BUSYBOX exists", File(AxeronPluginService.BUSYBOX).exists()) }
    runCatching { line("BASEAPK", AxeronPluginService.BASEAPK) }
    runCatching {
        val f = File(AxeronPluginService.AXERONBIN, "functions.sh")
        line("functions.sh", "exists=" + f.exists() + " size=" + f.length())
    }
    runCatching {
        val f = File(AxeronPluginService.AXERONBIN, "functions.sh")
        val hasFn = f.exists() && f.readText().contains("install_plugin")
        line("functions.sh install_plugin", hasFn)
    }
    runCatching {
        val flags = DeviceOwnerState.queryOwnerFlags(context)
        line("isDeviceOwner", flags.first)
        line("isProfileOwner", flags.second)
        line("DeviceOwnerState.admin", DeviceOwnerState.admin.flattenToString())
    }
    runCatching { line("localDpmUsable", DeviceOwnerPrivilege.isLocalDpmUsable(context)) }
    runCatching {
        line("shizuku pingBinder", rikka.shizuku.Shizuku.pingBinder())
        line(
            "shizuku permission",
            rikka.shizuku.Shizuku.checkSelfPermission() ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
        )
    }
    runCatching {
        line(
            "external storage writable",
            Environment.getExternalStorageDirectory()?.canWrite()
        )
    }
    return sb.toString()
}

/** 导出日志到 Download 目录，返回结果文案；失败返回 null。 */
private fun exportToDownload(): String? = runCatching {
    val dir = File(Environment.getExternalStorageDirectory(), "Download")
    if (!dir.exists()) dir.mkdirs()
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val target = File(dir, "AxManagerLog_" + stamp + ".txt")
    target.writeText(
        buildString {
            append("=== Axter runtime log ===\n")
            append("file: ").append(AxeronRuntimeLog.filePath()).append('\n')
            append("=== log ===\n")
            append(AxeronRuntimeLog.snapshot())
            append("\n=== env ===\n")
            append(buildEnvSnapshot(AxeronApplication.axeronApp))
        }
    )
    target.absolutePath
}.getOrNull()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TopBar(
    onBack: () -> Unit = {},
    onExport: () -> Unit = {},
    scrollBehavior: TopAppBarScrollBehavior? = null,
) {
    TopAppBar(
        title = {
            Text(
                text = stringResource(R.string.runtime_log),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
        },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
            }
        },
        actions = {
            // 唯一的附加操作：导出（在右上角）
            IconButton(onClick = onExport) {
                Icon(
                    imageVector = Icons.Filled.Save,
                    contentDescription = stringResource(R.string.runtime_log_export),
                )
            }
        },
        scrollBehavior = scrollBehavior,
    )
}
