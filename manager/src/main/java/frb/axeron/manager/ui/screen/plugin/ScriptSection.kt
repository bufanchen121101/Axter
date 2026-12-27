package frb.axeron.manager.ui.screen.plugin

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import frb.axeron.manager.features.script.ScriptMeta
import frb.axeron.manager.features.script.ScriptModule
import frb.axeron.manager.features.script.ScriptParam
import frb.axeron.manager.features.script.ScriptParams
import frb.axeron.manager.features.script.ScriptPermission
import frb.axeron.manager.features.script.ScriptRunner
import frb.axeron.manager.features.script.ScriptStore
import frb.axeron.manager.ui.component.AxMenuCheckBox
import frb.axeron.manager.ui.theme.LocalBaseColorScheme
import frb.axeron.manager.util.PrivilegeRouter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 脚本模块分区：一个 `.sh` 就是一个模块。
 *
 * 卡片与运行输出全部按 shell 模块那套走：
 *  - 卡片 = `ElevatedCard` + `shapes.medium`，点一下展开；
 *  - 动作 = 底部左侧「⋮」菜单（安装后运行 / 卸载）+ 右侧「运行」按钮；
 *  - 输出 = 点「运行」进入全屏运行页（`ScriptRunScreen`），等宽 ANSI + 自动滚底。
 *
 * @param refreshKey 外部导入 / 保存脚本后自增，用来触发列表重扫
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScriptSection(
    modifier: Modifier = Modifier,
    refreshKey: Int = 0,
    listState: LazyListState = rememberLazyListState(),
    autoRunOnceId: String? = null,
    onAutoRunOnceDone: () -> Unit = {},
    /** 打开全屏运行页（由 Plugin.kt 用导航实现；本组件不直接依赖 navigator）。 */
    onOpenRunScreen: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var modules by remember { mutableStateOf<List<ScriptModule>>(emptyList()) }
    var expandedId by remember { mutableStateOf<String?>(null) }

    // 下拉刷新状态：与 shell 模块列表（PluginList 的 PullToRefreshBox）同一套口径
    var listRefreshing by remember { mutableStateOf(false) }

    // 【需求 5】点「运行」不再把输出塞进卡片，而是跳到全屏运行页。
    // 这里只保留一个标记，用于「安装后运行」在后台跑时提示「运行中」。
    var backgroundRunningId by remember { mutableStateOf<String?>(null) }

    // 参数表单（脚本里有 #param: 时先弹）
    var paramTarget by remember { mutableStateOf<ScriptModule?>(null) }
    var paramList by remember { mutableStateOf<List<ScriptParam>>(emptyList()) }

    fun reload() {
        modules = ScriptStore.list(context)
    }

    LaunchedEffect(refreshKey) { reload() }

    /** 打开全屏运行页：参数先暂存，运行页自己取。 */
    fun openRunScreen(module: ScriptModule, params: Map<String, String>) {
        ScriptRunRequest.put(module.id, params)
        onOpenRunScreen(module.id)
    }

    /** 后台运行一次（仅用于「安装后运行」，不跳页、不改卡片内容）。 */
    fun startBackgroundRun(module: ScriptModule, params: Map<String, String>) {
        backgroundRunningId = module.id
        scope.launch {
            ScriptRunner.run(context, module, params)
            backgroundRunningId = null
            reload()
        }
    }

    // 导入时勾了「安装后运行」→ 导入完成后立刻跑一次（后台执行，结果写运行日志）
    LaunchedEffect(autoRunOnceId, modules) {
        val targetId = autoRunOnceId ?: return@LaunchedEffect
        val target = modules.firstOrNull { it.id == targetId } ?: return@LaunchedEffect
        expandedId = target.id
        onAutoRunOnceDone()
        val params = ScriptParams.parse(ScriptStore.readContent(target))
        if (params.isEmpty()) {
            startBackgroundRun(target, emptyMap())
        } else {
            paramTarget = target
            paramList = params
        }
    }

    if (modules.isEmpty()) {
        EmptyScriptHint(modifier = modifier)
        return
    }

    PullToRefreshBox(
        modifier = modifier.fillMaxWidth(),
        isRefreshing = listRefreshing,
        onRefresh = {
            if (!listRefreshing) {
                listRefreshing = true
                scope.launch {
                    // 和 shell 模块列表一致：真的重扫一次模块目录；
                    // 加一点最小间隔，避免刷新指示器闪一下就没（本地扫描通常 < 50ms）。
                    try {
                        delay(220)
                        reload()
                    } finally {
                        listRefreshing = false
                    }
                }
            }
        },
    ) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        state = listState,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 12.dp, end = 12.dp, top = 8.dp, bottom = 96.dp
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(modules, key = { it.id }) { module ->
            ScriptCard(
                module = module,
                running = backgroundRunningId == module.id,
                expanded = expandedId == module.id,
                onExpandToggle = {
                    expandedId = if (expandedId == module.id) null else module.id
                },
                onRun = {
                    if (backgroundRunningId == module.id) return@ScriptCard
                    val params = ScriptParams.parse(ScriptStore.readContent(module))
                    if (params.isEmpty()) {
                        openRunScreen(module, emptyMap())
                    } else {
                        paramTarget = module
                        paramList = params
                    }
                },
                onDelete = {
                    ScriptStore.delete(context, module)
                    reload()
                },
                onPermissionChange = { permission ->
                    ScriptStore.setPermission(context, module, permission)
                    reload()
                },
                onAutoRunChange = { enabled ->
                    ScriptStore.setAutoRun(context, module, enabled)
                    reload()
                },
            )
        }
    }
    }

    // 参数表单
    paramTarget?.let { target ->
        ScriptParamsDialog(
            title = target.name,
            params = paramList,
            onDismiss = { paramTarget = null },
            onConfirm = { values ->
                paramTarget = null
                // 参数确认后同样进入全屏运行页（参数由 ScriptRunRequest 暂存）。
                openRunScreen(target, values)
            }
        )
    }

}

/** 空状态：一个上下压扁的圆形（胶囊），中间写「暂无模块」。 */
@Composable
private fun EmptyScriptHint(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(width = 132.dp, height = 68.dp)
                    .background(
                        MaterialTheme.colorScheme.surfaceContainerHighest,
                        RoundedCornerShape(percent = 50)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "暂无模块",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** 单个脚本模块卡片：与 shell 模块卡片同一套骨架（ElevatedCard + 展开动作行）。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ScriptCard(
    module: ScriptModule,
    running: Boolean,
    expanded: Boolean,
    onExpandToggle: () -> Unit,
    onRun: () -> Unit,
    onDelete: () -> Unit,
    onPermissionChange: (ScriptPermission) -> Unit,
    onAutoRunChange: (Boolean) -> Unit,
) {
    var confirmDelete by remember { mutableStateOf(false) }
    // 卡片左下角「⋮」菜单（里面的「激活时运行」用方框勾选样式）
    var menuOpen by remember { mutableStateOf(false) }
    // 模块卡片保持自定义背景之前的原色，不使用玻璃色板。
    val baseColorScheme = LocalBaseColorScheme.current ?: MaterialTheme.colorScheme

    ElevatedCard(
        colors = CardDefaults.elevatedCardColors(
            containerColor = baseColorScheme.surfaceContainerLow,
            contentColor = baseColorScheme.onSurface,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(onClick = onExpandToggle)
    ) {
        Column(modifier = Modifier.padding(22.dp, 18.dp, 22.dp, 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.Terminal,
                    contentDescription = null,
                    modifier = Modifier.size(38.dp).padding(end = 8.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = module.name,
                    modifier = Modifier.weight(1f),
                    fontSize = MaterialTheme.typography.titleMedium.fontSize,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (running) {
                    Text(
                        text = "运行中",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // 与 shell 模块卡片相同的两行信息：版本 / 作者
            Text(
                text = "版本: ${module.version ?: "未知"}",
                fontSize = MaterialTheme.typography.bodySmall.fontSize,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "作者: ${module.author ?: "未知"}",
                fontSize = MaterialTheme.typography.bodySmall.fontSize,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn() + expandVertically(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column {
                    module.brand?.let {
                        Text(
                            text = "适用品牌: $it",
                            fontSize = MaterialTheme.typography.bodySmall.fontSize,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    module.description?.let {
                        Text(
                            text = it,
                            fontSize = MaterialTheme.typography.bodySmall.fontSize,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PermissionChip(
                            label = permissionLabel(module.permission),
                            selected = true,
                            onClick = { onPermissionChange(nextPermission(module.permission)) }
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = module.id,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // （需求 5）输出不再内嵌在卡片里：点「运行」后进入全屏运行页。

            Spacer(modifier = Modifier.height(6.dp))

            // 底部动作行：左下角「⋮」菜单（安装后运行 / 卸载），右侧运行按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = "更多",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(text = "激活时运行") },
                            leadingIcon = {
                                AxMenuCheckBox(
                                    checked = module.autoRun,
                                    boxSize = 20.dp,
                                    cornerRadius = 4.dp
                                )
                            },
                            onClick = {
                                onAutoRunChange(!module.autoRun)
                                menuOpen = false
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "卸载",
                                    color = MaterialTheme.colorScheme.error
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Delete,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                            },
                            onClick = {
                                menuOpen = false
                                confirmDelete = true
                            }
                        )
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                FilledTonalButton(
                    onClick = onRun,
                    enabled = !running
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = if (running) "运行中…" else "运行")
                }
            }
        }
    }


    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("卸载") },
            text = { Text("确定卸载「${module.name}」？脚本文件会被一并删除。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete()
                }) { Text("卸载", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            }
        )
    }
}

/** 身份胶囊：点击在 root → shell → app 之间循环切换。 */
@Composable
private fun PermissionChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        modifier = Modifier
            .background(
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                else Color.Transparent,
                RoundedCornerShape(50)
            )
            .border(
                1.dp,
                MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
                RoundedCornerShape(50)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.primary
    )
}

private fun permissionLabel(permission: ScriptPermission): String = when (permission) {
    ScriptPermission.ROOT -> "root"
    ScriptPermission.SHELL -> "shell"
    ScriptPermission.APP -> "app"
}

private fun nextPermission(current: ScriptPermission): ScriptPermission = when (current) {
    ScriptPermission.ROOT -> ScriptPermission.SHELL
    ScriptPermission.SHELL -> ScriptPermission.APP
    ScriptPermission.APP -> ScriptPermission.ROOT
}

/** 运行前参数表单（脚本里 `#param:` 声明的项）。 */
@Composable
fun ScriptParamsDialog(
    title: String,
    params: List<ScriptParam>,
    onDismiss: () -> Unit,
    onConfirm: (Map<String, String>) -> Unit,
) {
    val values = remember(params) {
        params.associate { it.key to it.default }.toMutableMap()
    }
    val states = remember(params) {
        params.associate { it.key to mutableStateOf(it.default) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                params.forEach { param ->
                    val state = states[param.key] ?: return@forEach
                    OutlinedTextField(
                        value = state.value,
                        onValueChange = {
                            state.value = it
                            values[param.key] = it
                        },
                        label = { Text(param.label) },
                        minLines = 1,
                        maxLines = 3,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(values.toMap()) }) { Text("确定") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

/**
 * 【写指令】弹窗：填一段 shell 指令 + 选运行身份，保存后就是一个脚本模块。
 *
 * 身份只列**当前设备真正可用**的。
 */
@Composable
fun ScriptCommandDialog(
    onDismiss: () -> Unit,
    onSave: (name: String, content: String, permission: ScriptPermission, autoRun: Boolean) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }
    var permission by remember { mutableStateOf(installPermissions().first()) }
    var autoRun by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("写指令") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("指令") },
                    minLines = 5,
                    textStyle = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp)
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "运行权限",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    installPermissions().forEach { perm ->
                        PermissionChip(
                            label = permissionLabel(perm),
                            selected = permission == perm,
                            onClick = { permission = perm }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "激活时运行",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.weight(1f))
                    Switch(checked = autoRun, onCheckedChange = { autoRun = it })
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = content.isNotBlank(),
                onClick = {
                    val finalName = name.ifBlank {
                        "指令_" + System.currentTimeMillis().toString().takeLast(6)
                    }
                    onSave(finalName, content, permission, autoRun)
                }
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/** 导入前选择运行身份。 */
@Composable
fun ScriptPermissionDialog(
    onDismiss: () -> Unit,
    onConfirm: (ScriptPermission, Boolean) -> Unit,
) {
    var permission by remember { mutableStateOf(installPermissions().first()) }
    var autoRun by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("运行权限") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    installPermissions().forEach { perm ->
                        PermissionChip(
                            label = permissionLabel(perm),
                            selected = permission == perm,
                            onClick = { permission = perm }
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "安装后运行",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.weight(1f))
                    Switch(checked = autoRun, onCheckedChange = { autoRun = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(permission, autoRun) }) { Text("下一步") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/**
 * 安装（导入 / 写指令）弹窗里可选的身份：不再提供 app。
 *
 * 设备既没有 root 也没有 shell 时仍回退 app，避免一个身份都选不了。
 */
private fun installPermissions(): List<ScriptPermission> =
    availablePermissions()
        .filter { it != ScriptPermission.APP }
        .ifEmpty { listOf(ScriptPermission.APP) }

/** 当前设备真正可用的身份列表。 */
private fun availablePermissions(): List<ScriptPermission> = buildList {
    if (PrivilegeRouter.isRootGranted()) add(ScriptPermission.ROOT)
    if (PrivilegeRouter.isShizukuGranted() || PrivilegeRouter.isServerAlive()) {
        add(ScriptPermission.SHELL)
    }
    add(ScriptPermission.APP)
}

/** 供外部（Plugin.kt）在导入成功后提示用。 */
fun scriptMetaHint(content: String): String {
    val meta = ScriptMeta.parse(content)
    return "作者: ${meta[ScriptMeta.KEY_AUTHOR] ?: "未知"}  版本: ${meta[ScriptMeta.KEY_VERSION] ?: "未知"}"
}
