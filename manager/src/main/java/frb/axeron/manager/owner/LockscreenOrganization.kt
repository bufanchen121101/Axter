package frb.axeron.manager.owner

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import frb.axeron.api.core.AxeronSettings

/**
 * 锁屏「此设备归 XX 所有」的**组织名称**设置（方案 A：纯 API，不 root）。
 *
 * 背景（AOSP 结论）：
 * - SystemUI 锁屏托管提示来自资源字符串：
 *     do_disclosure_with_name = "This device belongs to %s"   (%s = 组织名)
 *     do_disclosure_generic   = "This device belongs to your organization"（无组织名时的兜底）
 * - 「This device belongs to your organization」整句是 SystemUI 硬编码，只要
 *   isDeviceManaged() 为真就**无条件显示**，纯 API 无法删除整句。
 * - 唯一能改这句里「XX」的 API 是 [DevicePolicyManager.setOrganizationName]（API 24/26+）。
 *   因此本功能的语义是「自定义组织名」，而非「隐藏提示」。
 *
 * 设计原则：本文件自包含，读写走 [AxeronSettings.getPreferences]，
 * 不修改 [AxeronSettings] / 其他公共类，避免污染公共路径。
 */
object LockscreenOrganization {

    private const val KEY_ENABLED = "lockscreen_org_enabled"
    private const val KEY_NAME = "lockscreen_org_name"
    private const val KEY_COLLAPSED = "lockscreen_org_editor_collapsed"

    /** 是否启用自定义组织名。 */
    fun isEnabled(): Boolean =
        AxeronSettings.getPreferences().getBoolean(KEY_ENABLED, false)

    fun setEnabled(enabled: Boolean) {
        AxeronSettings.getPreferences().edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    /** 用户自定义的组织名（未设置时返回空串）。 */
    fun getName(): String =
        AxeronSettings.getPreferences().getString(KEY_NAME, "") ?: ""

    fun setName(name: String) {
        AxeronSettings.getPreferences().edit().putString(KEY_NAME, name).apply()
    }

    /**
     * 【1.5.0】名称输入区是否处于折叠状态。
     *
     * 默认 true（收起）：这块输入框平时用不到，一直展开会让设置项变得又高又空。
     * 折叠状态要持久化，否则每次进设置页都重新展开，等于白折叠。
     */
    fun isEditorCollapsed(): Boolean =
        AxeronSettings.getPreferences().getBoolean(KEY_COLLAPSED, true)

    fun setEditorCollapsed(collapsed: Boolean) {
        AxeronSettings.getPreferences().edit().putBoolean(KEY_COLLAPSED, collapsed).apply()
    }

    /**
     * 读取**系统里当前生效**的组织名（[DevicePolicyManager.getOrganizationName]）。
     *
     * 拿不到 DPM（未激活 DO / 也没有 Dhizuku 转发）时返回 null。
     * 调用方必须把 null 与「空串」区分开：null = 读不到，不能据此判断「不一致」，
     * 否则会在没有权限的设备上反复做无效写入。
     */
    fun getSystemName(context: Context): String? {
        val dpm = resolveDpm(context) ?: return null
        val admin = resolveAdmin(context)
        // getOrganizationName 的返回类型是 CharSequence?，本方法对外约定 String?，
        // 必须显式 toString()（CI 实测：不加会报 Return type mismatch）。
        return runCatching { (dpm.getOrganizationName(admin) ?: "").toString() }.getOrNull()
    }

    /**
     * 【1.5.0 · 每次打开软件时自检】把系统里的组织名纠正回用户设定的名称。
     *
     * 需求原话：「每次打开软件时检查名称是否为填入的那个名称，如果不是，则自动设置成那个名称」。
     * 这里的「那个名称」= 用户在输入框里保存过的名称（[KEY_NAME]），不是写死的常量 ——
     * 用户自己改名字后自检要跟着改，不能反过来把用户的设置覆盖成默认值。
     *
     * 需要纠正的典型场景：
     *   · 系统重启 / DPM 重建后组织名丢失；
     *   · 被别的设备管理工具（Dhizuku、其它 DO App）改掉；
     *   · 上次点「应用」时 DO 恰好不可用，写系统那一步实际没成功。
     *
     * @return null = 无需处理（没启用 / 没填名称 / 读不到 DPM / 本来就一致）；
     *         否则返回 [apply] 的结果，调用方可用于提示。
     */
    fun ensureSynced(context: Context): Pair<Boolean, String>? {
        if (!isEnabled()) return null
        val target = getName().trim()
        if (target.isEmpty()) return null
        val current = getSystemName(context) ?: return null
        if (current == target) return null
        return apply(context, target)
    }

    /**
     * 把当前配置写入系统：调用 [DevicePolicyManager.setOrganizationName]。
     *
     * @return Pair(是否成功, 说明文案)
     */
    fun apply(context: Context, name: String = getName()): Pair<Boolean, String> {
        val dpm = resolveDpm(context)
            ?: return false to "未检测到设备所有者（需先激活 Device Owner）"
        val admin = resolveAdmin(context)
        return try {
            dpm.setOrganizationName(admin, name)
            if (name.isBlank()) {
                true to "已清除组织名（锁屏将回退为系统默认文案）"
            } else {
                true to "组织名已设为「$name」"
            }
        } catch (e: Exception) {
            false to "设置失败：${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** 优先使用本进程内真实 DPM（自身即 Owner），否则回落 Dhizuku 转发。 */
    private fun resolveDpm(context: Context): DevicePolicyManager? {
        val sysDpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        if (sysDpm != null) {
            val pkg = DeviceOwnerState.admin.packageName
            val selfIsOwner =
                runCatching { sysDpm.isDeviceOwnerApp(pkg) }.getOrDefault(false) ||
                        runCatching { sysDpm.isProfileOwnerApp(pkg) }.getOrDefault(false)
            if (selfIsOwner) return sysDpm
        }
        return DeviceOwnerPrivilege.getDeviceOwnerDpm(context)
    }

    private fun resolveAdmin(context: Context): ComponentName =
        DeviceOwnerPrivilege.ownerComponent() ?: DeviceOwnerState.admin
}
