package frb.axeron.manager.ui.component

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import frb.axeron.manager.R
import frb.axeron.manager.owner.DeviceOwnerExtras
import frb.axeron.manager.ui.util.toBitmapSafely
import frb.axeron.manager.ui.viewmodel.ActivateViewModel
import kotlinx.coroutines.launch

/**
 * 【本次需求 ·「权限转移」从激活页搬到设置 → 设备所有者设置】
 *
 * 版式要求：
 *  - 与设置页其他条目**完全一致**（复用 [SettingsItemExpanded] 的卡片外观）；
 *  - 可转移应用名单默认收起，点击卡片标题才展开，展开时右侧箭头旋转 180°；
 *  - 展开的瞬间才去枚举候选（不在设置页一进来就扫全机 receiver，避免拖慢首屏）。
 *
 * 功能行为与原先激活页里的卡片保持一致（候选、置灰原因、二次确认、Toast 反馈），
 * 区别只在于承载容器：从「独立 ElevatedCard」换成「可折叠的设置项」。
 */
@Composable
fun OwnerTransferSection(activateViewModel: ActivateViewModel) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val confirmDialog = rememberConfirmDialog()

    val targets = activateViewModel.transferTargets
    val isBusy = activateViewModel.isTransferring
    val isOwner = activateViewModel.canRemoveOwner

    // 在 @Composable 作用域内预先解析字符串（不能在 onClick 回调里调用 stringResource）
    val titleStr = stringResource(R.string.owner_transfer_title)
    val descStr = stringResource(R.string.owner_transfer_desc)
    val confirmStr = stringResource(R.string.confirm)
    val dismissStr = stringResource(R.string.cancel)
    val confirmTemplate = stringResource(R.string.owner_transfer_confirm)
    val successStr = stringResource(R.string.owner_transfer_success)
    val failedTemplate = stringResource(R.string.owner_transfer_failed)
    val refreshStr = stringResource(R.string.owner_transfer_refresh)

    SettingsItemExpanded(
        iconVector = Icons.Outlined.Shield,
        label = titleStr,
        description = descStr,
    ) { _, expanded ->
        if (expanded) {
            // 首次展开时刷新一次「当前是否 Owner」与候选列表：
            // canRemoveOwner 依赖 ViewModel 里的 owner 状态，若用户是直接进设置页
            // （没经过激活页的 OnResumeEffect），该状态可能还是旧值，会误报「还不是 DO」。
            LaunchedEffect(Unit) {
                activateViewModel.refreshOwnerState()
                activateViewModel.refreshTransferTargets()
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.owner_transfer_target_label),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { activateViewModel.refreshTransferTargets() },
                        enabled = !isBusy
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = refreshStr,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                if (!isOwner) {
                    // 不是 DO / PO 时如实说明：转移必须以「当前 Owner 身份」发起，
                    // 否则系统一定拒绝（AOSP 会抛 SecurityException）。
                    Text(
                        text = "当前应用还不是设备所有者（DO），无法转移。" +
                                "请先在激活页激活设备所有者后再来此页。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                } else if (targets.isEmpty()) {
                    Text(
                        text = stringResource(R.string.owner_transfer_none_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    // 目标列表：图标 + 应用名 + 包名（整行可点）
                    targets.forEach { t ->
                        TransferTargetRow(
                            target = t,
                            enabled = !isBusy && t.supportsTransfer,
                            onClick = {
                                scope.launch {
                                    val result = confirmDialog.awaitConfirm(
                                        title = titleStr,
                                        content = confirmTemplate.format(t.label),
                                        markdown = false,
                                        confirm = confirmStr,
                                        dismiss = dismissStr
                                    )
                                    if (result == ConfirmResult.Confirmed) {
                                        activateViewModel.transferOwnership(t.receiver) { ok, err ->
                                            val msg = if (ok) {
                                                successStr
                                            } else {
                                                failedTemplate.format(err.orEmpty())
                                            }
                                            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

/**
 * 权限转移目标行（布局与原先激活页里的实现一致）。
 *
 * 整行可点，左侧应用图标、中间应用名 + 包名，右侧箭头；不支持接收所有者身份的目标
 * 置灰并给出原因（直接把这类目标过滤掉会让列表经常为空）。
 */
@Composable
private fun TransferTargetRow(
    target: DeviceOwnerExtras.TransferTarget,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val ctx = LocalContext.current
    val iconBitmap = androidx.compose.runtime.remember(target.packageName) {
        runCatching {
            ctx.packageManager.getApplicationIcon(target.packageName).toBitmapSafely(96)
        }.getOrNull()
    }
    val alpha = if (enabled) 1f else 0.45f

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap.asImageBitmap(),
                    contentDescription = null,
                    alpha = alpha,
                    modifier = Modifier.size(36.dp)
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.Shield,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = alpha),
                    modifier = Modifier.size(36.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = target.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha)
                )
                Text(
                    text = target.packageName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha)
                )
                if (!target.supportsTransfer) {
                    Text(
                        text = stringResource(R.string.owner_transfer_unsupported),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary.copy(alpha = alpha),
                modifier = Modifier.size(16.dp)
            )
        }
    }
}
