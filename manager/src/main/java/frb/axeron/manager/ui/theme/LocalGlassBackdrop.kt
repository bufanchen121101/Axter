package frb.axeron.manager.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf
import frb.axeron.manager.ui.glass.Backdrop

/**
 * 卡片毛玻璃的采样源。
 *
 * 只有「设置 → 外观 → 自定义背景」开启、且背景图确实可用时，
 * [frb.axeron.manager.ui.AxActivity] 才会在这里放一个录制了「背景图 + 色罩」的
 * `LayerBackdrop`（见 `ui/glass/LayerBackdrop.kt`）；
 * 其余情况（默认关闭、没选过图、图片文件丢失）一律为 `null`。
 *
 * 隔离性：
 *  - 为 `null` 时，卡片包装 `ElevatedCard` 不会添加任何绘制修饰符，
 *    未开启自定义背景的外观与改动前**逐像素一致**；
 *  - 本文件只声明一个 CompositionLocal，不改动任何绘制/主题逻辑。
 */
val LocalGlassBackdrop = staticCompositionLocalOf<Backdrop?> { null }
