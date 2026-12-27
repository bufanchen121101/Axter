package frb.axeron.manager.ui.screen

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import frb.axeron.manager.ui.component.AxMenuCheckBox
import frb.axeron.manager.ui.component.BottomInsetSnackbarHost
import frb.axeron.manager.ui.component.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.generated.destinations.AppRestoreScreenDestination
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import frb.axeron.manager.R
import frb.axeron.manager.appmgr.AppExtraOps
import frb.axeron.manager.appmgr.AppManageAction
import frb.axeron.manager.appmgr.AppManageRouter
import frb.axeron.manager.appmgr.AppManageVerifier
import frb.axeron.manager.appmgr.AppManageViewModel
import frb.axeron.manager.appmgr.AppQuickLaunch
import frb.axeron.manager.appmgr.DexCompileMode
import frb.axeron.manager.appmgr.DexCompileOps
import frb.axeron.manager.netmon.DomainStore
import frb.axeron.manager.netmon.NetworkMonitorSettings
import frb.axeron.manager.netmon.TrafficUsage
import frb.axeron.manager.util.PrivilegeRouter
import frb.axeron.manager.owner.DeviceOwnerExt
import frb.axeron.manager.ui.component.DoApiManageDialog
import frb.axeron.manager.ui.component.ShellApiManageDialog
import frb.axeron.manager.ui.component.ShellExecUidDialog
import frb.axeron.manager.ui.component.UseLifecycle
import frb.axeron.manager.ui.viewmodel.AppsViewModel
import frb.axeron.manager.ui.viewmodel.DhizukuPermissionViewModel
import frb.axeron.manager.ui.viewmodel.PrivilegeViewModel
import frb.axeron.manager.ui.viewmodel.ViewModelGlobal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.Calendar

/**
 * 特权页（本轮 UI 改版）。
 *
 * 结构：
 *   ① [PrivilegeListContent]   —— 特权用户列表：圆角搜索框 + 应用行（图标右下角小圆点表示有无特权）。
 *      右上角「⋮」菜单里两个开关：**显示系统应用** / **网络活动监控（默认开）**。
 *      点某一行进入 ②。
 *   ② [PrivilegeDetailContent] —— 单个应用的详情：
 *        · 「网络活动」卡片   → 进 [AppNetworkActivityScreen]（域名 + 上传/下载量）
 *        · 「权限管理」卡片   → 进 [AppPermissionsScreen]（已获得 / 未获得）
 *        · 「特权用户」开关   → 复用 [PrivilegeViewModel.grant] / [PrivilegeViewModel.revoke]
 *        · 「所有者权限」开关 → 复用 [DhizukuPermissionViewModel.setAllow]
 *        · 「软件管理」开关组 → 复用 [AppManageViewModel.perform]（动作见 [AppManageAction]）
 *        · 「强制卸载」「清除用户数据」「清理缓存」按钮
 *
 * 通道顺序（用户口径）：**有 root 用 root → 没有 root 用 ADB → 再叠加 DO**。
 * 该顺序由 [frb.axeron.manager.util.PrivilegeRouter.channel] 与 [AppExtraOps] 统一落地，
 * 本页不再自行判断身份。
 *
 * 只动 UI：颜色一律取 [MaterialTheme] 既有颜色角色，未新增/修改任何颜色。
 */
@Destination<RootGraph>
@Composable
fun PrivilegeScreen(
    navigator: DestinationsNavigator,
    viewModelGlobal: ViewModelGlobal,
) {
    val privilegeViewModel = viewModelGlobal.privilegeViewModel

    // 当前正在查看的应用（null = 停在列表页）。只存包名，避免把 Parcelable 状态塞大。
    // 注：列表已改为「一行一个包」（同 uid 的系统包不再互相覆盖），因此这里用包名而不是 uid。
    var openedPkg by rememberSaveable { mutableStateOf<String?>(null) }

    UseLifecycle(
        {
            privilegeViewModel.loadInstalledApps(false)
        }
    )

    // 读 privileges（Compose 状态）→ 授予/撤销后详情页会自动重组。
    val openedApp = openedPkg?.let { privilegeViewModel.privileges[it] }

    if (openedApp == null) {
        PrivilegeListContent(
            viewModel = privilegeViewModel,
            onOpenApp = { pkg -> openedPkg = pkg },
            // 【用户指定位置】标题栏右侧（⋮ 左边）的恢复图标 → 「恢复已卸载应用」。
            onOpenRestore = { navigator.navigate(AppRestoreScreenDestination) },
        )
    } else {
        PrivilegeDetailContent(
            viewModel = privilegeViewModel,
            app = openedApp,
            onBack = { openedPkg = null },
        )
    }
}

/* ═══════════════════════ ① 特权用户列表 ═══════════════════════ */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PrivilegeListContent(
    viewModel: PrivilegeViewModel,
    onOpenApp: (String) -> Unit,
    onOpenRestore: () -> Unit,
) {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(rememberTopAppBarState())
    val listState = rememberLazyListState()

    var menuOpen by remember { mutableStateOf(false) }
    // 监控总开关：默认开（见 NetworkMonitorSettings）。放在「⋮」菜单里，不占版面。
    var monitorEnabled by remember { mutableStateOf(NetworkMonitorSettings.isEnabled(context)) }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Text(
                            text = stringResource(R.string.privilege_user),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                    },
                    scrollBehavior = scrollBehavior,
                    actions = {
                        // 【用户指定位置】标题栏右侧、⋮ 左边：恢复已卸载应用的入口。
                        IconButton(onClick = onOpenRestore) {
                            Icon(
                                imageVector = Icons.Filled.Restore,
                                contentDescription = "恢复已卸载应用",
                            )
                        }
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(
                                imageVector = Icons.Filled.MoreVert,
                                contentDescription = null,
                            )
                        }
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        modifier = Modifier.width(210.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "显示系统应用",
                                            style = MaterialTheme.typography.bodyLarge,
                                            modifier = Modifier.weight(1f),
                                        )
                                        AxMenuCheckBox(checked = viewModel.showSystem)
                                    }
                                },
                                onClick = { viewModel.showSystem = !viewModel.showSystem },
                            )
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        modifier = Modifier.width(210.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "网络活动监控",
                                            style = MaterialTheme.typography.bodyLarge,
                                            modifier = Modifier.weight(1f),
                                        )
                                        AxMenuCheckBox(checked = monitorEnabled)
                                    }
                                },
                                onClick = {
                                    val next = !monitorEnabled
                                    monitorEnabled = next
                                    NetworkMonitorSettings.setEnabled(context, next)
                                    // 开关直接落到系统的「网络日志」上：
                                    // 由系统在后台记录 DNS，本应用不需要常驻、不需要建 VPN。
                                    if (DeviceOwnerExt.isSelfOwner(context)) {
                                        DeviceOwnerExt.setNetworkLogging(context, next)
                                    }
                                },
                            )
                            // 恢复入口在标题栏右侧图标位（见本文件 actions），
                            // 这里不再放「软件管理」菜单项。
                        }
                    },
                )
                // 常驻搜索框（重做版）：40dp 高的短条 + 细圆角 + 浅底色，
                // 用 BasicTextField 自绘，所以不会像 TextField 那样撑到 56dp、也不会带下划线。
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                        .height(40.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(8.dp))
                        BasicTextField(
                            value = viewModel.search,
                            onValueChange = { viewModel.search = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.weight(1f),
                            decorationBox = { innerTextField ->
                                Box(contentAlignment = Alignment.CenterStart) {
                                    // 【v1.6.2 修复】与 PrivilegeViewModel 的 trim 口径保持一致：
                                    // 只有空白字符时也算「没搜索」，placeholder 照常显示。
                                    if (viewModel.search.trim().isEmpty()) {
                                        Text(
                                            text = stringResource(R.string.search_label_apps),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    innerTextField()
                                }
                            },
                        )
                        if (viewModel.search.isNotEmpty()) {
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = null,
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .clickable { viewModel.search = "" },
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    ) { paddingValues ->
        PullToRefreshBox(
            modifier = Modifier.padding(paddingValues),
            isRefreshing = viewModel.isRefreshing,
            onRefresh = { viewModel.loadInstalledApps() },
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                contentPadding = remember { PaddingValues(top = 4.dp, bottom = 120.dp) },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(
                    viewModel.privilegeList,
                    key = { it.packageName }
                ) { app ->
                    // 每个应用是一张独立卡片（不再是 ListItem 贴边平铺）
                    ElevatedCard(
                        onClick = { onOpenApp(app.packageName) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp)
                            // 增删过渡：安装 / 卸载刷新列表时淡入淡出并平滑让位
                            .animateItem(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            AppIconWithStatus(app)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = app.label,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = app.packageName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                // 【状态徽标】隐藏包与挂起包在列表里一眼可辨。
                                // 这两个状态来自包枚举口径（见 InstalledApps.flags）：
                                // 只有带上 MATCH_UNINSTALLED_PACKAGES 才列得出来的包，
                                // 说明它对普通调用方不可见 → 「已隐藏」。
                                if (app.hidden || app.suspended) {
                                    Row(
                                        modifier = Modifier.padding(top = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        if (app.hidden) {
                                            AppStateBadge(
                                                text = "已隐藏",
                                                container = MaterialTheme.colorScheme.tertiaryContainer,
                                                content = MaterialTheme.colorScheme.onTertiaryContainer,
                                            )
                                        }
                                        if (app.suspended) {
                                            AppStateBadge(
                                                text = "已停用",
                                                container = MaterialTheme.colorScheme.errorContainer,
                                                content = MaterialTheme.colorScheme.onErrorContainer,
                                            )
                                        }
                                    }
                                }
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 应用图标 + 右下角状态小圆点（有特权=主题色，无特权=弱化色）。 */
@Composable
private fun AppIconWithStatus(app: AppsViewModel.AppInfo) {
    Box(
        modifier = Modifier
            .size(40.dp)
    ) {
        AsyncImage(
            model = ImageRequest.Builder(LocalContext.current)
                .data(app.packageInfo)
                .crossfade(true)
                .build(),
            contentDescription = app.label,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .size(12.dp)
                .clip(CircleShape)
                .background(
                    if (app.isAdded) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.surfaceVariant
                ),
        )
    }
}

/** 列表行里的状态徽标（已隐藏 / 已停用）。 */
@Composable
private fun AppStateBadge(
    text: String,
    container: Color,
    content: Color,
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = container,
        contentColor = content,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/* ═══════════════════════ ② 应用特权详情 ═══════════════════════ */

/** 详情页内部子页面（0=主页，1=网络活动，2=权限管理）。 */
private const val PAGE_MAIN = 0
private const val PAGE_NETWORK = 1
private const val PAGE_PERMISSIONS = 2

@Composable
private fun PrivilegeDetailContent(
    viewModel: PrivilegeViewModel,
    app: AppsViewModel.AppInfo,
    onBack: () -> Unit,
) {
    val appManageViewModel: AppManageViewModel = viewModel()
    var page by rememberSaveable(app.uid) { mutableStateOf(PAGE_MAIN) }

    // 权限快照：与「软件管理」页同一套实时判定（DO / PO / DP / shell）
    var privilege by remember {
        mutableStateOf(
            AppManageViewModel.PrivilegeSnapshot(
                hasDo = false,
                hasDp = false,
                hasShell = false,
            )
        )
    }
    LaunchedEffect(Unit) {
        privilege = appManageViewModel.queryPrivilegeSnapshot()
    }

    when (page) {
        PAGE_NETWORK -> AppNetworkActivityScreen(
            app = app,
            onBack = { page = PAGE_MAIN },
        )

        PAGE_PERMISSIONS -> AppPermissionsScreen(
            app = app,
            onBack = { page = PAGE_MAIN },
        )

        else -> PrivilegeDetailMain(
            viewModel = viewModel,
            app = app,
            appManageViewModel = appManageViewModel,
            privilege = privilege,
            onBack = onBack,
            onOpenNetwork = { page = PAGE_NETWORK },
            onOpenPermissions = { page = PAGE_PERMISSIONS },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PrivilegeDetailMain(
    viewModel: PrivilegeViewModel,
    app: AppsViewModel.AppInfo,
    appManageViewModel: AppManageViewModel,
    privilege: AppManageViewModel.PrivilegeSnapshot,
    onBack: () -> Unit,
    onOpenNetwork: () -> Unit,
    onOpenPermissions: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dhizukuViewModel: DhizukuPermissionViewModel = viewModel()
    val snackbarHostState = remember { SnackbarHostState() }

    val uid = app.uid
    val pkg = app.packageName
    BackHandler(enabled = true) { onBack() }


    // 所有者权限：读 Dhizuku 授权记录（未请求过授权的应用没有记录 → 开关不可用）
    LaunchedEffect(uid) { dhizukuViewModel.refresh() }
    val authEntry = dhizukuViewModel.authList.firstOrNull { it.uid == uid }

    // 软件管理各项当前状态（冻结 / 挂起 / 隐藏可静态校验；禁止联网无查询接口，按操作结果记本地态）
    var frozen by remember(uid) { mutableStateOf(false) }
    var suspended by remember(uid) { mutableStateOf(false) }
    var hidden by remember(uid) { mutableStateOf(false) }
    var netBlocked by remember(uid) { mutableStateOf(false) }
    LaunchedEffect(uid) {
        val states = withContext(Dispatchers.IO) {
            listOf(
                AppManageVerifier.verify(context, AppManageAction.FREEZE, pkg),
                AppManageVerifier.verify(context, AppManageAction.SUSPEND, pkg),
                AppManageVerifier.verify(context, AppManageAction.HIDE, pkg),
            )
        }
        frozen = states.getOrNull(0) == true
        suspended = states.getOrNull(1) == true
        hidden = states.getOrNull(2) == true
    }

    // 结果反馈（复用软件管理 ViewModel 的既有结果文案）
    LaunchedEffect(appManageViewModel.lastResult) {
        appManageViewModel.lastResult?.let {
            snackbarHostState.showSnackbar(it)
            appManageViewModel.consumeResult()
        }
    }

    val busy = appManageViewModel.busyPackage == pkg

    fun runAction(action: AppManageAction) {
        appManageViewModel.perform(action, pkg, privilege)
    }

    /* ── 「网络活动」「权限管理」两张入口卡的摘要 ── */
    var domainCount by remember(uid) { mutableStateOf<Int?>(null) }
    var todayTraffic by remember(uid) { mutableStateOf<Long?>(null) }
    var permissionTotal by remember(uid) { mutableStateOf<Int?>(null) }
    var permissionGranted by remember(uid) { mutableStateOf<Int?>(null) }

    LaunchedEffect(uid) {
        DomainStore.attach(context)
        domainCount = withContext(Dispatchers.IO) {
            DomainStore.query(context, uid, limit = 500).size
        }
        if (TrafficUsage.hasUsageAccess(context)) {
            val now = System.currentTimeMillis()
            todayTraffic = TrafficUsage.query(context, uid, privilegeDayStart(), now)?.total
        } else {
            todayTraffic = null
        }
        val permissions = withContext(Dispatchers.IO) { AppExtraOps.listPermissions(context, pkg) }
        val runtime = permissions.filter {
            !it.doManaged && it.kind == AppExtraOps.PermissionKind.DANGEROUS
        }
        permissionTotal = runtime.size
        permissionGranted = runtime.count { it.granted }
    }

    val networkSubtitle = buildString {
        append("已记录 ${domainCount ?: 0} 个域名")
        val traffic = todayTraffic
        if (traffic != null) {
            append(" · 今日上传/下载 ${TrafficUsage.format(traffic)}")
        } else {
            append(" · 流量需「使用情况访问」权限，进入后可授权")
        }
    }
    val permissionSubtitle = if (permissionTotal == null) {
        "正在读取…"
    } else {
        "运行时权限已获得 ${permissionGranted ?: 0} / ${permissionTotal}"
    }

    // 危险动作的二次确认（沿用源码既有行为，不删弹窗）
    var pendingAction by remember { mutableStateOf<AppManageAction?>(null) }
    // 卸载弹窗里的「卸载系统应用」开关（仅强制卸载时显示）
    var uninstallSystemMode by remember { mutableStateOf(false) }
    var uninstalling by remember { mutableStateOf(false) }
    var clearingCache by remember { mutableStateOf(false) }
    // 编译应用：6 种编译方式的选择弹窗是否打开
    var showCompile by rememberSaveable { mutableStateOf(false) }
    // 【v1.6.2 · 按软件 DO API 授权】「管理授权 API」弹窗（作用域 = 当前软件包名）
    var showDoApiDialog by remember { mutableStateOf(false) }
    // 【v1.6.4 · Shell API 授权管理】【v1.6.5】入口改成**ADB 模式也可见**：
    // 旧判定 `selectedIdentity() != ADB` 正好把它在 ADB 模式下隐藏了，
    // 而它要服务的正是 ADB（uid 2000）下调 Axeron / Shizuku 服务的那些软件。
    val showShellApiEntry = true
    var showShellApiDialog by remember { mutableStateOf(false) }
    // 【v1.6.5 · Root 执行 UID】「授予 shell 权限」的属性，独立弹窗
    var showShellExecUidDialog by remember { mutableStateOf(false) }

    Scaffold(
        // 【1.5.0】改成会避让悬浮胶囊底栏的宿主：原来这里贴在页面最底部，
        // 卸载应用后弹出的「用什么权限、什么方式」提示会被底栏整个盖住。
        snackbarHost = { BottomInsetSnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = app.label,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = null,
                        )
                    }
                },
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = remember { PaddingValues(bottom = 120.dp) },
        ) {
            item(key = "hero") {
                AppHeaderCard(
                    app = app,
                    onLaunch = {
                        scope.launch {
                            val launched = AppQuickLaunch.launch(context, pkg)
                            // 启动成功时应用已经切到前台，提示没机会被看到；
                            // 只有失败才需要留在详情页里说明原因（例如已被冻结/隐藏）。
                            if (!launched.ok) snackbarHostState.showSnackbar(launched.message)
                        }
                    },
                )
            }

            // 入口一：网络活动（域名 + 上传/下载量）
            item(key = "entry_network") {
                EntryCard(
                    title = "网络活动",
                    subtitle = networkSubtitle,
                    onClick = onOpenNetwork,
                )
            }

            // 入口二：权限管理（已获得 / 未获得）
            item(key = "entry_permissions") {
                EntryCard(
                    title = "权限管理",
                    subtitle = permissionSubtitle,
                    onClick = onOpenPermissions,
                )
            }

            // 开关一：特权用户（= 授予 ADB 权限）—— 统一卡片样式，整卡可点
            item(key = "privilege_switch") {
                SettingCard(
                    title = stringResource(R.string.privilege_user),
                    subtitle = stringResource(R.string.privilege_adb_desc),
                    // 【v1.6.6】ADB（shell）API 管理入口并入「授予软件 ADB 权限」卡片：
                    // 只占中间一小段可点文字，点它打开名单弹窗；点卡片其它区域仍是授予/撤销 ADB。
                    middle = if (showShellApiEntry) {
                        {
                            Text(
                                text = stringResource(R.string.shell_api_inline_entry),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { showShellApiDialog = true }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            )
                        }
                    } else null,
                    onClick = {
                        if (app.isAdded) viewModel.revoke(uid) else viewModel.grant(uid)
                    },
                    trailing = {
                        Switch(
                            checked = app.isAdded,
                            // 整卡已经负责切换；开关只作为状态指示，
                            // 传 null 可避免「点开关」与「点整卡」各触发一次。
                            onCheckedChange = null,
                        )
                    },
                )
            }

            // —— 【v1.6.5 · Root 执行 UID】授予 shell 权限的属性，独立于上面的 API 名单 ——
            // 位置：同在「特权用户」开关卡下方；弹窗内非 root 时只能选 Shell (2000)。
            item(key = "shell_exec_uid_entry") {
                SettingCard(
                    title = stringResource(R.string.shell_exec_uid_entry_title),
                    subtitle = stringResource(R.string.shell_exec_uid_entry_desc),
                    onClick = { showShellExecUidDialog = true },
                    trailing = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                        )
                    },
                )
            }

            // 开关二：所有者权限（原「管理设备所有者授权」入口 → 开关）
            item(key = "owner_switch") {
                SettingCard(
                    title = stringResource(R.string.privilege_owner),
                    subtitle = if (authEntry == null) {
                        stringResource(R.string.privilege_owner_desc_direct)
                    } else {
                        stringResource(R.string.privilege_owner_desc)
                    },
                    onClick = {
                        // 【v1.4.1】不再要求「目标应用先自己申请一次」：
                        // 没有授权记录时开关也直接可用，打开即现场创建记录
                        // （见 DhizukuPermissionViewModel.setAllowOrCreate）。
                        val checked = authEntry != null && authEntry.allowApi && !authEntry.blocked
                        dhizukuViewModel.setAllowOrCreate(uid, pkg, !checked)
                    },
                    trailing = {
                        Switch(
                            checked = authEntry != null && authEntry.allowApi && !authEntry.blocked,
                            onCheckedChange = null,
                        )
                    },
                )
            }

            // —— 【v1.6.2 · 按软件 DO API 授权】管理授权 API ——
            // 位置：紧贴「所有者权限」开关正下方（同一个软件的授权配置区）。
            // 语义：配置**这个软件**作为设备所有者调用方时，被允许/被禁止调用哪些 DO API；
            // 名单按调用方包名（pkg）独立存储，弹窗内勾选 = 禁止该软件调用。
            item(key = "do_api_entry") {
                SettingCard(
                    title = stringResource(R.string.do_api_manage_button),
                    subtitle = stringResource(R.string.do_api_entry_desc),
                    onClick = { showDoApiDialog = true },
                    trailing = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                        )
                    },
                )
            }
            // 小节：软件管理（原「软件管理」入口 → 开关组 + 两个按钮）
            item(key = "app_manage_section") {
                Text(
                    text = stringResource(R.string.app_manage_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 24.dp, end = 16.dp, top = 16.dp, bottom = 2.dp),
                )
            }

            // 编译入口：点开进入 6 种编译方式的选择界面（含命令预览与输出）
            item(key = "compile_entry") {
                EntryCard(
                    title = "编译应用",
                    subtitle = "6 种 ART 编译方式 · DEX 快速 / Speed / 系统编译，有 root 优先用 root",
                    onClick = { showCompile = true },
                )
            }

            item(key = "sw_freeze") {
                ActionSwitchRow(
                    title = AppManageRouter.actionLabel(AppManageAction.FREEZE),
                    description = stringResource(R.string.privilege_action_freeze_desc),
                    checked = frozen,
                    enabled = !busy,
                    onCheckedChange = { checked ->
                        frozen = checked
                        runAction(if (checked) AppManageAction.FREEZE else AppManageAction.RESTORE)
                    },
                )
            }

            item(key = "sw_suspend") {
                ActionSwitchRow(
                    title = AppManageRouter.actionLabel(AppManageAction.SUSPEND),
                    description = stringResource(R.string.privilege_action_suspend_desc),
                    checked = suspended,
                    enabled = !busy,
                    onCheckedChange = { checked ->
                        suspended = checked
                        runAction(if (checked) AppManageAction.SUSPEND else AppManageAction.RESTORE)
                    },
                )
            }

            item(key = "sw_hide") {
                ActionSwitchRow(
                    title = AppManageRouter.actionLabel(AppManageAction.HIDE),
                    description = stringResource(R.string.privilege_action_hide_desc),
                    checked = hidden,
                    enabled = !busy,
                    onCheckedChange = { checked ->
                        hidden = checked
                        runAction(if (checked) AppManageAction.HIDE else AppManageAction.RESTORE)
                    },
                )
            }

            item(key = "sw_block_network") {
                ActionSwitchRow(
                    title = AppManageRouter.actionLabel(AppManageAction.BLOCK_NETWORK),
                    description = stringResource(R.string.privilege_action_block_network_desc),
                    checked = netBlocked,
                    enabled = !busy,
                    onCheckedChange = { checked ->
                        netBlocked = checked
                        runAction(
                            if (checked) AppManageAction.BLOCK_NETWORK else AppManageAction.RESTORE
                        )
                    },
                )
            }

            // 危险项：按钮（不是开关），点击后仍走原有确认弹窗。
            // 与上面的设置行统一为卡片，不再是一条裸露的按钮行。
            item(key = "danger_buttons") {
                ElevatedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Button(
                            onClick = {
                                uninstallSystemMode = false
                                pendingAction = AppManageAction.FORCE_UNINSTALL
                            },
                            enabled = !busy && !uninstalling,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Delete,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(AppManageRouter.actionLabel(AppManageAction.FORCE_UNINSTALL))
                        }
                        OutlinedButton(
                            onClick = { pendingAction = AppManageAction.CLEAR_DATA },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error,
                            ),
                        ) {
                            Text(AppManageRouter.actionLabel(AppManageAction.CLEAR_DATA))
                        }
                    }

                    // 清理缓存：灰色按钮，与上面「强制卸载」同一张卡、整行同宽
                    Button(
                        onClick = {
                            if (!clearingCache) {
                                clearingCache = true
                                scope.launch {
                                    // 【v1.5.0 修复 · 点「清理缓存」一直转圈不返回】
                                    //
                                    // 旧写法用 withTimeout 包住 clearCache。withTimeout 只能
                                    // 取消**协程**，取消不掉里面的阻塞调用（Axeron / Shizuku 的
                                    // binder 同步调用、进程 waitFor 都不会因为协程被取消而返回）：
                                    // 协程永远恢复不了 → finally 里的 clearingCache = false 永不执行
                                    // → 按钮永久停在「正在清理缓存…」，用户看到的是一直转圈。
                                    //
                                    // 现在把工作丢到独立线程，用 Future.get(超时) 取结果。
                                    // get 到点**必然返回**，无论底层通道是否应答，界面都能复位。
                                    val message = withContext(Dispatchers.IO) {
                                        val task = java.util.concurrent.FutureTask<String> {
                                            kotlinx.coroutines.runBlocking {
                                                AppExtraOps.clearCache(context, pkg).message
                                            }
                                        }
                                        // 独立 daemon 线程：即使底层卡死，也不会拖住进程退出
                                        Thread(task, "axter-clear-cache").apply {
                                            isDaemon = true
                                            start()
                                        }
                                        try {
                                            task.get(20L, java.util.concurrent.TimeUnit.SECONDS)
                                        } catch (t: java.util.concurrent.TimeoutException) {
                                            task.cancel(true)
                                            "清理缓存超时：20 秒内没有任何响应，请检查 Root / ADB 通道是否可用"
                                        } catch (t: Throwable) {
                                            "清理缓存失败：" + ((t.cause ?: t).message ?: t.javaClass.simpleName)
                                        }
                                    }
                                    clearingCache = false
                                    snackbarHostState.showSnackbar(message)
                                }
                            }
                        },
                        enabled = !busy && !clearingCache,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    ) {
                        if (clearingCache) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(if (clearingCache) "正在清理缓存…" else "清理缓存")
                    }
                    }
                }
            }
        }
    }

    // 编译应用：6 种方式的选择界面（含命令预览 + 执行输出）
    if (showCompile) {
        CompileDialog(
            appLabel = app.label,
            pkg = pkg,
            onDismiss = { showCompile = false },
        )
    }
    // 【v1.6.2 · 按软件 DO API 授权】管理授权 API 弹窗（作用域 = 当前软件包名 pkg）
    if (showDoApiDialog) {
        val doApiSavedLabel = stringResource(R.string.do_api_saved)
        DoApiManageDialog(
            packageName = pkg,
            onDismiss = { showDoApiDialog = false },
            onConfirm = {
                showDoApiDialog = false
                Toast.makeText(context, doApiSavedLabel, Toast.LENGTH_SHORT).show()
            },
        )
    }
    // 【v1.6.4 · Shell API 授权管理】「自定义授予软件 shell 的 API」弹窗（作用域 = 当前软件 uid）
    if (showShellApiDialog) {
        val shellApiSavedLabel = stringResource(R.string.shell_api_saved)
        ShellApiManageDialog(
            uid = uid,
            packages = setOf(pkg),
            onDismiss = { showShellApiDialog = false },
            onConfirm = { permissionMessage ->
                showShellApiDialog = false
                Toast.makeText(
                    context,
                    permissionMessage ?: shellApiSavedLabel,
                    if (permissionMessage == null) Toast.LENGTH_SHORT else Toast.LENGTH_LONG
                ).show()
            },
        )
    }
    // 【v1.6.5 · Root 执行 UID】独立弹窗（不再放在 API 名单弹窗里）
    if (showShellExecUidDialog) {
        val shellExecUidSavedLabel = stringResource(R.string.shell_exec_uid_saved)
        ShellExecUidDialog(
            uid = uid,
            packages = setOf(pkg),
            onDismiss = { showShellExecUidDialog = false },
            onConfirm = {
                showShellExecUidDialog = false
                Toast.makeText(context, shellExecUidSavedLabel, Toast.LENGTH_SHORT).show()
            },
        )
    }

    pendingAction?.let { action ->
        val actionLabel = AppManageRouter.actionLabel(action)
        AlertDialog(
            onDismissRequest = { pendingAction = null },
            title = { Text(stringResource(R.string.privilege_confirm_title, actionLabel)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        when (action) {
                            AppManageAction.FORCE_UNINSTALL ->
                                stringResource(R.string.privilege_confirm_uninstall, app.label)

                            AppManageAction.CLEAR_DATA ->
                                stringResource(R.string.privilege_confirm_clear_data, app.label)

                            else ->
                                stringResource(R.string.privilege_confirm_generic, app.label, actionLabel)
                        }
                    )
                    // 「卸载系统应用」开关：只有强制卸载时出现。
                    // 默认关；打开后走 DO 的 deletePackageAsUser，或 ADB 下的
                    // 「保留数据卸载 → 禁用代替卸载」兜底。
                    if (action == AppManageAction.FORCE_UNINSTALL) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "卸载系统应用",
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "系统应用被卸载后，部分机型重启可能无法开机（变砖）。" +
                                            "确认了解风险再打开。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            Switch(
                                checked = uninstallSystemMode,
                                onCheckedChange = { uninstallSystemMode = it },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val systemMode = uninstallSystemMode
                        pendingAction = null
                        if (action == AppManageAction.FORCE_UNINSTALL) {
                            uninstalling = true
                            scope.launch {
                                // 同「清理缓存」：失败/取消也必须把按钮恢复，避免卡在忙碌态。
                                val message = try {
                                    AppExtraOps.uninstall(
                                        context = context,
                                        pkg = pkg,
                                        systemMode = systemMode,
                                    ).message
                                } catch (t: Throwable) {
                                    "卸载失败：" + (t.message ?: t.javaClass.simpleName)
                                } finally {
                                    uninstalling = false
                                }
                                snackbarHostState.showSnackbar(message)
                            }
                        } else {
                            runAction(action)
                        }
                    }
                ) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingAction = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/* ═══════════════════════ ③ 权限管理子页 ═══════════════════════ */

/**
 * 单个应用的权限列表。
 *
 * 交互：**整张卡片可点 → 弹窗选目标状态 → 点「确认」→ 卡片上直接显示新状态**。
 *
 * 每一项按**授予机制**分档（见 [AppExtraOps.PermissionKind]），能不能点取决于
 * 当前身份到底能不能改它，而不是统一按「危险权限」一刀切：
 *   · 运行时权限：DO 的 `setPermissionGrantState`（三态），或 root / ADB 的 `pm grant|revoke`
 *   · 开发权限（`WRITE_SECURE_SETTINGS` 这类）：只能 ADB / root
 *   · 特殊访问（`MANAGE_EXTERNAL_STORAGE`、`SYSTEM_ALERT_WINDOW`…）：只能 ADB / root 的 `appops`，
 *     四态里多一个「忽略」（`MODE_IGNORED`）
 *   · 系统签名权限：任何身份都没有入口，直接写明原因，不给假入口
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppPermissionsScreen(
    app: AppsViewModel.AppInfo,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    BackHandler(enabled = true) { onBack() }

    // 当前身份是否具备可写通道（设备所有者 / Root / ADB）。
    val canControl = remember { AppExtraOps.canControlPermissions(context) }
    // development / appop 两类权限只能靠 root、ADB 的 shell 身份改，DO 改不了。
    val hasShell = remember { AppExtraOps.hasShellChannel() }

    var items by remember { mutableStateOf<List<AppExtraOps.PermissionItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var pending by remember { mutableStateOf<String?>(null) }
    // 正在弹窗的那一项（null = 不显示弹窗）
    var dialogItem by remember { mutableStateOf<AppExtraOps.PermissionItem?>(null) }
    // 「其他权限」分组（安装时授予 / 签名决定）默认折叠
    var showOthers by rememberSaveable { mutableStateOf(false) }

    suspend fun reload() {
        loading = true
        try {
            items = withContext(Dispatchers.IO) {
                AppExtraOps.listPermissions(context, app.packageName)
            }
        } finally {
            loading = false
        }
    }

    LaunchedEffect(app.packageName) { reload() }

    /** 把某一项设成 [target]，然后刷新列表并用 snackbar 说明结果。 */
    fun apply(item: AppExtraOps.PermissionItem, target: AppExtraOps.PermissionState) {
        if (pending != null) return
        pending = item.name
        scope.launch {
            val message = try {
                AppExtraOps.setPermission(
                    context = context,
                    pkg = app.packageName,
                    permission = item.name,
                    target = target,
                    kind = item.kind,
                    appOp = item.appOp,
                    doManaged = item.doManaged,
                ).message
            } catch (t: Throwable) {
                "权限变更失败：" + (t.message ?: t.javaClass.simpleName)
            } finally {
                pending = null
            }
            reload()
            snackbarHostState.showSnackbar(message)
        }
    }

    /** 当前身份改不了的项，点一下也要有回应：说清是哪条通道缺什么。 */
    fun tip(item: AppExtraOps.PermissionItem) {
        val why = when (item.kind) {
            AppExtraOps.PermissionKind.DANGEROUS ->
                "「${item.label}」需要设备所有者，或 Root / ADB 才能修改"

            AppExtraOps.PermissionKind.DEVELOPMENT ->
                "「${item.label}」是 development 权限，只有 Root / ADB 能授予或撤销"

            AppExtraOps.PermissionKind.APPOPS ->
                "「${item.label}」属于 App Ops，需要 Root 或 ADB 才能写" +
                        "（设备所有者没有 MANAGE_APP_OPS_MODES）"

            AppExtraOps.PermissionKind.NORMAL ->
                "「${item.label}」是普通权限，安装时由系统自动授予，任何身份都改不了"

            AppExtraOps.PermissionKind.SYSTEM ->
                "「${item.label}」是系统签名/特权权限，判定看签名与分区位置，任何身份都改不了"
        }
        scope.launch { snackbarHostState.showSnackbar(why) }
    }

    dialogItem?.let { item ->
        PermissionStateDialog(
            item = item,
            busy = pending != null,
            onDismiss = { dialogItem = null },
            onConfirm = { target ->
                dialogItem = null
                apply(item, target)
            },
        )
    }

    Scaffold(
        // 【1.5.0】同上：避让悬浮胶囊底栏，避免提示被盖住
        snackbarHost = { BottomInsetSnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "权限管理",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = app.label,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
            )
        }
    ) { padding ->
        if (loading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 120.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // 软件权限：应用申请的权限 + appops 表里有记录的 op（App Ops 方式管理）
                // 底层权限：设备所有者三态管理的那份清单（与申请无关，每个应用都有）
                val permItems = items.filter { !it.doManaged }
                val opItems = permItems.filter { it.group != null }
                val doItems = items.filter { it.doManaged }
                val editablePerms = permItems.filter {
                    it.kind != AppExtraOps.PermissionKind.NORMAL &&
                            it.kind != AppExtraOps.PermissionKind.SYSTEM
                }
                val lockedPerms = permItems.filter {
                    it.kind == AppExtraOps.PermissionKind.NORMAL ||
                            it.kind == AppExtraOps.PermissionKind.SYSTEM
                }
                if (items.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            text = "没有读到权限信息（应用可能未申请任何权限）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (permItems.isNotEmpty()) {
                    item(key = "h_perm") {
                        PermissionSectionHeader(
                            title = "软件权限 ${permItems.size} 项",
                            subtitle = "应用申请的权限与 App Ops 记录，走 App Ops 方式管理",
                        )
                    }
                    items(editablePerms, key = { "p_" + it.name }) { item ->
                        PermissionCard(
                            item = item,
                            pending = pending,
                            onClick = {
                                if (canEditPermission(item, canControl, hasShell)) {
                                    dialogItem = item
                                } else {
                                    tip(item)
                                }
                            },
                        )
                    }
                }
                if (lockedPerms.isNotEmpty()) {
                    item(key = "others_header") {
                        // 普通权限装时自动授予、签名权限由签名决定，都没有可写入口，
                        // 所以默认折叠，不占主列表位置（与 App Ops / OwnDroid 的列表口径一致）。
                        ElevatedCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showOthers = !showOthers },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "其他权限 ${lockedPerms.size} 项",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "普通权限与系统签名权限：安装时授予或由签名决定，没有可写入口",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = if (showOthers) "收起" else "展开",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                    if (showOthers) {
                        items(lockedPerms, key = { "other_" + it.name }) { item ->
                            PermissionCard(
                                item = item,
                                pending = pending,
                                onClick = { tip(item) },
                            )
                        }
                    }
                }
                if (opItems.isNotEmpty()) {
                    // appops 记录项属于「软件权限」，这里不再单开一节标题。
                    itemsIndexed(opItems, key = { _, it -> "o_" + it.name }) { index, item ->
                        Column {
                            val prev = opItems.getOrNull(index - 1)?.group
                            if (item.group != null && item.group != prev) {
                                Text(
                                    text = item.group!!,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(
                                        start = 4.dp,
                                        top = if (index == 0) 6.dp else 14.dp,
                                        bottom = 4.dp,
                                    ),
                                )
                            }
                            PermissionCard(
                                item = item,
                                pending = pending,
                                onClick = {
                                    if (canEditPermission(item, canControl, hasShell)) {
                                        dialogItem = item
                                    } else {
                                        tip(item)
                                    }
                                },
                            )
                        }
                    }
                }
                if (doItems.isNotEmpty()) {
                    item(key = "h_do") {
                        PermissionSectionHeader(
                            title = "底层权限 ${doItems.size} 项",
                            subtitle = "由设备所有者管理：允许 / 拒绝 / 默认",
                        )
                    }
                    items(doItems, key = { "do_" + it.name }) { item ->
                        PermissionCard(
                            item = item,
                            pending = pending,
                            onClick = {
                                if (canEditPermission(item, canControl, hasShell)) {
                                    dialogItem = item
                                } else {
                                    tip(item)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 权限状态选择弹窗：**点一行选目标状态 → 点「确认」才生效**。
 *
 * 与 OwnDroid 的 `PackagePermissionDialog` 是同一套形态（标题=可读名、正文=权限全名、
 * 每行一个可选状态、选中行高亮 + 打勾），差别只在这里把可选状态按**授予机制**裁剪：
 * 运行时权限没有「忽略」，特殊访问才有。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PermissionStateDialog(
    item: AppExtraOps.PermissionItem,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (AppExtraOps.PermissionState) -> Unit,
) {
    // 默认选中当前状态，避免「一打开就误改」
    var selected by remember(item.name, item.state) {
        mutableStateOf(item.state)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(
                    text = item.label,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item.options.forEach { option ->
                    val chosen = option == selected
                    Surface(
                        onClick = { selected = option },
                        shape = RoundedCornerShape(12.dp),
                        color = if (chosen) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            Color.Transparent
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = option.label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (chosen) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier.weight(1f),
                            )
                            if (chosen) {
                                Icon(
                                    imageVector = Icons.Outlined.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = when (item.kind) {
                        AppExtraOps.PermissionKind.APPOPS ->
                            "「忽略」= 授权记录仍在，但调用被静默跳过 / 拿到空数据；" +
                                    "「默认」= 回到系统未设定状态"

                        AppExtraOps.PermissionKind.DANGEROUS ->
                            "由系统授权表决定；「默认」= 回到用户从未选择的状态"

                        AppExtraOps.PermissionKind.DEVELOPMENT ->
                            "只能通过 ADB / Root 授予或撤销"

                        AppExtraOps.PermissionKind.NORMAL,
                        AppExtraOps.PermissionKind.SYSTEM,
                        -> ""
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(selected) },
                enabled = !busy,
            ) { Text("确认") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
        },
    )
}

/** 分区小标题（「权限（设备所有者）」/「App Ops 操作」）。 */
@Composable
private fun PermissionSectionHeader(title: String, subtitle: String? = null) {
    Column(modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 2.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 一项权限的卡片：左侧可读中文名 + 权限全名，右侧状态胶囊。
 *
 * 与 OwnDroid 的 `GrantPermissionItem` 同一形态：**整卡可点** → 弹窗选目标状态。
 * 不用 Switch，因为开关表达不了三态（允许 / 拒绝 / 默认），也表达不了 appops 的「忽略」。
 */
@Composable
private fun PermissionCard(
    item: AppExtraOps.PermissionItem,
    pending: String?,
    onClick: () -> Unit,
) {
    val busy = pending == item.name
    val allowed = item.state == AppExtraOps.PermissionState.ALLOWED
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = if (allowed) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
            ) {
                Text(
                    text = if (busy) "处理中…" else item.state.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (allowed) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}

/**
 * 当前身份下这一项权限能不能真的改。
 *
 * 这是 UI 与后端分档的唯一对齐点：能改才给入口，不能改就写明原因，
 * 不再出现「看着能点、点了没反应」的灰开关。
 */
private fun canEditPermission(
    item: AppExtraOps.PermissionItem,
    canControl: Boolean,
    hasShell: Boolean,
): Boolean = when (item.kind) {
    AppExtraOps.PermissionKind.DANGEROUS -> canControl
    AppExtraOps.PermissionKind.DEVELOPMENT,
    AppExtraOps.PermissionKind.APPOPS -> hasShell

    AppExtraOps.PermissionKind.NORMAL -> false
    AppExtraOps.PermissionKind.SYSTEM -> false
}

/* ═══════════════════════ 编译应用（6 种方式） ═══════════════════════ */

/**
 * 「编译应用」的选择界面。
 *
 * 布局自上而下：
 *   ① 标题栏：标题 + 目标应用名 + 关闭
 *   ② 6 种编译方式（单选卡；当前系统不支持的置灰并写明原因）
 *   ③ 「强制重新编译」开关（= 命令里的 `-f`）
 *   ④ 即将执行的命令（等宽字体，先给用户看，再执行）
 *   ⑤ 执行中 / 输出结果区（命令回显 + exit 码 + 实际使用的通道）
 *   ⑥ 底部：「关闭」+「开始编译 / 重新编译」
 *
 * 命令一律经 [DexCompileOps.run] → `PrivilegeRouter.exec` 下发，
 * 因此通道由用户的身份选择决定：**有 root 用 root，没有才退化到 shell**。
 */
@Composable
private fun CompileDialog(
    appLabel: String,
    pkg: String,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val modes = remember { DexCompileMode.values().toList() }
    var selected by remember { mutableStateOf(DexCompileMode.SPEED) }
    var force by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<DexCompileOps.Outcome?>(null) }

    val command = remember(selected, force, pkg) {
        DexCompileOps.command(selected, pkg, force)
    }
    val selectable = DexCompileOps.available(selected)

    Dialog(
        onDismissRequest = { if (!running) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .heightIn(max = 640.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 2.dp,
        ) {
            Column(modifier = Modifier.padding(bottom = 12.dp)) {
                // ① 标题栏
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "编译应用",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = appLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { if (!running) onDismiss() }) {
                        Icon(Icons.Filled.Close, contentDescription = "关闭")
                    }
                }

                // ② 6 种方式（单选）
                LazyColumn(
                    modifier = Modifier.weight(1f, fill = false),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    items(modes, key = { it.name }) { mode ->
                        val supported = DexCompileOps.available(mode)
                        val isSelected = mode == selected
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .clickable(enabled = supported && !running) {
                                    selected = mode
                                },
                            shape = RoundedCornerShape(16.dp),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            contentColor = if (isSelected) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = null,
                                    enabled = supported && !running,
                                )
                                Spacer(Modifier.width(6.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = mode.title,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = if (supported) {
                                            mode.desc
                                        } else {
                                            "需要 Android 12（SDK 31）及以上"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (isSelected) {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                // ③ 强制重新编译
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "强制重新编译",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = "忽略已有编译产物（-f），耗时会更长",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = force,
                        onCheckedChange = { force = it },
                        enabled = !running,
                    )
                }

                // ④ 命令预览
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            text = "将执行",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = command,
                            style = MaterialTheme.typography.bodySmall
                                .copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }

                // ⑤ 执行中 / 输出
                if (running || outcome != null) {
                    val failed = outcome?.ok == false
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = if (failed) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            if (running) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = "正在编译，请勿退出…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            } else {
                                val o = outcome
                                if (o != null) {
                                    Text(
                                        text = buildString {
                                            append(if (o.ok) "编译完成" else "编译失败")
                                            append(" · exit=").append(o.code)
                                            if (o.channel.isNotBlank()) {
                                                append(" · ").append(o.channel)
                                            }
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (failed) {
                                            MaterialTheme.colorScheme.onErrorContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = o.output,
                                        style = MaterialTheme.typography.bodySmall
                                            .copy(fontFamily = FontFamily.Monospace),
                                        color = if (failed) {
                                            MaterialTheme.colorScheme.onErrorContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 140.dp)
                                            .verticalScroll(rememberScrollState()),
                                    )
                                }
                            }
                        }
                    }
                }

                // ⑥ 底部按钮
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { if (!running) onDismiss() }, enabled = !running) {
                        Text("关闭")
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            running = true
                            outcome = null
                            scope.launch {
                                // 双层兜底：run() 内部有通道超时，这里再叠一层硬超时，
                                // 保证按钮一定回到可用态（不会再出现「永远正在编译…」）。
                                val result = try {
                                    withTimeout(selected.timeoutMs + 30_000L) {
                                        DexCompileOps.run(selected, pkg, force)
                                    }
                                } catch (t: TimeoutCancellationException) {
                                    DexCompileOps.Outcome(
                                        command = command,
                                        channel = PrivilegeRouter.channelLabel(),
                                        ok = false,
                                        code = -2,
                                        output = "超时：${selected.timeoutMs / 1000} 秒内没有任何返回，" +
                                                "请检查 Root / ADB 通道是否可用",
                                    )
                                } catch (t: Throwable) {
                                    DexCompileOps.Outcome(
                                        command = command,
                                        channel = "",
                                        ok = false,
                                        code = -1,
                                        output = "异常：" + (t.message ?: t.javaClass.simpleName),
                                    )
                                } finally {
                                    running = false
                                }
                                outcome = result
                            }
                        },
                        enabled = !running && selectable,
                    ) {
                        Text(if (outcome == null) "开始编译" else "重新编译")
                    }
                }
            }
        }
    }
}

/* ═══════════════════════ 公共小部件 ═══════════════════════ */

/** 详情页里的「入口卡片」：标题 + 摘要 + 右侧箭头，整卡可点。 */
@Composable
private fun EntryCard(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    ElevatedCard(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 详情页头卡：图标 + 名称 + 版本 + 包名 + 「打开」三角按钮 + UID 徽标。 */
@Composable
private fun AppHeaderCard(app: AppsViewModel.AppInfo, onLaunch: () -> Unit) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(app.packageInfo)
                    .crossfade(true)
                    .build(),
                contentDescription = app.label,
                modifier = Modifier.size(56.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.label,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                app.packageInfo.versionName?.let { version ->
                    Text(
                        text = version,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = app.packageName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // 「打开应用」按钮：圆形主色底 + 居中播放三角。
            // 放在 UID 徽标之前（从右往左：三角 → UID），与右侧徽标同一行、同一垂直中线。
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .clickable(onClick = onLaunch),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = "打开应用",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            ) {
                Text(
                    text = stringResource(R.string.privilege_uid_format, app.uid),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }
    }
}

/** 软件管理的一行开关（统一卡片样式：标题 + 说明 + 右侧开关，整卡可点）。 */
@Composable
private fun ActionSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    SettingCard(
        title = title,
        subtitle = description,
        enabled = enabled,
        onClick = { onCheckedChange(!checked) },
        trailing = {
            Switch(
                checked = checked,
                enabled = enabled,
                // 整卡负责切换，开关只作状态指示
                onCheckedChange = null,
            )
        },
    )
}

/**
 * 详情页里「一行设置」的统一样式：标题 + 副标题 + 右侧尾随内容，整张卡片可点。
 *
 * 这与「网络活动 / 权限管理」两张入口卡（[EntryCard]）是同一套外形，
 * 目的就是让详情页不再出现「有的项是卡片、有的项是裸露的一行文字」。
 *
 * @param onClick 传 null 表示这张卡只展示不可点（例如正在执行时）
 */
@Composable
private fun SettingCard(
    title: String,
    subtitle: String? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    /** 【v1.6.6】标题列与尾部开关之间的可选可点内容（如「调用API管理」）。 */
    middle: (@Composable () -> Unit)? = null,
) {
    val modifier = Modifier
        .fillMaxWidth()
        .padding(start = 16.dp, end = 16.dp, top = 8.dp)
    val body: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (middle != null) {
                Spacer(Modifier.width(8.dp))
                middle()
            }
            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                trailing()
            }
        }
    }
    if (onClick != null) {
        ElevatedCard(onClick = onClick, enabled = enabled, modifier = modifier) { body() }
    } else {
        ElevatedCard(modifier = modifier) { body() }
    }
}

/** 今天 0 点的时间戳（流量统计用）。 */
private fun privilegeDayStart(): Long = Calendar.getInstance().apply {
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
}.timeInMillis
