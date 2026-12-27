package frb.axeron.manager.ui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.unit.dp
import frb.axeron.manager.R
import frb.axeron.manager.shellapi.ShellPolicyStore
import frb.axeron.manager.util.PrivilegeRouter
import frb.axeron.server.shellapi.ShellClientPolicy

/**
 * 【v1.6.5 · Root 执行 UID】「该软件经 shell 服务执行命令时的真实 uid」设置弹窗。
 *
 * 它是「特权用户（授予 shell 权限）」这个开关的属性，不再塞进 Shell API 名单弹窗里。
 *
 *  - 取值 ∈ {0, 1000, 2000}，默认 2000（shell）；
 *  - 只有本应用已取得 root（server 以 root 在跑，或 root 已授权）时才能选 0 / 1000；
 *    ADB 模式下只有 2000 可选（服务端本身就没有 0/1000 的能力）；
 *  - 保存只覆盖策略里的 execUid，API 名单（deniedApis）原样保留。
 *
 * 服务端执行侧：`newProcess` 由 ShellProcessLauncher 按该 uid 降权启动；
 * 非 root 的 server 收到 0/1000 时拒绝执行（fail-closed，不静默回退到 shell）。
 */
@Composable
fun ShellExecUidDialog(
    uid: Int,
    packages: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val context = LocalContext.current
    val initial = remember(uid) {
        ShellPolicyStore.getOrDefault(context, uid, packages)
    }
    // 【v1.6.6】必须是「当前 Axeron server 自身以 root 运行」才具备切换 0/1000 的能力。
    // 只看 isRootGranted() 不够：ADB / ROOT(su-c) 身份下即便本地能 su，
    // 运行中的 server 仍是 uid 2000，策略推给它后 ShellProcessLauncher 会拒绝执行。
    val rootCapable = remember {
        runCatching { PrivilegeRouter.isServerRoot() }
            .getOrDefault(false)
    }
    var execUid by remember(uid) {
        mutableStateOf(
            if (!rootCapable) ShellClientPolicy.DEFAULT_EXEC_UID else initial.execUid
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.shell_api_exec_uid_title)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.shell_exec_uid_entry_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!rootCapable) {
                    Text(
                        text = stringResource(R.string.shell_exec_uid_root_only),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ExecUidOption(
                        label = stringResource(R.string.shell_api_exec_root),
                        selected = execUid == 0,
                        enabled = rootCapable,
                        onSelect = { execUid = 0 },
                        modifier = Modifier.weight(1f),
                    )
                    ExecUidOption(
                        label = stringResource(R.string.shell_api_exec_system),
                        selected = execUid == 1000,
                        enabled = rootCapable,
                        onSelect = { execUid = 1000 },
                        modifier = Modifier.weight(1f),
                    )
                    ExecUidOption(
                        label = stringResource(R.string.shell_api_exec_shell),
                        selected = execUid == 2000,
                        enabled = true,
                        onSelect = { execUid = 2000 },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val target = if (rootCapable) execUid else ShellClientPolicy.DEFAULT_EXEC_UID
                ShellPolicyStore.save(
                    context,
                    initial.copy(
                        packages = packages,
                        execUid = target,
                    ),
                )
                onConfirm()
            }) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun ExecUidOption(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.clickable(enabled = enabled, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onSelect, enabled = enabled)
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = if (enabled) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}
