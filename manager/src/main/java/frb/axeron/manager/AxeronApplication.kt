package frb.axeron.manager

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import coil.Coil
import coil.ImageLoader
import com.topjohnwu.superuser.Shell
import frb.axeron.Axerish
import frb.axeron.api.AxeronPluginService
import frb.axeron.api.core.AxeronSettings
import frb.axeron.api.core.Engine
import frb.axeron.manager.ui.util.createShellBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import me.zhanghai.android.appiconloader.coil.AppIconFetcher
import me.zhanghai.android.appiconloader.coil.AppIconKeyer
import okhttp3.Cache
import okhttp3.CertificatePinner
import okhttp3.OkHttpClient
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.File
import java.util.Locale

open class AxeronApplication : Engine() {
    companion object {
        lateinit var axeronApp: AxeronApplication

        init {
//            logd("ShizukuApplication", "init")
            // 【v1.9.0 闪退加固 — 高版本重点】
            // 本 init 会在**任何**访问 AxeronApplication 的进程里执行，包括
            // DeviceOwnerReceiver 在「DO 激活成功」瞬间被系统广播唤醒的后台进程。
            // 类初始化块里任何一步抛异常都会变成 ExceptionInInitializerError
            // → 进程当场闪退，现象正是用户反馈的「激活成功了，但界面突然闪退」。
            // 因此这里逐步隔离：失败只记录日志，绝不冒泡。
            runCatching { Axerish.initialize(BuildConfig.APPLICATION_ID) }
                .onFailure { android.util.Log.e("AxManager", "Axerish.initialize failed", it) }
            // 【v1.5.1】libsu 默认 builder 不在这里设置：`createShellBuilder` 要读用户
            // 选择的身份（AxeronSettings），而本 init 早于 `AxeronSettings.initialize`，
            // 读不到偏好会被当成 ADB 身份。设置动作已移到 attachBaseContext。

            if (Build.VERSION.SDK_INT >= 28) {
                runCatching { HiddenApiBypass.setHiddenApiExemptions("") }
                    .onFailure { android.util.Log.e("AxManager", "HiddenApiBypass failed", it) }
            }
            // 【v1.6.3 · DO API fail-closed】HiddenApiBypass 生效后再构造
            // 「事务码 → DPM 方法名」映射（需要反射隐藏类 IDevicePolicyManager$Stub），
            // 并记录映射是否可信（不可信时转发层按 fail-closed 处理）。
            runCatching {
                val ready = frb.axeron.manager.dhizuku.AxManagerDhizukuService.preloadMethodMap()
                android.util.Log.i("AxManager", "DPM method map ready=$ready")
            }.onFailure { android.util.Log.e("AxManager", "preloadMethodMap failed", it) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching { System.loadLibrary("adb") }
                    .onFailure { android.util.Log.e("AxManager", "loadLibrary(adb) failed", it) }
            }
        }
    }

    lateinit var okhttpClient: OkHttpClient

    override fun attachBaseContext(base: Context?) {
        super.attachBaseContext(base)
        axeronApp = this
        AxeronSettings.initialize(axeronApp)
        // 【v1.5.1】libsu 默认 builder 在这里设置：必须晚于 AxeronSettings.initialize，
        // 否则读不到用户选择的身份（见 companion init 里的说明）。
        runCatching {
            Shell.setDefaultBuilder(createShellBuilder())
            Shell.enableLegacyStderrRedirection = true
            Shell.enableVerboseLogging = BuildConfig.DEBUG
        }.onFailure { android.util.Log.e("AxManager", "Shell init failed", it) }
        // 【v1.4.6】把真实 applicationId 注入设备管理组件（修复 manages 变体
        // （frb.axerond.manages）下 DO 激活/解除/转移与 axeron-dpm 自我 DO 判定全部查错包的问题）
        runCatching { frb.axeron.manager.owner.DeviceOwnerState.init(this) }
        // 【v2.0.0】把 Application 注入 util 层，Root 探测（PackageManager 查管理器包名）
        // 在非 Compose / 非 Activity 上下文里也能工作，避免 util 反向依赖 app 层。
        runCatching { frb.axeron.manager.util.AxAppContextHolder.install(this) }
    }

    @SuppressLint("ResourceType")
    override fun onCreate() {
        super.onCreate()

        // 【v1.9.0 闪退定位 · 高版本】
        // 目的：让真机闪退后能拿到堆栈。
        // 现状：父类 Engine.onCreate 已注册全局处理器，但只把日志写 externalCacheDir/crash.log
        //       （路径 Android/data/<pkg>/cache/），普通用户几乎无法访问，也没有 UI 入口，
        //       所以「激活成功瞬间闪退」反馈发生时，我们手里没有任何堆栈可查。
        // 做法：**包装**（而不是替换）现有处理器 —— 崩溃时先补写一份到
        //       externalFilesDir/AxManagerD/logs/crash_<时间戳>.log（与运行日志同一可取出目录），
        //       然后把异常原样交回原处理器，CrashActivity/杀进程等既有行为完全不变。
        // 隔离性：只在 App 侧追加，不改 api 模块 Engine（公共路径）。
        runCatching {
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching {
                    val dir = File(getExternalFilesDir(null), "AxManagerD/logs")
                    if (dir.exists() || dir.mkdirs()) {
                        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                            .format(java.util.Date())
                        File(dir, "crash_$stamp.log").writeText(
                            "=== Crash at ${System.currentTimeMillis()} ===\n" +
                                    android.util.Log.getStackTraceString(throwable) + "\n"
                        )
                    }
                }
                if (previous != null) {
                    previous.uncaughtException(thread, throwable)
                } else {
                    android.os.Process.killProcess(android.os.Process.myPid())
                }
            }
        }

        val context = this
        val iconSize = resources.getDimensionPixelSize(android.R.dimen.app_icon_size)
        Coil.setImageLoader(
            ImageLoader.Builder(context)
                .components {
                    add(AppIconKeyer())
                    add(AppIconFetcher.Factory(iconSize, false, context))
                }
                .build()
        )


        okhttpClient =
            OkHttpClient.Builder().cache(Cache(File(cacheDir, "okhttp"), 10 * 1024 * 1024))
                // [harden] 证书固定(SPKI)：只作用于官方 AI 中转站域名，其它域名不受影响。
                // 故意不 pin 叶证书（Let's Encrypt 90 天轮换会直接打死客户端），
                // 而是 pin 当前链上的中间CA + ISRG 根，任一枚命中即通过。
                .certificatePinner(
                    CertificatePinner.Builder()
                        .add(
                            "ai-relay-9rw.pages.dev",
                            "sha256/brzvtCELCIZUo4sD/qPX0ccRtPsd3DY6RfmxpOU9oB4=",
                            "sha256/sCkq5UWXjg+7mKu9lMhhYF5bGLsy7VI/UNW3tccdR7w=",
                            "sha256/diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI="
                        )
                        .build()
                )
                // AI 推理（尤其 reasoning 模型）响应很慢，放宽读写超时，避免 10s 默认值截断请求
                .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
                .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                .addInterceptor { block ->
                    block.proceed(
                        block.request().newBuilder()
                            .header("User-Agent", "AxManager/${BuildConfig.VERSION_CODE}")
                            .header("Accept-Language", Locale.getDefault().toLanguageTag()).build()
                    )
                }.build()
        // 【R1】不再注入 AI 命令分析器：运行 / 启用前拦截分析已移除

        // 初始化运行时日志落盘（v1.3.1）：模块安装 / 特权路由 / 环境注入等关键
        // 链路日志，可在「设置 → 运行日志」中查看、复制与导出。
        runCatching { frb.axeron.api.AxeronRuntimeLog.init(context) }


        // 【v1.4.2 修复 · 「DO 显示已授权但没有任何功能」的启动兜底】
        //
        // 背景：非 ADB 直连激活时，setActiveAdmin 先于 setDeviceOwner 执行，
        // 系统那次 onEnabled 回调里 isDeviceOwnerApp 还是 false → grantPermissions
        // 全部落空；DO 设定后系统只发 ACTION_DEVICE_OWNER_CHANGED（隐式广播），
        // manifest receiver 收不到 ⇒ 后置初始化不会自己补上。
        //
        // 这里在每次冷启动时做一次「已经是 Owner 就补 sync」：
        //   · 对已经激活但权限没授上的用户，升级后重启 App 即可自愈，无需重新激活；
        //   · sync 内部会实时查询 DPM（queryIsOwner），不会因为静态缓存过期而误判；
        //   · grantPermissions 是幂等的（重复授予同一状态无副作用）。
        // 放到后台线程，避免 binder 调用拖慢冷启动。
        runCatching {
            val app = this
            Thread {
                try {
                    if (frb.axeron.manager.owner.DeviceOwnerState.queryIsOwner(app)) {
                        frb.axeron.manager.owner.DeviceOwnerState.sync(app)
                    }
                } catch (t: Throwable) {
                    android.util.Log.w("AxManager", "onCreate post-activation sync failed", t)
                }
            }.start()
        }.onFailure {
            android.util.Log.w("AxManager", "onCreate post-activation sync spawn failed", it)
        }

        // 【网络活动 · 域名记录】设备所有者下由「系统的网络日志」在后台记录 DNS：
        // 不建 VPN、不需要本应用常驻。冷启动时只要用户没关掉「网络活动监控」
        // 且本应用仍是 Owner，就把系统开关对齐一次；之后即使本应用被杀，
        // 系统仍会继续记录，并在攒满一批后回调 DeviceOwnerReceiver 落库。
        runCatching {
            val app = this
            Thread {
                try {
                    if (frb.axeron.manager.netmon.NetworkMonitorSettings.isEnabled(app) &&
                        frb.axeron.manager.owner.DeviceOwnerExt.isSelfOwner(app)
                    ) {
                        frb.axeron.manager.owner.DeviceOwnerExt.setNetworkLogging(app, true)
                    }
                } catch (t: Throwable) {
                    android.util.Log.w("AxManager", "network logging boot sync failed", t)
                }
            }.start()
        }.onFailure {
            android.util.Log.w("AxManager", "network logging boot hook spawn failed", it)
        }
        // 【方案22·B】启动兜底：已激活但 $AXERONBIN 缺脚本/库（Android 14+ 激活
        // 没走到 ensureScripts/ensureLibrary）时，冷启动补一次，不必等「激活」按钮或安装模块。
        runCatching {
            Thread {
                try {
                    if (runCatching { frb.axeron.api.Axeron.pingBinder() }.getOrDefault(false)) {
                        kotlinx.coroutines.runBlocking {
                            frb.axeron.api.AxeronPluginService.ensureBootstrap()
                        }
                    }
                } catch (t: Throwable) {
                    android.util.Log.w("AxManager", "startup ensureBootstrap failed", t)
                }
            }.start()
        }.onFailure {
            android.util.Log.w("AxManager", "startup ensureBootstrap spawn failed", it)
        }
        // 【v6.0 · Bug2】启动同步：挂载层 / 安全层的 prefs（界面状态）↔ 磁盘 marker（注入端唯一判据）
        // 对齐一次（幂等）：prefs 开着但 marker 缺失 → 补部署 + on；失败把 prefs 回置 false；
        // prefs 关着但 marker 还在 → off 清残留。只在 adb 模式执行（root 模式不动磁盘）。
        runCatching {
            val app = this
            Thread {
                try {
                    kotlinx.coroutines.runBlocking {
                        frb.axeron.manager.features.ModuleExecEnv.syncOnStartup(app)
                    }
                } catch (t: Throwable) {
                    android.util.Log.w("AxManager", "startup mount-layer sync failed", t)
                }
            }.start()
        }.onFailure {
            android.util.Log.w("AxManager", "startup mount-layer sync spawn failed", it)
        }
        // 【v6.1】切换工作模式（ADB / root / root-shell）后的模块停放：
        // 比对上次记录的工作模式与当前身份，不同 → 把当前身份下的非备份模块标成「待卸载·可恢复」。
        runCatching {
            val app = this
            Thread {
                try {
                    kotlinx.coroutines.runBlocking {
                        frb.axeron.manager.features.WorkModePark.onStartup(app)
                    }
                } catch (t: Throwable) {
                    android.util.Log.w("AxManager", "startup work-mode park failed", t)
                }
            }.start()
        }.onFailure {
            android.util.Log.w("AxManager", "startup work-mode park spawn failed", it)
        }
        // 【v1.6.4 · Shell API 授权管理】绑定到（新的）server 时全量重推 shell 策略：
        // 覆盖「冷启动 / server 重启 / 切换工作模式后重连」三种时机
        // （server 侧有自己的配置镜像，Manager 未启动时先按镜像判定）。
        runCatching {
            val app = this
            frb.axeron.api.Axeron.addBinderReceivedListenerSticky {
                Thread {
                    try {
                        frb.axeron.manager.shellapi.ShellPolicyStore.pushAll(app)
                    } catch (t: Throwable) {
                        android.util.Log.w("AxManager", "shell policy push failed", t)
                    }
                }.start()
            }
        }.onFailure {
            android.util.Log.w("AxManager", "shell policy push listener failed", it)
        }
    }
}