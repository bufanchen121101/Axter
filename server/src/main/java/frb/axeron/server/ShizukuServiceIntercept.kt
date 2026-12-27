package frb.axeron.server

import android.content.Intent
import android.content.pm.PackageInfo
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.Parcelable
import frb.axeron.server.api.ShizukuIntercept
import frb.axeron.server.util.Logger
import frb.axeron.server.util.OsUtils
import frb.axeron.server.util.UserHandleCompat
import frb.axeron.shared.AxeronApiConstant
import frb.axeron.shared.AxeronApiConstant.server.TYPE_ENV
import frb.axeron.shared.ShizukuApiConstant.ATTACH_APPLICATION_API_VERSION
import frb.axeron.shared.ShizukuApiConstant.ATTACH_APPLICATION_PACKAGE_NAME
import frb.axeron.shared.ShizukuApiConstant.BINDER_TRANSACTION_transact
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuApplication
import moe.shizuku.server.IShizukuService
import moe.shizuku.server.IShizukuServiceConnection
import rikka.hidden.compat.ActivityManagerApis
import rikka.hidden.compat.PackageManagerApis
import rikka.parcelablelist.ParcelableListSlice

class ShizukuServiceIntercept(val shizukuIntercept: ShizukuIntercept) : IShizukuService.Stub() {
    companion object {
        val LOGGER = Logger("ShizukuServiceIntercept")
    }

    override fun getVersion(): Int {
        // 【v1.6.5】二级 Binder 方法同样过统一强制点（NEGOTIATION 里的自检类未授权也放行）。
        shizukuIntercept.enforceShellApi("getVersion")
        return 13
    }

    override fun getUid(): Int {
        shizukuIntercept.enforceShellApi("getUid")
        // 【v1.6.5】直接取本进程自身身份，避免再绕一次 getServerInfo 的强制点（协商链路不能被连带拒绝）。
        return OsUtils.getUid()
    }

    override fun checkPermission(permission: String?): Int {
        // 【v1.6.5】二级 Binder 方法同样过统一强制点。
        shizukuIntercept.enforceShellApi("checkPermission")
        return shizukuIntercept.checkPermission(permission)
    }

    override fun newProcess(
        cmd: Array<out String?>?,
        env: Array<out String?>?,
        dir: String?
    ): IRemoteProcess {
        // 禁 `shell:newProcess` = 该软件完全不能执行 shell 命令。
        shizukuIntercept.enforceShellApi("newProcess")
        // 【v1.6.6】取默认环境属于内部实现，不能再走带权限判定的 getEnvironment；
        // 否则用户只禁 shell:getEnvironment 时，允许的 newProcess 也会被误拒。
        return shizukuIntercept.newProcess(
            cmd,
            env ?: shizukuIntercept.getEnvironmentInternal(TYPE_ENV).env,
            dir
        )
    }

    override fun getSELinuxContext(): String {
        shizukuIntercept.enforceShellApi("getSELinuxContext")
        // 同上：直接读本进程身份，避免二次强制。
        return OsUtils.getSELinuxContext()
    }

    override fun getSystemProperty(
        name: String?,
        defaultValue: String?
    ): String {
        shizukuIntercept.enforceShellApi("getSystemProperty")
        return shizukuIntercept.getSystemProperty(name, defaultValue)
    }

    override fun setSystemProperty(name: String?, value: String?) {
        shizukuIntercept.enforceShellApi("setSystemProperty")
        shizukuIntercept.setSystemProperty(name, value)
    }

    override fun addUserService(
        conn: IShizukuServiceConnection?,
        args: Bundle?
    ): Int {
        shizukuIntercept.enforceShellApi("addUserService")
        return shizukuIntercept.addUserService(conn, args)
    }

    override fun removeUserService(
        conn: IShizukuServiceConnection?,
        args: Bundle?
    ): Int {
        shizukuIntercept.enforceShellApi("removeUserService")
        return shizukuIntercept.removeUserService(conn, args)
    }

    override fun requestPermission(requestCode: Int) {
        // 协商类（NEGOTIATION）：未授权也放行，只受显式禁止约束。
        shizukuIntercept.enforceShellApi("requestPermission")
        return shizukuIntercept.requestPermission(requestCode)
    }

    override fun checkSelfPermission(): Boolean {
        shizukuIntercept.enforceShellApi("checkSelfPermission")
        return shizukuIntercept.checkSelfPermission()
    }

    override fun shouldShowRequestPermissionRationale(): Boolean {
        shizukuIntercept.enforceShellApi("shouldShowRequestPermissionRationale")
        return shizukuIntercept.shouldShowRequestPermissionRationale()
    }

    override fun attachApplication(
        application: IShizukuApplication?,
        args: Bundle?
    ) {
        shizukuIntercept.enforceShellApi("attachApplication")
        shizukuIntercept.attachApplication(application, args)
    }

    override fun exit() {
        // 仅管理器可调用（会关掉 shizuku 兼容服务并强杀单包进程）。
        shizukuIntercept.enforceManagerApi("exit")
        val callingUid = getCallingUid()
        val userId = UserHandleCompat.getUserId(callingUid)
        LOGGER.i("exit: CallingUid:%s, UserId:%s", callingUid, userId)
        val packages = PackageManagerApis.getPackagesForUidNoThrow(callingUid)
        shizukuIntercept.enableShizukuService(false)
        if (packages.size == 1) {
            LOGGER.i("exit: Force Stop %s", packages[0])
            ActivityManagerApis.forceStopPackageNoThrow(packages[0], userId)
        }
    }

    override fun attachUserService(binder: IBinder?, options: Bundle) {
        // 仅管理器可调用（MANAGER_ONLY）。
        shizukuIntercept.enforceManagerApi("attachUserService")
        shizukuIntercept.attachUserService(binder, options)
    }

    override fun dispatchPackageChanged(intent: Intent?) {
        shizukuIntercept.enforceManagerApi("dispatchPackageChanged")
        shizukuIntercept.dispatchPackageChanged(intent)
    }

    override fun isHidden(uid: Int): Boolean {
        shizukuIntercept.enforceManagerApi("isHidden")
        return false
    }

    override fun dispatchPermissionConfirmationResult(
        requestUid: Int,
        requestPid: Int,
        requestCode: Int,
        data: Bundle?
    ) {
        shizukuIntercept.enforceManagerApi("dispatchPermissionConfirmationResult")
        shizukuIntercept.dispatchPermissionConfirmationResult(requestUid, requestPid, requestCode, data)
    }

    override fun getFlagsForUid(uid: Int, mask: Int): Int {
        shizukuIntercept.enforceManagerApi("getFlagsForUid")
        return shizukuIntercept.getFlagsForUid(uid, mask)
    }

    override fun updateFlagsForUid(uid: Int, mask: Int, value: Int) {
        shizukuIntercept.enforceManagerApi("updateFlagsForUid")
        shizukuIntercept.updateFlagsForUid(uid, mask, value)
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        when (code) {
            ServerConstants.BINDER_TRANSACTION_getApplications -> {
                data.enforceInterface(AxeronApiConstant.server.SHIZUKU_BINDER_DESCRIPTOR)
                val userId = data.readInt()
                val result: ParcelableListSlice<PackageInfo?> = shizukuIntercept.getApplications(userId)
                reply!!.writeNoException()
                result.writeToParcel(reply, Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
                return true
            }
            BINDER_TRANSACTION_transact -> {
                data.enforceInterface(AxeronApiConstant.server.SHIZUKU_BINDER_DESCRIPTOR)
                shizukuIntercept.transactRemote(data, reply, flags)
                return true
            }
            14 -> {
                data.enforceInterface(AxeronApiConstant.server.SHIZUKU_BINDER_DESCRIPTOR)
                val binder = data.readStrongBinder()
                val packageName = data.readString()
                val args = Bundle()
                args.putString(ATTACH_APPLICATION_PACKAGE_NAME, packageName)
                args.putInt(ATTACH_APPLICATION_API_VERSION, -1)
                attachApplication(IShizukuApplication.Stub.asInterface(binder), args)
                reply!!.writeNoException()
                return true
            }
            else -> return super.onTransact(code, data, reply, flags)
        }
    }
}
