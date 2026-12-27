package frb.axeron.manager.ui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import frb.axeron.manager.R
import frb.axeron.manager.shellapi.AdbPermissionCatalog
import frb.axeron.manager.shellapi.AdbPermissionOps
import frb.axeron.manager.shellapi.ShellPolicyStore
import frb.axeron.server.shellapi.ShellApiCatalog
import kotlinx.coroutines.launch

/**
 * 【v1.6.4 · Shell API 授权管理】【v1.6.5 · 拆分】「自定义授予软件 shell 的 API」弹窗。
 *
 * 作用域 = 当前软件。本弹窗两段：
 *  - 列表 = [ShellApiCatalog.CLIENT_APIS]（从 IAxeronService / IShizukuService 动态枚举），
 *    勾选 = 禁止调用；配合搜索与 `shell:*` 全通配；
 *  - 下方 Android 权限（[AdbPermissionCatalog]）：勾选 = 授予，标注类型并提示可能无法生效；
 *    ADB 身份经 ADB 通道、ROOT/ROOT_SHELL 经 root 通道执行；
 *  - 交互与 DO API 弹窗一致：搜索、勾选、确定 / 取消。
 *
 * 已移除（不再混在这里）：
 *  - 执行身份 execUid → 移到「特权用户（授予 shell 权限）」下的独立设置
 *    （见 [ShellExecUidDialog]）；
 *  - 禁止执行的命令 / 允许复杂命令 → 属于命令策略层，不在 API 名单里配。
 *
 * 保存时保留原有策略里的 execUid / deniedCommands / allowRawShell，
 * 只覆盖 deniedApis（否则改一次名单会把执行 UID 冲掉）。
 */
@Composable
fun ShellApiManageDialog(
    uid: Int,
    packages: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (String?) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pkg = packages.firstOrNull().orEmpty()
    val initial = remember(uid) {
        ShellPolicyStore.getOrDefault(context, uid, packages)
    }
    var denied by remember(uid) { mutableStateOf(initial.deniedApis) }
    var allowBinderTransact by remember(uid) { mutableStateOf(initial.allowBinderTransact) }
    val permissionItems = remember { AdbPermissionCatalog.ALL }
    val initialPermissionState = remember(uid) {
        permissionItems.associate { it.permission to AdbPermissionOps.isGranted(context, pkg, it) }
    }
    var permissionChecked by remember(uid) { mutableStateOf(initialPermissionState) }
    var applying by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }

    val allApis = remember { ShellApiCatalog.CLIENT_APIS }
    val filtered = remember(query, allApis) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) allApis else allApis.filter { it.lowercase().contains(q) }
    }
    val showWildcard = remember(query) {
        val q = query.trim().lowercase()
        q.isEmpty() || "shell:*".contains(q)
    }
    val filteredPermissions = remember(query, permissionItems) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) permissionItems
        else permissionItems.filter {
            it.shortName.lowercase().contains(q) || it.permission.lowercase().contains(q)
        }
    }

    AlertDialog(
        onDismissRequest = { if (!applying) onDismiss() },
        title = { Text(stringResource(R.string.shell_api_dialog_title)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.shell_api_dialog_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // transactRemote 任意转发默认关闭，避免绕过逐 API 名单。
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.shell_api_allow_binder_title),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = stringResource(R.string.shell_api_allow_binder_desc),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = allowBinderTransact,
                        onCheckedChange = { allowBinderTransact = it },
                    )
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.shell_api_search_hint)) },
                )
                Text(
                    text = stringResource(R.string.shell_api_blocked_count, denied.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (filtered.isEmpty() && !showWildcard && filteredPermissions.isEmpty()) {
                    Text(
                        text = stringResource(R.string.do_api_empty_result),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    if (showWildcard) {
                        item(key = "wildcard_all") {
                            ShellApiRow(
                                id = "shell:*",
                                checked = denied.contains("shell:*"),
                                onChange = { checked ->
                                    denied = if (checked) denied + "shell:*" else denied - "shell:*"
                                },
                            )
                        }
                    }
                    items(filtered, key = { it }) { func ->
                        val apiId = ShellApiCatalog.apiId(func)
                        ShellApiRow(
                            id = apiId,
                            checked = denied.contains(apiId),
                            onChange = { checked ->
                                denied = if (checked) denied + apiId else denied - apiId
                            },
                        )
                    }
                    if (filteredPermissions.isNotEmpty()) {
                        item(key = "adb_perm_header") {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.shell_api_perm_section),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = stringResource(R.string.shell_api_perm_section_hint),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        items(filteredPermissions, key = { "perm:" + it.permission }) { item ->
                            val checked = permissionChecked[item.permission] == true
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        permissionChecked = permissionChecked +
                                                (item.permission to !checked)
                                    }
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = {
                                        permissionChecked = permissionChecked +
                                                (item.permission to it)
                                    },
                                )
                                Column(modifier = Modifier.padding(start = 4.dp)) {
                                    Text(
                                        text = item.shortName,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.shell_api_perm_type,
                                            item.typeLabel,
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !applying, onClick = {
                // 覆盖 deniedApis / allowBinderTransact；execUid / 命令策略原样保留。
                ShellPolicyStore.save(
                    context,
                    initial.copy(
                        packages = packages,
                        deniedApis = denied,
                        allowBinderTransact = allowBinderTransact,
                    ),
                )
                val changed = permissionItems.filter { item ->
                    permissionChecked[item.permission] != initialPermissionState[item.permission]
                }
                if (changed.isEmpty()) {
                    onConfirm(null)
                } else {
                    applying = true
                    scope.launch {
                        val failed = ArrayList<String>()
                        for (item in changed) {
                            val target = permissionChecked[item.permission] == true
                            val r = AdbPermissionOps.set(context, pkg, item, target)
                            if (!r.ok) failed += r.message
                        }
                        applying = false
                        onConfirm(
                            if (failed.isEmpty()) null
                            else "权限已处理，以下可能无法生效：\n" + failed.joinToString("\n")
                        )
                    }
                }
            }) {
                Text(
                    stringResource(
                        if (applying) R.string.shell_api_applying else R.string.confirm
                    )
                )
            }
        },
        dismissButton = {
            TextButton(enabled = !applying, onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun ShellApiRow(
    id: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(
            text = id,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}
