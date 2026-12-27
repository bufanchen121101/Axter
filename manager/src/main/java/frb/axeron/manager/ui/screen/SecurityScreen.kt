package frb.axeron.manager.ui.screen

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import frb.axeron.manager.features.security.Security
import frb.axeron.manager.features.security.SecurityEngine
import frb.axeron.manager.features.security.SecurityPolicy
import frb.axeron.manager.ui.component.BottomInsetSnackbarHost
import frb.axeron.manager.ui.component.ConfirmResult
import frb.axeron.manager.ui.component.ElevatedCard
import frb.axeron.manager.ui.component.LocalBottomBarInset
import frb.axeron.manager.ui.component.SearchAppBar
import frb.axeron.manager.ui.component.SettingsItem
import frb.axeron.manager.ui.component.rememberConfirmDialog
import frb.axeron.manager.ui.util.LocalSnackbarHost
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 设置 → 工具与记录 → 全局安全设置
 *
 * 独立安全层（命令层 PATH 过滤）的独立设置页，结构与设置编辑器一致：
 * 搜索栏 + 胶囊标签页 + HorizontalPager + 下拉刷新 + 底部弹层编辑。
 * 标签页按功能自适应：总览（开关）/ 应用 / 路径 / 设置键 / 日志。
 *
 * 【1.6.0】按修复文档删除「标准 / 严格」模式与「指令（pm）」页。
 * 【v5.7】「路径」页文件层（libsec.so）已实现：可增删；「设置键」页显示系统当前值。
 */
private enum class SecTab(val label: String) {
    OVERVIEW("总览"),
    APPS("应用"),
    PATHS("路径"),
    KEYS("设置键"),
    LOGS("日志"),
}

private fun formatLogLine(line: String): String {
    val parts = line.split('\t')
    if (parts.size < 3) return line
    val time = parts[0].toLongOrNull()?.let {
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(it * 1000L))
    } ?: parts[0]
    return "$time [${parts[1]}] ${parts[2]}"
}

/** 【v5.7】解析引擎 `setting-values` 输出：ns<TAB>key<TAB>%XX值 → Map<"ns:key", 值>。 */
private fun parseSettingValues(out: String): Map<String, String> {
    val map = LinkedHashMap<String, String>()
    out.lineSequence().forEach { line ->
        if (line.isBlank()) return@forEach
        val p = line.split('\t')
        if (p.size < 2) return@forEach
        val k = p[0].trim() + ":" + p[1].trim()
        map[k] = if (p.size >= 3) secUnescape(p[2]) else ""
    }
    return map
}

/** 【v5.7】`%XX` 反转义（与引擎 `_sec_esc` 同规则；未转义字符原样保留）。 */
private fun secUnescape(s: String): String {
    if ('%' !in s) return s
    val out = java.io.ByteArrayOutputStream(s.length)
    var i = 0
    while (i < s.length) {
        if (s[i] == '%' && i + 2 < s.length) {
            val h = s.substring(i + 1, i + 3).toIntOrNull(16)
            if (h != null) {
                out.write(h)
                i += 3
                continue
            }
        }
        val cp = s.codePointAt(i)
        val b = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8)
        out.write(b, 0, b.size)
        i += Character.charCount(cp)
    }
    return out.toString("UTF-8")
}

@OptIn(ExperimentalMaterial3Api::class)
@Destination<RootGraph>
@Composable
fun SecurityScreen(navigator: DestinationsNavigator) {
    val context = LocalContext.current
    val snackBarHost = LocalSnackbarHost.current
    val scope = rememberCoroutineScope()

    val tabs = remember { SecTab.entries.toList() }
    var query by remember { mutableStateOf("") }
    var selectedTab by remember { mutableStateOf(SecTab.OVERVIEW) }
    val pagerState = rememberPagerState(pageCount = { tabs.size })

    var enabled by remember { mutableStateOf(Security.isEnabled(context)) }
    var policy by remember { mutableStateOf(SecurityPolicy()) }
    var logLines by remember { mutableStateOf<List<String>>(emptyList()) }
    // 【v5.7 · 设置键显示当前值】setting-values 的输出：ns:key -> 真实系统值。
    var settingValues by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var keyValuesLoaded by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }

    /** 新增条目的弹层（null = 关闭）。 */
    var sheetTab by remember { mutableStateOf<SecTab?>(null) }

    /** 已装应用（受保护应用从已装包选）。 */
    val installedApps = remember {
        runCatching {
            val pm = context.applicationContext.packageManager
            pm.getInstalledApplications(0).map { ai ->
                val label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(ai.packageName)
                ai.packageName to label.trim()
            }.sortedBy { it.second.lowercase() }
        }.getOrDefault(emptyList())
    }

    val confirmDialog = rememberConfirmDialog()

    fun say(msg: String) {
        scope.launch { snackBarHost.showSnackbar(msg) }
    }

    fun refresh() {
        scope.launch {
            loading = true
            val dep = SecurityEngine.ensureDeployed(context)
            if (dep.isFailure) {
                loading = false
                say(dep.exceptionOrNull()?.message ?: "引擎部署失败")
                return@launch
            }
            policy = SecurityPolicy.parse(SecurityEngine.run("policy-show").getOrNull() ?: "")
            logLines = (SecurityEngine.run("log", "200").getOrNull() ?: "")
                .lineSequence().filter { it.isNotBlank() }.toList()
            // 【v5.7 · 设置键显示当前值】真实系统值（引擎直读 /system/bin/settings，不走安全层包装器）
            settingValues = parseSettingValues(SecurityEngine.run("setting-values").getOrNull() ?: "")
            keyValuesLoaded = true
            enabled = Security.isEnabled(context)
            // 【v5.7 · 禁写路径文件层】开关开着时顺带补部署/更新安全库（App 升级后库内容会变）
            if (enabled) SecurityEngine.ensureLibDeployed(context)
            loading = false
        }
    }

    fun save(next: SecurityPolicy) {
        scope.launch {
            val r = SecurityEngine.runStdin(next.serialize().toByteArray(), "policy-write")
            if (r.isSuccess) {
                policy = next
                say("已保存")
            } else {
                say("保存失败：" + (r.exceptionOrNull()?.message ?: "未知错误"))
            }
        }
    }

    fun toggle(target: Boolean) {
        scope.launch {
            val outcome = if (target) Security.enable(context) else Security.disable(context)
            enabled = Security.isEnabled(context)
            outcome.message?.let { say(it) }
            refresh()
        }
    }

    fun add(tab: SecTab, value: String) {
        var v = value.trim()
        if (v.isEmpty()) return
        if (tab == SecTab.PATHS) {
            // 【v5.7 · 禁写路径文件层】与引擎同口径：绝对路径、去尾斜杠、不允许 ..
            if (!v.startsWith("/")) {
                say("路径必须以 / 开头")
                return
            }
            if (v.contains("..")) {
                say("路径里不能含有 ..")
                return
            }
            while (v.length > 1 && v.endsWith("/")) v = v.dropLast(1)
        }
        val next = when (tab) {
            SecTab.APPS -> policy.copy(apps = (policy.apps + v).distinct())
            SecTab.PATHS -> policy.copy(paths = (policy.paths + v).distinct())
            SecTab.KEYS -> policy.copy(settings = (policy.settings + v).distinct())
            else -> policy
        }
        sheetTab = null
        save(next)
    }

    fun remove(tab: SecTab, value: String) {
        scope.launch {
            val r = confirmDialog.awaitConfirm(
                title = "删除确认",
                content = "从策略里删除 $value？",
                confirm = "删除",
                dismiss = "取消",
            )
            if (r != ConfirmResult.Confirmed) return@launch
            val next = when (tab) {
                SecTab.APPS -> policy.copy(apps = policy.apps - value)
                SecTab.PATHS -> policy.copy(paths = policy.paths - value)
                SecTab.KEYS -> policy.copy(settings = policy.settings - value)
                else -> policy
            }
            save(next)
        }
    }

    LaunchedEffect(Unit) { refresh() }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.distinctUntilChanged().collect { page ->
            selectedTab = tabs[page]
        }
    }

    Scaffold(
        topBar = {
            SearchAppBar(
                title = {
                    Text(
                        text = "全局安全设置",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                searchLabel = "搜索安全设置",
                searchText = query,
                onSearchTextChange = { query = it },
                onClearClick = { query = "" },
                onBackClick = { navigator.popBackStack() },
                action = {
                    IconButton(onClick = { refresh() }) {
                        Icon(Icons.Outlined.Refresh, null)
                    }
                },
            )
        },
        snackbarHost = { BottomInsetSnackbarHost(snackBarHost) },
        floatingActionButton = {
            val tab = selectedTab
            if (tab != SecTab.OVERVIEW && tab != SecTab.LOGS) {
                FloatingActionButton(
                    modifier = Modifier.padding(bottom = LocalBottomBarInset.current),
                    onClick = { sheetTab = tab },
                ) {
                    Icon(Icons.Filled.Add, null)
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            SecRoundedTabRow(
                tabs = tabs,
                selected = selectedTab,
                onSelect = { tab ->
                    scope.launch {
                        val idx = tabs.indexOf(tab)
                        if (idx >= 0 && pagerState.currentPage != idx) {
                            pagerState.animateScrollToPage(idx)
                        }
                    }
                },
            )
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                key = { page -> tabs[page].name },
            ) { page ->
                when (tabs[page]) {
                    SecTab.OVERVIEW -> SecOverviewPage(
                        enabled = enabled,
                        loading = loading,
                        onToggle = { toggle(it) },
                        onRefresh = { refresh() },
                    )

                    SecTab.APPS -> SecListPage(
                        items = policy.apps,
                        query = query,
                        emptyText = "还没有受保护应用：点右下角 + 从已装应用里选。",
                        note = "input / screencap / screenrecord / app_process 目前仅占位透传（阶段 2 接入）。",
                        onDelete = { remove(SecTab.APPS, it) },
                    )

                    SecTab.PATHS -> SecListPage(
                        items = policy.paths,
                        query = query,
                        emptyText = "还没有禁写路径。",
                        note = "禁写路径由文件层 libsec.so 拦截：命中前缀的写类调用返回 EACCES。",
                        onDelete = { remove(SecTab.PATHS, it) },
                    )

                    SecTab.KEYS -> SecListPage(
                        items = policy.settings,
                        query = query,
                        emptyText = "还没有禁改的 settings 键。",
                        note = "当前值直读系统（/system/bin/settings），是真实值；与模块被安全层拦截时读到的假值无关。",
                        onDelete = { remove(SecTab.KEYS, it) },
                        details = remember(policy.settings, settingValues, keyValuesLoaded) {
                            policy.settings.associateWith { k ->
                                val v = settingValues[k]
                                when {
                                    !keyValuesLoaded -> "读取中…"
                                    v.isNullOrEmpty() -> "未设置"
                                    else -> "当前值：" + v
                                }
                            }
                        },
                    )

                    SecTab.LOGS -> SecLogPage(
                        lines = logLines,
                        query = query,
                        onRefresh = { refresh() },
                        onClear = {
                            scope.launch {
                                SecurityEngine.run("log-clear")
                                refresh()
                                say("日志已清空")
                            }
                        },
                    )
                }
            }
        }
    }

    // 新增条目：应用走「已装包选择」，设置键走文本输入
    sheetTab?.let { tab ->
        if (tab == SecTab.APPS) {
            SecAppPickerSheet(
                apps = installedApps,
                onDismiss = { sheetTab = null },
                onAdd = { add(SecTab.APPS, it) },
            )
        } else {
            SecAddSheet(
                tab = tab,
                onDismiss = { sheetTab = null },
                onAdd = { add(tab, it) },
            )
        }
    }
}

@Composable
private fun SecRoundedTabRow(
    tabs: List<SecTab>,
    selected: SecTab,
    onSelect: (SecTab) -> Unit,
) {
    val selectedIndex = tabs.indexOf(selected)
    SecondaryScrollableTabRow(
        selectedTabIndex = if (selectedIndex < 0) 0 else selectedIndex,
        modifier = Modifier
            .fillMaxWidth()
            .padding(12.dp)
            .clip(RoundedCornerShape(50)),
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        indicator = { null },
        edgePadding = 0.dp,
        divider = {},
    ) {
        tabs.forEachIndexed { index, tab ->
            val isSelected = index == selectedIndex
            val textColor by animateColorAsState(
                if (isSelected) MaterialTheme.colorScheme.onPrimary
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
            // 【1.6.0】Tab 内部用 ripple 作为 indication：bounded 遮罩是矩形，
            // 点按后 state layer 也会在胶囊上留下方形色块（「方框而非圆」的来源）。
            // 用 LocalRippleConfiguration 提供 null 关闭 ripple，
            // 仅保留胶囊背景的选中态切换作为反馈。
            CompositionLocalProvider(LocalRippleConfiguration provides null) {
                Tab(
                    selected = isSelected,
                    onClick = { onSelect(tab) },
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(
                            if (isSelected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                        .padding(horizontal = 8.dp),
                    text = {
                        Text(
                            text = tab.label,
                            color = textColor,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SecOverviewPage(
    enabled: Boolean,
    loading: Boolean,
    onToggle: (Boolean) -> Unit,
    onRefresh: () -> Unit,
) {
    PullToRefreshBox(isRefreshing = loading, onRefresh = onRefresh) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 120.dp),
        ) {
            // 首页只保留开关本身：不显示说明 / 状态 / 模式等任何文字。
            item {
                SettingsItem(
                    iconVector = Icons.Filled.Security,
                    label = "全局安全设置",
                    checked = enabled,
                    onSwitchChange = { onToggle(it) },
                )
            }
        }
    }
}

@Composable
private fun SecListPage(
    items: List<String>,
    query: String,
    emptyText: String,
    note: String? = null,
    onDelete: ((String) -> Unit)? = null,
    details: Map<String, String> = emptyMap(),
) {
    val filtered = remember(items, query, details) {
        if (query.isBlank()) items
        else items.filter { it.contains(query, true) || details[it]?.contains(query, true) == true }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 120.dp),
    ) {
        if (note != null) {
            item {
                Text(
                    text = note,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (filtered.isEmpty()) {
            item {
                Text(
                    text = emptyText,
                    modifier = Modifier.padding(24.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(filtered, key = { it }) { entry ->
            SecEntryCard(
                text = entry,
                detail = details[entry],
                onDelete = onDelete?.let { d -> { d(entry) } },
            )
        }
    }
}

@Composable
private fun SecEntryCard(
    text: String,
    detail: String? = null,
    onDelete: (() -> Unit)? = null,
) {
    ElevatedCard(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                    ),
                )
                // 【v5.7】副行：设置键页显示当前值（长值自动换行，见 SmartWrappedText）
                if (detail != null) {
                    Spacer(Modifier.height(2.dp))
                    SmartWrappedText(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (onDelete != null) {
                IconButton(onClick = onDelete) {
                    Icon(Icons.Outlined.Delete, contentDescription = "删除")
                }
            }
        }
    }
}

@Composable
private fun SecLogPage(
    lines: List<String>,
    query: String,
    onRefresh: () -> Unit,
    onClear: () -> Unit,
) {
    val filtered = remember(lines, query) {
        if (query.isBlank()) lines else lines.filter { it.contains(query, true) }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 120.dp),
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onRefresh) { Text("刷新") }
                TextButton(onClick = onClear) { Text("清空") }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
        }
        if (filtered.isEmpty()) {
            item {
                Text(
                    text = "暂无拦截日志",
                    modifier = Modifier.padding(24.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(filtered) { line ->
            Text(
                text = formatLogLine(line),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SecAddSheet(
    tab: SecTab,
    onDismiss: () -> Unit,
    onAdd: (String) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    val title = when (tab) {
        SecTab.PATHS -> "添加禁写路径"
        else -> "添加 settings 键"
    }
    val label = when (tab) {
        SecTab.PATHS -> "绝对路径"
        else -> "命名空间:键名"
    }
    val hint = when (tab) {
        SecTab.PATHS -> "例：/storage/emulated/0/Android/data/com.android.camera"
        else -> "例：secure:mock_location"
    }
    ModalBottomSheet(
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        onDismissRequest = onDismiss,
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(10.dp))
            TextField(
                modifier = Modifier.fillMaxWidth(),
                value = text,
                onValueChange = { text = it },
                label = { Text(label) },
                textStyle = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                singleLine = true,
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    unfocusedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    disabledTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                shape = RoundedCornerShape(12.dp),
                keyboardOptions = KeyboardOptions.Default.copy(imeAction = ImeAction.Done),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onDismiss) { Text("取消") }
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(
                    enabled = text.isNotBlank(),
                    onClick = { onAdd(text) },
                ) { Text("添加") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SecAppPickerSheet(
    apps: List<Pair<String, String>>,
    onDismiss: () -> Unit,
    onAdd: (String) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    val filtered = remember(apps, text) {
        val q = text.trim()
        if (q.isEmpty()) apps
        else apps.filter { it.first.contains(q, true) || it.second.contains(q, true) }
    }
    ModalBottomSheet(
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        onDismissRequest = onDismiss,
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            Text(
                text = "添加受保护应用",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(10.dp))
            TextField(
                modifier = Modifier.fillMaxWidth(),
                value = text,
                onValueChange = { text = it },
                label = { Text("搜索已装应用，或直接输入包名") },
                textStyle = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                singleLine = true,
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    unfocusedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    disabledTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                shape = RoundedCornerShape(12.dp),
                keyboardOptions = KeyboardOptions.Default.copy(imeAction = ImeAction.Done),
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("取消") }
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(
                    enabled = text.isNotBlank(),
                    onClick = { onAdd(text) },
                ) { Text("按包名添加") }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
            LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                items(filtered.take(200), key = { it.first }) { (pkg, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onAdd(pkg) }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = pkg,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}