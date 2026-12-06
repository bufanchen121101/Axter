package frb.axeron.manager.ui.util

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Environment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import frb.axeron.manager.AxeronApplication.Companion.axeronApp
import frb.axeron.manager.ui.util.module.LatestVersionInfo
import frb.axeron.manager.util.registerReceiverNotExportedCompat
import okhttp3.Request
import org.json.JSONObject

/**
 * @author weishu
 * @date 2023/6/22.
 */
@SuppressLint("Range")
fun download(
    context: Context,
    url: String,
    fileName: String,
    description: String,
    onDownloaded: (Uri) -> Unit = {},
    onDownloading: () -> Unit = {}
) {
    val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    val query = DownloadManager.Query()
    query.setFilterByStatus(DownloadManager.STATUS_RUNNING or DownloadManager.STATUS_PAUSED or DownloadManager.STATUS_PENDING)
    downloadManager.query(query).use { cursor ->
        while (cursor.moveToNext()) {
            val uri = cursor.getString(cursor.getColumnIndex(DownloadManager.COLUMN_URI))
            val localUri = cursor.getString(cursor.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI))
            val status = cursor.getInt(cursor.getColumnIndex(DownloadManager.COLUMN_STATUS))
            val columnTitle = cursor.getString(cursor.getColumnIndex(DownloadManager.COLUMN_TITLE))
            if (url == uri || fileName == columnTitle) {
                if (status == DownloadManager.STATUS_RUNNING || status == DownloadManager.STATUS_PENDING) {
                    onDownloading()
                    return
                } else if (status == DownloadManager.STATUS_SUCCESSFUL) {
                    onDownloaded(Uri.parse(localUri))
                    return
                }
            }
        }
    }

    val request = DownloadManager.Request(Uri.parse(url))
        .setDestinationInExternalPublicDir(
            Environment.DIRECTORY_DOWNLOADS,
            fileName
        )
        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        .setMimeType("application/zip")
        .setTitle(fileName)
        .setDescription(description)

    downloadManager.enqueue(request)
}

fun checkNewVersion(): LatestVersionInfo {
    // Next version updates
    val url = "https://api.github.com/repos/bufanchen121101/Axter/releases/latest"
    // default null value if failed
    val defaultValue = LatestVersionInfo()
    runCatching {
        axeronApp.okhttpClient.newCall(Request.Builder().url(url).build()).execute()
            .use { response ->
                if (!response.isSuccessful) {
                    return defaultValue
                }
                val body = response.body?.string() ?: return defaultValue
                val json = JSONObject(body)
                val changelog = json.optString("body")

                val assets = json.getJSONArray("assets")
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    val name = asset.getString("name")
                    if (!name.endsWith(".apk")) {
                        continue
                    }

                    val regex = Regex("v(.+?)_(\\d+)-")
                    val matchResult = regex.find(name) ?: continue
                    matchResult.groupValues[1]
                    val versionCode = matchResult.groupValues[2].toInt()
                    val downloadUrl = asset.getString("browser_download_url")

                    return LatestVersionInfo(
                        versionCode,
                        downloadUrl,
                        changelog
                    )
                }

            }
    }
    return defaultValue
}

@Composable
fun DownloadListener(context: Context, onDownloaded: (Uri) -> Unit) {
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            @SuppressLint("Range")
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == DownloadManager.ACTION_DOWNLOAD_COMPLETE) {
                    val id = intent.getLongExtra(
                        DownloadManager.EXTRA_DOWNLOAD_ID, -1
                    )
                    val query = DownloadManager.Query().setFilterById(id)
                    val downloadManager =
                        context?.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    // 【修复】原实现拿到 cursor 后既不 use 也不 close，每次下载完成都会
                    // 泄漏一个 CursorWindow（logcat 里的 "CursorWindow finalized without
                    // being closed"），多下几次后查询会开始失败（-28 / 窗口耗尽）。
                    downloadManager.query(query)?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val status = cursor.getInt(
                                cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                            )
                            if (status == DownloadManager.STATUS_SUCCESSFUL) {
                                val uri = cursor.getString(
                                    cursor.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
                                )
                                onDownloaded(Uri.parse(uri))
                            }
                        }
                    }
                }
            }
        }
        // 【v1.6.5 修复 · Android 12 点「模块」页必闪退】
        // 旧写法是直接 ContextCompat.registerReceiver(..., RECEIVER_NOT_EXPORTED)：
        //   API ≤ 32 上 ContextCompat 用「<包名>.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION」
        //   这条 signature 权限来模拟「不导出」，注册前会校验它是否已授予；
        //   本工程清单曾用 tools:node="remove" 把该权限剔除，于是注册时直接抛
        //     RuntimeException: Permission ... is required by your application
        //     to receive broadcasts, please add it to your manifest
        //   而 `PluginList` 组合时就会走到这里 → 一进模块页就崩（OPPO PDCM00/Android12 实测）。
        // 改用安全封装：优先保持「不导出」语义（依然能收到系统发的下载完成广播，
        // 且第三方应用无法伪造），万一权限缺失则降级为普通注册，绝不再让界面崩溃。
        context.registerReceiverNotExportedCompat(
            receiver,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            tag = "Downloader"
        )
        onDispose {
            // 注册失败（含降级也失败）时 unregisterReceiver 会抛 IllegalArgumentException，
            // 在 Compose 的 onDispose 中抛出会直接把界面带崩，必须吞掉。
            runCatching { context.unregisterReceiver(receiver) }
        }
    }
}
