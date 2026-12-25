package frb.axeron.manager.ui.screen

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Adb
import androidx.compose.material.icons.filled.Api
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Article
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Coffee
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderDelete
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.rememberLifecycleOwner
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.generated.destinations.AppearanceScreenDestination
import com.ramcosta.composedestinations.generated.destinations.DeveloperScreenDestination
import com.ramcosta.composedestinations.generated.destinations.DiagnosticScreenDestination
import com.ramcosta.composedestinations.generated.destinations.FlashScreenDestination
import com.ramcosta.composedestinations.generated.destinations.RunRecorderScreenDestination
import com.ramcosta.composedestinations.generated.destinations.RuntimeLogScreenDestination
import com.ramcosta.composedestinations.generated.destinations.SettingsEditorScreenDestination
import com.ramcosta.composedestinations.generated.destinations.ShimMountScreenDestination
import com.ramcosta.composedestinations.generated.destinations.UsageStatsScreenDestination
import com.ramcosta.composedestinations.generated.destinations.WhitelistScreenDestination
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import frb.axeron.adb.util.AdbEnvironment
import frb.axeron.api.Axeron
import frb.axeron.manager.R
import frb.axeron.manager.ui.component.ConfirmResult
import frb.axeron.manager.ui.component.OwnerTransferSection
import frb.axeron.manager.ui.component.SettingsItem
import frb.axeron.manager.ui.component.SettingsItemType
import frb.axeron.manager.ui.component.rememberConfirmDialog
import frb.axeron.manager.ui.viewmodel.ViewModelGlobal
import frb.axeron.manager.features.keepalive.KeepAliveService
import frb.axeron.manager.owner.LockscreenOrganization
import frb.axeron.manager.ui.icon.AxeronIcons
import frb.axeron.shared.AxeronApiConstant
import frb.axeron.shared.PathHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Destination<RootGraph>
@Composable
fun SettingsScreen(navigator: DestinationsNavigator, viewModelGlobal: ViewModelGlobal) {
    val activateViewModel = viewModelGlobal.activateViewModel
    val settings = viewModelGlobal.settingsViewModel
//    val privilegeViewModel = viewModelGlobal.privilegeViewModel
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(rememberTopAppBarState())
    val confirmDialog = rememberConfirmDialog()
    val scope = rememberCoroutineScope()
    val settingsContext = LocalContext.current
    // 【v1.3.1 仿 shevery 通知栏保活】保活通知要用到通知权限：Android 13（API 33）
    // 起若未授权，前台服务的通知**不会**出现在消息栏 —— 用户也就看不到展开区的
    // 「停止」按钮。因此打开「保活通知」开关时顺带申请一次。
    // 被拒绝也不阻塞开关本身：服务照常运行，用户之后在系统设置里授权即可看到通知。
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 无需处理结果：授权后系统会立即显示已存在的保活通知 */ }
    var showDevDialog by remember { mutableStateOf(false) }

    // 【1.4.3】致谢名单展开状态（点击才展开，默认收起）
    var showThanks by remember { mutableStateOf(false) }

    // 锁屏组织名称开关状态（初始值从偏好读取，避免每次重组重置）
    var orgEnabled by remember { mutableStateOf(LockscreenOrganization.isEnabled()) }

    // 【v1.5.0 设置二级目录】空串 = 一级目录列表；非空 = 已进入同名二级页。
    // 只用页面内本地状态切换，不新增导航目的地：二级页只是设置页的另一种内容，
    // 这样不会改动导航图、不影响返回栈与底栏状态。
    var openGroup by rememberSaveable { mutableStateOf("") }

    // 二级页里按系统返回键回到一级列表，而不是直接退出整个设置页。
    BackHandler(enabled = openGroup.isNotEmpty()) { openGroup = "" }


    DeveloperInfo(
        showDevDialog
    ) {
        showDevDialog = false
    }


    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (openGroup.isNotEmpty()) {
                        IconButton(onClick = { openGroup = "" }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = null
                            )
                        }
                    }
                },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (openGroup.isEmpty()) {
                                stringResource(R.string.settings)
                            } else {
                                openGroup
                            },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                },
                actions = {
                    IconButton(
                        modifier = Modifier.padding(end = 5.dp),
                        onClick = {
                            showDevDialog = true
                        })
                    {
                        Icon(Icons.Outlined.Info, null)
                    }
                }
            )
        }
    ) { paddingValues ->

        val axeronRunning = activateViewModel.axeronInfo.isRunning()

        // 是否真的拥有 root —— 决定「Root 开机自启动」开关能否点击（无 root 置灰）。
        // 与主页授权方式条同一口径：不看 Status.hasRoot（它把「有 su 痕迹但未授权」也算真）。
        val hasRoot = remember(
            activateViewModel.rootStatus,
            activateViewModel.isRootActive
        ) {
            activateViewModel.isRootActive ||
                activateViewModel.rootStatus.isGranted ||
                frb.axeron.manager.util.PrivilegeRouter.isRootGranted()
        }

        Column(
            modifier = Modifier
                .padding(paddingValues)
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .verticalScroll(rememberScrollState())
                // 悬浮底栏：bottom 由 32dp 提到 120dp，滚到底时最后一项不被玻璃栏遮住
                .padding(top = 16.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {

            if (openGroup.isEmpty()) {

                // ==================== 一级目录 ====================
                // 分组入口只保留文字，不带图标；右侧「>」表示点进去是二级页。

                SettingsItem(
                    label = "激活设置",
                    description = "AX-Permission 拦截、TCP 通信",
                    trailingArrow = true,
                    onClick = { openGroup = "激活设置" }
                )

                SettingsItem(
                    label = "开机自启动",
                    description = "开机激活、Root / 设备所有者自启",
                    trailingArrow = true,
                    onClick = { openGroup = "开机自启动" }
                )

                SettingsItem(
                    label = "后台运行",
                    description = "后台保活、保活通知",
                    trailingArrow = true,
                    onClick = { openGroup = "后台运行" }
                )

                SettingsItem(
                    label = "设备所有者设置",
                    description = "锁屏组织名称",
                    trailingArrow = true,
                    onClick = { openGroup = "设备所有者设置" }
                )

                SettingsItem(
                    label = "工具与记录",
                    description = "设置编辑器、开发者、运行日志",
                    trailingArrow = true,
                    onClick = { openGroup = "工具与记录" }
                )

                SettingsItem(
                    label = "致谢",
                    description = "致谢名单",
                    trailingArrow = true,
                    onClick = { openGroup = "致谢" }
                )

                // 【ShimMount】挂载入口：选择注入库、自动适配、导入 .so、测试映射与恢复。
                // 二级内容较多（弹窗 + 文件选择 + 逐行测试输出），因此走独立页面而不是 openGroup。
                SettingsItem(
                    label = "挂载",
                    description = "ShimMount：选择注入库、自动适配、导入 .so、测试映射",
                    trailingArrow = true,
                    onClick = {
                        navigator.navigate(ShimMountScreenDestination)
                    }
                )

                // 【独立卡 · 第一级】重置 Axter：恢复初始状态并删除所有插件（图标保持原样）
                AnimatedVisibility(visible = axeronRunning) {
                    val title = stringResource(R.string.ask_reset_path)
                    val content = stringResource(R.string.ask_reset_path_desc)
                    val confirm = stringResource(R.string.reset)
                    val dismiss = stringResource(R.string.cancel)
                    SettingsItem(
                        iconVector = Icons.Filled.FolderDelete,
                        label = stringResource(R.string.reset_path),
                        description = stringResource(R.string.reset_path_desc),
                        onClick = {
                            scope.launch {
                                val confirmResult = confirmDialog.awaitConfirm(
                                    title,
                                    content = content.format(PathHelper.getWorkingPath(
                                        Axeron.getAxeronInfo().isRoot(),
                                        AxeronApiConstant.folder.PARENT
                                    ).absolutePath),
                                    confirm = confirm,
                                    dismiss = dismiss
                                )
                                if (confirmResult == ConfirmResult.Confirmed) {
                                    navigator.navigate(FlashScreenDestination(FlashIt.FlashUninstall))
                                }
                            }
                        }
                    )
                }

                // 【独立卡 · 第一级】运行历史：按模块名查看拦截抓取到的指令
                SettingsItem(
                    iconVector = Icons.Filled.Article,
                    label = stringResource(R.string.run_recorder),
                    description = stringResource(R.string.run_recorder_desc),
                    onClick = {
                        navigator.navigate(RunRecorderScreenDestination)
                    }
                )

                // 【独立卡 · 第一级】主题设置
                SettingsItem(
                    iconVector = Icons.Filled.Palette,
                    label = stringResource(R.string.appearance),
                    onClick = {
                        navigator.navigate(AppearanceScreenDestination)
                    }
                )
                // 【v1.5.0 · 需求】一级页不再提供「设置编辑器」入口，
                // 只保留「工具与记录」二级页里的那一处，避免同一个功能两个入口。


            } else {

                // ==================== 二级页 ====================
                when (openGroup) {

                    // ---------- 激活设置 ----------
                    "激活设置" -> {
                        AnimatedVisibility(visible = axeronRunning) {
                            val lifecycleOwner = rememberLifecycleOwner()
                            DisposableEffect(Unit) {
                                val observer = object : androidx.lifecycle.DefaultLifecycleObserver {
                                    override fun onResume(owner: androidx.lifecycle.LifecycleOwner) {
                                        activateViewModel.checkShizukuIntercept()
                                    }
                                }
                                lifecycleOwner.lifecycle.addObserver(observer)
                                onDispose {
                                    lifecycleOwner.lifecycle.removeObserver(observer)
                                }
                            }
                            SettingsItem(
                                iconPainter = painterResource(R.drawable.ic_axeron),
                                label = stringResource(R.string.axeron_permission),
                                description = stringResource(R.string.axeron_permission_desc),
                                checked = activateViewModel.isShizukuActive,
                                onSwitchChange = {
                                    activateViewModel.setShizukuIntercept(it)
                                }
                            )
                        }

                        SettingsItem(
                            iconVector = Icons.Filled.Adb,
                            label = stringResource(R.string.tcp_mode),
                            description = stringResource(R.string.tcp_mode_desc),
                            checked = settings.isTcpModeEnabled,
                            onSwitchChange = {
                                settings.setTcpMode(it)
                            }
                        ) { enabled, checked ->
                            AnimatedVisibility(checked) {
                                SettingsItem(
                                    type = SettingsItemType.CHILD
                                ) { _, _ ->
                                    var tcpPortText by remember {
                                        mutableStateOf(settings.tcpPortInt.toString())
                                    }
                                    val context = LocalContext.current

                                    Column(
                                        modifier = Modifier.padding(horizontal = 12.dp)
                                    ) {
                                        var isFocused by remember { mutableStateOf(false) }
                                        val focusManager = LocalFocusManager.current

                                        val portInt = tcpPortText.toIntOrNull()
                                        val isError = tcpPortText.isNotEmpty() &&
                                                (portInt == null || portInt !in 1024..65535)

                                        TextField(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .onFocusChanged { state ->
                                                    isFocused = state.isFocused
                                                },
                                            value = tcpPortText,
                                            onValueChange = { newValue ->
                                                if (newValue.all { it.isDigit() } && newValue.length <= 5) {
                                                    tcpPortText = newValue
                                                }
                                            },
                                            label = {
                                                Text(stringResource(R.string.tcp_port))
                                            },
                                            supportingText = {
                                                AnimatedVisibility(
                                                    visible = isError,
                                                    modifier = Modifier.padding(bottom = 6.dp)
                                                ) {
                                                    Text(
                                                        text = stringResource(R.string.invalid_port),
                                                        color = MaterialTheme.colorScheme.error
                                                    )
                                                }
                                            },
                                            isError = isError,
                                            trailingIcon = {
                                                if (isFocused) {
                                                    IconButton(
                                                        enabled = !isError && portInt != null,
                                                        onClick = {
                                                            portInt?.let {
                                                                settings.setTcpPort(it)
                                                                focusManager.clearFocus()
                                                            }
                                                        }
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Default.Save,
                                                            contentDescription = "Save TCP port"
                                                        )
                                                    }
                                                } else if (settings.tcpPortInt != AdbEnvironment.getAdbTcpPort()) {
                                                    val reactiveToChange = stringResource(R.string.reactive_to_apply)
                                                    IconButton(
                                                        onClick = {
                                                            Toast.makeText(
                                                                context,
                                                                reactiveToChange,
                                                                Toast.LENGTH_SHORT
                                                            ).show()
                                                        }
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Default.RestartAlt,
                                                            contentDescription = "Re-Activate Axter"
                                                        )
                                                    }
                                                }
                                            },
                                            colors = TextFieldDefaults.colors(
                                                focusedIndicatorColor = Color.Transparent,
                                                unfocusedIndicatorColor = Color.Transparent,
                                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                                                disabledIndicatorColor = Color.Transparent
                                            ),
                                            shape = RoundedCornerShape(12.dp),
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.Number
                                            ),
                                            singleLine = true
                                        )

                                    }
                                }
                            }
                        }
                    }

                    // ---------- 开机自启动 ----------
                    "开机自启动" -> {
                        SettingsItem(
                            iconVector = Icons.Filled.RestartAlt,
                            label = stringResource(R.string.active_on_boot),
                            description = stringResource(R.string.active_on_boot_desc),
                            checked = settings.isActivateOnBootEnabled,
                            onSwitchChange = {
                                settings.setActivateOnBoot(it)
                            }
                        )

                        // Root 开机自启动：开机后以 root 拉起 server，并顺带把已装模块拉起。
                        // 无 root 时置灰：su 不存在，开了也没有意义。
                        SettingsItem(
                            iconVector = Icons.Filled.Security,
                            label = stringResource(R.string.boot_start_root_switch),
                            description = stringResource(
                                if (hasRoot) R.string.boot_start_root_desc
                                else R.string.boot_start_root_no_root
                            ),
                            // 卡片本身保持与其他项一致的外观（enabled 不能传 false：
                            // Material3 会把整卡压到 38% 透明，看起来就不像一张卡片）；
                            // 只把开关置灰，不可用的原因由下方描述说明。
                            switchEnabled = hasRoot,
                            checked = hasRoot && settings.isBootStartRootEnabled,
                            onSwitchChange = {
                                settings.setBootStartRoot(it)
                            }
                        )

                        SettingsItem(
                            iconVector = Icons.Filled.Adb,
                            label = stringResource(R.string.boot_start_switch),
                            description = stringResource(R.string.boot_start_switch_desc),
                            checked = settings.isBootStartEnabled,
                            onSwitchChange = {
                                settings.setBootStart(it)
                            }
                        )

                        SettingsItem(
                            iconVector = Icons.Filled.Refresh,
                            label = stringResource(R.string.ignite_when_relog),
                            description = stringResource(R.string.ignite_when_relog_desc),
                            checked = settings.isIgniteWhenRelogEnabled,
                            onSwitchChange = {
                                settings.setIgniteWhenRelog(it)
                            }
                        )
                    }

                    // ---------- 后台运行 ----------
                    "后台运行" -> {
                        SettingsItem(
                            iconVector = Icons.Filled.BugReport,
                            label = stringResource(R.string.keep_alive),
                            description = stringResource(R.string.keep_alive_desc),
                            checked = settings.isKeepAliveEnabled,
                            onSwitchChange = { enabled ->
                                settings.setKeepAlive(enabled)
                                if (enabled) {
                                    KeepAliveService.start(settingsContext)
                                } else {
                                    KeepAliveService.stop(settingsContext)
                                }
                            }
                        )
                        SettingsItem(
                            iconVector = Icons.Filled.Notifications,
                            label = stringResource(R.string.do_keep_alive),
                            description = stringResource(R.string.do_keep_alive_desc),
                            checked = settings.isDoKeepAliveEnabled,
                            onSwitchChange = { enabled ->
                                // 【v1.3.1 仿 shevery 通知栏保活】该开关已改名换功能：
                                // 不再是「设备所有者保活加固」，而是「保活通知」——
                                //   打开：启动保活服务，通知栏出现一条可展开、带「停止」按钮的通知；
                                //   关闭：把通知重建成普通状态通知（服务是否继续交给「后台保活」开关）。
                                // 【v1.3.1】Android 13+ 先要通知权限，否则通知栏看不到这条通知。
                                if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    ContextCompat.checkSelfPermission(
                                        settingsContext,
                                        Manifest.permission.POST_NOTIFICATIONS
                                    ) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                                // 具体动作（含联动「后台保活」总开关）都在 ViewModel 里，UI 只转发。
                                settings.setDoKeepAlive(enabled)
                            }
                        )
                    }

                    // ---------- 设备所有者设置 ----------
                    "设备所有者设置" -> {
                        // 锁屏组织名称：自定义「此设备归 XX 所有」中的 XX。
                        // 需设备所有者；仅改名称文案，纯 API、不需要 root，不影响签名。
                        SettingsItem(
                            iconVector = Icons.Filled.Security,
                            label = stringResource(R.string.lockscreen_org),
                            description = stringResource(R.string.lockscreen_org_desc),
                            checked = orgEnabled,
                            onSwitchChange = { enabled ->
                                orgEnabled = enabled
                                LockscreenOrganization.setEnabled(enabled)
                                if (enabled) {
                                    scope.launch {
                                        val (ok, msg) = kotlinx.coroutines.withContext(
                                            kotlinx.coroutines.Dispatchers.IO
                                        ) { LockscreenOrganization.apply(settingsContext) }
                                        Toast.makeText(
                                            settingsContext,
                                            msg,
                                            if (ok) Toast.LENGTH_SHORT else Toast.LENGTH_LONG
                                        ).show()
                                    }
                                } else {
                                    // 关闭：清除组织名，恢复系统默认文案
                                    scope.launch {
                                        val (ok, msg) = kotlinx.coroutines.withContext(
                                            kotlinx.coroutines.Dispatchers.IO
                                        ) { LockscreenOrganization.apply(settingsContext, "") }
                                        Toast.makeText(
                                            settingsContext,
                                            msg,
                                            if (ok) Toast.LENGTH_SHORT else Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                            }
                        ) { _, checked ->
                            AnimatedVisibility(checked) {
                                val orgNameState = remember { mutableStateOf(LockscreenOrganization.getName()) }
                                // 【1.5.0】输入区可折叠：默认收起，点右侧箭头展开/收起。
                                // 状态持久化在偏好里（LockscreenOrganization.KEY_COLLAPSED），
                                // 退出设置页再进来会保持上次的展开状态。
                                var editorCollapsed by remember {
                                    mutableStateOf(LockscreenOrganization.isEditorCollapsed())
                                }
                                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                                    // 折叠标题行：左边是「组织名称」，右边是可点的箭头
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = stringResource(R.string.lockscreen_org_hint),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = {
                                                editorCollapsed = !editorCollapsed
                                                LockscreenOrganization.setEditorCollapsed(editorCollapsed)
                                            }
                                        ) {
                                            Icon(
                                                imageVector = if (editorCollapsed) {
                                                    Icons.Default.KeyboardArrowDown
                                                } else {
                                                    Icons.Default.KeyboardArrowUp
                                                },
                                                contentDescription = null
                                            )
                                        }
                                    }
                                    AnimatedVisibility(!editorCollapsed) {
                                        TextField(
                                            modifier = Modifier.fillMaxWidth(),
                                            value = orgNameState.value,
                                            onValueChange = { orgNameState.value = it },
                                            label = { Text(stringResource(R.string.lockscreen_org_hint)) },
                                            singleLine = true,
                                            trailingIcon = {
                                                IconButton(
                                                    onClick = {
                                                        val name = orgNameState.value.trim()
                                                        LockscreenOrganization.setName(name)
                                                        scope.launch {
                                                            val (ok, msg) = kotlinx.coroutines.withContext(
                                                                kotlinx.coroutines.Dispatchers.IO
                                                            ) { LockscreenOrganization.apply(settingsContext, name) }
                                                            Toast.makeText(
                                                                settingsContext,
                                                                msg,
                                                                if (ok) Toast.LENGTH_SHORT else Toast.LENGTH_LONG
                                                            ).show()
                                                        }
                                                    }
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Save,
                                                        contentDescription = stringResource(R.string.lockscreen_org_save)
                                                    )
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        // ---------- 权限转移（本次需求：从激活页搬到这里） ----------
                        // 名单默认收起，点击卡片标题才展开；展开的瞬间才枚举候选。
                        OwnerTransferSection(activateViewModel)
                    }

                    // ---------- 工具与记录 ----------
                    "工具与记录" -> {
                        AnimatedVisibility(visible = axeronRunning) {
                            SettingsItem(
                                iconVector = Icons.Filled.Edit,
                                label = stringResource(R.string.settings_editor),
                                onClick = {
                                    navigator.navigate(SettingsEditorScreenDestination)
                                }
                            )
                        }

                        // 开发者
                        SettingsItem(
                            iconVector = Icons.Filled.BugReport,
                            label = stringResource(R.string.developer),
                            onClick = {
                                navigator.navigate(DeveloperScreenDestination)
                            }
                        )

                        // 运行日志入口（v1.3.1）：软件内直接查看/复制/导出关键链路日志
                        SettingsItem(
                            iconVector = Icons.Filled.Article,
                            label = stringResource(R.string.runtime_log),
                            description = stringResource(R.string.runtime_log_desc),
                            onClick = {
                                navigator.navigate(RuntimeLogScreenDestination)
                            }
                        )
                    }

                    // ---------- 致谢 ----------
                    "致谢" -> {
                        SettingsItem(
                            iconVector = Icons.Filled.Coffee,
                            label = "致谢名单",
                            description = if (showThanks) "点击收起" else "点击展开",
                            onClick = { showThanks = !showThanks }
                        )
                        AnimatedVisibility(visible = showThanks) {
                            SettingsItem { _, _ ->
                                Text(
                                    text = "爱吃白菜的鱼",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 28.dp, vertical = 12.dp),
                                )
                            }
                        }
                    }

                    else -> {
                        // 理论上不会走到这里：openGroup 只由上面六个常量赋值。
                    }
                }
            }
        }
    }
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeveloperInfo(
    showDialog: Boolean,
    onDismissRequest: () -> Unit
) {
    val uriHandler = LocalUriHandler.current
    val githubUrl = "https://github.com/bufanchen121101/Axter"
    var showDonate by remember { mutableStateOf(false) }
    var showSponsor by remember { mutableStateOf(false) }

    if (showDialog) {
        ModalBottomSheet(
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            onDismissRequest = onDismissRequest
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(110.dp)
                        .shadow(8.dp, CircleShape)
                        .clip(CircleShape)
                        .background(Color(0xFF303030)),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                    painter = painterResource(id = R.drawable.developer_avatar),
                    contentDescription = "Developer Profile Picture",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            .background(Color(0xFF303030))
                    )
                }


                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = "小陈",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = stringResource(R.string.developer_and_maintainer),
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.primary
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = "网站开发者",
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "ZTX · 尘风Official",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = "“Everything is an Idea”",
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f),
                    modifier = Modifier.padding(horizontal = 16.dp)
                )

                Spacer(modifier = Modifier.height(24.dp))

                Row(
                    modifier = Modifier
                        .padding(top = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // Tombol GitHub
                    FilledTonalButton(
                        onClick = { uriHandler.openUri(githubUrl) },
                        modifier = Modifier.height(38.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_github),
                            contentDescription = "GitHub",
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.github))
                    }

                    // 赞助商
                    FilledTonalButton(
                        onClick = { showSponsor = true },
                        modifier = Modifier.height(38.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Coffee,
                            contentDescription = "赞助商",
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("赞助商")
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))

                FilledTonalButton(
                    onClick = { showDonate = true },
                    modifier = Modifier.height(38.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Coffee,
                        contentDescription = "Support / Donate",
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.support_or_donate))
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
        DonateSheet(showDonate) { showDonate = false }
        SponsorSheet(showSponsor) { showSponsor = false }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DonateSheet(
    show: Boolean,
    onDismissRequest: () -> Unit
) {
    if (show) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = stringResource(R.string.donate_wechat_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.donate_wechat_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(16.dp))
                Image(
                    painter = painterResource(id = R.drawable.wechat_pay),
                    contentDescription = "WeChat Pay QR Code",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    contentScale = ContentScale.Fit
                )
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SponsorSheet(
    show: Boolean,
    onDismissRequest: () -> Unit
) {
    if (show) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "赞助商",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "孟凡嘴",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "bxlkn",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "方源",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}
