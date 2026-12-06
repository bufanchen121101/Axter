package frb.axeron.manager.appmgr

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import frb.axeron.api.AxeronRuntimeLog
import frb.axeron.manager.ai.PrivilegedShell
import java.lang.reflect.Proxy
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 用 **shell（uid 2000）身份** 调系统接口删掉指定应用的缓存。
 *
 * ## 为什么不用 `pm clear --cache-only`
 *
 * 历史版本在 ADB 档直接放弃，理由写的是「这条命令会卡死」。本机（vivo A13，
 * 系统补丁 2026-01）实测确认了这句话是真的：
 *
 *  - 普通应用、系统应用、先 `am force-stop` 再清 —— **全部** 40 秒以上无返回；
 *  - 同一台机器上 `pm trim-caches` **秒回 `rc=0`**，说明 installd 正常、
 *    也没有锁被占住（否则它会被同一个 install lock 拦住）。
 *
 * 两条合起来只有一个解释：服务端其实已经把缓存删完了，**挂住的是 `pm` 这个
 * 一次性进程在等 `IPackageDataObserver` 回调**。所以「卡死」不是能力问题，
 * 是调用方式问题 —— 用一次性 `pm` 就必然踩到。
 *
 * ## 所以照 AppManager 的做法
 *
 * AppManager 的 `ClearCacheAction` 最终只做一件事（源码：
 * `actions/ClearCacheAction.java` → `compat/PackageManagerCompat.java`）：
 *
 * ```
 * IPackageManager.deleteApplicationCacheFilesAsUser(packageName, userId, observer)
 * ```
 *
 * 它的调用方是常驻的特权进程，回调能正常回到自己进程，因此不会挂。这里把同一个
 * binder 经 Shizuku 包成 **shell 身份**、在**本进程的 worker 线程**上调用，
 * 并加一个有界等待：超时只如实报告，绝不拖住界面。
 *
 * ## 边界
 *
 *  - 只做「清缓存」，不碰应用数据（`clearApplicationUserData` 会连登录态一起清）。
 *  - 只有在 Shizuku 已运行且已授权时才可用；否则 [isAvailable] 为 false，
 *    调用方应如实说明并改用 root 档或外部缓存兜底。
 */
object ShellCacheCleaner {

    private const val TAG = "ShellCacheCleaner"

    /** `IPackageDataObserver.onRemoveCompleted` 的事务号（AIDL 第一个方法，常量 1）。 */
    private val TRANSACTION_ON_REMOVE_COMPLETED: Int = IBinder.FIRST_CALL_TRANSACTION

    /** Shizuku 通道是否可用（已运行 + 已授权）。 */
    fun isAvailable(): Boolean = runCatching {
        PrivilegedShell.isShizukuAlive() && PrivilegedShell.isShizukuGranted()
    }.getOrDefault(false)

    /**
     * 清 [pkg] 在当前用户下的缓存。
     *
     * @param userId 目标用户（本应用所在用户，通常是 0）
     * @param timeoutMs 有界等待；超时不会抛异常，只返回 `ok=false` + 原因
     * @return [Result.ok] 为真表示系统确认已清理
     */
    fun clear(pkg: String, userId: Int, timeoutMs: Long): Result {
        if (!isAvailable()) {
            return Result(false, "Shizuku 未运行或未授权")
        }
        val task = FutureTask<Boolean>(
            Callable<Boolean> {
                val binder = rikka.shizuku.SystemServiceHelper.getSystemService("package")
                    ?: throw IllegalStateException("拿不到 package 服务")
                // 关键：包一层 Shizuku，让 system_server 看到的调用方是 shell(2000)。
                val wrapped = rikka.shizuku.ShizukuBinderWrapper(binder)
                val pm = Class.forName("android.content.pm.IPackageManager\$Stub")
                    .getMethod("asInterface", IBinder::class.java)
                    .invoke(null, wrapped)
                    ?: throw IllegalStateException("IPackageManager.asInterface 失败")
                val methods = pm.javaClass.methods.filter {
                    it.name == "deleteApplicationCacheFilesAsUser"
                }
                // 观察者必须给一个真实对象：部分 ROM 的实现不判空，传 null 会 NPE。
                // 造不出来就直接失败 —— 宁可报错，也不要把 null 塞进 system_server。
                val observer = newObserver()
                    ?: throw IllegalStateException("无法构造 IPackageDataObserver")
                // Android 7+ 是 3 参 (pkg, userId, observer)；更老的实现是 2 参。
                val three = methods.firstOrNull { it.parameterTypes.size == 3 }
                val two = methods.firstOrNull { it.parameterTypes.size == 2 }
                val ret = when {
                    three != null -> {
                        three.isAccessible = true
                        three.invoke(pm, pkg, userId, observer)
                    }

                    two != null -> {
                        two.isAccessible = true
                        two.invoke(pm, pkg, observer)
                    }

                    else -> throw IllegalStateException("系统没有 deleteApplicationCacheFilesAsUser")
                }
                // 标准实现返回 boolean；个别 ROM 返回 void，此时以「没有抛异常」为成功。
                (ret as? Boolean) ?: true
            }
        )
        val worker = Thread(task, "axter-clear-cache").apply { isDaemon = true }
        worker.start()
        return try {
            val ok = task.get(timeoutMs, TimeUnit.MILLISECONDS)
            AxeronRuntimeLog.i(TAG, "clear pkg=$pkg ok=$ok")
            if (ok) Result(true, "系统已清理该应用缓存") else Result(false, "系统返回失败")
        } catch (e: TimeoutException) {
            // 不取消、不 join：binder 调用可能被 ROM 卡住，让它自生自灭即可，
            // 界面拿到的是「没结果」，而不是一个转不完的圈。
            AxeronRuntimeLog.i(TAG, "clear pkg=$pkg timeout ${timeoutMs}ms")
            Result(false, "系统 ${timeoutMs}ms 内没有返回结果")
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            AxeronRuntimeLog.i(TAG, "clear pkg=$pkg failed: ${cause.message}")
            Result(false, cause.message ?: cause.javaClass.simpleName)
        }
    }

    /** 一次清缓存的结果。 */
    data class Result(val ok: Boolean, val detail: String)

    /**
     * 造一个 `IPackageDataObserver` 的代理：`asBinder()` 返回我们自己的 [Binder]，
     * 回调 `onRemoveCompleted(String, boolean)` 直接忽略（真实结果取方法返回值）。
     */
    private fun newObserver(): Any? = runCatching {
        val iface = Class.forName("android.content.pm.IPackageDataObserver")
        val binder = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
                if (code == TRANSACTION_ON_REMOVE_COMPLETED) {
                    // onRemoveCompleted(packageName, succeeded)：结果不用读，直接吃掉。
                    true
                } else {
                    super.onTransact(code, data, reply, flags)
                }
        }
        Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, method, _ ->
            when (method.name) {
                "asBinder" -> binder
                "hashCode" -> System.identityHashCode(binder)
                "equals" -> false
                "toString" -> "AxterCacheObserver"
                else -> null
            }
        }
    }.getOrNull()
}
