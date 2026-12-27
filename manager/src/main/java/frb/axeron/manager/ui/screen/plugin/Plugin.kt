package frb.axeron.manager.ui.screen.plugin

import android.app.Activity.RESULT_OK
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeveloperMode
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.Download
// 【需求①】LinkMount 卡片图标（原三点菜单里没有图标，这里给一个「链接」图标）
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MoreVert
import frb.axeron.manager.features.linkmount.LinkMount
// 【ShimMount】注入式映射（LD_PRELOAD + 规则表），开关与本弹窗里 LinkMount 开关同位置风格
import androidx.compose.material.icons.filled.Memory
import frb.axeron.manager.features.shimmount.ShimMount
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.generated.destinations.FlashScreenDestination
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import frb.axeron.api.AxeronPluginService
import frb.axeron.api.AxeronPluginService.ensureManageExternalStorageAllowed
import frb.axeron.manager.R
import com.ramcosta.composedestinations.generated.destinations.AiHubScreenDestination
import com.ramcosta.composedestinations.generated.destinations.AIMainScreenDestination
import com.ramcosta.composedestinations.generated.destinations.ModuleDevScreenDestination
import com.ramcosta.composedestinations.generated.destinations.ScriptRunScreenDestination
import frb.axeron.manager.ui.component.LocalBottomBarInset
import frb.axeron.manager.ui.component.AxSnackBarHost
import frb.axeron.manager.ui.component.SearchAppBar
import frb.axeron.manager.ui.component.SettingsItem
import frb.axeron.manager.ui.component.rememberLoadingDialog
import frb.axeron.manager.features.script.ScriptPermission
import frb.axeron.manager.features.script.ScriptStore
import frb.axeron.manager.ui.screen.FlashIt
import frb.axeron.manager.ui.util.LocalSnackbarHost
import frb.axeron.manager.ui.viewmodel.PluginViewModel
import frb.axeron.manager.ui.viewmodel.SettingsViewModel
import frb.axeron.manager.ui.viewmodel.ViewModelGlobal
import frb.axeron.manager.ui.webui.WebUIActivity
import frb.axeron.server.PluginInfo
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TextButton
import frb.axeron.shared.AxeronApiConstant
import frb.axeron.shared.PathHelper
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import frb.axeron.server.PluginInstaller
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Destination<RootGraph>
@Composable
fun PluginScreen(navigator: DestinationsNavigator, viewModelGlobal: ViewModelGlobal) {
    val settingsViewModel = viewModelGlobal.settingsViewModel
    val context = LocalContext.current
    val snackBarHost = LocalSnackbarHost.current
    val pluginViewModel = viewModelGlobal.pluginViewModel
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(rememberTopAppBarState())

    LaunchedEffect(Unit, pluginViewModel.plugins, pluginViewModel.isNeedRefresh) {
        if (pluginViewModel.plugins.isEmpty() || pluginViewModel.isNeedRefresh) {
            pluginViewModel.fetchModuleList()
        }
    }

    val listState = rememberLazyListState()
    var showFab by remember { mutableStateOf(true) }

    // 分区：0 = shell 模块（原有插件体系，保持不动），1 = 脚本模块（.sh 直接运行）
    var section by rememberSaveable { mutableIntStateOf(0) }

    // ── 脚本分区状态 ────────────────────────────────────────────────
    // scriptRefresh：导入 / 写指令成功后自增，驱动脚本列表重扫
    var scriptRefresh by remember { mutableIntStateOf(0) }
    // showScriptMenu：右下角按钮是否已展开成「写指令 / 导入模块」两项
    var showScriptMenu by remember { mutableStateOf(false) }
    var showCommandDialog by remember { mutableStateOf(false) }
    var showPermissionDialog by remember { mutableStateOf(false) }
    var pendingPermission by remember { mutableStateOf(ScriptPermission.ROOT) }
    // 导入前在「运行权限」弹窗里勾的「安装后运行」
    var pendingAutoRun by remember { mutableStateOf(false) }
    // 导入完成后要立刻跑一次的脚本 id（只有勾了「安装后运行」才有值）
    var scriptAutoRunId by remember { mutableStateOf<String?>(null) }

    // 【脚本模块】导入脚本：先弹「选择运行权限」，用户确认后再选文件。
    // launcher 放在页面顶层，弹窗与悬浮按钮都用同一个实例。
    val scriptImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val module = ScriptStore.importFromUri(context, uri, pendingPermission)
        if (module != null) {
            // 导入时勾了「安装后运行」→ 导入完成后立刻跑一次，输出回填到该卡片
            if (pendingAutoRun) scriptAutoRunId = module.id
            scriptRefresh++
            Toast.makeText(
                context,
                "已导入：${module.name}（作者 ${module.author ?: "未知"}）",
                Toast.LENGTH_SHORT
            ).show()
        } else {
            Toast.makeText(context, "导入失败：文件为空或无法读取", Toast.LENGTH_LONG).show()
        }
    }

    // 切分区时把悬浮菜单收起，并恢复悬浮按钮（原 v1.4.0 的可见性修复保留）
    LaunchedEffect(section) {
        showFab = true
        showScriptMenu = false
    }

    // 【v1.4.0 修复①】卸载运行时模块后「加模块」悬浮按钮消失、必须重进页面才恢复。
    //
    // 根因：FAB 的可见性由 showFab 控制，而 showFab 只在「列表向上滚动」时才被置回 true。
    // 卸载模块后列表变短，列表项数减少不会触发向上滚动事件，于是 showFab 一直停留在
    // 之前「向下滚动」时被置成的 false —— 看起来就是按钮凭空消失，只有重新进入页面
    // （remember 重新初始化 showFab = true）才回来。
    //
    // 修复：订阅运行时模块数量（安装/卸载/重扫都会改变它）与分区切换，数量一变就恢复
    // 悬浮按钮显示。只影响「按钮可见性」，不触碰滚动时的自动隐藏逻辑。
    LaunchedEffect(section, scriptRefresh) {
        showFab = true
    }

    LaunchedEffect(listState) {
        var lastIndex = listState.firstVisibleItemIndex
        var lastOffset = listState.firstVisibleItemScrollOffset

        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (currIndex, currOffset) ->
                val isScrollingDown = currIndex > lastIndex ||
                        (currIndex == lastIndex && currOffset > lastOffset + 4)
                val isScrollingUp = currIndex < lastIndex ||
                        (currIndex == lastIndex && currOffset < lastOffset - 4)

                when {
                    isScrollingDown && showFab -> showFab = false
                    isScrollingUp && !showFab -> showFab = true
                }

                lastIndex = currIndex
                lastOffset = currOffset
            }
    }

    val webUILauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { pluginViewModel.fetchModuleList() }

    var showExtraDialog by remember { mutableStateOf(false) }

    // ── LinkMount / ShimMount（两种挂载方式）───────────────────────────────
    // 只在 adb / shell 工作模式提供；root / root-shell 模式不显示这两项。
    // 两者互斥——都会搬同一个模块目录（$BASE/mods/<id>），同时开会互相抢目录。
    // 现在由数据层直接拒绝（一个开着时另一个 enable() 返回失败），界面把对应开关置灰并提示。
    val linkMountSupported = remember { LinkMount.isSupported() }
    val linkMountScope = rememberCoroutineScope()
    val linkMountLoading = rememberLoadingDialog()

    val shimMountSupported = remember { ShimMount.isSupported() }
    val shimMountScope = rememberCoroutineScope()
    val shimMountLoading = rememberLoadingDialog()
    // 未选择 .so 时开关置灰：每次弹窗打开重新判一次（在设置 → 挂载里选完库返回即可用）。
    // 【修复】判据改成「有没有选过库」的持久化记录：引擎目录是 shell 700，
    // App 侧 stat 不到里面的 .so，用 File.exists() 判断会让开关永远灰着。
    val shimMountReady = remember(showExtraDialog) { ShimMount.isReady(context) }

    // 两个开关的界面状态必须都先声明：两个 toggle 都要互相同步对方的显示。
    var linkMountOn by remember { mutableStateOf(LinkMount.isEnabled(context)) }
    var shimMountOn by remember { mutableStateOf(ShimMount.isEnabled(context)) }

    fun toggleLinkMount(target: Boolean) {
        linkMountScope.launch {
            val outcome = linkMountLoading.withLoading {
                if (target) {
                    // 【互斥】不再自动关掉对方：另一个开着时 enable() 直接拒绝并带提示返回，
                    // 必须先手动关闭已开启的那个，才能打开这一个。
                    LinkMount.enable(context, pluginViewModel.pluginList)
                } else LinkMount.disable(context, pluginViewModel.pluginList)
            }
            linkMountOn = LinkMount.isEnabled(context)
            shimMountOn = ShimMount.isEnabled(context)
            pluginViewModel.fetchModuleList()
            outcome.message?.let { snackBarHost.showSnackbar(it) }
        }
    }

    fun toggleShimMount(target: Boolean) {
        shimMountScope.launch {
            val outcome = shimMountLoading.withLoading {
                if (!target) {
                    ShimMount.disable(context, pluginViewModel.pluginList)
                } else {
                    // 【互斥】不再自动关掉对方：另一个开着时 enable() 直接拒绝并带提示返回，
                    // 必须先手动关闭已开启的那个，才能打开这一个。
                    ShimMount.enable(context, pluginViewModel.pluginList)
                }
            }
            linkMountOn = LinkMount.isEnabled(context)
            shimMountOn = ShimMount.isEnabled(context)
            pluginViewModel.fetchModuleList()
            outcome.message?.let { snackBarHost.showSnackbar(it) }
        }
    }

    // 新装模块自动进挂载目录（「以后安装也都如此」）。
    // 只认「模块数量变大」这一种变化：打开开关的那一瞬间不搬任何东西。
    // 【修复】旧写法只监听 linkMountOn —— ShimMount 开着时新装的模块永远不会被同步，
    // 表现就是「装完了，模块目录里没有它，也没有按映射方式安装」。现在两个开关都监听。
    var lastPluginCount by remember { mutableStateOf(-1) }
    LaunchedEffect(pluginViewModel.pluginList.size, linkMountOn, shimMountOn) {
        val size = pluginViewModel.pluginList.size
        if (lastPluginCount < 0) {
            lastPluginCount = size
            return@LaunchedEffect
        }
        if (size > lastPluginCount) {
            if (shimMountOn) {
                val o = ShimMount.syncInstalled(context, pluginViewModel.pluginList)
                if (!o.ok) snackBarHost.showSnackbar(o.message ?: "按映射方式安装失败")
            } else if (linkMountOn) {
                val o = LinkMount.syncInstalled(context, pluginViewModel.pluginList)
                if (!o.ok) snackBarHost.showSnackbar(o.message ?: "按挂载方式安装失败")
            }
        }
        lastPluginCount = size
    }

    // 【需求①】右上角三点不再是「菜单」，点击后直接弹这个弹窗；
    // LinkMount 开关也搬进该弹窗，作为最上面的一项。
    ExtraFilterSettings(
        showDialog = showExtraDialog,
        settingsViewModel = settingsViewModel,
        pluginViewModel = pluginViewModel,
        linkMountSupported = linkMountSupported,
        linkMountOn = linkMountOn,
        onToggleLinkMount = { toggleLinkMount(it) },
        // 【ShimMount】开关排在本弹窗最上方；未选 .so 时置灰，点击给提示。
        shimMountSupported = shimMountSupported,
        shimMountOn = shimMountOn,
        shimMountReady = shimMountReady,
        onToggleShimMount = { toggleShimMount(it) }
    ) {
        showExtraDialog = false
    }

    Scaffold(
        topBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                SearchAppBar(
                    title = {
                        Text(
                            text = stringResource(R.string.plugin),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                    },
                    searchLabel = stringResource(R.string.search_label_plugin),
                    searchText = pluginViewModel.search,
                    onSearchTextChange = { pluginViewModel.search = it },
                    onClearClick = { pluginViewModel.search = "" },
                    scrollBehavior = scrollBehavior,
                    action = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // 模块开发入口
                            // 【v2.0.0 · 按需求重做图标】原来是一个「拼图(Extension) + 右下角小扳手(Build)」
                            // 的复合图标，缩到 24dp 里两个图形互相压扁、识别度很低。
                            // 现在直接用一个单独的扳手（朝左上的 Icons.Filled.Build），
                            // 与「模块开发 / 制作模块」的语义也更贴。
                            IconButton(onClick = { navigator.navigate(ModuleDevScreenDestination) }) {
                                Icon(
                                    Icons.Filled.Build,
                                    contentDescription = "模块开发",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                            // 【1.4.0】AI 设置入口：所有 AI 配置集中到 AiHubScreen，
                            // 模块页顶部直接可达，不必再进系统设置翻找。
                            TextButton(onClick = { navigator.navigate(AiHubScreenDestination) }) {
                                Text(
                                    text = "AI 设置",
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            // 【需求①】原来这里是「三点 → 下拉菜单（LinkMount 开关 + 过滤设置）」，
                            // 现在菜单整体取消：点三点直接弹出过滤设置弹窗（LinkMount 开关已并入
                            // 该弹窗、并放在最上面），不再提供任何其它菜单项。
                            IconButton(onClick = { showExtraDialog = true }) {
                                Icon(Icons.Outlined.MoreVert, null)
                            }
                        }
                    }
                )
                // 分区切换：图标胶囊（按设计稿：圆角胶囊内两枚图标，选中项为实心块 + 反色图标）
                // 左 = shell 模块（原有插件体系），右 = 脚本模块（.sh 直接运行）
                SectionIconSwitch(
                    selected = section,
                    onSelect = { section = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        },
        floatingActionButton = {
            AnimatedVisibility(
                visible = showFab,
                enter = fadeIn() + slideInVertically(initialOffsetY = { it }),
                exit = fadeOut() + slideOutVertically(targetOffsetY = { it }),
            ) {
                val selectZipLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) { result ->
                    if (result.resultCode != RESULT_OK) {
                        return@rememberLauncherForActivityResult
                    }
                    val data = result.data ?: return@rememberLauncherForActivityResult
                    val clipData = data.clipData
                    val installers = mutableListOf<PluginInstaller>()
                    if (clipData != null) {
                        for (i in 0 until clipData.itemCount) {
                            clipData.getItemAt(i)?.uri?.let {
                                installers.add(PluginInstaller(it))
                            }
                        }
                    } else {
                        data.data?.let {
                            installers.add(PluginInstaller(it))
                        }
                    }

                    if (installers.isEmpty()) return@rememberLauncherForActivityResult

                    pluginViewModel.updateZipUris(installers)
                    navigator.navigate(FlashScreenDestination(FlashIt.FlashPlugins(installers)))
                    pluginViewModel.clearZipUris()
                    pluginViewModel.markNeedRefresh()
                }
                val loadingDialog = rememberLoadingDialog()
                val scope = rememberCoroutineScope()

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (section == 1) {
                        // ── 脚本模块分区：右下角按钮展开成两项 ──
                        // 上面 = 写指令，下面 = 导入模块
                        AnimatedVisibility(
                            visible = showScriptMenu,
                            enter = fadeIn() + slideInVertically(initialOffsetY = { it }),
                            exit = fadeOut() + slideOutVertically(targetOffsetY = { it }),
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                SmallFloatingActionButton(
                                    onClick = {
                                        showCommandDialog = true
                                        showScriptMenu = false
                                    }
                                ) {
                                    Icon(Icons.Filled.Edit, "写指令")
                                }
                                Spacer(modifier = Modifier.padding(3.dp))
                                Text(
                                    text = "写指令",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.padding(6.dp))
                                SmallFloatingActionButton(
                                    onClick = {
                                        showPermissionDialog = true
                                        showScriptMenu = false
                                    }
                                ) {
                                    Icon(Icons.Filled.Add, "导入模块")
                                }
                                Spacer(modifier = Modifier.padding(3.dp))
                                Text(
                                    text = "导入模块",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.padding(6.dp))
                            }
                        }

                        FloatingActionButton(
                            modifier = Modifier.padding(bottom = LocalBottomBarInset.current),
                            onClick = { showScriptMenu = !showScriptMenu }
                        ) {
                            Icon(
                                if (showScriptMenu) Icons.Filled.Close else Icons.Filled.Add,
                                contentDescription = null
                            )
                        }
                    } else {

                    AnimatedVisibility(
                        visible = pluginViewModel.isNeedReignite,
                        enter = fadeIn() + slideInVertically(initialOffsetY = { it }),
                        exit = fadeOut() + slideOutVertically(targetOffsetY = { it }),
                    ) {
                        IconButton(
                            colors = IconButtonDefaults.iconButtonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer
                            ),
                            onClick = {
                                scope.launch {
                                    val success = loadingDialog.withLoading {
                                        AxeronPluginService.igniteSuspendService()
                                    }

                                    if (success) {
                                        pluginViewModel.fetchModuleList()
                                    }
                                }
                            }
                        ) {
                            Icon(Icons.Filled.LocalFireDepartment, null)
                        }
                    }

                    Spacer(modifier = Modifier.padding(6.dp))

                    val permissionDenied = stringResource(R.string.permission_denied)
                    FloatingActionButton(
                        // 悬浮底栏占位：不让「加模块」入口落进底栏区域被盖住（见 ui/component/BottomBarInset.kt）
                        modifier = Modifier.padding(bottom = LocalBottomBarInset.current),
                        onClick = {
                            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                                setType("application/zip")
                                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                ensureManageExternalStorageAllowed(context) {
                                    if (it) {
                                        selectZipLauncher.launch(intent)
                                    } else {
                                        Toast.makeText(context, permissionDenied, Toast.LENGTH_LONG)
                                            .show()
                                    }
                                }
                            } else {
                                selectZipLauncher.launch(intent)
                            }
                        }
                    ) {
                        Icon(Icons.Filled.Add, null)
                    }
                    }
                }
            }
        },
        snackbarHost = { AxSnackBarHost(hostState = snackBarHost) }
    ) { paddingValues ->
        if (section == 0) {
            PluginList(
                navigator = navigator,
                settings = settingsViewModel,
                viewModel = pluginViewModel,
                modifier = Modifier.padding(paddingValues),
                onInstallModule = {
                    navigator.navigate(
                        FlashScreenDestination(
                            FlashIt.FlashPlugins(
                                listOf(
                                    PluginInstaller(it)
                                )
                            )
                        )
                    )
                },
                onClickModule = { plugin ->
                    if (plugin.hasWebUi) {
                        webUILauncher.launch(
                            Intent(context, WebUIActivity::class.java).apply {
                                // 必须传目录名 dirId，不能传 prop.id：
                                // 服务端 getPluginById 把入参当作 plugins/<dir> 的目录名，
                                // 传 prop.id（如 com.demo.xx）会查不到并返回 null，
                                // 导致 WebUIActivity 空指针崩溃。
                                putExtra("id", plugin.dirId)
                            }
                        )
                    }
                },
                context = context,
                snackBarHost = snackBarHost,
                listState = listState
            )
        } else {
            // ── 脚本模块分区 ──
            // 一个 .sh 就是一个模块：列表 + 运行 + 日志 + 身份切换，全部在 ScriptSection 内。
            ScriptSection(
                modifier = Modifier.padding(paddingValues),
                refreshKey = scriptRefresh,
                listState = listState,
                autoRunOnceId = scriptAutoRunId,
                onAutoRunOnceDone = { scriptAutoRunId = null },
                // 需求 5：点「运行」进入全屏运行页（与 shell 模块的运行界面同口径）。
                onOpenRunScreen = { moduleId ->
                    navigator.navigate(ScriptRunScreenDestination(moduleId))
                },
            )
        }
    }

    // ── 脚本模块弹窗 ────────────────────────────────────────────────
    // 写指令：填一段 shell 指令 + 选运行身份，保存后成为一个脚本模块
    if (showCommandDialog) {
        ScriptCommandDialog(
            onDismiss = { showCommandDialog = false },
            onSave = { name, content, permission, autoRun ->
                showCommandDialog = false
                val module = ScriptStore.saveCommand(context, name, content, permission)
                if (module != null) {
                    if (autoRun) ScriptStore.setAutoRun(context, module, true)
                    scriptRefresh++
                    Toast.makeText(
                        context,
                        "已保存：${module.name}（作者 ${module.author ?: "未知"}）",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    Toast.makeText(context, "保存失败：指令为空", Toast.LENGTH_LONG).show()
                }
            }
        )
    }

    // 导入模块：先选运行权限，确认后再打开文件选择器挑 .sh
    if (showPermissionDialog) {
        ScriptPermissionDialog(
            onDismiss = { showPermissionDialog = false },
            onConfirm = { permission, autoRun ->
                showPermissionDialog = false
                pendingPermission = permission
                pendingAutoRun = autoRun
                scriptImportLauncher.launch(arrayOf("*/*"))
            }
        )
    }
}

/**
 * 分区切换：底边栏同款胶囊条（对齐「设置 → 主题设置 → 美化底边栏」的底边栏样式）。
 *
 * 与底边栏一致的只有形状与交互：整条 `RoundedCornerShape(28.dp)`、内层胶囊两端半圆、
 * 选中胶囊用弹簧在两项之间滑动。
 * 刻意**不加**液态玻璃：不挂模糊/折射/高光，只用纯色容器，避免与页面背景耦合。
 *
 * 两项文字为「shell模块」「脚本模块」，左侧小圆点（两点）替代原来的图案图标：
 * 选中项圆点为主题色，未选中项圆点为低透明度灰。
 *
 * 左 = shell 模块（原有插件体系），右 = 脚本模块（.sh 直接运行）。
 */
@Composable
private fun SectionIconSwitch(
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val labels = listOf("shell模块", "脚本模块")
    val barShape = RoundedCornerShape(28.dp)
    val pillShape = RoundedCornerShape(percent = 50)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLow, barShape)
            .padding(4.dp)
    ) {
        val tabWidth = maxWidth / labels.size
        val pillWidth = tabWidth * 0.74f
        val pillX by animateDpAsState(
            targetValue = tabWidth * selected + (tabWidth - pillWidth) / 2,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow
            ),
            label = "sectionPill"
        )

        // 选中胶囊：纯色滑块，没有模糊与高光
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = pillX)
                .width(pillWidth)
                .height(40.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest, pillShape)
        )

        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            labels.forEachIndexed { index, label ->
                val active = index == selected
                Row(
                    modifier = Modifier
                        .width(tabWidth)
                        .fillMaxHeight()
                        .clip(pillShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onSelect(index) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(
                                if (active) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f),
                                CircleShape
                            )
                    )
                    Text(
                        text = label,
                        modifier = Modifier.padding(start = 8.dp),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExtraFilterSettings(
    showDialog: Boolean,
    settingsViewModel: SettingsViewModel,
    pluginViewModel: PluginViewModel,
    // 【需求①】LinkMount 开关并入本弹窗后需要这三个入参。
    // 全部带默认值，保持既有调用点（若还有）行为不变。
    linkMountSupported: Boolean = false,
    linkMountOn: Boolean = false,
    onToggleLinkMount: (Boolean) -> Unit = {},
    // 【ShimMount】同样的口径：带默认值，保持既有调用点行为不变。
    shimMountSupported: Boolean = false,
    shimMountOn: Boolean = false,
    shimMountReady: Boolean = false,
    onToggleShimMount: (Boolean) -> Unit = {},
    onDismissRequest: () -> Unit
) {
    if (showDialog) {
        ModalBottomSheet(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            onDismissRequest = onDismissRequest
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val context = LocalContext.current
                val snackBarHost = LocalSnackbarHost.current
                val scope = rememberCoroutineScope()
                val ascOption = listOf(R.string.ascending, R.string.descending)
                val sortOption = listOf(
                    R.string.name, R.string.size,
                    R.string.enable, R.string.action, R.string.web_ui
                )

                // 【ShimMount】最上面一项：注入式映射开关。
                // 仅在 adb / shell 工作模式下显示，root 模式保持不出现。
                // 未选择 .so（shimMountReady=false）时开关置灰、卡片本身仍可点，
                // 点击给出「先去设置 → 挂载里选择 .so」的提示。
                if (shimMountSupported) {
                    val shimMountHint = "请先在设置 → 挂载 里选择 .so"
                    // 【互斥】LinkMount 开着时 ShimMount 无法打开：开关置灰，点击给提示。
                    val shimBlockedByLink = linkMountOn && !shimMountOn
                    SettingsItem(
                        iconVector = Icons.Filled.Memory,
                        label = "ShimMount",
                        description = when {
                            shimBlockedByLink -> "请先关闭 LinkMount，再打开 ShimMount"
                            shimMountReady || shimMountOn ->
                                "注入式映射：模块按自身 mount/manifest 自动生成映射，删规则即恢复"
                            else -> "未选择 .so —— 请先到设置 → 挂载 里选择"
                        },
                        checked = shimMountOn,
                        switchEnabled = (shimMountReady || shimMountOn) && !shimBlockedByLink,
                        onSwitchChange = {
                            when {
                                shimBlockedByLink -> scope.launch {
                                    snackBarHost.showSnackbar("请先关闭 LinkMount，再打开 ShimMount")
                                }
                                shimMountReady || shimMountOn -> onToggleShimMount(it)
                                else -> scope.launch { snackBarHost.showSnackbar(shimMountHint) }
                            }
                        },
                        onClick = {
                            when {
                                shimBlockedByLink -> scope.launch {
                                    snackBarHost.showSnackbar("请先关闭 LinkMount，再打开 ShimMount")
                                }
                                !shimMountReady && !shimMountOn -> scope.launch {
                                    snackBarHost.showSnackbar(shimMountHint)
                                }
                            }
                        }
                    )
                }

                // 【1.6.0】恢复 LinkMount 开关（1.5.0 曾整块隐藏入口，本次连同修复一起放出来）。
                // 与 ShimMount 对称：ShimMount 开着时开关置灰，点击给提示（数据层同样会拒绝）。
                if (linkMountSupported) {
                    val linkBlockedByShim = shimMountOn && !linkMountOn
                    SettingsItem(
                        iconVector = Icons.Outlined.Link,
                        label = "LinkMount",
                        description = when {
                            linkBlockedByShim -> "请先关闭 ShimMount，再打开 LinkMount"
                            else -> "符号链接挂载：模块搬到挂载目录，原位留链接，卸载时逐项还原"
                        },
                        checked = linkMountOn,
                        switchEnabled = !linkBlockedByShim,
                        onSwitchChange = {
                            if (linkBlockedByShim) scope.launch {
                                snackBarHost.showSnackbar("请先关闭 ShimMount，再打开 LinkMount")
                            } else onToggleLinkMount(it)
                        },
                        onClick = {
                            if (linkBlockedByShim) scope.launch {
                                snackBarHost.showSnackbar("请先关闭 ShimMount，再打开 LinkMount")
                            }
                        }
                    )
                }

                SettingsItem(
                    label = stringResource(R.string.filter_settings),
                    iconVector = Icons.Outlined.FilterAlt
                ) { enabled, checked ->
                    Column(
                        modifier = Modifier
                            .padding(horizontal = 12.dp)
                            .padding(bottom = 12.dp)
                    ) {
                        SingleChoiceSegmentedButtonRow {
                            ascOption.forEachIndexed { index, labelId ->
                                SegmentedButton(
                                    colors = SegmentedButtonDefaults.colors().copy(
                                        inactiveContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                        inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    icon = {},
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = index,
                                        count = ascOption.size,
                                        baseShape = SegmentedButtonDefaults.baseShape.copy(
                                            bottomStart = CornerSize(6.dp),
                                            bottomEnd = CornerSize(6.dp),
                                            topStart = CornerSize(6.dp),
                                            topEnd = CornerSize(6.dp)
                                        )
                                    ),
                                    onClick = { pluginViewModel.setSelectedAsc(index) },
                                    selected = index == pluginViewModel.getSelectedAsc,
                                    label = {
                                        Text(
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Normal,
                                            text = stringResource(labelId)
                                        )
                                    }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.padding(2.dp))

                        SingleChoiceSegmentedButtonRow {
                            sortOption.forEachIndexed { index, labelId ->
                                SegmentedButton(
                                    colors = SegmentedButtonDefaults.colors().copy(
                                        inactiveContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                        inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    icon = {},
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = index,
                                        count = sortOption.size,
                                        baseShape = SegmentedButtonDefaults.baseShape.copy(
                                            bottomStart = CornerSize(6.dp),
                                            bottomEnd = CornerSize(6.dp),
                                            topStart = CornerSize(6.dp),
                                            topEnd = CornerSize(6.dp)
                                        )
                                    ),
                                    onClick = { pluginViewModel.setSelectedSort(index) },
                                    selected = index == pluginViewModel.getSelectedSort,
                                    label = {
                                        Text(
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Normal,
                                            text = stringResource(labelId)
                                        )
                                    }
                                )
                            }
                        }
                    }

                }

                SettingsItem(
                    iconVector = Icons.Filled.DeveloperMode,
                    label = stringResource(R.string.enable_developer_mode),
                    description = stringResource(R.string.enable_developer_mode_msg),
                    checked = settingsViewModel.isDeveloperModeEnabled,
                    onSwitchChange = {
                        settingsViewModel.setDeveloperOptions(it)
                    }
                )

                SettingsItem(
                    iconVector = Icons.Filled.Extension,
                    label = stringResource(R.string.plugin_compat),
                    description = stringResource(R.string.plugin_compat_desc),
                    checked = pluginViewModel.isPluginCompatEnabled,
                    onSwitchChange = {
                        pluginViewModel.setPluginCompat(it)
                    }
                )
                SettingsItem(
                    iconVector = Icons.Outlined.Download,
                    label = stringResource(R.string.export_running_log),
                    description = stringResource(R.string.export_running_log_desc),
                    onClick = {
                        scope.launch {
                            exportRunningLogs(context, snackBarHost)
                        }
                    }
                )
            }
        }
    }
}

/**
 * 导出运行日志：将 axeron/logs/ 目录下的所有 .log 文件复制到 Download 目录，
 * 方便用户查看、分享或反馈问题时提供日志。
 */
suspend fun exportRunningLogs(context: Context, snackbar: SnackbarHostState) {
    val logSaved = context.getString(R.string.log_saved_to)
    val logFailed = context.getString(R.string.failed_to_save_log)
    val emptyMsg = context.getString(R.string.export_running_log_empty)
    val sourceDir = PathHelper.getPath(AxeronApiConstant.folder.PARENT_LOG)
    val logs = sourceDir.listFiles { f -> f.isFile && f.name.endsWith(".log") }
        ?: emptyArray()
    if (logs.isEmpty()) {
        snackbar.showSnackbar(emptyMsg)
        return
    }
    val format = SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.getDefault())
    val date = format.format(Date())
    val downloadDir =
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    val targetDir = File(downloadDir, "AxManager_logs_$date")
    try {
        if (!targetDir.exists()) targetDir.mkdirs()
        logs.forEach { src ->
            src.copyTo(File(targetDir, src.name), overwrite = true)
        }
        snackbar.showSnackbar(logSaved.format(targetDir.absolutePath))
    } catch (e: Exception) {
        snackbar.showSnackbar(logFailed.format(e.message))
    }
}

val dummyPlugin = PluginInfo()

@Preview
@Composable
fun ItemPreview() {
    PluginItem(
        navigator = null,
        settings = viewModel(),
        viewModel = viewModel(),
        plugin = dummyPlugin,
        updateUrl = "https://example.com/update",
        onUninstall = {},
        onRestore = {},
        onCheckChanged = {},
        onUpdate = {},
        onClick = {},
        expanded = false,
        onExpandToggle = {},
    )
}