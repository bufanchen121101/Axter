package frb.axeron.manager.features.shimmount

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import frb.axeron.api.AxeronPluginService
import frb.axeron.manager.features.linkmount.LinkMount
import frb.axeron.manager.features.linkmount.LinkMountEngine
import frb.axeron.manager.features.security.Security
import frb.axeron.server.PluginInfo
import frb.axeron.shared.AxeronApiConstant
import java.io.IOException

/**
 * ShimMount：LD_PRELOAD 前缀映射式"挂载"（严格照 `VFS映射/` 方案，无账本）。
 *
 * ## 与 LinkMount 的区别
 *
 * - LinkMount 用符号链接改系统路径，要求目标目录可写、文件系统支持链接
 *  （`/system` 只读，`/sdcard` 是 FUSE 禁链），因此很多模块根本挂不上去；
 * - ShimMount 不写系统分区、不动磁盘上的原文件：把「系统路径」前缀映射到
 *  「模块目录里的文件」，进程读/写该路径时自动落到模块文件。
 *
 * ## 恢复（方案 §RESTORE：删规则即恢复）
 *
 * 状态只有纯文本规则：`$BASE/shimmount/map.txt`（VFS）+ `binder.txt`（命令层），
 * 以及开关标记 `$BASE/shimmount/enabled`。
 * 关闭/卸载 = `shimmount off`（删标记 + 删规则 + 删命令层），或 `shimmount del <id>`；
 * 没有备份、没有账本、没有残留。规则文件一删，注入端读不到规则，立即回真实行为。
 *
 * ## 开关门控
 *
 * 没打开这个功能时（`enabled` 不存在）引擎不落 bin、不写规则，运行时也不注入
 * 任何环境变量 —— 与方案「不开启就没有任何效果」一致。
 *
 * ## 两层注入（方案原文）
 *
 * - VFS 层：`LD_PRELOAD=libaxmmap.so` + `AXM_MAP=map.txt`，规则 `<目标> <替换>`；
 * - 命令层：`PATH=bin:$PATH` + `AXM_BINDER_MAP=binder.txt`，只伪造
 * `settings get/list` 与 `pm list`，未命中一律 `exec /system/bin/cmd`。
 *
 * ## 对模块的要求：零
 *
 * 规则全部来自模块自己的 `mount/manifest`（或 `manifest`）与 `binder.txt`，
 * 模块一行都不用改。
 */
object ShimMount {

    private const val TAG = "ShimMount"
    private const val PREF = "shimmount"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_SO_NAME = "so_name"
    private const val KEY_SO_ARCH = "so_arch"

    /** 引擎里的 ShimMount 目录（与 axm 引擎保持一致）。 */
    val DIR: String get() = LinkMountEngine.BASE + "/shimmount"

    val SO_PATH: String get() = "$DIR/libaxmmap.so"

    val MAP_PATH: String get() = "$DIR/map.txt"

    /** ShimMount 专用模块目录：开启时模块真实文件在这里，与默认模块目录完全分开。 */
    val MODULES_DIR: String get() = "$DIR/modules"

    /** 命令层（settings / pm / cmd 伪造）的 PATH 目录与规则表。 */
    val BIN_DIR: String get() = "$DIR/bin"

    val BINDER_PATH: String get() = "$DIR/binder.txt"

    /** 一次操作的结果。 */
    data class Outcome(val ok: Boolean, val message: String? = null)

    /** 内置架构。 */
    data class Arch(val id: String, val label: String, val asset: String)

    val BUILTIN: List<Arch> = listOf(
        // 安卓手机 SoC（骁龙 / 天玑 / 麒麟 / Exynos / Tensor）都是 ARM64 → 同一个 ABI，一套 .so 通用
        Arch("arm64-v8a", "ARM64（arm64-v8a · 骁龙/天玑/麒麟/Exynos/Tensor）", "shimmount/libaxmmap-arm64-v8a.so"),
        Arch("armeabi-v7a", "ARM32（armeabi-v7a · 老骁龙/联发科 32 位）", "shimmount/libaxmmap-armeabi-v7a.so"),
        Arch("x86_64", "x86_64（模拟器 / ChromeOS）", "shimmount/libaxmmap-x86_64.so")
    )

    fun isSupported(): Boolean = LinkMountEngine.isSupported()

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)
    private fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    /**
     * 【v6.0 · Bug2】【v6.1 · Bug1】注入端判据：磁盘标记 `$DIR/enabled` + 关键文件（libaxmmap.so / shimmount.sh）都在。
     *
     * App 的 uid 进不去 shell 的 user_de 目录（700），只能借 shell 通道 stat。
     *
     * 【v6.1 · Bug1】三态返回值：
     *  - null  = 通道不可用 / 命令失败（状态未知，调用方不得据此改写界面状态）；
     *  - true  = 就绪（标记与关键文件都在）；
     *  - false = 通道可用但标记/文件缺失。
     */
    private suspend fun markerReady(): Boolean? {
        val q = { s: String -> LinkMountEngine.quoteForShell(s) }
        val cmd = "if [ -f " + q("$DIR/enabled") + " ] && [ -f " + q(SO_PATH) +
                " ] && [ -f " + q(ShimMountEngine.ENGINE) + " ]; then echo SM_READY; fi"
        val r = LinkMountEngine.shell(cmd, 8_000L)
        if (r.isFailure) return null
        return (r.getOrNull() ?: "").contains("SM_READY")
    }

    /**
     * 【v6.0 · Bug2】注入端统一判定：
     * prefs（界面状态）+ marker + 关键文件 + isSupported() 同时成立才算生效。
     *
     * UI 侧仍用 [isEnabled]；root 模式下 [isSupported] 为 false → 不注入。
     */
    suspend fun isActive(context: Context): Boolean =
        isSupported() && isEnabled(context) && markerReady() == true

    /**
     * 【v6.0 · Bug2】【v6.1 · Bug1】启动同步：prefs（界面状态）↔ 磁盘 marker（注入端唯一判据）对齐，幂等。
     *
     *  - 通道不可用（markerReady 返回 null）→ 不改 prefs，直接返回（下次再同步）；
     *  - prefs = true 但 marker / 关键文件缺失 → 重新部署引擎并 `on`；失败只记日志、不回置 prefs
     *    （避免把「通道暂时失败」当成「用户关了」导致开关被误关）；
     *  - prefs = false 但 marker 还在 → 跑 `off` 清残留（旧版本 / 清数据留下的），失败直接删标记兜底。
     * root 模式（isSupported = false）不动磁盘，返回 false。
     */
    suspend fun syncSwitchWithMarker(context: Context): Boolean {
        if (!isSupported()) return false
        val enabled = isEnabled(context)
        val ready = markerReady()
        if (ready == null) {
            Log.w(TAG, "syncSwitchWithMarker: shell channel unavailable, keep prefs")
            return false
        }
        if (enabled) {
            if (ready) return true
            val deployed = runCatching { ShimMountEngine.ensureDeployed(context) }.getOrNull()
            if (deployed == null || deployed.isFailure) {
                Log.w(TAG, "syncSwitchWithMarker: deploy failed, keep prefs")
                return false
            }
            val on = runCatching { ShimMountEngine.run("on") }.getOrNull()
            if (on == null || on.isFailure) {
                Log.w(TAG, "syncSwitchWithMarker: on failed, keep prefs")
                return false
            }
            // 库缺失时 `on` 也会落标记，但注入端判据含 libaxmmap.so → 这里只记日志，不回置 prefs。
            if (markerReady() != true) {
                Log.w(TAG, "syncSwitchWithMarker: marker not ready after on, keep prefs")
                return false
            }
            return true
        }
        if (ready) {
            runCatching { ShimMountEngine.run("off") }
            if (markerReady() == true) {
                val q = { s: String -> LinkMountEngine.quoteForShell(s) }
                runCatching { LinkMountEngine.shell("rm -f " + q("$DIR/enabled"), 8_000L) }
            }
        }
        return false
    }


    /** 当前选中的 .so 名称（null = 尚未选择）。 */
    fun selectedName(context: Context): String? =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY_SO_NAME, null)?.takeIf { it.isNotBlank() }

    /** 当前选中的架构 id（内置）；导入的自定义库返回 "custom"。 */
    fun selectedArch(context: Context): String? =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY_SO_ARCH, null)?.takeIf { it.isNotBlank() }

    private fun rememberSelection(context: Context, name: String, arch: String?) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(KEY_SO_NAME, name)
            .putString(KEY_SO_ARCH, arch ?: "custom")
            .apply()
    }

    /** 设备首选 ABI。 */
    fun deviceAbi(): String {
        val abis = Build.SUPPORTED_ABIS
        val hit = abis.firstOrNull { a -> BUILTIN.any { it.id == a } }
        return hit ?: abis.firstOrNull() ?: Build.CPU_ABI ?: "arm64-v8a"
    }

    /**
     * App 侧的「是否已选过库」。
     *
     * 【重要】不能用 `File(SO_PATH).exists()` 判断：引擎目录 `$BASE/linkmount` 是
     * `drwx------ shell shell`（700），App 的 uid 连目录都进不去，stat 永远 false，
     * 表现就是「设置里选完了，模块页开关还是灰的」。
     * 所以这里只看持久化的选择记录；真实是否落地由 [verifyReady] 走 shell 去问引擎。
     */
    fun isReady(context: Context): Boolean = selectedName(context) != null

    /** 权威判定：让引擎自己报告库在不在（`SO_READY`）。 */
    suspend fun verifyReady(): Boolean =
        ShimMountEngine.run("status").getOrNull().orEmpty().contains("SO_READY")

    /** 只看真实链接目标，不依赖开关：这个模块是否由 ShimMount 独立目录管理。 */
    suspend fun owns(dirId: String): Boolean {
        if (dirId.isBlank() || !isSupported()) return false
        val check = buildString {
            append("p=").append(LinkMountEngine.quoteForShell(LinkMountEngine.pluginPath(dirId))).append("; ")
            append("want=").append(LinkMountEngine.quoteForShell("$MODULES_DIR/$dirId")).append("; ")
            append("if [ -L \"\$p\" ] && [ \"\$(readlink \"\$p\" 2>/dev/null)\" = \"\$want\" ]; then echo OWNED; fi")
        }
        return LinkMountEngine.shell(check).getOrNull()
            ?.lineSequence()?.any { it.trim() == "OWNED" } == true
    }

    /**
     * 运行时注入用的环境前缀。
     *
     * 不在这里 stat 库文件（同 [isReady] 的原因）；调用方已按开关状态过滤，
     * 库真的缺失时 `LD_PRELOAD` 会被 bionic 静默忽略，等价于不注入。
     *
     * 【方案口径 · 每模块独立规则表】方案中每个模块的规则就在自己的
     * `mods/<id>/map.txt` / `mods/<id>/binder.txt`，注入的 `AXM_MAP` 指向它。
     * 这里对应 `rules/<id>.map` / `rules/<id>.binder`：只注入本模块那份，
     * 文件不存在就是空规则 —— 绝不退回合并表，避免跨模块串味。
     */
    fun envPrefix(dirId: String? = null): String {
        val so = LinkMountEngine.quoteForShell(SO_PATH)
        val map = LinkMountEngine.quoteForShell(MAP_PATH)
        val bin = LinkMountEngine.quoteForShell(BIN_DIR)
        val binder = LinkMountEngine.quoteForShell(BINDER_PATH)
        var s = "export LD_PRELOAD=$so; export AXM_WRITE=real; "
        if (!dirId.isNullOrBlank()) {
            val mmap = LinkMountEngine.quoteForShell("$DIR/rules/$dirId.map")
            val mbinder = LinkMountEngine.quoteForShell("$DIR/rules/$dirId.binder")
            s += "export AXM_MAP=$mmap; export AXM_BINDER_MAP=$mbinder; "
        } else {
            s += "export AXM_MAP=$map; export AXM_BINDER_MAP=$binder; "
        }
        s += "export PATH=$bin:\$PATH; "
        // AXM_ID：模块脚本里的 `settings put/delete` 由命令层改写进本模块的 binder 规则，
        // 不写 system_server；卸载删规则即回真值。
        if (!dirId.isNullOrBlank()) {
            val id = LinkMountEngine.quoteForShell(dirId)
            val rules = LinkMountEngine.quoteForShell("$DIR/rules")
            val engine = LinkMountEngine.quoteForShell(ShimMountEngine.ENGINE)
            s += "export AXM_ID=$id; export AXM_RULES=$rules; export AXM_ENGINE=$engine; "
        }
        return s
    }

    // ---------------------------------------------------------------- .so 部署

    /**
     * 把选定的 .so 落地到引擎目录。
     *
     * 【Android 14+ 缺组 shell】不再经 `Android/data` 暂存（缺 ext_data_rw/sdcard_rw
     * 的 shell 读不到）：字节直接经 **stdin 管道**喂给引擎的 `so-stdin`，
     * 由 shell 自己写到 `$BASE/shimmount/libaxmmap.so`，权限无关。
     */
    private suspend fun deploySo(context: Context, bytes: ByteArray, name: String, arch: String?): Outcome {
        if (bytes.isEmpty()) return Outcome(false, "库文件为空")
        ShimMountEngine.ensureDeployed(context).exceptionOrNull()?.let {
            return Outcome(false, it.message ?: "引擎部署失败")
        }
        val r = ShimMountEngine.runStdin(bytes, "so-stdin", bytes.size.toString())
        return if (r.isSuccess) {
            rememberSelection(context, name, arch)
            Outcome(true, "已选择 $name")
        } else {
            Outcome(false, "库部署失败：" + (r.exceptionOrNull()?.message ?: ""))
        }
    }

    /** 选择某个内置架构。 */
    suspend fun applyBuiltin(context: Context, archId: String): Outcome {
        val arch = BUILTIN.firstOrNull { it.id == archId }
            ?: return Outcome(false, "未知架构：$archId")
        val bytes = runCatching {
            context.assets.open(arch.asset).use { it.readBytes() }
        }.getOrNull()
        if (bytes == null || bytes.isEmpty()) return Outcome(false, "读取内置库失败：文件缺失或为空")
        return deploySo(context, bytes, arch.label, arch.id)
    }

    /** 自动适配：按设备首选 ABI 选内置库。 */
    suspend fun autoSelect(context: Context): Outcome {
        val abi = deviceAbi()
        val arch = BUILTIN.firstOrNull { it.id == abi }
            ?: return Outcome(false, "设备架构 $abi 没有对应的内置库，请手动导入")
        return applyBuiltin(context, arch.id)
    }

    /** 导入用户自选的 .so（SAF Uri）。 */
    suspend fun importSo(context: Context, uri: Uri): Outcome {
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw IOException("无法读取所选文件")
        }.getOrElse { return Outcome(false, "导入失败：" + (it.message ?: "")) }
        if (bytes.isEmpty()) return Outcome(false, "导入失败：文件为空")
        val name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "导入的库"
        return deploySo(context, bytes, name, null)
    }

    /** 引擎状态（SO_READY/MAP_READY/rules/modules）。 */
    suspend fun status(context: Context): String {
        ShimMountEngine.ensureDeployed(context)
        // 顺手做一次历史迁移：旧版本把模块搬进 modules/ 并留符号链接，这里搬回原位。
        // 迁移只是「链接 → 真目录」，不改任何规则；失败也不影响状态查询。
        runCatching { ShimMountEngine.run("migrate") }
        return ShimMountEngine.run("status").getOrNull()?.trim().orEmpty()
    }

    /** 全格式指令映射 + 恢复自测，返回逐行结果。 */
    suspend fun selfTest(context: Context): Result<List<String>> {
        ShimMountEngine.ensureDeployed(context).exceptionOrNull()?.let {
            return Result.failure(IOException(it.message ?: "引擎部署失败"))
        }
        val r = ShimMountEngine.run("test", timeoutMs = 120_000L)
        val lines = r.getOrElse {
            return Result.failure(IOException(it.message ?: "自测执行失败"))
        }.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        return Result.success(lines)
    }

    // ---------------------------------------------------------------- 开关

    /**
     * 打开 ShimMount：**立刻**把现有模块逐个按映射方式安装（搬目录 + 生成规则 + merge）。
     *
     * 【修复】旧实现只是把所有模块标记成「已卸载」，再提示用户一个个点「恢复」——
     * 结果就是用户看到的「开关开了，但模块根本没进挂载目录、也没按映射方式安装」。
     * 现在开启即安装，逐个结果汇总，失败会明确报出来。
     */
    suspend fun enable(context: Context, plugins: List<PluginInfo>): Outcome {
        if (!isSupported()) return Outcome(false, "ShimMount 仅支持 adb(shell) 工作模式")
        // 【互斥】LinkMount 与 ShimMount 不能同时开启：另一个开着时直接拒绝打开。
        if (LinkMount.isEnabled(context)) {
            return Outcome(false, "LinkMount 已开启，请先关闭 LinkMount 再打开 ShimMount")
        }
        // 【顺序】先部署引擎再问状态：分离后 shimmount.sh 是独立文件，
        // 升级后首次运行前设备上还没有它，先 verifyReady 会误报 SO_MISSING。
        ShimMountEngine.ensureDeployed(context).exceptionOrNull()?.let {
            return Outcome(false, it.message ?: "引擎部署失败")
        }
        if (!verifyReady()) return Outcome(false, "请先在 设置 → 挂载 里选择 .so（引擎报告 SO_MISSING）")
        // 先落开关：用户点了「开启」就算开启，单个模块失败不改变这个事实
        setEnabled(context, true)
        // 引擎侧开关标记（$SM/enabled）：只有它存在，引擎才落命令层、运行时才注入。
        // 没打开这个功能时引擎什么都不做 —— 这是方案「没开启就没有效果」的落点。
        val on = ShimMountEngine.run("on")
        if (on.isFailure) {
            setEnabled(context, false)
            return Outcome(
                false,
                "打开 ShimMount 失败：" + (on.exceptionOrNull()?.message ?: "引擎拒绝")
            )
        }
        var done = 0
        var failed = 0
        val failedIds = ArrayList<String>()
        plugins.forEach { plugin ->
            // 备份安装（plugins_backup）与已经标记卸载的模块不参与映射
            if (plugin.backup || plugin.remove || plugin.dirId.isBlank()) return@forEach
            if (installOne(plugin.dirId)) {
                done++
            } else {
                failed++
                failedIds += plugin.dirId
            }
        }
        Log.i(TAG, "enable: installed=$done failed=$failed")
        val msg = buildString {
            append("已开启 ShimMount：")
            append(done)
            append(" 个模块已按映射方式安装")
            if (failed > 0) {
                append("，").append(failed).append(" 个失败（")
                append(failedIds.take(3).joinToString("、"))
                if (failedIds.size > 3) append(" 等")
                append("）")
            }
        }
        return Outcome(failed == 0, msg)
    }

    /** 关掉 ShimMount：逐个按 VFS 方案恢复（删规则 + 真实目录搬回默认模块目录）。 */
    suspend fun disable(context: Context, plugins: List<PluginInfo>): Outcome {
        ShimMountEngine.ensureDeployed(context)
        var moved = 0
        var failed = 0
        plugins.forEach { plugin ->
            if (plugin.backup || plugin.dirId.isBlank()) return@forEach
            // 已标记卸载的模块：只清规则，不搬目录（它马上要被真正删掉）
            if (plugin.remove) {
                ShimMountEngine.run("del", plugin.dirId)
                return@forEach
            }
            if (restoreOne(plugin.dirId)) moved++ else failed++
        }
        // 关掉引擎开关：删标记 → 删命令层 → 删所有规则与合并表。
        // 这一步就是方案里的「恢复」：注入端读不到规则，立即回到真实行为。
        val off = ShimMountEngine.run("off")
        if (off.isFailure) {
            Log.w(TAG, "disable: shimmount off failed: " + (off.exceptionOrNull()?.message ?: ""))
        }
        setEnabled(context, false)
        val msg = buildString {
            append("已关闭 ShimMount：")
            append(moved)
            append(" 个模块已回到默认模块目录")
            if (failed > 0) append("，").append(failed).append(" 个需要手动检查")
            if (off.isFailure) append("；引擎清理失败，请重试")
        }
        return Outcome(off.isSuccess, msg)
    }

    /**
     * 「按映射方式安装一个模块」= 引擎 `shimmount install` 一条命令完成：
     * 真实目录搬进 [MODULES_DIR]（独立目录，与未开启时的默认模块目录不同）→
     * 默认目录留符号链接（服务靠它枚举模块）→ 生成 `rules/<id>.map` → 重建 `map.txt`。
     *
     * 安装完成（afterInstall）、开启开关（enable）、补齐（syncInstalled）、
     * 卡片「恢复」（restore）四条路共用这一条命令，不再各写一遍。
     */
    private suspend fun installOne(dirId: String): Boolean {
        val r = ShimMountEngine.run("install", dirId, LinkMountEngine.pluginPath(dirId))
        if (r.isFailure) {
            Log.w(TAG, "installOne $dirId failed: " + (r.exceptionOrNull()?.message ?: ""))
            return false
        }
        Log.i(TAG, "installOne ok $dirId -> " + r.getOrNull().orEmpty().trim())
        return true
    }

    /** 回查必须明确读到 NO_RULE；命令失败或空输出都不能当作恢复成功。 */
    private suspend fun rulesCleared(dirId: String): Boolean {
        val r = ShimMountEngine.run("has", dirId)
        return r.isSuccess && r.getOrNull().orEmpty()
            .lineSequence().any { it.trim() == "NO_RULE" }
    }

    /** VFS 原生恢复：删规则并重建生效表，不搬目录、不碰 LinkMount。 */
    private suspend fun detachOne(dirId: String): Boolean {
        val r = ShimMountEngine.run("del", dirId)
        if (r.isFailure) {
            Log.w(TAG, "detachOne $dirId failed: " + (r.exceptionOrNull()?.message ?: ""))
            return false
        }
        if (!rulesCleared(dirId)) {
            Log.w(TAG, "detachOne $dirId: unable to confirm NO_RULE")
            return false
        }
        return true
    }

    /**
     * 关闭开关时使用：先撤映射，再把真实目录搬回默认模块目录，因为模块仍需保留。
     * 卸载不走这里，避免一次毫无必要且可能失败的来回搬移。
     */
    private suspend fun restoreOne(dirId: String): Boolean {
        val r = ShimMountEngine.run("restore", dirId, LinkMountEngine.pluginPath(dirId))
        if (r.isFailure) {
            Log.w(TAG, "restoreOne $dirId failed: " + (r.exceptionOrNull()?.message ?: ""))
            return false
        }
        if (!rulesCleared(dirId)) {
            Log.w(TAG, "restoreOne $dirId: unable to confirm NO_RULE")
            return false
        }
        return true
    }

    /** Igniter 已停服务并执行卸载脚本后，再确认独立目录与链接均已清除。 */
    suspend fun purgeAfterUninstall(dirId: String): Outcome {
        val r = ShimMountEngine.run("purge", dirId, LinkMountEngine.pluginPath(dirId))
        return if (r.isSuccess) {
            Log.i(TAG, "purgeAfterUninstall $dirId: " + r.getOrNull().orEmpty().trim())
            Outcome(true)
        } else {
            Outcome(false, "清理 ShimMount 模块目录失败：" + (r.exceptionOrNull()?.message ?: ""))
        }
    }

    /** 模块卡片右下角「恢复」：搬进挂载目录 + 生成映射规则 + 合并生效。 */
    suspend fun restore(context: Context, plugin: PluginInfo): Outcome {
        if (!isEnabled(context)) {
            val ok = runCatching {
                AxeronPluginService.restorePlugin(plugin.dirId, plugin.backup)
            }.getOrDefault(false)
            return Outcome(ok, if (ok) null else "恢复失败")
        }
        if (plugin.backup) {
            val ok = runCatching {
                AxeronPluginService.restorePlugin(plugin.dirId, true)
            }.getOrDefault(false)
            return Outcome(ok, if (ok) null else "恢复失败")
        }
        if (!isSupported()) return Outcome(false, "ShimMount 仅支持 adb(shell) 工作模式")
        ShimMountEngine.ensureDeployed(context).exceptionOrNull()?.let {
            return Outcome(false, it.message ?: "引擎部署失败")
        }
        if (!verifyReady()) return Outcome(false, "请先在 设置 → 挂载 里选择 .so")

        if (!installOne(plugin.dirId)) {
            return Outcome(false, "按映射方式安装失败：" + plugin.dirId + "（详见日志 ShimMount）")
        }
        val cleared = runCatching {
            AxeronPluginService.restorePlugin(plugin.dirId, false)
        }.getOrDefault(false)
        if (!cleared) return Outcome(false, "清除卸载标记失败")
        // 【方案24·C】恢复映射后重跑安装脚本，让安装期的 settings/pm/文件效果回来。
        val pluginPath = LinkMountEngine.pluginPath(plugin.dirId)
        val hasScript = LinkMountEngine.shell(
            "test -f " + LinkMountEngine.quoteForShell("$pluginPath/customize.sh") + " && echo YES"
        ).getOrNull().orEmpty().contains("YES")
        if (hasScript) {
            rerunInstallScript(context, plugin.dirId).onFailure { t ->
                return Outcome(false, "映射已恢复，但安装脚本执行失败：" + (t.message ?: ""))
            }
            return Outcome(true, plugin.prop.name + " 已按 ShimMount 方式安装（已重跑安装脚本）")
        }
        return Outcome(true, plugin.prop.name + " 已按 ShimMount 方式安装")
    }

    /**
     * 【方案24·C】重跑模块的 customize.sh（卡片「恢复」后调用）。
     *
     * 执行环境与 functions.sh 安装期子进程同构：先 source functions.sh（拿 ui_print / abort 等），
     * 再 source customize.sh；LD_PRELOAD / AXM_WRITE=real / AXM_MAP / AXM_BINDER_MAP /
     * PATH / AXM_ID / AXM_RULES / AXM_ENGINE 由 [envPrefix] 提供，写出的文件/设置
     * 会进注入层并记入 files/<id>.list，卸载时可还原。
     */
    private suspend fun rerunInstallScript(context: Context, dirId: String): Result<String> {
        val q = { s: String -> LinkMountEngine.quoteForShell(s) }
        val pluginDir = LinkMountEngine.pluginPath(dirId)
        val fn = AxeronPluginService.AXERONBIN + "/functions.sh"
        val ver = runCatching {
            AxeronApiConstant.server.VERSION_CODE.toString()
        }.getOrDefault("0")
        val cmd = buildString {
            append(envPrefix(dirId))
            // 【1.6.0 · 全局安全设置】重跑安装脚本等同「安装期 customize」注入点：
            // 安全层开时追加安全 bin 前缀（排 PATH 最前），关时追加空串。
            append(Security.envPrefixOrEmpty(context))
            append("export AXERONDIR=").append(q(AxeronPluginService.AXERONDIR)).append("; ")
            append("export AXERONBIN=").append(q(AxeronPluginService.AXERONBIN)).append("; ")
            append("export AXERONVER=").append(q(ver)).append("; ")
            append("export BUSYBOX=").append(q(AxeronPluginService.BUSYBOX)).append("; ")
            append("export MODPATH=").append(q(pluginDir)).append("; ")
            append("export MODID=").append(q(dirId)).append("; ")
            append("export MODROOT=").append(q(LinkMountEngine.pluginDir())).append("; ")
            append("export TMPDIR=/data/local/tmp; ")
            append("cd ").append(q(pluginDir)).append("; ")
            append("/system/bin/sh -c '. \"\$1\"; . \"\$2\"' sh ")
            append(q(fn)).append(" ").append(q("$pluginDir/customize.sh"))
        }
        return LinkMountEngine.shell(cmd, 120_000L)
    }

    /**
     * 卸载前只做 VFS 原生恢复：删规则、重建生效表并确认 NO_RULE。
     *
     * 不再把目录搬回默认位置：接下来 Igniter 会先停服务、执行 uninstall.sh，
     * 最后由 `shimmount purge` 直接删除独立目录及其链接。关闭开关才需要 restoreOne 搬回。
     * 不看开关状态，开关记录丢失时也同样清理残留规则。
     */
    suspend fun beforeUninstall(context: Context, plugin: PluginInfo): Outcome {
        val id = plugin.dirId
        if (id.isBlank()) return Outcome(true)
        ShimMountEngine.ensureDeployed(context).exceptionOrNull()?.let {
            return Outcome(false, "引擎部署失败：" + (it.message ?: ""))
        }
        Log.i(TAG, "beforeUninstall detach $id backup=${plugin.backup}")
        if (!detachOne(id)) {
            return Outcome(false, "卸载前停用 VFS 映射失败：$id（详见日志 ShimMount）")
        }
        return Outcome(true)
    }

    /**
     * 安装完成后的接入：装完即进挂载目录并生成映射。
     *
     * 【修复】旧写法在 `!isEnabled` / `!verifyReady()` 时**静默 return true**：
     * 装完模块既没搬进挂载区、也没生成规则，界面上不给任何提示——
     * 这正是「模块压根没安装到挂载目录里」的来源。现在失败一律带原因返回并写日志。
     */
    suspend fun afterInstall(context: Context, dirId: String): Outcome {
        if (dirId.isBlank()) return Outcome(false, "模块 id 为空")
        if (!isSupported()) return Outcome(false, "ShimMount 仅支持 adb(shell) 工作模式")
        if (!isEnabled(context)) return Outcome(false, "ShimMount 未开启")
        ShimMountEngine.ensureDeployed(context).exceptionOrNull()?.let {
            return Outcome(false, it.message ?: "引擎部署失败")
        }
        if (!verifyReady()) return Outcome(false, "请在 设置 → 挂载 里选择 .so（引擎报告 SO_MISSING）")
        val ok = installOne(dirId)
        Log.i(TAG, "afterInstall $dirId -> $ok")
        return if (ok) Outcome(true, "$dirId 已按映射方式安装")
        else Outcome(false, "按映射方式安装失败：$dirId（详见日志 ShimMount）")
    }

    /** 补齐：把仍留在默认目录的可见模块搬进挂载目录并生成规则。 */
    suspend fun syncInstalled(context: Context, plugins: List<PluginInfo>): Outcome {
        if (!isEnabled(context)) return Outcome(false, "ShimMount 未开启")
        if (!isSupported()) return Outcome(false, "ShimMount 仅支持 adb(shell) 工作模式")
        ShimMountEngine.ensureDeployed(context).exceptionOrNull()?.let {
            return Outcome(false, it.message ?: "引擎部署失败")
        }
        if (!verifyReady()) return Outcome(false, "请在 设置 → 挂载 里选择 .so（引擎报告 SO_MISSING）")
        val ids = plugins
            .filter { !it.backup && !it.remove && it.dirId.isNotBlank() }
            .map { it.dirId }
        if (ids.isEmpty()) return Outcome(true, "没有需要补齐的模块")
        // 判定「还没按新口径装好」有两种：
        //   REAL    —— 默认目录里是真目录（未开启时装的老模块 / 刚装的新模块）
        //   MIGRATE —— 是符号链接，但指向旧版共用目录 mods/，需要迁到独立 modules/
        val rulesQ = LinkMountEngine.quoteForShell("$DIR/rules")
        val check = buildString {
            append("want=").append(LinkMountEngine.quoteForShell(MODULES_DIR)).append("; ")
            append("for d in ")
            append(ids.joinToString(" ") { LinkMountEngine.quoteForShell(it) })
            append("; do p=")
            append(LinkMountEngine.quoteForShell(LinkMountEngine.pluginDir()))
            append("/\$d; ")
            append("if [ -L \"\$p\" ]; then ")
            append("if [ \"\$(readlink \"\$p\")\" = \"\$want/\$d\" ]; then echo \"\$d LINKED\"; ")
            append("else echo \"\$d MIGRATE\"; fi; ")
            // 【2026-12-15 修复】规则已存在 = 已按映射方式装好，不再重跑 install。
            // 否则 install → sm_install → sm_add 会在模块没有 binder.txt 时
            // rm -f rules/<id>.binder，把 customize.sh 刚影子写出来的规则删掉
            // → 卸载时无规则可删 → settings 真值不变（「卸载后不恢复」）。
            append("else if [ -f ").append(rulesQ).append("/\$d.map ] || [ -f ").append(rulesQ).append("/\$d.binder ]; then echo \"\$d INSTALLED\"; ")
            append("else echo \"\$d REAL\"; fi; fi; done")
        }
        val out = LinkMountEngine.shell(check).getOrNull() ?: return Outcome(false, "状态检查失败")
        val pending = out.lineSequence()
            .map { it.trim() }
            .filter { it.endsWith(" REAL") || it.endsWith(" MIGRATE") }
            .map { it.removeSuffix(" REAL").removeSuffix(" MIGRATE") }
            .filter { it.isNotBlank() }
            .toList()
        if (pending.isEmpty()) return Outcome(true, "所有模块都已在挂载目录中")
        var failed = 0
        val failedIds = ArrayList<String>()
        pending.forEach { dirId ->
            if (!installOne(dirId)) {
                failed++
                failedIds += dirId
            }
        }
        Log.i(TAG, "syncInstalled: pending=${pending.size} failed=$failed")
        return if (failed == 0) Outcome(true, "已按映射方式补齐 ${pending.size} 个模块")
        else Outcome(
            false,
            "有 $failed 个模块未能按映射方式安装（" + failedIds.take(3).joinToString("、") + "）"
        )
    }

    /** 关闭全部注入（应用退出/切换工作模式时用）：删规则即恢复。 */
    suspend fun restoreAll(context: Context) {
        runCatching { ShimMountEngine.ensureDeployed(context) }
        runCatching { ShimMountEngine.run("off") }
        Log.i(TAG, "shimmount rules cleared")
    }
}
