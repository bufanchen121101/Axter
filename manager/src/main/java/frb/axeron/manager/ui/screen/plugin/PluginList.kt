package frb.axeron.manager.ui.screen.plugin

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import frb.axeron.api.AxeronPluginService
import frb.axeron.manager.AxeronApplication.Companion.axeronApp
import frb.axeron.manager.R
import frb.axeron.manager.ai.RestoreScriptPreviewActivity
import frb.axeron.manager.ai.UninstallRollback
import frb.axeron.manager.features.WorkModePark
import frb.axeron.manager.features.linkmount.LinkMount
import frb.axeron.manager.features.shimmount.ShimMount
import frb.axeron.manager.ui.component.ConfirmResult
import frb.axeron.manager.ui.component.rememberConfirmDialog
import frb.axeron.manager.ui.component.rememberLoadingDialog
import frb.axeron.manager.ui.util.DownloadListener
import frb.axeron.manager.ui.util.download
import frb.axeron.manager.ui.viewmodel.PluginViewModel
import frb.axeron.manager.ui.viewmodel.SettingsViewModel
import frb.axeron.server.PluginInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginList(
    navigator: DestinationsNavigator,
    settings: SettingsViewModel,
    viewModel: PluginViewModel,
    modifier: Modifier,
    onInstallModule: (Uri) -> Unit,
    onClickModule: (plugin: PluginInfo) -> Unit,
    context: Context,
    snackBarHost: SnackbarHostState,
    listState: LazyListState
) {
    val failedEnable = stringResource(R.string.failed_enable_plugin)
    val failedDisable = stringResource(R.string.failed_disable_plugin)

    val loadingDialog = rememberLoadingDialog()
    val confirmDialog = rememberConfirmDialog()

    var expandedPluginId by rememberSaveable { mutableStateOf<String?>(null) }

    val updateText = stringResource(R.string.update)
    val changelogText = stringResource(R.string.changelog)
    val downloadingText = stringResource(R.string.downloading_plugin)
    val startDownloadingText = stringResource(R.string.start_downloading_plugin)
    val fetchChangeLogFailed = stringResource(R.string.fetch_changelog_failed)

    suspend fun onModuleUpdate(
        plugin: PluginInfo,
        changelogUrl: String,
        downloadUrl: String,
        fileName: String,
    ) {
        val changelogResult = loadingDialog.withLoading {
            withContext(Dispatchers.IO) {
                runCatching {
                    axeronApp.okhttpClient.newCall(
                        Request.Builder().url(changelogUrl).build()
                    ).execute().body!!.string()
                }
            }
        }

        val showToast: suspend (String) -> Unit = { msg ->
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    context,
                    msg,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        val changelog = changelogResult.getOrElse {
            showToast(fetchChangeLogFailed.format(it.message))
            return
        }.ifBlank {
            showToast(fetchChangeLogFailed.format(plugin.prop.name))
            return
        }

        // changelog is not empty, show it and wait for confirm
        val confirmResult = confirmDialog.awaitConfirm(
            title = changelogText,
            content = changelog,
            markdown = true,
            confirm = updateText,
            dragHandle = true,
        )

        if (confirmResult != ConfirmResult.Confirmed) {
            return
        }

        showToast(startDownloadingText.format(plugin.prop.name))

        val downloading = downloadingText.format(plugin.prop.name)
        withContext(Dispatchers.IO) {
            download(
                context,
                downloadUrl,
                fileName,
                downloading,
                onDownloaded = onInstallModule,
                onDownloading = {
                    launch(Dispatchers.Main) {
                        Toast.makeText(context, downloading, Toast.LENGTH_SHORT).show()
                    }
                }
            )
        }
    }

    val askUninstallPlugin = stringResource(R.string.ask_uninstall_plugin)
    val uninstall = stringResource(R.string.uninstall)
    val rollbackUninstall = stringResource(R.string.rollback_uninstall)
    val cancel = stringResource(R.string.cancel)
    val moduleUninstallConfirm = stringResource(R.string.uninstall_plugin_confirmation)
    val successUninstall = stringResource(R.string.plugin_uninstalled)
    val failedUninstall = stringResource(R.string.failed_to_uninstall_plugin)
    val restartService = stringResource(R.string.restart_service)
    val rollbackNoLog = stringResource(R.string.uninstall_rollback_no_log)
    val rollbackNoAi = stringResource(R.string.uninstall_rollback_no_ai)

    suspend fun doUninstall(plugin: PluginInfo): Boolean {
        // 按实际链接目标路由，不让两套挂载引擎交叉处理同一个模块。
        // ShimMount 是纯 VFS：卸载前只撤规则；LinkMount 的 PACKED / unpack 状态机不参与。
        val shimOwned = ShimMount.isSupported() && ShimMount.owns(plugin.dirId)
        if (!shimOwned) {
            val pre = LinkMount.beforeUninstall(context, plugin)
            if (!pre.ok) {
                Toast.makeText(
                    context,
                    pre.message ?: failedUninstall.format(plugin.prop.name),
                    Toast.LENGTH_LONG
                ).show()
                return false
            }
        }
        // ShimMount：只要引擎可用就补这一步 —— 删掉该模块的映射规则并重建合并表
        //（无账本，删规则即恢复）。
        // 【修复】不再要求「开关处于开启状态」：开关中途被关掉、换版本后开关记录丢失时，
        // 规则仍可能留在引擎里；旧写法直接跳过 → 卸载后映射继续生效（就是「卸载没有用」）。
        // 到底要不要清理由 ShimMount.beforeUninstall 按引擎实况判断，代价只有一条 shell 查询。
        if (ShimMount.isSupported()) {
            val preShim = ShimMount.beforeUninstall(context, plugin)
            if (!preShim.ok) {
                Toast.makeText(
                    context,
                    preShim.message ?: failedUninstall.format(plugin.prop.name),
                    Toast.LENGTH_LONG
                ).show()
                return false
            }
        }
        val success = loadingDialog.withLoading {
            withContext(Dispatchers.IO) {
                // 【卸载语义恢复】只写 remove 标记，不在这里自动跑 Igniter。
                // 真正删目录 / 执行 uninstall.sh / purge 规则，仍然由用户点卡片上的
                // 「重载 → 卸载」触发（Igniter 会先 del 规则、跑 uninstall.sh、再 purge）。
                // 上一版在标记之后立刻 ignite，卡片来不及显示「重载 → 卸载」就消失了，
                // 看起来像「点卸载直接删掉」，用户也无从确认到底执行了没有。
                AxeronPluginService.uninstallPlugin(plugin.dirId, plugin.backup)
            }
        }
        if (success) {
            Toast.makeText(
                context,
                successUninstall.format(plugin.prop.name),
                Toast.LENGTH_SHORT
            ).show()
            viewModel.fetchModuleList()
        }
        return success
    }

    /**
     * v1.1.0 卸载回滚：uninstallPlugin 仅写 remove 标记（先卸载），
     * 随后引导用户执行 AI 生成的恢复脚本（撤销模块历史系统操作）。
     */
    suspend fun doUninstallWithRollback(plugin: PluginInfo) {
        // 1. 读取拦截器落盘的指令日志；无日志则提示并退回到普通卸载
        val logContent = UninstallRollback.readLog(context, plugin.prop, plugin.dirId)
        if (logContent.isNullOrBlank()) {
            Toast.makeText(context, rollbackNoLog, Toast.LENGTH_SHORT).show()
            doUninstall(plugin)
            return
        }
        // 2. 未配置云端 AI 时降级提示（无法生成恢复脚本）
        if (!frb.axeron.manager.ai.AIChatService.isCloudConfigured()) {
            val degrade = confirmDialog.awaitConfirm(
                askUninstallPlugin,
                content = rollbackNoAi,
                confirm = uninstall,
                dismiss = cancel
            )
            if (degrade == ConfirmResult.Confirmed) {
                doUninstall(plugin)
            }
            return
        }
        // 3. 始终基于最新拦截日志重新生成恢复脚本（去除缓存，选 A）
        loadingDialog.showLoading()
        val script = withContext(Dispatchers.IO) {
            UninstallRollback.generateRestoreScript(context, plugin.prop, logContent)
        }
        loadingDialog.hide()
        if (script.isNullOrBlank()) {
            Toast.makeText(context, rollbackNoAi, Toast.LENGTH_SHORT).show()
            doUninstall(plugin)
            return
        }
        // 4. 高危指令过滤（HIGH 风险行剔除，绝不执行）
        val validated = UninstallRollback.filterDangerous(script)
        // 5. 先卸载（写 remove 标记），再跳转预览执行界面让用户执行恢复脚本
        val uninstalled = doUninstall(plugin)
        if (!uninstalled) {
            Toast.makeText(context, failedUninstall.format(plugin.prop.name), Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(context, RestoreScriptPreviewActivity::class.java)
            .putExtra(RestoreScriptPreviewActivity.EXTRA_SCRIPT, validated.script)
            .putExtra(RestoreScriptPreviewActivity.EXTRA_DIR_ID, plugin.dirId)
            .putExtra(RestoreScriptPreviewActivity.EXTRA_NAME, plugin.prop.name)
            .putStringArrayListExtra(
                RestoreScriptPreviewActivity.EXTRA_BLOCKED,
                ArrayList(validated.blockedLines)
            )
            // 原始完整脚本 + 危险行：供「不拦截」入口按需放回执行
            .putExtra(RestoreScriptPreviewActivity.EXTRA_FULL_SCRIPT, script)
            .putStringArrayListExtra(
                RestoreScriptPreviewActivity.EXTRA_DANGEROUS,
                ArrayList(validated.dangerousLines)
            )
            // 拦截到的原始指令清单（供恢复界面展示，验证拦截是否正确）
            .putExtra(
                RestoreScriptPreviewActivity.EXTRA_CAPTURED,
                UninstallRollback.buildCapturedCommandList(logContent)
            )
        context.startActivity(intent)
    }

    suspend fun onModuleUninstall(plugin: PluginInfo) {
        val confirmResult = confirmDialog.awaitConfirm(
            askUninstallPlugin,
            content = moduleUninstallConfirm.format(plugin.prop.name),
            confirm = uninstall,
            dismiss = cancel,
            neutral = rollbackUninstall
        )
        when (confirmResult) {
            ConfirmResult.Confirmed -> {
                doUninstall(plugin)
            }
            ConfirmResult.Neutral -> {
                doUninstallWithRollback(plugin)
            }
            else -> { /* Dismissed：取消 */ }
        }
    }

    val askRestorePlugin = stringResource(R.string.ask_restore_plugin)
    val restore = stringResource(R.string.restore)
    val moduleRestoreConfirm = stringResource(R.string.restore_plugin_confirmation)
    val pluginRestored = stringResource(R.string.plugin_restored)
    val failedRestore = stringResource(R.string.failed_to_restore_plugin)

    suspend fun onModuleRestore(plugin: PluginInfo) {

        val confirmResult = confirmDialog.awaitConfirm(
            askRestorePlugin,
            content = moduleRestoreConfirm.format(plugin.prop.name),
            confirm = restore,
            dismiss = cancel
        )
        if (confirmResult != ConfirmResult.Confirmed) {
            return
        }

        // 挂载开启时：恢复 = 按挂载方式重新安装（搬目录 + 留链接/生成映射），
        // 关闭时行为与原来完全一致（只清 remove 标记）。
        // ShimMount 与 LinkMount 互斥，两者都开启的情况不会出现；这里只做分流。
        val outcome = loadingDialog.withLoading {
            when {
                ShimMount.isSupported() && ShimMount.isEnabled(context) -> {
                    // ShimMount 与 LinkMount 的 Outcome 是两个类型，这里统一成 LinkMount.Outcome，
                    // 后面只用到 ok / message 两个字段。
                    val o = ShimMount.restore(context, plugin)
                    LinkMount.Outcome(o.ok, o.message)
                }
                LinkMount.isSupported() && LinkMount.isEnabled(context) -> {
                    LinkMount.restore(context, plugin)
                }
                else -> {
                    // 【v6.1】其它身份（root / root-shell / 无挂载层）：恢复 = 重新安装
                    // （清 remove 标记 → 重新启用 → ignite）。
                    val ok = WorkModePark.reinstallAfterPark(context, plugin)
                    LinkMount.Outcome(ok, null)
                }
            }
        }
        if (outcome.ok) {
            viewModel.fetchModuleList()
            Toast.makeText(context, outcome.message ?: pluginRestored, Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, outcome.message ?: failedRestore, Toast.LENGTH_SHORT).show()
        }
    }
    PullToRefreshBox(
        modifier = modifier,
        isRefreshing = viewModel.isRefreshing,
        onRefresh = {
            viewModel.fetchModuleList()
        }
    ) {

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(TopAppBarDefaults.pinnedScrollBehavior(rememberTopAppBarState()).nestedScrollConnection),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = remember {
                PaddingValues(
                    start = 16.dp,
                    top = 16.dp,
                    end = 16.dp,
                    bottom = 120.dp
                )
            },
        ) {
            when {
                viewModel.pluginList.isEmpty() -> {
                    item {
                        Box(
                            modifier = Modifier.fillParentMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                stringResource(R.string.no_plugin_installed),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                else -> {
                    // 【v1.5.5】运行历史入口已按用户要求移回「设置」界面，
                    // 这里不再放卡片，保持模块页只有模块列表。
                    items(viewModel.pluginList) { plugin ->
                        val scope = rememberCoroutineScope()
                        val updatedModule by produceState(
                            key1 = plugin.prop.id,
                            initialValue = Triple("", "", "")
                        ) {
                            value = withContext(Dispatchers.IO) {
                                viewModel.checkUpdate(plugin)
                            }
                        }

                        PluginItem(
                            navigator = navigator,
                            settings = settings,
                            viewModel = viewModel,
                            plugin = plugin,
                            updateUrl = updatedModule.first,
                            onUninstall = {
                                scope.launch { onModuleUninstall(plugin) }
                            },
                            onRestore = {
                                scope.launch { onModuleRestore(plugin) }
                            },
                            onCheckChanged = { targetEnabled ->
                                scope.launch {
                                    // 【1.4.1】启用方向：不再进入「启用 xxx」整页界面，也不做任何拦截分析。
                                    // 开关本身只做 togglePlugin + ignite（与原版一样快），
                                    // 抓取改为启用成功后**后台静默执行一次脚本**（真实环境、无沙箱、
                                    // sh -x 采指令），结果落盘内部目录 filesDir/rollback/{dirId}/，
                                    // 与「点击运行」真实运行段的采集完全同源，界面全程无任何提示框。
                                    // 禁用方向：保持原逻辑，直接 togglePlugin。
                                    if (targetEnabled) {
                                        val ok = loadingDialog.withLoading {
                                            PluginSilentEnable.enable(context, plugin).isSuccess
                                        }
                                        if (ok) {
                                            viewModel.fetchModuleList()
                                        } else {
                                            snackBarHost.showSnackbar(
                                                failedEnable.format(plugin.prop.name)
                                            )
                                        }
                                        return@launch
                                    }

                                    val success = loadingDialog.withLoading {
                                        withContext(Dispatchers.IO) {
                                            AxeronPluginService.togglePlugin(
                                                plugin.dirId,
                                                false,
                                                plugin.backup
                                            )
                                        }
                                    }

                                    if (success) {
                                        viewModel.fetchModuleList()
                                    } else {
                                        snackBarHost.showSnackbar(
                                            failedDisable.format(plugin.prop.name)
                                        )
                                    }
                                }
                            },
                            onUpdate = {
                                scope.launch {
                                    onModuleUpdate(
                                        plugin,
                                        updatedModule.third,
                                        updatedModule.first,
                                        "${plugin.prop.name}-${updatedModule.second}.zip"
                                    )
                                    viewModel.fetchModuleList()
                                }
                            },
                            onClick = {
                                onClickModule(plugin)
                            },
                            expanded = expandedPluginId == plugin.prop.id,
                            onExpandToggle = {
                                expandedPluginId =
                                    if (expandedPluginId == plugin.prop.id) null else plugin.prop.id
                            }
                        )

                        Spacer(Modifier.height(1.dp))
                    }
                }
            }
        }

        DownloadListener(context, onInstallModule)
    }
}

