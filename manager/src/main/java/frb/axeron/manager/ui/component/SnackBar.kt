package frb.axeron.manager.ui.component

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun AxSnackBarHost(
    hostState: SnackbarHostState
) {

    SnackbarHost(
        hostState = hostState,
        // 【1.5.0】避让悬浮胶囊底栏：底栏是浮在内容之上的覆盖层，宿主贴在页面最底部
        // 会被整个盖住（用户反馈：卸载应用的「用什么权限、什么方式」提示看不见）。
        // 上抬底栏占用的高度；底栏隐藏的路由 inset 为 0，布局与原来一致。
        modifier = Modifier.padding(bottom = LocalBottomBarInset.current)
    ) { data ->
        return@SnackbarHost Snackbar(
            modifier = Modifier.padding(12.dp),
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            content = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Outlined.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(Modifier.width(8.dp))
                    data.visuals.message.let {
                        Text(
                            it, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            },
            action = {
                data.visuals.actionLabel?.let {
                    TextButton(onClick = { data.performAction() }) {
                        Text(it, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        )
    }
}
