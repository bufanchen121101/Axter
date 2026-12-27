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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import frb.axeron.manager.R
import frb.axeron.manager.owner.DoApiDenyStore
import frb.axeron.manager.owner.DoApiInvoker

/**
 * 【v1.6.0 · DO API 授权】【v1.6.2 · 按软件】「管理授权 API」弹窗。
 *
 * 作用域 = 调用方包名 [packageName]：这一份名单只约束该软件能调用哪些设备所有者 API。
 *
 * - 列表 = 动态发现的所有可调用 API：`cmd:<命令名>`（DeviceOwnerPrivilege 命令表）
 *   + `dpm:<方法>(<参数类型…>)`（DevicePolicyManager 反射，含 @hide 隐藏方法）；
 * - 勾选 = 禁止调用；
 * - 点「确定」→ 保存当前勾选集合到 `pkg:<packageName>` 键
 *   （空集合 = 对该软件不做任何限制，行为与旧版一致）；
 * - 点「取消」→ 什么都不改，直接关闭。
 */
@Composable
fun DoApiManageDialog(
    packageName: String,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> Unit
) {
    val context = LocalContext.current
    val allApis = remember { DoApiInvoker.discoverApis() }
    var query by remember { mutableStateOf("") }
    // 【v1.6.5】作用域固定为「这个软件」：DO 弹窗只保留按软件名单。
    // shell / 模块脚本的通道不在这里管（ADB 的权限由 Shell API 管理负责）。
    var denied by remember(packageName) {
        mutableStateOf(DoApiDenyStore.denied(context, packageName))
    }

    val filtered = remember(query, allApis) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) allApis else allApis.filter { it.id.lowercase().contains(q) }
    }
    val cmdList = remember(filtered) { filtered.filter { it.group == "cmd" } }
    val dpmList = remember(filtered) { filtered.filter { it.group == "dpm" } }
    // 【v1.6.3】整类通配项（固定置顶，不受搜索过滤影响，方便一键「全部禁止」）。
    val wildcardMatches = { id: String ->
        query.trim().isEmpty() || id.contains(query.trim().lowercase())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.do_api_dialog_title)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.do_api_dialog_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                // 【v1.6.5】作用域说明：只对本软件生效（全局名单开关已移除，避免作用域误导）。
                Text(
                    text = stringResource(R.string.do_api_scope_package_fmt, packageName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.do_api_search_hint)) }
                )
                Text(
                    text = stringResource(R.string.do_api_blocked_count, denied.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                if (filtered.isEmpty()) {
                    Text(
                        text = stringResource(R.string.do_api_empty_result),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val showCmdWildcard = wildcardMatches("cmd:*")
                val showDpmWildcard = wildcardMatches("dpm:*")
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    if (cmdList.isNotEmpty() || showCmdWildcard) {
                        item(key = "group_cmd") {
                            Text(
                                text = stringResource(R.string.do_api_group_cmd),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                        // 【v1.6.3】整类通配项：勾选即禁止全部 cmd: 命令（粗筛也能用）。
                        if (showCmdWildcard) {
                            item(key = "wildcard_cmd") {
                                DoApiRow(
                                    id = "cmd:*",
                                    checked = denied.contains("cmd:*"),
                                    onChange = { checked ->
                                        denied = if (checked) denied + "cmd:*" else denied - "cmd:*"
                                    }
                                )
                            }
                        }
                        items(cmdList, key = { it.id }) { item ->
                            DoApiRow(
                                id = item.id,
                                checked = denied.contains(item.id),
                                onChange = { checked ->
                                    denied = if (checked) denied + item.id else denied - item.id
                                }
                            )
                        }
                    }
                    if (dpmList.isNotEmpty() || showDpmWildcard) {
                        item(key = "group_dpm") {
                            Text(
                                text = stringResource(R.string.do_api_group_dpm),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                        // 【v1.6.3】整类通配项：勾选即禁止全部 DPM 方法（含隐藏 API）。
                        if (showDpmWildcard) {
                            item(key = "wildcard_dpm") {
                                DoApiRow(
                                    id = "dpm:*",
                                    checked = denied.contains("dpm:*"),
                                    onChange = { checked ->
                                        denied = if (checked) denied + "dpm:*" else denied - "dpm:*"
                                    }
                                )
                            }
                        }
                        items(dpmList, key = { it.id }) { item ->
                            DoApiRow(
                                id = item.id,
                                checked = denied.contains(item.id),
                                onChange = { checked ->
                                    denied = if (checked) denied + item.id else denied - item.id
                                }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                // 【v1.6.5】作用域固定为本软件（packageName）。
                DoApiDenyStore.setDenied(context, denied, packageName)
                onConfirm(denied)
            }) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
private fun DoApiRow(
    id: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(
            text = id,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(start = 4.dp)
        )
    }
}