package frb.axeron.manager.appmgr

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import frb.axeron.manager.ui.component.BottomInsetSnackbarHost
import frb.axeron.manager.ui.component.ElevatedCard

/**
 * 「恢复已卸载应用」页面。
 *
 * 入口：**特权用户页标题栏右侧的恢复图标**（[PrivilegeScreen]，用户指定位置）。
 *
 * 列表不是「只有本应用卸过的」，而是**系统实时扫描**（[UninstalledApps]）：
 * 被 ADB / 设备所有者 / root 用 `pm uninstall --user` 卸掉的、被 `pm hide` 隐藏的，
 * 只要包还在，都会出现在这里。记录（[AppRestoreStore]）只补两件事：
 * 标注当时的卸载方式、以及列出系统里彻底看不见的挂载型条目。
 *
 * 页面只负责展示与二次确认，真正的执行在 [AppRestoreOps]：
 *  - 用户级：`pm unhide / enable / unsuspend` + `pm install-existing`；
 *  - 挂载级：删 systemless 模块里的屏蔽条目 + 提示重启。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Destination<RootGraph>
@Composable
fun AppRestoreScreen(
    navigator: DestinationsNavigator,
) {
    val vm = viewModel<AppRestoreViewModel>()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    // 二次确认的目标：非空即弹确认框（只用一个对话框窗口，避免「黑一下」）
    var confirming by remember { mutableStateOf<RestoreEntry?>(null) }

    LaunchedEffect(Unit) { vm.refresh(context) }

    LaunchedEffect(vm.lastResult) {
        vm.lastResult?.let {
            snackbarHostState.showSnackbar(it)
            vm.consumeResult()
        }
    }

    Scaffold(
        snackbarHost = { BottomInsetSnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("恢复已卸载应用") },
                navigationIcon = {
                    IconButton(onClick = { navigator.navigateUp() }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { vm.refresh(context) }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "刷新")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // 顶部常驻一行「当前恢复模式」：用户点恢复前就能看到会用哪种身份
            ModeBanner()

            when {
                vm.entries.isEmpty() -> EmptyHint()
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(items = vm.entries, key = { it.pkg }) { entry ->
                        RestoreCard(
                            context = context,
                            entry = entry,
                            // 仅在「已装回」时才需要查询，避免每条都读 PM
                            installed = vm.installedMap[entry.pkg] == true,
                            busy = vm.busyPkg == entry.pkg,
                            onRestore = { confirming = entry },
                            onForget = { vm.forget(context, entry.pkg) },
                        )
                    }
                }
            }
        }
    }

    confirming?.let { entry ->
        RestoreConfirmDialog(
            entry = entry,
            busy = vm.busyPkg == entry.pkg,
            onDismiss = { if (vm.busyPkg == null) confirming = null },
            onConfirm = {
                confirming = null
                vm.restore(context, entry)
            },
        )
    }
}

/** 顶部权限/模式提示条。 */
@Composable
private fun ModeBanner() {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Restore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "当前恢复模式：${AppRestoreOps.modeLabel()}",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = AppRestoreOps.modeDetail(),
                style = MaterialTheme.typography.labelSmall,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "列表来自系统实时扫描：ADB / 设备所有者 / root 卸载的当前用户应用，" +
                        "以及被隐藏的应用，只要安装包还在就会出现在这里。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 系统里查不到已卸载应用时的空态。 */
@Composable
private fun EmptyHint() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.Filled.Restore,
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "系统里没有查到已卸载的应用",
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "这里按系统实际状态列出「当前用户已卸载 / 被隐藏、但安装包还在」的应用 —— " +
                        "被 ADB、设备所有者、root 或其它工具卸掉的都能看到，点「恢复」即可装回。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 单条记录卡片：左图标 + 中间方案说明 + 最右恢复按钮。 */
@Composable
private fun RestoreCard(
    context: Context,
    entry: RestoreEntry,
    installed: Boolean,
    busy: Boolean,
    onRestore: () -> Unit,
    onForget: () -> Unit,
) {
    val allowed = AppRestoreOps.canRestore(entry)
    val info = packageInfoOf(context, entry.pkg)

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (info != null) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(info)
                        .crossfade(true)
                        .build(),
                    contentDescription = entry.label,
                    modifier = Modifier.size(38.dp),
                )
            } else {
                Icon(
                    imageVector = Icons.Filled.Android,
                    contentDescription = null,
                    modifier = Modifier.size(38.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = entry.pkg,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                // 卸载方案（用户要求：每张卡片后面标注被卸载的方式）
                Text(
                    text = "卸载方式：${entry.kind.label}" +
                            (if (entry.systemApp) " · 系统应用" else ""),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (installed) {
                    Text(
                        text = "已恢复（该用户已安装）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                } else if (!allowed.first) {
                    Text(
                        text = allowed.second,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (entry.kind == RestoreKind.ROOT_MOUNT) {
                    Text(
                        text = "恢复需重启一次",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.width(8.dp))

            // 扫描来的条目没有本地记录，只给「恢复」；
            // 有记录且已经装回的，才提供「清除记录」（清掉过期的卸载方式标注）。
            if (installed && entry.kind != RestoreKind.UNRECORDED) {
                TextButton(onClick = onForget, enabled = !busy) { Text("清除记录") }
            } else {
                TextButton(onClick = onRestore, enabled = allowed.first && !busy) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Text("恢复")
                    }
                }
            }
        }
    }
}

/**
 * 二次确认弹窗。
 *
 * 用户要求：弹窗里要提示**当前的恢复模式**，并给出这条记录会被怎么处理。
 * 只用一个对话框窗口（点「恢复」后直接关窗再执行），不会出现两个窗口叠加闪黑。
 */
@Composable
private fun RestoreConfirmDialog(
    entry: RestoreEntry,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("恢复「${entry.label}」？") },
        text = {
            Column {
                Text(
                    text = "卸载方式：${entry.kind.label}" +
                            (if (entry.systemApp) "（系统应用）" else ""),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "当前恢复模式：${AppRestoreOps.modeLabel()}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = AppRestoreOps.modeDetail(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = if (entry.kind == RestoreKind.ROOT_MOUNT) {
                        "这条记录是 root 写入 systemless 屏蔽模块实现的卸载：会删除模块里的屏蔽条目，" +
                                "并尝试对当前用户装回。挂载在开机时建立，所以需要重启一次才会真正生效。"
                    } else {
                        "会对当前用户依次执行 pm unhide、pm enable、pm unsuspend，" +
                                "再用 pm install-existing 把应用装回，数据仍在。" +
                                "ADB、设备所有者与 root 的用户级卸载都适用。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !busy) { Text("恢复") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
        },
    )
}

/** 读应用信息（允许读「已卸载」的包，否则用户级卸载后拿不到图标）。 */
private fun packageInfoOf(context: Context, pkg: String): ApplicationInfo? = runCatching {
    context.packageManager.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
}.getOrNull()
