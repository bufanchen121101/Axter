package frb.axeron.manager.features.linkmount

import android.content.Context
import frb.axeron.api.AxeronPluginService
import frb.axeron.manager.features.shimmount.ShimMount
import frb.axeron.server.PluginInfo

/**
 * LinkMount：把模块以「符号链接挂载」的方式安装。
 *
 * ## 名词
 *
 * 本机的 shell 没有 `CAP_SYS_ADMIN`（`CapEff=0`），`mount --bind` 直接失败，
 * 所以这里的"挂载"=**符号链接替换**：
 *  - 模块目录本身搬到 `.../axeron/linkmount/mods/<dirId>`，
 *    原位置 `plugins/<dirId>` 留一条 symlink（server 的 `File.isDirectory()` 会跟随）；
 *  - 模块若带 `mount/manifest`，引擎再按 manifest 把模块文件链接到系统路径。
 *
 * ## 状态机
 *
 * ```
 * 关闭  --开启-->  全部模块标 remove（界面显示"已卸载" + 右下角「恢复」）
 *                        |点「恢复」
 *                        v
 *                   pack + mount（真正走挂载方式安装）
 * 开启中 --卸载-->  先 unmount 还原系统，再 unpack 搬回原位，最后交给原卸载流程
 * 开启中 --关闭-->  全部 unmount + unpack + 清 remove（不提示重新安装）
 * ```
 */
object LinkMount {

    private const val PREF = "linkmount"
    private const val KEY_ENABLED = "enabled"

    /** 一次操作的结果。message 用于界面提示，null 表示不需要提示。 */
    data class Outcome(val ok: Boolean, val message: String? = null)

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    private fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    /** 开关是否可用（只用 adb / shell 工作模式）。 */
    fun isSupported(): Boolean = LinkMountEngine.isSupported()

    /**
     * 打开 LinkMount：把所有模块标记为「已卸载」。
     *
     * 这里**不搬目录**——搬目录（pack）放到用户点卡片右下角「恢复」时做，
     * 这样"已卸载"是纯粹的视觉状态，任何时刻关掉开关都不会有半搬的中间态。
     */
    suspend fun enable(context: Context, plugins: List<PluginInfo>): Outcome {
        if (!isSupported()) {
            return Outcome(
                false,
                LinkMountEngine.unsupportedReason() ?: "LinkMount 仅支持 adb(shell) 工作模式"
            )
        }
        // 【互斥】LinkMount 与 ShimMount 不能同时开启：另一个开着时直接拒绝打开。
        if (ShimMount.isEnabled(context)) {
            return Outcome(false, "ShimMount 已开启，请先关闭 ShimMount 再打开 LinkMount")
        }
        LinkMountEngine.ensureDeployed(context).exceptionOrNull()?.let {
            return Outcome(false, it.message ?: "引擎部署失败")
        }

        var done = 0
        var failed = 0
        plugins.forEach { plugin ->
            if (plugin.backup) return@forEach
            val ok = runCatching {
                AxeronPluginService.uninstallPlugin(plugin.dirId, false)
            }.getOrDefault(false)
            if (ok) done++ else failed++
        }
        setEnabled(context, true)
        val msg = buildString {
            append("已开启 LinkMount：")
            append(done)
            append(" 个模块转为已卸载")
            if (failed > 0) append("，").append(failed).append(" 个标记失败")
            append("。点模块卡片右下角「恢复」即按挂载方式重新安装。")
        }
        return Outcome(true, msg)
    }

    /**
     * 关闭 LinkMount：全部还原并搬回默认模块目录。
     *
     * 对每个模块：unmount（还原系统改动）→ unpack（目录搬回）→ 清 remove 标记，
     * 全程不需要用户再点任何"重新安装"。
     */
    suspend fun disable(context: Context, plugins: List<PluginInfo>): Outcome {
        // 自愈：引擎若被清理掉，unpack 会全部失败；这里先确保部署（失败也不阻断流程）
        LinkMountEngine.ensureDeployed(context)
        var moved = 0
        var failed = 0
        plugins.forEach { plugin ->
            if (plugin.backup) return@forEach
            // 没挂载/没搬过的模块这几步都会幂等跳过，不用判断状态
            // 【v4】unmount 失败（账本里还有没还原成功的条目）不能再当成功：
            // 系统改动还没回去就把开关关掉，之后就没有入口再重试了。
            val unmounted = LinkMountEngine.run("unmount", plugin.dirId)
            val unpacked = LinkMountEngine.run(
                "unpack", plugin.dirId, LinkMountEngine.pluginPath(plugin.dirId)
            ).isSuccess
            val restored = runCatching {
                AxeronPluginService.restorePlugin(plugin.dirId, false)
            }.getOrDefault(false)
            if (unmounted.isSuccess && unpacked && restored) moved++ else failed++
        }
        // 【v4】中途失败不关开关：保留开启状态，用户才能再点一次「关闭」重试没还原完的模块。
        if (failed == 0) setEnabled(context, false)
        val msg = buildString {
            if (failed == 0) append("已关闭 LinkMount：") else append("关闭 LinkMount 未完成：")
            append(moved)
            append(" 个模块已回到默认模块目录")
            if (failed > 0) append("，").append(failed).append(" 个未还原成功（开关保持开启，可重试）")
        }
        return Outcome(true, msg)
    }

    /**
     * 点模块卡片右下角「恢复」。
     *
     * LinkMount 开启时走挂载方式安装：pack（搬目录 + 留链接）→ payload 有 manifest 才 mount
     * → 最后清掉 remove 标记让模块回到可用状态。
     */
    suspend fun restore(context: Context, plugin: PluginInfo): Outcome {
        if (!isEnabled(context)) {
            val ok = runCatching {
                AxeronPluginService.restorePlugin(plugin.dirId, plugin.backup)
            }.getOrDefault(false)
            return Outcome(ok, if (ok) null else "恢复失败")
        }
        if (plugin.backup) {
            // 备份目录里的模块暂不参与挂载
            val ok = runCatching {
                AxeronPluginService.restorePlugin(plugin.dirId, true)
            }.getOrDefault(false)
            return Outcome(ok, if (ok) null else "恢复失败")
        }
        if (!isSupported()) {
            return Outcome(
                false,
                LinkMountEngine.unsupportedReason() ?: "LinkMount 仅支持 adb(shell) 工作模式"
            )
        }
        LinkMountEngine.ensureDeployed(context).exceptionOrNull()?.let {
            return Outcome(false, it.message ?: "引擎部署失败")
        }

        val packed = LinkMountEngine.run(
            "pack", plugin.dirId, LinkMountEngine.pluginPath(plugin.dirId)
        )
        if (packed.isFailure) {
            return Outcome(false, "搬入挂载目录失败：" + (packed.exceptionOrNull()?.message ?: ""))
        }
        if (LinkMountEngine.hasPayload(plugin.dirId)) {
            // 【v4】挂载前先 verify：src 缺失 / 目录不可写 / 建不了链接 / 残留 .axmorig
            // 都会在 verify 里报出来；不通过就不去 mount，避免挂到一半留下半套账本。
            // 已挂载（ledger 在）时不 verify：verify 会把挂载态必然存在的 .axmorig
            // 误报成冲突，而 mount 自己会幂等 skip。
            val state = LinkMountEngine.run("check", plugin.dirId).getOrNull().orEmpty()
            val alreadyMounted = state.lineSequence().any { it.trim() == "MOUNTED" }
            if (!alreadyMounted) {
                val verified = LinkMountEngine.run("verify", plugin.dirId)
                if (verified.isFailure) {
                    return Outcome(
                        false,
                        "挂载前检查未通过：" + (verified.exceptionOrNull()?.message ?: "") +
                                "（模块已搬到挂载目录，可修正后重试）"
                    )
                }
            }
            val mounted = LinkMountEngine.run("mount", plugin.dirId, timeoutMs = 60_000L)
            if (mounted.isFailure) {
                return Outcome(
                    false,
                    "挂载失败：" + (mounted.exceptionOrNull()?.message ?: "") +
                            "（模块已搬到挂载目录，可修正后重试）"
                )
            }
        }
        val cleared = runCatching {
            AxeronPluginService.restorePlugin(plugin.dirId, false)
        }.getOrDefault(false)
        if (!cleared) return Outcome(false, "清除卸载标记失败")
        return Outcome(true, plugin.prop.name + " 已按 LinkMount 方式安装")
    }

    /**
     * 卸载前的还原（挂载中卸载必须第一步）。
     *
     * 只做「还原系统改动 + 把模块目录搬回原位」，不删除任何东西；
     * 后面照常走原来的 uninstallPlugin / igniter 删除流程。
     */
    suspend fun beforeUninstall(context: Context, plugin: PluginInfo): Outcome {
        if (plugin.backup) return Outcome(true)
        // 引擎可能被外部清理掉；这里先自愈部署，避免后面误判成"还原失败"而卡住卸载。
        LinkMountEngine.ensureDeployed(context)

        // 【修复】不再只看开关。
        // 开关中途被关掉、或换版本后 SharedPreferences 丢失时，模块目录仍在挂载区、
        // 账本也还在；旧写法直接 return，卸载只删掉 plugins 里那条 symlink，
        // 真目录与账本全部留成"幽灵模块"（本机实测过）。
        // 现在看引擎实况：PACKED=真目录在挂载区，LEDGER=还有账本没还原。
        val state = LinkMountEngine.run("check", plugin.dirId).getOrNull().orEmpty()
        val packed = state.lineSequence().any { it.trim() == "PACKED" }
        val hasLedger = state.lineSequence().any { it.trim() == "LEDGER" || it.trim() == "PM_LEDGER" }
        if (!isEnabled(context) && !packed && !hasLedger) return Outcome(true)

        // 没挂载过也没搬过时，两步都是幂等 skip
        // 【v4】unmount 失败（账本里还有没还原成功的条目）必须阻断卸载：
        // 卸载删掉模块后，系统改动（链接 / settings）就再也找不到还原信息了。
        val unmounted = LinkMountEngine.run("unmount", plugin.dirId)
        if (unmounted.isFailure) {
            return Outcome(
                false,
                "还原系统改动失败：" + (unmounted.exceptionOrNull()?.message ?: "")
            )
        }
        val unpacked = LinkMountEngine.run(
            "unpack", plugin.dirId, LinkMountEngine.pluginPath(plugin.dirId)
        )
        if (unpacked.isFailure) {
            // 只有"真目录确实还留在挂载区"才算必须阻断；
            // 引擎缺失等原因导致的失败不能拦住卸载。
            val still = LinkMountEngine.run("check", plugin.dirId).getOrNull().orEmpty()
            if (still.lineSequence().any { it.trim() == "PACKED" } || LinkMountEngine.isLinked(plugin.dirId)) {
                return Outcome(
                    false,
                    "还原模块目录失败：" + (unpacked.exceptionOrNull()?.message ?: "")
                )
            }
        }
        return Outcome(true)
    }

    /**
     * 新模块安装完成后的接入动作（LinkMount 开启时）。
     *
     * 用户口径：「以后安装也都如此」——装完直接进挂载目录，不需要再点恢复。
     */
    suspend fun afterInstall(context: Context, dirId: String): Outcome {
        if (!isEnabled(context) || dirId.isBlank()) return Outcome(true)
        if (!isSupported()) return Outcome(true)
        LinkMountEngine.ensureDeployed(context).exceptionOrNull()?.let {
            return Outcome(false, it.message ?: "引擎部署失败")
        }
        val packed = LinkMountEngine.run(
            "pack", dirId, LinkMountEngine.pluginPath(dirId)
        )
        if (packed.isFailure) {
            return Outcome(false, "搬入挂载目录失败：" + (packed.exceptionOrNull()?.message ?: ""))
        }
        if (LinkMountEngine.hasPayload(dirId)) {
            // 【v4】mount 失败（fail>0 时引擎返回 1）要如实上报，不能再吞掉当成成功。
            val mounted = LinkMountEngine.run("mount", dirId, timeoutMs = 60_000L)
            if (mounted.isFailure) {
                return Outcome(
                    false,
                    "挂载失败：" + (mounted.exceptionOrNull()?.message ?: "") +
                            "（模块已搬到挂载目录，可修正后重试）"
                )
            }
        }
        return Outcome(true)
    }

    /**
     * 补齐：把「还留在默认模块目录」的模块搬进挂载目录。
     *
     * 调用点有两处：
     *  - Flash.kt：安装成功后**立即**调用（装完即进挂载目录并 mount，不用等界面刷新）；
     *  - Plugin.kt：回到模块列表页、且模块数量变大时兜底再同步一次。
     *
     * 只用一次 shell 批量判断 `[ -L ]`，避免每个模块一次 IPC。
     */
    suspend fun syncInstalled(context: Context, plugins: List<PluginInfo>): Outcome {
        if (!isEnabled(context) || !isSupported()) return Outcome(true)
        // 【语义】只补齐「界面上可见（没标 remove）」的模块。
        // 开启 LinkMount 时全部模块会被标 remove 变成"已卸载"；如果这里不过滤，
        // 只要再装一个新模块触发一次同步，那些"已卸载"的模块就会被顺手搬进挂载区并挂载，
        // 界面显示已卸载、系统改动却生效 —— 状态直接反了。
        val ids = plugins
            .filter { !it.backup && !it.remove && it.dirId.isNotBlank() }
            .map { it.dirId }
        if (ids.isEmpty()) return Outcome(true)
        LinkMountEngine.ensureDeployed(context).exceptionOrNull()?.let {
            return Outcome(false, it.message ?: "引擎部署失败")
        }
        val check = buildString {
            append("for d in ")
            append(ids.joinToString(" ") { LinkMountEngine.quoteForShell(it) })
            append("; do p=")
            append(LinkMountEngine.quoteForShell(LinkMountEngine.pluginDir()))
            append("/\$d; ")
            append("if [ -L \"\$p\" ]; then echo \"\$d LINKED\"; ")
            append("else echo \"\$d REAL\"; fi; done")
        }
        val out = LinkMountEngine.shell(check).getOrNull() ?: return Outcome(false, "状态检查失败")
        val pending = out.lineSequence()
            .map { it.trim() }
            .filter { it.endsWith(" REAL") }
            .map { it.removeSuffix(" REAL") }
            .filter { it.isNotBlank() }
            .toList()
        if (pending.isEmpty()) return Outcome(true)
        var failed = 0
        pending.forEach { dirId ->
            val packed = LinkMountEngine.run(
                "pack", dirId, LinkMountEngine.pluginPath(dirId)
            ).isSuccess
            if (!packed) {
                failed++
                return@forEach
            }
            if (LinkMountEngine.hasPayload(dirId)) {
                // 【v4】mount 失败要计数上报，不能再忽略。
                val mounted = LinkMountEngine.run("mount", dirId, timeoutMs = 60_000L)
                if (mounted.isFailure) {
                    failed++
                    return@forEach
                }
            }
        }
        return if (failed == 0) Outcome(true)
        else Outcome(false, "有 $failed 个模块未能搬入或挂载")
    }

    /** 查询某模块的引擎状态（PACKED/UNPACKED、MOUNTED/IDLE、HAS_PAYLOAD/NO_PAYLOAD）。 */
    suspend fun status(dirId: String): String? =
        LinkMountEngine.run("check", dirId).getOrNull()?.trim()
}