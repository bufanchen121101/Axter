package frb.axeron.manager.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * 以「不导出」（RECEIVER_NOT_EXPORTED）语义注册**运行时**广播接收器，
 * 并在旧系统上自动降级，**任何情况下都不会抛异常到调用方**。
 *
 * 【为什么需要它 · AOSP 与 androidx.core 源码依据】
 *  - API 33+：系统自带 `Context.RECEIVER_NOT_EXPORTED` 标志，ContextCompat 直接透传；
 *  - API ≤ 32：系统没有这个标志，ContextCompat 改用「本应用的 signature 级自定义权限」
 *    来模拟「只有我自己能发」：
 *      `ContextCompat.obtainAndCheckReceiverPermission()` 里拼出
 *      `<包名>.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`，
 *      并用 `PermissionChecker.checkSelfPermission()` 校验；未授予就直接
 *        `throw RuntimeException("Permission ... is required by your application " +
 *         "to receive broadcasts, please add it to your manifest")`。
 *
 * 这条权限本应由 androidx.core 的 AAR manifest 自动并入，但本工程曾为精简权限清单
 * 用 `tools:node="remove"` 把它剔除了，于是：
 *  - Android 13/14/15（API 33+）走系统 flags 分支，一切正常；
 *  - Android 12 及以下（API ≤ 32）走权限模拟分支 → 注册即抛 → 闪退。
 *  实测：OPPO PDCM00（Android 12 / SDK 31）点「模块」页必崩，
 *  因为 `PluginList` 组合时会调用 `DownloadListener` 完成注册。
 *
 * 现在 manifest 已保留该权限（见 AndroidManifest.xml 同名注释）；本函数再兜一层：
 * 万一权限因个别 ROM 定制、或后续又被误删而未授予，退化为普通注册，
 * 绝不让界面因为「注册一个广播」而崩溃。
 *
 * @return true 表示已按「不导出」语义注册成功；false 表示走了降级或两次都失败。
 */
internal fun Context.registerReceiverNotExportedCompat(
    receiver: BroadcastReceiver,
    filter: IntentFilter,
    tag: String = "AxterReceiver",
): Boolean {
    val strict = runCatching {
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }
    if (strict.isSuccess) return true

    Log.w(tag, "RECEIVER_NOT_EXPORTED 注册失败，降级为普通注册", strict.exceptionOrNull())
    return runCatching { registerReceiver(receiver, filter) }
        .onFailure { Log.w(tag, "普通注册同样失败，本次不接收该广播", it) }
        .isSuccess
}
