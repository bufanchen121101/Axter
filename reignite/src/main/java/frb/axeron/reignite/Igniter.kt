package frb.axeron.reignite

import android.ddm.DdmHandleAppName
import android.system.ErrnoException
import android.system.Os
import android.util.Log
import java.io.File

object Igniter {

    private var VERSION = "v1.1"

    private val AXERONDIR = System.getenv("AXERONDIR")
    private val PLUGINS_DIR = File("$AXERONDIR/plugins")
    private val PLUGINS_BACKUP_DIR = File("$AXERONDIR/plugins_backup")
    private val PLUGINS_UPDATE_DIR = File("$AXERONDIR/plugins_update")
    private val AXERONXBIN = File("$AXERONDIR/xbin")

    // ===============================
    // 【ShimMount】LD_PRELOAD 路径映射 + cmd PATH wrapper（严格照 VFS映射/ 方案）
    // ===============================
    // 注入前提只有一个：App 侧 `shimmount on` 落下的开关标记 `enabled` 存在。
    // 没打开这个功能时**一个变量都不注入**，模块行为与未安装本功能完全一致。
    // 恢复不需要任何脚本：App 侧 `shimmount off` 删标记与规则，注入端读不到规则即回真实行为。
    // LinkMount 引擎（挂载/卸载/打包等命令）
    private val ENGINE = File("$AXERONDIR/linkmount/linkmount.sh")
    // ShimMount 引擎（独立脚本，子命令直接分发，不再带 shimmount 前缀）
    private val SHIM_ENGINE = File("$AXERONDIR/linkmount/shimmount.sh")
    private val SHIMMOUNT_DIR = File("$AXERONDIR/linkmount/shimmount")
    private val SHIMMOUNT_ENABLED = File(SHIMMOUNT_DIR, "enabled")
    private val SHIMMOUNT_SO = File(SHIMMOUNT_DIR, "libaxmmap.so")
    private val SHIMMOUNT_MAP = File(SHIMMOUNT_DIR, "map.txt")
    private val SHIMMOUNT_MODULES = File(SHIMMOUNT_DIR, "modules")
    // 命令层：PATH 前置的 cmd 包装器 + 规则表（只伪造 settings get/list 与 pm list）
    private val SHIMMOUNT_BIN = File(SHIMMOUNT_DIR, "bin")
    private val SHIMMOUNT_CMD = File(SHIMMOUNT_BIN, "cmd")
    private val SHIMMOUNT_BINDER = File(SHIMMOUNT_DIR, "binder.txt")
    // 每模块独立规则表（方案：每个模块一份 map.txt / binder.txt）
    private val SHIMMOUNT_RULES = File(SHIMMOUNT_DIR, "rules")

    private var DEBUG = false

    // ===============================
    // ENTRY
    // ===============================
    @JvmStatic
    fun main(args: Array<String>) {
        val debug = args.firstOrNull() == "true"
        DEBUG = debug

        DdmHandleAppName.setAppName("axeron_plugin_igniter", 0)
        Log.i("test", "AXERON Plugin Manager ($VERSION)")
        println("AXERON Plugin Manager ($VERSION)")

        cleanUpdateDir()
        mainLoop()

        println("- Completed")
        kotlin.system.exitProcess(0)
    }

    // ===============================
    // MAIN LOOP
    // ===============================
    private fun mainLoop() {
        // 扫描默认安装目录与备份安装目录（备份安装使用独立目录，便于卸载时还原）
        scanPlugins(PLUGINS_DIR, backupInstall = false)
        scanPlugins(PLUGINS_BACKUP_DIR, backupInstall = true)
    }

    private fun scanPlugins(pluginsDir: File, backupInstall: Boolean) {
        pluginsDir.listFiles()?.forEach { plugin ->
            if (!plugin.isDirectory) return@forEach

            val name = plugin.name
            val bin = File(plugin, "system/bin")
            val fsData = File(plugin, "post-fs-data.sh")
            val sProp = File(plugin, "system.prop")
            val service = File(plugin, "service.sh")
            val uninstall = File(plugin, "uninstall.sh")

            val disable = File(plugin, "disable")
            val remove = File(plugin, "remove")
            val update = File(plugin, "update")

            when {
                remove.exists() -> {
                    println("- Disable and uninstalling $name")
                    stopPlugin(name, bin)
                    uninstallPlugin(name, uninstall, bin, pluginsDir)
                    return@forEach
                }

                disable.exists() -> {
                    println("- Disable $name")
                    stopPlugin(name, bin)
                    return@forEach
                }

                update.exists() -> {
                    println("- Updating $name")
                    stopPlugin(name, bin)
                    if (update.delete()) {
                        println(" - Update $name Complete")
                    } else {
                        println(" - Failed to update $name")
                    }
                }

                isServiceRunning(name) -> {
                    val pid = SystemProp.get("log.tag.service.$name")
                    println("- $name:$pid is already running, skip.")
                    return@forEach
                }
            }

            println("- Starting $name")
            startPlugin(name, fsData, sProp, service, bin)
        }
    }

    // ===============================
    // START PLUGIN (subshell + &)
    // ===============================
    private fun isStandalone(script: File): Boolean {
        if (!script.exists()) return false
        return script.useLines { lines ->
            lines.any { it.trim() == "ASH_STANDALONE=1" }
        }
    }

    private fun startPlugin(
        name: String,
        fsData: File,
        sProp: File,
        service: File,
        bin: File
    ) {
        if (bin.exists()) {
            linkBin(bin)
        }
        if (fsData.exists()) {
            postFsData(name, fsData)
        }
        if (sProp.exists()) {
            applySetprop(name, sProp)
        }
        if (service.exists()) {
            startService(name, service)
        }
    }

    // ===============================
    // SERVICE (setsid + echo $$ + exec)
    // ===============================

    private fun logPipe(tag: String): String {
//        return if (DEBUG)
//            "2>&1 | busybox log -t $tag"
//        else
        return ">/dev/null 2>&1"
    }

    private fun applySetprop(name: String, sProp: File) {
        val tag = "log.tag.props.$name"

        if (SystemProp.get(tag) != "-1") {
            SystemProp.set("-f", sProp.absolutePath)
            SystemProp.set(tag, "1")
            println(" - applySetprop $name")
        }
    }

    private fun postFsData(name: String, fsData: File) {
        val tag = "log.tag.fs.$name"
        val standalone = isStandalone(fsData)

        if (SystemProp.get(tag) != "1") {
            execWaitEnv(
                arrayOf(
                    "busybox",
                    "sh" + if (standalone) " -o standalone" else "",
                    fsData.absolutePath
                ),
                shimEnvWithPath(name)
            )
            SystemProp.set(tag, "1")
            println(" - postExecuted $name")
        }
    }

    private fun startService(name: String, service: File) {
        val tag = "axeron.plugin.$name"
        val log = logPipe(tag)
        val standalone = isStandalone(service)

        val execLine = if (standalone)
            "exec busybox sh -o standalone \"${service.absolutePath}\""
        else
            "exec busybox sh \"${service.absolutePath}\""

        // 【ShimMount】开关打开时才注入 LD_PRELOAD / AXM_MAP / AXM_BINDER_MAP / PATH。
        val inner = shimPrefix(name) + execLine

        val service = $$"""
            busybox setsid sh -c '
              $$inner
            ' $$log &
            pid=$!
            resetprop log.tag.service.$$name "$pid"
        """.trimIndent()

        println(" - startService $name")
        exec(arrayOf("busybox", "sh", "-c", service))
    }


    // ===============================
    // STOP / UNINSTALL
    // ===============================
    private fun stopPlugin(name: String, bin: File) {
        SystemProp.set("log.tag.fs.$name", "0")
        SystemProp.set("log.tag.props.$name", "0")

        val pid = SystemProp.get("log.tag.service.$name")
        if (pid.isNotBlank() && pid != "-1") {
            println(" - try to stopping service $name:-$pid")
            execWait(arrayOf("busybox", "kill", "-TERM", "-$pid"))
        }

        execWait(arrayOf("busybox", "pkill", "-f", name))
        SystemProp.set("log.tag.service.$name", "-1")

        unlinkBin(bin)
    }

    private fun uninstallPlugin(name: String, uninstall: File, bin: File, pluginsDir: File) {
        val pluginDir = File(pluginsDir, name)
        // 必须在任何清理前固定归属； purge 后链接会消失，再判断就晚了。
        val shimOwned = isShimMountLink(name, pluginDir)
        // 先还原共用账本与映射规则；必须在真实目录被 purge 前完成。
        // ShimMount 不搬目录，普通 LinkMount 模块仍保留原有 unpack 兜底。
        restoreMountState(name, pluginDir, shimOwned)
        // 执行插件自带的 uninstall.sh（若存在），用于清理插件自身的资源
        if (uninstall.exists()) {
            val standalone = isStandalone(uninstall)
            // 这里**不注入**映射环境：按方案口径，卸载是「先按映射恢复（删规则）→ 再跑卸载脚本」，
            // 走到这一步本模块的规则已经删掉了；此时再注入只会让脚本被别的模块规则带偏，
            // 误删别人的替换文件。脚本面对真实路径才是正确语义。
            execWait(
                arrayOf(
                    "busybox",
                    "sh" + if (standalone) " -o standalone" else "",
                    uninstall.absolutePath
                )
            )
        }
        // 备份安装的模块：卸载时按快照还原被修改的系统属性
        restoreBackupState(pluginDir)
        unlinkBin(bin)
        if (shimOwned) {
            // uninstall.sh 与属性快照都处理完后才能删真实目录；purge 会同时删除独立目录和链接。
            // 失败时保留现场并停止通用 deleteRecursively，避免沿符号链接误删或留下半卸载状态。
            val rc = execWait(
                arrayOf(
                    "/system/bin/sh", SHIM_ENGINE.absolutePath,
                    "purge", name, pluginDir.absolutePath
                )
            )
            if (rc != 0) {
                println(" - Failed to purge ShimMount module $name: exit=$rc")
                return
            }
        }
        // 【符号链接】deleteRecursively() 内部走 listFiles()，会把**符号链接解析进真实目录**：
        // plugins/<id> 一旦指向 shimmount/modules/<id>，这里就会把模块本体清空、只删掉链接、
        // 留下一个空目录（实测 modules/file_in_tools、modules/user_setup_complete_0 都是这样变空的）。
        // 链接只删链接本身；真目录才递归。
        if (isSymlink(pluginDir.absolutePath)) {
            if (!pluginDir.delete()) println(" - Failed to remove link: ${pluginDir.absolutePath}")
        } else {
            pluginDir.deleteRecursively()
        }
    }

    /**
     * 备份安装的模块在安装前会快照系统属性到 `.backup/props.snapshot`；
     * 卸载时逐条对比当前值与快照值，把「被模块改动过」的属性还原为快照值，
     * 实现类似 Magisk 的卸载还原。默认安装的模块没有快照，此方法为空操作。
     */
    private fun restoreBackupState(pluginDir: File) {
        val snapshot = File(pluginDir, ".backup/props.snapshot")
        if (!snapshot.exists()) return
        println(" - Restoring original system properties from snapshot")
        try {
            snapshot.forEachLine { line ->
                // getprop 输出格式： [key]: [value]
                val idx = line.indexOf("]: [")
                if (idx <= 0) return@forEachLine
                val key = line.substring(1, idx)
                val originalValue = line.substring(idx + 4).removeSuffix("]")
                val currentValue = SystemProp.get(key)
                if (currentValue != originalValue) {
                    SystemProp.set(key, originalValue)
                    println("   - restored $key = $originalValue")
                }
            }
        } catch (e: Exception) {
            println(" - Failed to restore backup state: ${e.message}")
        }
    }

    // ===============================
    // LINK BIN
    // ===============================
    private fun linkBin(bin: File) {
        if (!bin.isDirectory) return

        AXERONXBIN.mkdirs()
        bin.listFiles()?.forEach { src ->
            val dst = File(AXERONXBIN, src.name)

            try {
                if (dst.exists()) {
                    if (!dst.delete()) {
                        println(" - Failed to remove: ${dst.absolutePath}")
                    }
                }
                // buat symlink baru
                Os.symlink(src.absolutePath, dst.absolutePath)
                println(" - Linked : ${dst.absolutePath}")
            } catch (_: ErrnoException) {
                println(" - Failed Linking : ${src.absolutePath}")
            }
        }
    }

    private fun unlinkBin(bin: File) {
        if (!bin.exists()) return
        bin.listFiles()?.forEach { src ->
            val dst = File(AXERONXBIN, src.name)
            if (!dst.exists()) return@forEach
            if (Os.readlink(dst.absolutePath) == src.absolutePath) {
                println(" - Unlinked : ${dst.absolutePath}")
                File(AXERONXBIN, src.name).delete()
            }
        }
    }

    // ===============================
    // ShimMount 注入（严格照 VFS映射/ 方案）
    // ===============================
    // 开关标记由 App 侧的 `shimmount on` 落盘、`shimmount off` 删除。
    // 没打开这个功能时（标记不存在）**一个环境变量都不注入**，模块行为与从前一致。

    /** 开关是否打开（引擎标记文件，唯一判据）。 */
    private fun shimEnabled(): Boolean = SHIMMOUNT_ENABLED.isFile

    /**
     * 每模块规则文件（方案：每个模块自己的 map.txt / binder.txt）。
     *
     * `rules/<id>.map` 只属于该模块：存在就用它，**不存在也算「空规则」**，
     * 绝不退回合并表（否则 A 模块的伪造值会被 B 模块读到）。
     */
    private fun moduleRule(name: String?, suffix: String, fallback: File): File {
        if (name.isNullOrBlank()) return fallback
        return File(SHIMMOUNT_RULES, name + suffix)
    }

    /** 常驻脚本里的映射注入（写在单引号内，只能用双引号）。 */
    private fun shimPrefix(name: String? = null): String {
        if (!shimEnabled()) return ""
        val sb = StringBuilder()
        if (SHIMMOUNT_SO.isFile) {
            val mapFile = moduleRule(name, ".map", SHIMMOUNT_MAP)
            sb.append("export LD_PRELOAD=\"${SHIMMOUNT_SO.absolutePath}\"; ")
            sb.append("export AXM_WRITE=\"real\"; ")
            sb.append("export AXM_MAP=\"${mapFile.absolutePath}\"; ")
        }
        if (SHIMMOUNT_CMD.isFile) {
            val binderFile = moduleRule(name, ".binder", SHIMMOUNT_BINDER)
            sb.append("export AXM_BINDER_MAP=\"${binderFile.absolutePath}\"; ")
            sb.append("export PATH=\"${SHIMMOUNT_BIN.absolutePath}\":\$PATH; ")
        }
        // AXM_ID：模块脚本里的 `settings put/delete` 由命令层改写进本模块的 binder 规则，
        // 不写 system_server；卸载删规则即回真值（没有账本）。
        if (!name.isNullOrBlank()) {
            sb.append("export AXM_ID=\"$name\"; ")
            sb.append("export AXM_RULES=\"${File(SHIMMOUNT_DIR, "rules").absolutePath}\"; ")
            sb.append("export AXM_ENGINE=\"${SHIM_ENGINE.absolutePath}\"; ")
        }
        return sb.toString()
    }

    /** ProcessBuilder 版的映射注入（PATH 由 [shimEnvWithPath] 统一拼，这里不碰）。 */
    private fun shimEnv(name: String? = null): Map<String, String> {
        if (!shimEnabled()) return emptyMap()
        val env = mutableMapOf<String, String>()
        if (SHIMMOUNT_SO.isFile) {
            env["LD_PRELOAD"] = SHIMMOUNT_SO.absolutePath
            env["AXM_WRITE"] = "real"
            env["AXM_MAP"] = moduleRule(name, ".map", SHIMMOUNT_MAP).absolutePath
        }
        if (SHIMMOUNT_CMD.isFile) {
            env["AXM_BINDER_MAP"] = moduleRule(name, ".binder", SHIMMOUNT_BINDER).absolutePath
        }
        if (!name.isNullOrBlank()) {
            env["AXM_ID"] = name
            env["AXM_RULES"] = File(SHIMMOUNT_DIR, "rules").absolutePath
            env["AXM_ENGINE"] = SHIM_ENGINE.absolutePath
        }
        return env
    }

    /** postFsData 用：映射变量 + 命令层目录前置的 PATH。 */
    private fun shimEnvWithPath(name: String? = null): Map<String, String> {
        val env = shimEnv(name).toMutableMap()
        if (env.isNotEmpty() && SHIMMOUNT_CMD.isFile) {
            val path = System.getenv("PATH") ?: "/system/bin"
            env["PATH"] = SHIMMOUNT_BIN.absolutePath + ":" + path
        }
        return env
    }
    /**
     * 引擎侧卸载还原。
     *
     * 所有模块都先执行 `unmount`：它只还原模块运行期写入的 settings/pm 等共用账本，
     * 不会搬动模块目录。ShimMount 随后只删 VFS 规则，绝不能进入 LinkMount 的 unpack；
     * 独立目录与链接由调用方在 uninstall.sh 执行完后通过 purge 清理。
     *
     * 非 ShimMount 模块保持原有兜底：删规则后，如默认位置仍是符号链接，
     * 依次尝试 ShimMount restore 与 LinkMount unpack，再交给通用删除流程。
     */
    private fun restoreMountState(name: String, pluginDir: File, shimOwned: Boolean) {
        if (!safeName(name)) return
        // 两个引擎分离后各自独立部署：只检测本次真正要用的那一个。
        // （只装过 ShimMount、从没用过 LinkMount 的设备上可能没有 linkmount.sh，
        //   不能因此把 ShimMount 的 del/restore 一并跳过。）
        val linkEngine = ENGINE.isFile
        val shimEngine = SHIM_ENGINE.isFile
        if (!linkEngine && !shimEngine) {
            // 引擎都不在（root 模式 / 尚未部署）：没有任何规则可清。
            return
        }
        // ShimMount 模块：只删规则（方案 §RESTORE 方式 B），**不碰账本**。
        // unmount 是 LinkMount 的声明式 settings 事务账本，ShimMount 从不用它；
        // 在这里跳过可以保证「卸载 = 删规则」，没有第二条还原链路。
        if (shimOwned) {
            if (shimEngine) {
                execWait(arrayOf("/system/bin/sh", SHIM_ENGINE.absolutePath, "del", name))
            }
            return
        }
        if (linkEngine) {
            execWait(arrayOf("/system/bin/sh", ENGINE.absolutePath, "unmount", name))
        }
        // 不经 App 的卸载路径（外部 remove 标记、服务重启清理）也必须撤销 VFS 规则。
        if (shimEngine) {
            execWait(arrayOf("/system/bin/sh", SHIM_ENGINE.absolutePath, "del", name))
        }
        if (isSymlink(pluginDir.absolutePath)) {
            if (shimEngine) {
                execWait(
                    arrayOf(
                        "/system/bin/sh", SHIM_ENGINE.absolutePath,
                        "restore", name, pluginDir.absolutePath
                    )
                )
            }
            if (linkEngine) {
                execWait(
                    arrayOf(
                        "/system/bin/sh", ENGINE.absolutePath,
                        "unpack", name, pluginDir.absolutePath
                    )
                )
            }
        }
    }
    /**
     * 模块名（目录名）白名单：只允许 [A-Za-z0-9._-]。
     *
     * 这里要拼 `plugins/<name>` 与 `shimmount/modules/<name>`，不能接受空名、`.`、`..`、
     * 含 `/` 的名字 —— 否则后续 delete / readlink / unlink 会指到别的目录去。
     */
    private fun safeName(name: String): Boolean =
        name.isNotEmpty() &&
            name != "." && name != ".." &&
            name.all { it.isLetterOrDigit() || it == '.' || it == '_' || it == '-' }

    /** 只认精确指向本模块独立目录的链接，避免把 LinkMount 或普通目录误判为 ShimMount。 */
    private fun isShimMountLink(name: String, pluginDir: File): Boolean {
        if (!safeName(name)) return false
        val expected = File(SHIMMOUNT_MODULES, name).absolutePath
        return try {
            Os.readlink(pluginDir.absolutePath) == expected
        } catch (_: Exception) {
            false
        }
    }


    private fun isSymlink(path: String): Boolean = try {
        Os.readlink(path)
        true
    } catch (_: Exception) {
        false
    }

    // ===============================
    // UTIL
    // ===============================
    private fun cleanUpdateDir() {
        PLUGINS_UPDATE_DIR.listFiles()?.forEach {
            if (it.isDirectory) it.deleteRecursively()
        }
    }

    private fun isServiceRunning(name: String): Boolean {
        // 【修复恒真】旧实现第一条「pid 非空且不是 -1」就直接判运行中：
        // 进程崩了/被杀之后属性还留着，于是永远 skip 重启，服务再也不会起来。
        // 只有 /proc/<pid> 真实存在才算在跑；否则退回 pgrep 兜底。
        val pid = SystemProp.get("log.tag.service.$name").trim()
        if (pid.isNotBlank() && pid != "-1" && File("/proc/$pid").exists()) return true
        return execWait(arrayOf("busybox", "pgrep", "-f", name)) == 0
    }

    private fun execWait(cmd: Array<String>): Int =
        try {
            Runtime.getRuntime().exec(cmd).waitFor()
        } catch (_: Exception) {
            -1
        }

    /** 带额外环境变量执行（用于给模块脚本注入 AXM_ID + 桩目录优先的 PATH）。 */
    private fun execWaitEnv(cmd: Array<String>, env: Map<String, String>): Int =
        try {
            val pb = ProcessBuilder(*cmd)
            if (env.isNotEmpty()) pb.environment().putAll(env)
            pb.start().waitFor()
        } catch (_: Exception) {
            -1
        }

    private fun exec(cmd: Array<String>) {
        try {
            Runtime.getRuntime().exec(cmd)
        } catch (_: Exception) {
            println("ERROR: $cmd")
        }
    }

}