/*
 * 悬浮胶囊底栏（1.5.0 UI 美化 · 按设计稿实现）。
 *
 * 外观（对照设计稿）：
 *   - 整条栏：一个大圆角胶囊（圆角 = 栏高的一半），淡蓝白容器（暗色主题为深灰蓝）；
 *   - 选中项：实心靛蓝胶囊，两端全圆，内部图标纯白；
 *   - 未选中：深蓝灰描边图标，无文字标签；
 *   - 角标：插件 tab 的更新数角标照旧。
 *
 * 与旧版（LiquidGlassBottomBar）的区别：
 *   - 完全去掉液态玻璃：不采样背板、不做 blur/vibrancy/lens 折射、不画高光与内外阴影、
 *     不做手指柔光与整栏鼓起。容器就是一块纯色圆角矩形，背后内容一律不透出。
 *   - 交互动画原样保留：沿用同一个 DampedDragAnimation 状态机 ——
 *     选中胶囊用弹簧在 tab 之间滑动（animateToValue），按下时按 pressedScale 放大、松手回弹。
 *
 * 配色说明（1.5.0 修订）：原先三色写死成「淡蓝白容器 + 靛蓝胶囊」，好处是与设计稿逐像素一致，
 * 坏处是用户换主题色后底栏仍是一块固定靛蓝，与整机观感割裂（用户反馈「开了美化底栏就默认蓝」）。
 * 现改为全部取 [MaterialTheme] 语义色，换主题色时底栏一起变：
 *   · 容器     = colorScheme.surfaceContainer
 *   · 选中胶囊 = colorScheme.primary
 *   · 选中图标 = colorScheme.onPrimary（浅主色时自动转深，保证对比度）
 *   · 未选中   = colorScheme.onSurfaceVariant
 */
package frb.axeron.manager.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import frb.axeron.manager.ui.glass.DampedDragAnimation
import frb.axeron.manager.ui.navigation.BottomBarDestination

/**
 * 悬浮胶囊底栏。
 *
 * @param destinations 当前可见的 tab（Axeron 未运行时部分 tab 会被过滤掉）
 * @param selectedIndex 当前选中索引（跟随真实导航状态）
 * @param moduleUpdateCount 模块更新数（>0 时给「插件」tab 打角标）
 * @param onSelect 点击回调，参数是 [destinations] 里的索引
 */
@Composable
fun CapsuleBottomBar(
    destinations: List<BottomBarDestination>,
    selectedIndex: Int,
    moduleUpdateCount: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    if (destinations.isEmpty()) return

    // ---- 配色（1.5.0：全部跟随主题） ----
    // 旧实现把三色写死（容器 0xFFE9ECF6 / 胶囊 0xFF4E5CA8 / 图标 0xFF2B3442），
    // 用户换主题色后底栏仍是固定靛蓝。现在统一取 MaterialTheme 语义色：
    //   · 容器     = surfaceContainer（主题表面容器层）
    //   · 选中胶囊 = primary（主题主色）
    //   · 选中图标 = onPrimary（与主色成对的高对比前景色）
    //   · 未选中   = onSurfaceVariant（次要前景色）
    val colorScheme = MaterialTheme.colorScheme
    val containerColor = colorScheme.surfaceContainer
    val capsuleColor = colorScheme.primary
    val iconSelectedColor = colorScheme.onPrimary
    val iconIdleColor = colorScheme.onSurfaceVariant

    val barHeight = 56.dp
    val capsuleHeight = 42.dp
    // 图标刻意做小：设计稿里图标相对栏高约三分之一，留白多、观感轻
    val iconSize = 18.dp
    // 栏与胶囊都是「全圆角」：percent = 50 → 两端半圆，随尺寸自适应
    val barShape = RoundedCornerShape(percent = 50)
    val capsuleShape = RoundedCornerShape(percent = 50)

    val tabsCount = destinations.size
    val animationScope = rememberCoroutineScope()

    BoxWithConstraints(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        // 每个 tab 的宽度：栏内均分（外层已留出左右边距）
        val tabWidth = maxWidth / tabsCount

        // 动画状态机与旧版一致：按下放大 / 松手弹簧回弹 / 选中胶囊平滑过去
        val animation = remember(animationScope, tabsCount) {
            DampedDragAnimation(
                animationScope = animationScope,
                // coerceIn：tab 数量可能因为 Axeron 运行状态变化而减少，避免初始位置落到栏外
                initialValue = selectedIndex.coerceIn(0, tabsCount - 1).toFloat(),
                valueRange = 0f..(tabsCount - 1).toFloat(),
                visibilityThreshold = 0.001f,
                initialScale = 1f,
                // 按下时胶囊放大到 1.35 倍（与原实现一致）；42dp × 1.35 ≈ 57dp，偶尔会略微鼓出栏体，正是「弹出」的手感
                pressedScale = 1.35f,
                onDragStarted = {},
                onDragStopped = {},
                // 本版不做「拖动切换 tab」，只借用它的按压/回弹状态机
                onDrag = { _, _ -> }
            )
        }

        // 外部选中项变化（点击 tab / 返回栈变化 / 深链）→ 胶囊用弹簧滑过去，并带一次按压缩放反馈
        LaunchedEffect(selectedIndex, animation) {
            animation.animateToValue(selectedIndex.coerceIn(0, tabsCount - 1).toFloat())
        }

        val capsuleWidth = tabWidth * 0.80f

        // ---- 整条栏：纯色胶囊容器（无玻璃、无模糊、无折射） ----
        // 用 background(shape) 而不是 clip：不裁剪子层，按下放大时胶囊可以「鼓」出栏体一点点
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(barHeight)
                .background(containerColor, barShape)
        ) {
            // ---- 第 1 层：选中胶囊（实心色块，随 animation 值在 tab 之间滑动） ----
            Box(
                modifier = Modifier
                    .offset(
                        x = tabWidth * animation.value + (tabWidth - capsuleWidth) / 2,
                        y = (barHeight - capsuleHeight) / 2
                    )
                    .width(capsuleWidth)
                    .height(capsuleHeight)
                    .graphicsLayer {
                        scaleX = animation.scaleX
                        scaleY = animation.scaleY
                    }
                    .clip(capsuleShape)
                    .background(capsuleColor)
            )

            // ---- 第 2 层：图标 + 角标 ----
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(barHeight),
                verticalAlignment = Alignment.CenterVertically
            ) {
                destinations.forEachIndexed { index, destination ->
                    val isSelected = index == selectedIndex
                    val label = stringResource(id = destination.labelId)
                    val iconTint = if (isSelected) iconSelectedColor else iconIdleColor

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                // 只负责导航；选中索引由上层跟随真实路由更新
                                onSelect(index)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (destination == BottomBarDestination.Plugin && moduleUpdateCount > 0) {
                            BadgedBox(badge = { Badge { Text(moduleUpdateCount.toString()) } }) {
                                Icon(
                                    imageVector = if (isSelected) destination.iconSelected
                                    else destination.iconNotSelected,
                                    contentDescription = label,
                                    tint = iconTint,
                                    modifier = Modifier.size(iconSize)
                                )
                            }
                        } else {
                            Icon(
                                imageVector = if (isSelected) destination.iconSelected
                                else destination.iconNotSelected,
                                contentDescription = label,
                                tint = iconTint,
                                modifier = Modifier.size(iconSize)
                            )
                        }
                    }
                }
            }
        }
    }
}
