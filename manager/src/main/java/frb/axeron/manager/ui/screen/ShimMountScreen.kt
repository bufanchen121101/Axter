package frb.axeron.manager.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import frb.axeron.api.Axeron
import frb.axeron.manager.features.linkmount.LinkMount
import frb.axeron.manager.features.shimmount.ShimMount
import frb.axeron.manager.ui.component.BottomInsetSnackbarHost
import frb.axeron.manager.ui.component.SettingsItem
import frb.axeron.manager.ui.component.rememberLoadingDialog
import frb.axeron.manager.ui.util.LocalSnackbarHost
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 设置 → 挂载（ShimMount）
 *
 * 卡片顺序按需求自上而下：
 *  0. shell 域限制提示卡 —— 常显在最上方，提示用 root 跑复制框里的指令解除限制
 *     （固定配色，不随主题变化）；
 *  1. 选择架构 .so —— 弹窗列出内置的四个架构库；
 *  2. 自动适配 —— 按设备首选 ABI 自动选库；
 *  3. 导入 .so —— 用户自选本地文件（SAF，无需存储权限）；
 *  4. 测试入口 —— 自动跑一遍全格式 shell 指令的映射与恢复。
 *
 * 未选择库时，模块页弹窗里的 ShimMount 开关保持置灰（判据就是 [ShimMount.isReady]）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Destination<RootGraph>
@Composable
fun ShimMountScreen(navigator: DestinationsNavigator) {
    val context = LocalContext.current
    val snackBarHost = LocalSnackbarHost.current
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(rememberTopAppBarState())
    val scope = rememberCoroutineScope()
    val loading = rememberLoadingDialog()

    val supported = remember { ShimMount.isSupported() }
    var selectedName by remember { mutableStateOf(ShimMount.selectedName(context)) }
    var selectedArch by remember { mutableStateOf(ShimMount.selectedArch(context)) }
    var engineStatus by remember { mutableStateOf("") }
    var showArchPicker by remember { mutableStateOf(false) }
    var testLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var testResult by remember { mutableStateOf<Boolean?>(null) }
    // 挂载页最上方的 ShimMount 开关：与模块页弹窗里的开关读同一份持久化状态。
    var shimMountOn by remember { mutableStateOf(ShimMount.isEnabled(context)) }
    var shimMountReady by remember { mutableStateOf(ShimMount.isReady(context)) }
    // 强制恢复确认弹窗（LinkMount 关闭/卸载卡住时的逃生口）
    var showForceRecover by remember { mutableStateOf(false) }

    fun refreshStatus() {
        scope.launch { engineStatus = ShimMount.status(context) }
    }

    LaunchedEffect(Unit) { refreshStatus() }

    // 导入用户自选的 .so：OpenDocument 返回的是临时可读 Uri，读完即可，不需要任何存储权限。
    val importSo = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val outcome = loading.withLoading { ShimMount.importSo(context, uri) }
            if (outcome.ok) {
                selectedName = ShimMount.selectedName(context)
                selectedArch = ShimMount.selectedArch(context)
                shimMountReady = ShimMount.isReady(context)
                refreshStatus()
            }
            outcome.message?.let { snackBarHost.showSnackbar(it) }
        }
    }

    fun pickBuiltin(archId: String) {
        scope.launch {
            val outcome = loading.withLoading { ShimMount.applyBuiltin(context, archId) }
            if (outcome.ok) {
                selectedName = ShimMount.selectedName(context)
                selectedArch = ShimMount.selectedArch(context)
                shimMountReady = ShimMount.isReady(context)
                refreshStatus()
            }
            outcome.message?.let { snackBarHost.showSnackbar(it) }
        }
    }

    // 挂载页最上方的 ShimMount 开关：与模块页弹窗的 toggleShimMount 同一套逻辑，
    // 开启即把现有模块逐个按映射方式安装，关闭即删规则并把模块搬回默认目录。
    fun toggleShimMount(target: Boolean) {
        scope.launch {
            val outcome = loading.withLoading {
                val plugins = runCatching { Axeron.getPlugins() }.getOrDefault(emptyList())
                if (target) ShimMount.enable(context, plugins) else ShimMount.disable(context, plugins)
            }
            shimMountOn = ShimMount.isEnabled(context)
            shimMountReady = ShimMount.isReady(context)
            refreshStatus()
            outcome.message?.let { snackBarHost.showSnackbar(it) }
        }
    }

    Scaffold(
        topBar = {
            ShimMountTopBar(
                onBack = { navigator.popBackStack() },
                scrollBehavior = scrollBehavior
            )
        },
        snackbarHost = { BottomInsetSnackbarHost(snackBarHost) }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .padding(paddingValues)
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .verticalScroll(rememberScrollState())
                .padding(top = 16.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {

            // ---------- 顶部：ShimMount 挂载开关 ----------
            // 放在挂载页最上方，避免用户找不到开关（模块页弹窗里的同名开关仍然保留）。
            if (supported) {
                val shimMountHint = "未选择 .so —— 请先在下方选择架构 .so或点「自动适配」"
                SettingsItem(
                    iconVector = Icons.Filled.Memory,
                    label = "ShimMount挂载",
                    description = when {
                        shimMountOn -> "已开启：模块按自身 mount/manifest 自动生成映射，删规则即恢复"
                        shimMountReady -> "开启后模块按映射方式运行；关闭即删规则并还原模块目录"
                        else -> shimMountHint
                    },
                    checked = shimMountOn,
                    switchEnabled = shimMountReady || shimMountOn,
                    onSwitchChange = {
                        when {
                            shimMountReady || shimMountOn -> toggleShimMount(it)
                            else -> scope.launch { snackBarHost.showSnackbar(shimMountHint) }
                        }
                    },
                    onClick = {
                        if (!shimMountReady && !shimMountOn) {
                            scope.launch { snackBarHost.showSnackbar(shimMountHint) }
                        }
                    }
                )
            }

            // ---------- 强制恢复 LinkMount（关闭/卸载卡住时的逃生口） ----------
            SettingsItem(
                iconVector = Icons.Filled.Warning,
                label = "强制恢复 LinkMount",
                description = "关闭/卸载卡住时用：尽力还原并清理残留，无法还原的账目会被丢弃",
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                onClick = { showForceRecover = true }
            )

            // ---------- 0. shell 域限制提示卡（常显） ----------
            ShellSecureSettingsCard()

            // ---------- 1. 选择架构 .so ----------
            SettingsItem(
                iconVector = Icons.Filled.Memory,
                label = "选择架构 .so",
                description = when {
                    !supported -> "仅 adb 工作模式下可用（root 模式不提供）"
                    selectedName != null -> "当前：$selectedName"
                    else -> "尚未选择 —— 未选择时模块页的 ShimMount 开关不可打开"
                },
                trailingArrow = true,
                onClick = { showArchPicker = true }
            ) { _, _ ->
                if (engineStatus.isNotBlank()) {
                    Text(
                        text = engineStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                    )
                }
            }

            // ---------- 2. 自动适配 ----------
            SettingsItem(
                iconVector = Icons.Filled.AutoFixHigh,
                label = "自动适配",
                description = "按设备 ABI 自动选择：${ShimMount.deviceAbi()}",
                onClick = {
                    scope.launch {
                        val outcome = loading.withLoading { ShimMount.autoSelect(context) }
                        if (outcome.ok) {
                            selectedName = ShimMount.selectedName(context)
                            selectedArch = ShimMount.selectedArch(context)
                            shimMountReady = ShimMount.isReady(context)
                            refreshStatus()
                        }
                        outcome.message?.let { snackBarHost.showSnackbar(it) }
                    }
                }
            )

            // ---------- 3. 导入 .so ----------
            SettingsItem(
                iconVector = Icons.Filled.FileOpen,
                label = "导入 .so",
                description = "自己选择本地 .so 文件导入使用",
                onClick = { importSo.launch(arrayOf("*/*")) }
            )

            // ---------- 4. 测试入口 ----------
            SettingsItem(
                iconVector = Icons.Filled.PlayArrow,
                label = "测试映射与恢复",
                description = if (testResult == null) {
                    "自动测试全部 shell 指令格式的映射与恢复"
                } else if (testResult == true) {
                    "上次测试：全部通过"
                } else {
                    "上次测试：存在失败项，请查看下方输出"
                },
                onClick = {
                    scope.launch {
                        testResult = null
                        testLines = emptyList()
                        val result = loading.withLoading { ShimMount.selfTest(context) }
                        result.getOrNull()?.let { lines ->
                            testLines = lines
                            testResult = lines.any { it.contains("FAIL=0") } &&
                                    !lines.any { it.startsWith("SO_MISSING") }
                        }
                        result.exceptionOrNull()?.let {
                            testLines = listOf("执行失败：" + (it.message ?: ""))
                            testResult = false
                        }
                        refreshStatus()
                    }
                }
            ) { _, _ ->
                if (testLines.isNotEmpty()) {
                    HorizontalDivider()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp)
                    ) {
                        testLines.forEach { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (line.contains("FAIL=0") || line.contains("PASS"))
                                    MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }

    // LinkMount 强制恢复确认弹窗
    if (showForceRecover) {
        AlertDialog(
            onDismissRequest = { showForceRecover = false },
            title = { Text("强制恢复 LinkMount？") },
            text = {
                Text(
                    "将逐模块 unmount（失败行丢弃）、unpack 符号链接、删除 enabled 与 bin、清理账本。\n" +
                            "之后状态会回到「未开启 LinkMount」。不可恢复的项会列在结果里。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showForceRecover = false
                    scope.launch {
                        val outcome = loading.withLoading { LinkMount.forceRecover(context) }
                        refreshStatus()
                        outcome.message?.let { snackBarHost.showSnackbar(it) }
                    }
                }) { Text("强制恢复") }
            },
            dismissButton = {
                TextButton(onClick = { showForceRecover = false }) { Text("取消") }
            }
        )
    }

    // 内置架构选择弹窗
    if (showArchPicker) {
        AlertDialog(
            onDismissRequest = { showArchPicker = false },
            title = { Text("选择架构 .so") },
            text = {
                Column {
                    ShimMount.BUILTIN.forEach { arch ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    showArchPicker = false
                                    pickBuiltin(arch.id)
                                }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selectedArch == arch.id,
                                onClick = null
                            )
                            Text(
                                text = arch.label,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showArchPicker = false }) { Text("取消") }
            }
        )
    }
}

/** root 解除 shell 域限制的指令。 */
private const val SHELL_PERM_GRANT_COMMAND =
    "su -c 'pm grant --user 0 com.android.shell android.permission.WRITE_SECURE_SETTINGS'"

/**
 * shell 域限制提示卡：常显在挂载页最上方。
 *
 * 【配色】全部是固定色值，故意不取 MaterialTheme.colorScheme ——
 * 这样换主题、换动态取色都不会改变这张卡片的样子。
 * 【布局】上面一行提示文字，下面是等宽字体的指令框，复制按钮贴在指令框右上角。
 */
@Composable
private fun ShellSecureSettingsCard() {
    val context = LocalContext.current
    val cardBg = Color(0xFFFFF4E5)
    val cardBorder = Color(0xFFFFCC80)
    val textColor = Color(0xFF6B4400)
    val codeBg = Color(0xFFFFFFFF)
    val codeBorder = Color(0xFFE8D5B7)
    val codeText = Color(0xFF4A3300)

    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(cardBg)
            .border(1.dp, cardBorder, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "由于目前root对shell域的限制，如果您的设备有root权限，请使用root运行以下指令解除限制",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = textColor
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(codeBg)
                .border(1.dp, codeBorder, RoundedCornerShape(10.dp))
        ) {
            Text(
                text = SHELL_PERM_GRANT_COMMAND,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = codeText,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, top = 12.dp, end = 48.dp, bottom = 12.dp)
            )
            IconButton(
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(
                        ClipData.newPlainText("axter-root-grant", SHELL_PERM_GRANT_COMMAND)
                    )
                    copied = true
                },
                modifier = Modifier.align(Alignment.TopEnd)
            ) {
                Icon(
                    imageVector = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                    contentDescription = if (copied) "已复制" else "复制",
                    tint = textColor,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShimMountTopBar(
    onBack: () -> Unit = {},
    scrollBehavior: TopAppBarScrollBehavior? = null
) {
    TopAppBar(
        title = {
            Text(
                text = "挂载",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Black
            )
        },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
            }
        },
        scrollBehavior = scrollBehavior
    )
}
