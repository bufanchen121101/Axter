package frb.axeron.manager.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 「⋮」菜单 / 卡片里统一的**方框勾选**控件（替代 M3 的 Switch）。
 *
 * 外观：选中 = 主题色圆角方块 + 白色对勾；未选中 = 同尺寸描边空框。
 * 两种状态尺寸完全一致，切换时不会引起所在行宽度跳动。
 *
 * 只负责**显示**：点击行为由外层（DropdownMenuItem / Row）承担，
 * 这样整行都能点，触摸区域不会被 22dp 的小方块限制住。
 */
@Composable
fun AxMenuCheckBox(
    checked: Boolean,
    modifier: Modifier = Modifier,
    boxSize: Dp = 22.dp,
    cornerRadius: Dp = 5.dp,
) {
    val shape = RoundedCornerShape(cornerRadius)
    if (checked) {
        Box(
            modifier = modifier
                .size(boxSize)
                .clip(shape)
                .background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(boxSize * 0.68f),
            )
        }
    } else {
        Box(
            modifier = modifier
                .size(boxSize)
                .border(1.5.dp, MaterialTheme.colorScheme.outline, shape),
        )
    }
}