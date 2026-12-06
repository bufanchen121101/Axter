package frb.axeron.manager.ui.theme

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize

/**
 * 统一动效令牌（Motion tokens）。
 *
 * 设计约束：
 *  - 本文件**只新增**弹簧参数与两个 Modifier 扩展，不改动任何既有颜色 / 尺寸 / 排版常量，
 *    因此不接入本文件的界面外观与改动前逐像素一致；
 *  - 所有效果都走 `graphicsLayer`（只影响绘制帧）或 `AnimatedVisibility`（只影响出现/消失过程），
 *    不参与测量，不会引起布局跳动。
 *
 * 四档弹簧的物理含义（dampingRatio 越小越「弹」，stiffness 越大越快）：
 *  - [smooth] 临界阻尼，不超调 —— 用于透明度、尺寸这类「超调会难看」的场合；
 *  - [snappy] 轻微超调，收得住 —— 用于按压下沉、弹窗出现；
 *  - [bouncy] 明显回弹 —— 用于松手回弹，是「手感」的来源；
 *  - [follow] 高刚度跟随 —— 用于需要紧跟手指 / 快速定位的场合。
 */
object AxMotion {

    /** 按下时卡片缩到的比例（1.0 → 0.968，约 3.2% 视觉下沉，肉眼可见但不喧闹）。 */
    const val PressedScale: Float = 0.968f

    /** 弹窗出现时的起始缩放。 */
    const val DialogInitialScale: Float = 0.92f

    /** 临界阻尼，无超调。 */
    val smooth: SpringSpec<Float> = spring(dampingRatio = 1.0f, stiffness = 157.9f)

    /** 轻微超调，收得住。 */
    val snappy: SpringSpec<Float> = spring(dampingRatio = 0.85f, stiffness = 157.9f)

    /** 明显回弹。 */
    val bouncy: SpringSpec<Float> = spring(dampingRatio = 0.70f, stiffness = 157.9f)

    /** 高刚度快速跟随。 */
    val follow: SpringSpec<Float> = spring(dampingRatio = 0.86f, stiffness = 1200f)

    // 尺寸类（高度展开 / 收起）与上面对应的 Float 档位同参数，供 expandVertically 等使用。
    val snappySize: SpringSpec<IntSize> = spring(dampingRatio = 0.85f, stiffness = 157.9f)
    val smoothSize: SpringSpec<IntSize> = spring(dampingRatio = 1.0f, stiffness = 157.9f)
}

/**
 * 按下 / 松手的弹性缩放。
 *
 * 用法：挂到任何「可点击容器」的 modifier 上即可，不消费手势，因此不会抢走点击、
 * 也不会影响所在列表的滚动；图形缩放不参与测量，布局与不加时完全一致。
 *
 * @param enabled 为 false 时不挂任何手势与动画，行为等同原样返回（用于 disabled 的卡片）。
 * @param pressedScale 按下时的缩放比例。
 */
@Composable
fun Modifier.axPressScale(
    enabled: Boolean = true,
    pressedScale: Float = AxMotion.PressedScale,
): Modifier {
    if (!enabled) return this

    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        // 按下用 snappy（快速到位），松手用 bouncy（回弹过冲，手感的来源）
        animationSpec = if (pressed) AxMotion.snappy else AxMotion.bouncy,
        label = "axPressScale"
    )

    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .pointerInput(Unit) {
            awaitEachGesture {
                // 不要求未被消费：卡片内部的可点击 / 开关已经先消费了按下事件，
                // 这里只「旁听」状态，不拦截、不消费。
                awaitFirstDown(requireUnconsumed = false)
                pressed = true
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.none { it.pressed }) break
                    }
                } finally {
                    // 手势被取消（例如被外层滚动抢走）时也要复位，避免卡在按下态
                    pressed = false
                }
            }
        }
}

/**
 * 弹窗 / 浮层的出现动画：从 [initialScale] 弹性放大到 1 倍，同时淡入。
 *
 * 只在自身首帧触发一次；消失过程交给所在的 `Dialog` 窗口本身，
 * 这样不改变任何布局，也不影响弹窗内内容的测量。
 */
@Composable
fun Modifier.axDialogEnter(
    initialScale: Float = AxMotion.DialogInitialScale,
): Modifier {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }

    val progress by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = AxMotion.snappy,
        label = "axDialogEnter"
    )

    return this.graphicsLayer {
        val s = initialScale + (1f - initialScale) * progress
        scaleX = s
        scaleY = s
        alpha = progress
    }
}