package frb.axeron.manager.ui.screen

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Update
import androidx.compose.material3.CardDefaults
import frb.axeron.manager.ui.component.LocalBottomBarInset
import frb.axeron.manager.ui.component.ElevatedCard
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.generated.destinations.ActivateScreenDestination
import com.ramcosta.composedestinations.generated.destinations.QuickShellScreenDestination
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import frb.axeron.api.Axeron
import frb.axeron.api.AxeronCommandSession
import frb.axeron.api.AxeronPluginService
import frb.axeron.api.core.Starter
import frb.axeron.api.core.AxeronSettings
import frb.axeron.manager.BuildConfig
import frb.axeron.manager.R
import frb.axeron.manager.features.ModuleExecEnv
import frb.axeron.manager.ui.AxActivity
import frb.axeron.manager.ui.component.PowerDialog
import frb.axeron.manager.ui.component.rememberConfirmDialog
import frb.axeron.manager.ui.component.rememberLoadingDialog
import frb.axeron.manager.ui.icon.AxeronIcons
import frb.axeron.manager.ui.util.checkNewVersion
import frb.axeron.manager.ui.util.module.LatestVersionInfo
import frb.axeron.manager.ui.theme.LocalGlassEdgeEnabled
import frb.axeron.manager.util.PrivilegeRouter
import frb.axeron.manager.util.RootManager
import frb.axeron.manager.ui.viewmodel.ActivateViewModel
import frb.axeron.manager.ui.viewmodel.ViewModelGlobal
import frb.axeron.shared.AxeronApiConstant.server.VERSION_CODE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Destination<RootGraph>(start = true)
@Composable
fun HomeScreen(navigator: DestinationsNavigator, viewModelGlobal: ViewModelGlobal) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(rememberTopAppBarState())
    val pluginViewModel = viewModelGlobal.pluginViewModel
    val privilegeViewModel = viewModelGlobal.privilegeViewModel
    val activateViewModel = viewModelGlobal.activateViewModel
    // 首页顶栏在自定义背景开启后直接透出背景，不再覆盖一层白/灰的色带。
    val customBackgroundEnabled = LocalGlassEdgeEnabled.current

    val isRunning = activateViewModel.activateStatus is ActivateViewModel.ActivateStatus.Running

    // 【主页身份条】当前选择的执行身份（持久化在 AxeronSettings）。
    var identity by remember { mutableStateOf(PrivilegeRouter.selectedIdentity()) }
    // 【v1.5.1 · 需求①】待确认的身份切换目标：非 null 时弹确认框。
    // 只有点「确定」才写入偏好并重启；点「取消」直接丢弃，任何状态都不改。
    var pendingIdentity by remember { mutableStateOf<PrivilegeRouter.Identity?>(null) }

    val homeScope = rememberCoroutineScope()
    val homeContext = LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                colors = if (customBackgroundEnabled) {
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                    )
                } else {
                    TopAppBarDefaults.topAppBarColors()
                },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                modifier = Modifier.padding(start = 10.dp),
                                text = stringResource(R.string.app_name),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                modifier = Modifier.padding(start = 10.dp),
                                text = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                },
                actions = {
                    val loadingDialog = rememberLoadingDialog()
                    val scope = rememberCoroutineScope()

                    var showDialog by remember { mutableStateOf(false) }

                    if (showDialog) {
                        PowerDialog(
                            onDismiss = { showDialog = false },
                            onReignite = {
                                scope.launch {
                                    val success = loadingDialog.withLoading {
                                        AxeronPluginService.igniteSuspendService()
                                    }

                                    if (success) {
                                        pluginViewModel.fetchModuleList()
                                    }
                                }
                            },
                            // 【需求②】取消激活（上滑）必须立刻生效。
                            // 旧实现只调 Axeron.destroy()，界面状态没有任何代码刷新，
                            // 而且 binder 断线监听器还会把服务当成「意外掉线」自动重连，
                            // 于是界面一直停在「已激活」，必须退出重进软件才变。
                            // 现在统一交给 ViewModel：压住自动重连 → 立即置未激活
                            // → destroy → 等 binder 真正断开。
                            onShutdown = {
                                scope.launch {
                                    activateViewModel.deactivateNow()
                                }
                            },
                            onRestart = {
                                Axeron.newProcess(
                                    AxeronCommandSession.getQuickCmd(
                                        Starter.internalCommand,
                                        true,
                                        false
                                    ),
                                    null,
                                    null
                                )
                            }
                        )
                    }

                    AnimatedVisibility(visible = isRunning) {
                        IconButton(
                            modifier = Modifier.padding(end = 2.dp),
                            onClick = { showDialog = true }
                        ) {
                            Icon(
                                imageVector = Icons.Default.PowerSettingsNew,
                                contentDescription = "Shutdown"
                            )
                        }

                    }
                    Spacer(modifier = Modifier.padding(end = 12.dp))

                    // 【v1.3.0】主页右上角「软件管理」入口已迁移至
                    // 底部导航栏「特权」页（PrivilegeScreen）内，此处不再提供入口。
                },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionButton = {
            AnimatedVisibility(visible = isRunning) {
                // 右下角**始终**是「运行指令」入口，不随权限身份变化。
                // 旧实现里选 root / root-shell 会把它换成「重启」，与用户预期不符，已移除。
                FloatingActionButton(
                    // 悬浮底栏占位：不让「运行指令」入口落进底栏区域被盖住（见 ui/component/BottomBarInset.kt）
                    modifier = Modifier.padding(bottom = LocalBottomBarInset.current),
                    onClick = {
                        navigator.navigate(QuickShellScreenDestination)
                    }
                ) {
                    Icon(Icons.Filled.Terminal, null)
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 12.dp)
                .padding(bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            StatusCard(
                activateViewModel = activateViewModel,
                moduleCount = pluginViewModel.plugins.size,
                privilegeCount = privilegeViewModel.privilegedCount,
                // 【本次需求】运行中卡片右上角箭头：改为进入「激活」页（原来进终端）。
                // 必须先打下「主动查看」标记：激活页里有一段「服务已在运行就自动
                // popBackStack()」的逻辑，不标记的话这次进入会立刻被弹回来
                //（就是用户说的「刚进入两秒就自动退出」）。
                onOpenShell = {
                    activateViewModel.markManualOpen()
                    navigator.navigate(ActivateScreenDestination)
                },
                onClick = { on ->
                    if (!on) {
                        navigator.navigate(ActivateScreenDestination)
                    }
                }
            )

            // 【新增】无标题卡片：左侧身份单选（ADB / root(模式) / root-shell），右侧 DO 闸门按钮
            // 只有**真的拿到 root** 才显示 root / root-shell 两项。
            // 不能用 Status.hasRoot：它把「有 su 痕迹但未授权」也算真，
            // 于是没拿到 root 的设备也会冒出 root(...)。这里只认三种已授权证据：
            // 本次已确认授权 / 状态为 GRANTED / server 以 root 跑或上次 root 激活成功。
            val rootGranted = remember(
                activateViewModel.rootStatus,
                activateViewModel.isRootActive
            ) {
                activateViewModel.isRootActive ||
                    activateViewModel.rootStatus.isGranted ||
                    PrivilegeRouter.isRootGranted()
            }

            // 【1.6.0】ROOT 与 ROOT_SHELL 身份都要把 server 拉成 root（与「用 Root 激活」
            // 同一条链路 startRootSmart）：否则「选了 root 但模块还是 shell」——
            // 模块运行按 server 身份，ROOT 档只在命令通道上走 `su -c`。
            // startRootSmart 内部：只读探测有无 root 痕迹 → 未授权则申请（管理器弹窗）
            // → 已授权则 `su -M -c` 启动 server；失败保留 NOT_GRANTED 可重试。
            LaunchedEffect(rootGranted, identity) {
                if (identity == PrivilegeRouter.Identity.ADB) return@LaunchedEffect
                if (PrivilegeRouter.isServerRoot()) return@LaunchedEffect
                // 【v6.0 · Bug2 补充】切到 root 前先关掉 adb-only 的挂载层（ShimMount / LinkMount）；
                // 关不掉就中止切换并退回 ADB 身份，避免留下半关状态。
                val layersOff = withContext(Dispatchers.IO) {
                    runCatching { ModuleExecEnv.disableMountLayersBeforeRoot(homeContext) }
                        .getOrDefault(false)
                }
                if (!layersOff) {
                    identity = PrivilegeRouter.Identity.ADB
                    PrivilegeRouter.setIdentity(PrivilegeRouter.Identity.ADB)
                    Toast.makeText(
                        homeContext,
                        "关闭 ShimMount / LinkMount 失败，已中止切换并保持 ADB 身份",
                        Toast.LENGTH_LONG
                    ).show()
                    return@LaunchedEffect
                }
                val result = withContext(Dispatchers.IO) {
                    runCatching { activateViewModel.startRootSmart() }.getOrNull()
                }
                val ok = result == ActivateViewModel.ACTIVATE_SUCCESS ||
                        result == ActivateViewModel.ACTIVATE_PROCESS ||
                        PrivilegeRouter.isServerRoot()
                if (ok) {
                    activateViewModel.refreshAllStates()
                } else if (!rootGranted) {
                    // 【v1.5.1 · 需求①】不再「静默」退回：明确告诉用户为什么变回 ADB。
                    identity = PrivilegeRouter.Identity.ADB
                    PrivilegeRouter.setIdentity(PrivilegeRouter.Identity.ADB)
                    Toast.makeText(
                        homeContext,
                        "没有拿到有效的 root 授权，已保持 ADB 身份",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }

            IdentityDoCard(
                identity = identity,
                hasRoot = rootGranted,
                rootModeTag = rootModeTag(activateViewModel.rootStatus),
                onIdentityChange = { next ->
                    // 【v1.5.1 · 需求①】这里只记「想切到哪个」，不再直接写入：
                    // 写入 + 重启都放到确认框的「确定」里。点同一个身份不弹框。
                    if (next != identity) {
                        pendingIdentity = next
                    }
                }
            )

            // 【v1.5.1 · 需求①】身份切换确认框。
            // 为什么不直接切：libsu 的 shell builder 与 server 的连接身份都是
            // **进程启动时**按当时的偏好生成一次，只改偏好不重启根本不会换档，
            // 用户会以为「切了没反应」。所以把「要不要重启」交给用户决定：
            //   确定 → 写入偏好 + 重启应用（真正换档）
            //   取消 → 什么都不写，保持原身份
            val pending = pendingIdentity
            if (pending != null) {
                val rootTag = rootModeTag(activateViewModel.rootStatus)
                val targetLabel = when (pending) {
                    PrivilegeRouter.Identity.ADB -> "ADB"
                    PrivilegeRouter.Identity.ROOT ->
                        if (rootTag.isEmpty()) "root" else "root($rootTag)"
                    PrivilegeRouter.Identity.ROOT_SHELL ->
                        stringResource(R.string.home_root_shell_chip)
                }
                AlertDialog(
                    onDismissRequest = { pendingIdentity = null },
                    title = { Text(text = "切换权限身份") },
                    text = {
                        Text(
                            text = "即将切换到 $targetLabel 身份。\n\n" +
                                    "切换需要重启应用才会真正生效：\n" +
                                    "· 点「确定」立即重启应用\n" +
                                    "· 点「取消」保持当前身份不变"
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                pendingIdentity = null
                                // 【v6.0 · Bug2 补充】记下切换前的身份：关挂载层失败时要退回来。
                                val previousIdentity = identity
                                // 【修复 ·「切身份后重进还是旧身份」】
                                // 旧实现是 setIdentity() → SharedPreferences.apply()（异步落盘），
                                // 紧接着就 killProcess 重启；写入可能还没进磁盘，重启后读回旧值。
                                // 这里改成 commit 同步落盘，只有写成功才重启。
                                val persisted = PrivilegeRouter.setIdentitySync(pending)
                                if (!persisted) {
                                    identity = PrivilegeRouter.selectedIdentity()
                                    Toast.makeText(
                                        homeContext,
                                        "身份偏好写入失败，已保持原身份",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    return@TextButton
                                }
                                identity = pending
                                homeScope.launch {
                                    // 【1.6.0】root / root-shell 都要先把 server 拉成 root，再重启，
                                    // 否则重启后仍是旧的 server 身份（沿用原有链路）。
                                    val needsRootServer =
                                        pending == PrivilegeRouter.Identity.ROOT_SHELL ||
                                                pending == PrivilegeRouter.Identity.ROOT
                                    if (needsRootServer &&
                                        !PrivilegeRouter.isServerRoot()
                                    ) {
                                        // 【v6.0 · Bug2 补充】切 root 前先关掉 adb-only 的挂载层；
                                        // 关不掉就把身份偏好退回切换前并中止重启。
                                        val layersOff = withContext(Dispatchers.IO) {
                                            runCatching {
                                                ModuleExecEnv.disableMountLayersBeforeRoot(homeContext)
                                            }.getOrDefault(false)
                                        }
                                        if (!layersOff) {
                                            PrivilegeRouter.setIdentitySync(previousIdentity)
                                            identity = previousIdentity
                                            Toast.makeText(
                                                homeContext,
                                                "关闭 ShimMount / LinkMount 失败，已中止切换",
                                                Toast.LENGTH_LONG
                                            ).show()
                                            return@launch
                                        }
                                        runCatching { activateViewModel.startRootSmart() }
                                    }
                                    restartApplication(homeContext)
                                }
                            }
                        ) {
                            Text(text = "确定")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingIdentity = null }) {
                            Text(text = "取消")
                        }
                    }
                )
            }

            UpdateCard()
            InfoCard(activateViewModel)

            SupportCard()
            LearnCard()
            IssueReportCard()
        }
    }
}

@Composable
fun SupportCard() {
    val uriHandler = LocalUriHandler.current
    val githubUrl = "https://github.com/bufanchen121101/Axter"

    ElevatedCard(
        onClick = {
            uriHandler.openUri(githubUrl)
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.support_me),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.support_me_msg),
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )
            }
            Icon(
                modifier = Modifier.padding(end = 10.dp, start = 24.dp),
                painter = painterResource(R.drawable.ic_github),
                contentDescription = "Support to github",
            )
        }
    }
}

@Composable
fun LearnCard() {
    val uriHandler = LocalUriHandler.current
    val learnAxManager = "https://1852775966.share.123pan.cn/123pan/J03gvd-2dC8h"

    ElevatedCard(
        onClick = {
            uriHandler.openUri(learnAxManager)
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.learn_more),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.learn_more_msg),
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )
            }
            Icon(
                modifier = Modifier.padding(end = 10.dp, start = 24.dp),
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = "Support to github",
            )
        }
    }
}

@Composable
fun StatusCard(
    activateViewModel: ActivateViewModel,
    moduleCount: Int = 0,
    privilegeCount: Int = 0,
    onClick: (Boolean) -> Unit = {},
    // 可选：运行中卡片右上角箭头的入口（不传则不显示，保持其他调用方零改动）
    onOpenShell: (() -> Unit)? = null,
) {
    val axeronInfo = activateViewModel.axeronInfo
    val context = LocalContext.current
    val isRunning = activateViewModel.activateStatus is ActivateViewModel.ActivateStatus.Running
    val isUpdating = activateViewModel.activateStatus is ActivateViewModel.ActivateStatus.Updating
    val isNeedExtraStep = activateViewModel.activateStatus is ActivateViewModel.ActivateStatus.NeedExtraStep

    val uriHandler = LocalUriHandler.current
    val extraStepUrl =
        "https://fahrez182.github.io/AxManager/guide/faq.html#start-via-wireless-debugging-start-by-connecting-to-a-computer-the-permission-of-adb-is-limited"

    // 【v1.3.1】主页状态卡进入/恢复时刷新权限状态，
    // 外部 Dhizuku / Shizuku 应用中的授予或撤销能及时反映。
    LaunchedEffect(Unit) {
        activateViewModel.refreshAllStates()
        activateViewModel.refreshTempDoState()
        activateViewModel.refreshProfileOwnerState()
    }

    ElevatedCard(
        colors = CardDefaults.elevatedCardColors(
            containerColor = run {
                when {
                    isUpdating -> MaterialTheme.colorScheme.primaryContainer
                    isNeedExtraStep -> MaterialTheme.colorScheme.errorContainer
                    isRunning -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.surfaceContainerHigh
                }
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
    ) {
        val updating = stringResource(R.string.updating)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    if (isUpdating) {
                        Toast.makeText(context, updating, Toast.LENGTH_SHORT).show()
                        return@clickable
                    }
                    if (isNeedExtraStep) {
                        uriHandler.openUri(extraStepUrl)
                        return@clickable
                    }
                    // 【v1.6.5 移除 · 调试残留导致的真实崩溃】
                    // 这里原来有一段「运行中连点卡片 8 次就手动抛异常」的调试代码：
                    //   if (debugClickCount >= 8) throw RuntimeException("AxManager Manual Crash Test")
                    // 它挂在整张卡片（含右上角箭头）的 clickable 上，机主连点就会真的崩溃，
                    // 崩溃栈正是 HomeKt.StatusCard$lambda$3$6$0 → "AxManager Manual Crash Test"。
                    // 发行版绝不能保留任何「主动制造崩溃」的代码，整段删除。
                    onClick(isRunning)
                }
        ) {
            val isDark = isSystemInDarkTheme()
            val colorScheme = MaterialTheme.colorScheme
            val fadeColor = when {
                isDark -> colorScheme.surfaceVariant
                else -> colorScheme.surfaceVariant
            }

            when {
                isUpdating -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .offset(20.dp, 30.dp),
                        contentAlignment = Alignment.BottomEnd
                    ) {
                        Icon(
                            modifier = Modifier.size(145.dp),
                            imageVector = Icons.Outlined.Update,
                            contentDescription = null
                        )
                    }
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        fadeColor.copy(alpha = 0.0f),
                                        fadeColor.copy(alpha = 0.55f)
                                    ),
                                    startY = 0f,
                                    endY = Float.POSITIVE_INFINITY
                                )
                            )
                    )
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val serverUpdatingVersion = stringResource(R.string.server_updating_version)
                        Text(
                            text = updating,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = serverUpdatingVersion.format(axeronInfo.getVersionCode(), VERSION_CODE),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                isNeedExtraStep -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .offset(40.dp, 40.dp),
                        contentAlignment = Alignment.BottomEnd
                    ) {
                        Icon(
                            modifier = Modifier.size(145.dp),
                            imageVector = Icons.Outlined.Build,
                            contentDescription = null
                        )
                    }
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        fadeColor.copy(alpha = 0.0f),
                                        fadeColor.copy(alpha = 0.55f)
                                    ),
                                    startY = 0f,
                                    endY = Float.POSITIVE_INFINITY
                                )
                            )
                    )
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.home_need_fix),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = stringResource(R.string.home_need_fix_msg),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                isRunning -> {
                    var time by remember { mutableLongStateOf(0) }
                    LaunchedEffect(Unit) {
                        while (true) {
                            time = SystemClock.elapsedRealtime() - axeronInfo.serverInfo.starting
                            delay(1000)
                        }
                    }

                    Column(modifier = Modifier.fillMaxWidth()) {
                        Box(modifier = Modifier.fillMaxWidth()) {
                            // 右上角入口：按需求去掉原来的「关机键」，只保留进入终端的箭头
                            onOpenShell?.let { open ->
                                IconButton(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(top = 2.dp, end = 2.dp),
                                    onClick = open
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = null
                                    )
                                }
                            }

                            // 软件图标水印：直接用源码资源 drawable/ic_axeron（官方 A 形标记）
                            Icon(
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .padding(end = 2.dp)
                                    .size(width = 118.dp, height = 148.dp)
                                    .alpha(0.14f),
                                painter = painterResource(R.drawable.ic_axeron),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface
                            )

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 40.dp, top = 16.dp, bottom = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        text = stringResource(id = R.string.home_running),
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(11.dp)
                                            .clip(CircleShape)
                                            .background(LocalContentColor.current)
                                    )
                                }

                                // 运行时间 ｜ PID ｜ Ver（等宽数字，单条胶囊）
                                // 宽度按卡片内宽分配、三段各自 weight 平分；
                                // 文字一律 maxLines=1 + 不换行，避免被压成逐字竖排。
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(50))
                                        .background(LocalContentColor.current.copy(alpha = 0.08f))
                                        .padding(horizontal = 14.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        text = formatUptime(
                                            time,
                                            stringResource(R.string.day_singular),
                                            stringResource(R.string.day_plural)
                                        ),
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                    MetaDivider()
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = "PID",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                        Text(
                                            text = "${axeronInfo.serverInfo.pid}",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                    MetaDivider()
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = "Ver",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                        Text(
                                            text = "${axeronInfo.serverInfo.versionCode}",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }

                        // 下半：特权数量 / 模块数量（与上半分色，贴合设计稿）
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface)
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StatTile(
                                count = privilegeCount,
                                label = stringResource(R.string.home_privilege_count),
                                icon = AxeronIcons.AxeronShield,
                                modifier = Modifier.weight(1f)
                            )
                            Box(
                                modifier = Modifier
                                    .padding(horizontal = 14.dp)
                                    .width(1.dp)
                                    .height(34.dp)
                                    .background(MaterialTheme.colorScheme.outlineVariant)
                            )
                            StatTile(
                                count = moduleCount,
                                label = stringResource(R.string.home_module_count),
                                icon = Icons.Outlined.Extension,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                else -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        StatusRing(
                            icon = Icons.Filled.Close,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.home_not_running),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = stringResource(R.string.home_not_running_msg),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            modifier = Modifier.size(22.dp),
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun UpdateCard() {
    val latestVersionInfo = LatestVersionInfo()
    val newVersion by produceState(initialValue = latestVersionInfo) {
        value = withContext(Dispatchers.IO) {
            checkNewVersion()
        }
    }

    val currentVersionCode = BuildConfig.VERSION_CODE
    val newVersionCode = newVersion.versionCode
    val newVersionUrl = newVersion.downloadUrl
    val changelog = newVersion.changelog

    val uriHandler = LocalUriHandler.current
    val title = stringResource(R.string.changelog)
    val updateText = stringResource(R.string.update)
    val newVersionAvailable = stringResource(R.string.new_version_available)

    AnimatedVisibility(
        visible = newVersionCode > currentVersionCode,
        enter = fadeIn() + expandVertically(),
        exit = shrinkVertically() + fadeOut()
    ) {
        val updateDialog = rememberConfirmDialog(onConfirm = { uriHandler.openUri(newVersionUrl) })
        WarningCard(
            message = newVersionAvailable.format(newVersionCode),
            MaterialTheme.colorScheme.outlineVariant
        ) {
            if (changelog.isEmpty()) {
                uriHandler.openUri(newVersionUrl)
            } else {
                updateDialog.showConfirm(
                    title = title,
                    content = changelog,
                    markdown = true,
                    confirm = updateText
                )
            }
        }
    }
}

@Composable
fun WarningCard(
    message: String, color: Color = MaterialTheme.colorScheme.error, onClick: (() -> Unit)? = null
) {
    ElevatedCard(
        colors = CardDefaults.elevatedCardColors(
            containerColor = color
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(onClick?.let { Modifier.clickable { it() } } ?: Modifier)
                .padding(24.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                modifier = Modifier
                    .padding(end = 10.dp)
                    .size(18.dp),
                imageVector = Icons.Outlined.Info,
                contentDescription = null
            )
            Text(
                text = message, style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Composable
fun InfoCard(activateViewModel: ActivateViewModel) {
    val axeronInfo = activateViewModel.axeronInfo
    val versionPid = stringResource(R.string.version_pid)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            modifier = Modifier.padding(start = 8.dp),
            text = stringResource(R.string.home_device_info),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )

        ElevatedCard(
            elevation = CardDefaults.cardElevation(
                defaultElevation = 1.dp
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
            ) {
                InfoCardItem(
                    label = stringResource(R.string.home_device),
                    content = "${Build.MANUFACTURER} ${Build.MODEL}"
                )

                InfoCardDivider()

                InfoCardItem(
                    label = stringResource(R.string.android_version),
                    content = "${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"
                )

                InfoCardDivider()

                InfoCardItem(
                    label = stringResource(R.string.abi_supported),
                    content = Build.SUPPORTED_ABIS.joinToString(", ")
                )

                InfoCardDivider()

                InfoCardItem(
                    label = stringResource(R.string.selinux_context),
                    content = axeronInfo.serverInfo.selinuxContext
                )

                InfoCardDivider()

                InfoCardItem(
                    label = stringResource(R.string.home_service_version),
                    content = versionPid.format(axeronInfo.getVersionCode(), axeronInfo.serverInfo.pid)
                )

                InfoCardDivider()

                InfoCardItem(
                    label = stringResource(R.string.home_manager_version),
                    content = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
                )
            }
        }
    }
}

@Composable
private fun InfoCardItem(label: String, content: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 13.dp, horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(16.dp))
        Text(
            modifier = Modifier.weight(1f),
            text = content,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.End,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun InfoCardDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant)
    )
}

@Composable
private fun StatusRing(icon: ImageVector, tint: Color) {
    Box(
        modifier = Modifier
            .size(26.dp)
            .border(width = 2.dp, color = tint, shape = CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            modifier = Modifier.size(14.dp),
            imageVector = icon,
            contentDescription = null,
            tint = tint
        )
    }
}

@Composable
private fun StatusChip(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(percent = 50))
            .background(MaterialTheme.colorScheme.onPrimaryContainer)
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primaryContainer
        )
    }
}

private fun formatUptime(millis: Long, daySingular: String, dayPlural: String): String {
    val totalSeconds = millis / 1000
    val days = totalSeconds / 86400
    val hours = (totalSeconds % 86400) / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    val dayPart = when {
        days == 1L -> "1 $daySingular "
        days > 1 -> "$days $dayPlural "
        else -> ""
    }
    return "T+$dayPart%02d:%02d:%02d".format(hours, minutes, seconds)
}


@Composable
fun IssueReportCard() {
    val feedbackEmail = "xx1112z@qq.com"
    val uriHandler = LocalUriHandler.current
    val telegramUrl = "https://t.me/axManagerD"
    val qqGroupUrl = "https://qun.qq.com/universal-share/share?ac=1&authKey=d7sQ4bPq9T2YrL4C0ruZJBoX7DjJJ95yLYHpw%2BOFCldG%2BWsZZFap%2FrC%2BZHNC2Nct&busi_data=eyJncm91cENvZGUiOiI2NzQyNjM3NzgiLCJ0b2tlbiI6Imo2b1dWTXdVK2tYQXk1Z0hPNUpqOU9PSXc4cWtyVWpRNVVKVjRQK0hscTdJMFZSVkN6R2lJK2N5NmVaMjM3T2kiLCJ1aW4iOiIzNjM3MjY5MDM0In0%3D&data=1dbLzn9aN3Dk2XP5imCU2oQXSvyu_JjceIr7kJHyVbCqeaqTGVd4azMIoELzvNU-uSzT2T-TlDACdKf9AGxIHA&svctype=4&tempid=h5_group_info"

    ElevatedCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.report_issue),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.report_issue_msg),
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.report_issue_msg2),
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "发送邮件至 $feedbackEmail",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Row(
                modifier = Modifier.padding(start = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(onClick = { uriHandler.openUri(telegramUrl) }) {
                    Icon(
                        modifier = Modifier.size(28.dp),
                        painter = painterResource(R.drawable.ic_telegram),
                        contentDescription = "Telegram",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { uriHandler.openUri(qqGroupUrl) }) {
                    Icon(
                        modifier = Modifier.size(28.dp),
                        painter = painterResource(R.drawable.ic_qq),
                        contentDescription = "QQ Group",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** 卡片下半的一格统计：图标方块 + 名称 + 数量（对应「特权 / 模块」两栏）。 */
@Composable
private fun StatTile(
    count: Int,
    label: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                modifier = Modifier.size(20.dp),
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        }
        Column {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

/** 运行信息胶囊里的竖分隔线。 */
@Composable
private fun MetaDivider() {
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(14.dp)
            .background(LocalContentColor.current.copy(alpha = 0.20f))
    )
}

/**
 * root 工作模式的展示后缀，用于身份条里的 `root(Magic Mount)` 这类文案。
 *
 * 只有「临时」需要本地化（三语），其余是各管理器自己的技术名，保持原样。
 */
@Composable
private fun rootModeTag(status: RootManager.Status): String {
    // 【1.6.0】probe 不再判 Kind/WorkMode；冷启动时 rootStatus.mode 可能是 NONE，
    // 这时读 SharedPreferences 里的指纹兜底，否则身份条会退化成没有模式的「root」。
    val mode = status.mode.takeIf { it != RootManager.WorkMode.NONE }
        ?: RootManager.rememberedStatus().mode
    return when (mode) {
        RootManager.WorkMode.MAGIC_MOUNT -> "Magic Mount"
        RootManager.WorkMode.KERNEL_PATCH -> "KernelPatch"
        RootManager.WorkMode.LKM -> "LKM"
        RootManager.WorkMode.GKI -> "GKI"
        RootManager.WorkMode.TEMPORARY -> stringResource(R.string.root_mode_temporary)
        RootManager.WorkMode.NONE -> ""
    }
}

/**
 * 授权方式：一行横向胶囊按钮（数量随实际拥有的权限增减），末尾是 DO 闸门。
 *
 * - 只显示**真实拥有**的权限：没有 root 时不会出现 `root` / `root-shell` 两项；
 * - 选择只决定「用哪个身份执行」，持久化到 [AxeronSettings.setPrivilegeIdentity]，
 *   不改变 ADB shell 原有的「Axeron server 优先 → Shizuku 回退」链路；
 * - DO 胶囊整体配色跟随主题，仅「开 / 关」两个字为红色；关闭时只阻断模块经
 *   `axeron-dpm`（[frb.axeron.manager.AxManagerProvider.callExecDpm]）的调用，
 *   软件自身的授权、挂起等操作照常可用。
 */
@Composable
fun IdentityDoCard(
    identity: PrivilegeRouter.Identity,
    hasRoot: Boolean,
    rootModeTag: String,
    onIdentityChange: (PrivilegeRouter.Identity) -> Unit,
) {
    var doEnabled by remember {
        mutableStateOf(runCatching { AxeronSettings.getModuleDoEnabled() }.getOrDefault(false))
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = stringResource(R.string.home_auth_method),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IdentityChip(
                label = "ADB",
                selected = identity == PrivilegeRouter.Identity.ADB
            ) { onIdentityChange(PrivilegeRouter.Identity.ADB) }

            if (hasRoot) {
                IdentityChip(
                    label = if (rootModeTag.isEmpty()) "root" else "root($rootModeTag)",
                    selected = identity == PrivilegeRouter.Identity.ROOT
                ) { onIdentityChange(PrivilegeRouter.Identity.ROOT) }

                IdentityChip(
                    label = stringResource(R.string.home_root_shell_chip),
                    selected = identity == PrivilegeRouter.Identity.ROOT_SHELL
                ) { onIdentityChange(PrivilegeRouter.Identity.ROOT_SHELL) }
            }

            DoChip(enabled = doEnabled) { next ->
                doEnabled = next
                runCatching { AxeronSettings.setModuleDoEnabled(next) }
            }
        }
    }
}

/** 授权方式里的一个胶囊按钮。 */
@Composable
private fun IdentityChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    Text(
        text = label,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(
                if (selected) accent else MaterialTheme.colorScheme.surfaceContainerHighest
            )
            .border(
                width = 1.dp,
                color = if (selected) Color.Transparent else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(50)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** DO 闸门胶囊：整体配色与主题一致；「开」为绿色、「关」为红色。 */
@Composable
private fun DoChip(enabled: Boolean, onToggle: (Boolean) -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(accent.copy(alpha = 0.12f))
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(50))
            .clickable { onToggle(!enabled) }
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = "DO",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = accent
        )
        Text(
            text = stringResource(if (enabled) R.string.do_gate_on else R.string.do_gate_off),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Bold,
            // 开启时「开」显示绿色，关闭时「关」仍为红色。
            color = if (enabled) Color(0xFF43A047) else Color(0xFFE53935)
        )
    }
}

/**
 * 重启本应用（切换权限身份后用）。
 *
 * 与 `CrashActivity.restartApp()` 同一套做法：先以 `CLEAR_TASK` 打开主界面，
 * 再结束当前进程 —— 只有换进程，libsu / server 的连接身份才会按新偏好重建。
 */
private fun restartApplication(context: Context) {
    runCatching {
        val intent = Intent(context, AxActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        context.startActivity(intent)
    }
    // 【修复 ·「点确定后应用直接消失」】
    // 旧实现 startActivity 之后立刻 killProcess：新 Activity 还没真正起来，
    // 旧进程就被杀掉，桌面看到的是「点了没反应 / 闪一下就没了」。
    // 先让启动请求走完（延迟 300ms），再结束旧进程，换进程才会真正生效。
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
        android.os.Process.killProcess(android.os.Process.myPid())
    }, 300L)
}
