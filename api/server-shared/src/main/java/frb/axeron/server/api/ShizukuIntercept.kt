package frb.axeron.server.api

import android.content.Intent
import android.content.pm.PackageInfo
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import frb.axeron.server.Environment
import frb.axeron.server.ServerInfo
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuApplication
import moe.shizuku.server.IShizukuServiceConnection
import rikka.parcelablelist.ParcelableListSlice

interface ShizukuIntercept {

    /**
     * 【v1.6.5 · Shell API 统一强制点】二级 Binder（`IShizukuService`）的方法也要过策略判定：
     * 与一级网关同名方法走 `enforceCallingPermission(func)`。
     */
    fun enforceShellApi(func: String)

    /** 【v1.6.5】仅管理器可调用的二级方法（exit / attachUserService / getFlagsForUid …）。 */
    fun enforceManagerApi(func: String)

    fun getServerInfo(): ServerInfo
    fun transactRemote(data: Parcel, reply: Parcel?, flags: Int)
    fun checkPermission(permission: String?): Int
    fun newProcess(cmd: Array<out String?>?, env: Array<out String?>?, dir: String?): IRemoteProcess
    fun getEnvironment(envType: Int): Environment
    /**
     * 【v1.6.6】内部取环境，不做调用方权限判定。
     * 只供服务端自身实现（例如 Shizuku 兼容层的 newProcess 补默认环境）使用，
     * 不能直接暴露给客户端。
     */
    fun getEnvironmentInternal(envType: Int): Environment
    fun getSystemProperty(name: String?, defaultValue: String?): String
    fun setSystemProperty(name: String?, value: String?)
    fun addUserService(conn: IShizukuServiceConnection?, args: Bundle?): Int
    fun removeUserService(conn: IShizukuServiceConnection?, args: Bundle?): Int
    fun requestPermission(requestCode: Int)
    fun checkSelfPermission(): Boolean
    fun shouldShowRequestPermissionRationale(): Boolean
    fun attachApplication(application: IShizukuApplication?, args: Bundle?)
    fun enableShizukuService(bool: Boolean)
    fun attachUserService(binder: IBinder?, options: Bundle)
    fun dispatchPackageChanged(intent: Intent?)
    fun dispatchPermissionConfirmationResult(
        requestUid: Int,
        requestPid: Int,
        requestCode: Int,
        data: Bundle?
    )

    fun getFlagsForUid(uid: Int, mask: Int): Int
    fun updateFlagsForUid(uid: Int, mask: Int, value: Int)
    fun getApplications(userId: Int): ParcelableListSlice<PackageInfo?>
}
