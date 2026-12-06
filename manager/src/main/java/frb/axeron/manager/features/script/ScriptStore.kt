package frb.axeron.manager.features.script

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File

/**
 * 脚本模块的存储层：目录、扫描、导入、改名去重、删除、权限 sidecar。
 *
 * ## 为什么落在 getExternalFilesDir
 *
 * 脚本要能被三种身份读到：
 *  - root（su）读到它 → 可以；
 *  - shell / Shizuku（uid 2000）读到它 → 可以（/sdcard 下的 Android/data 对 shell 可见）；
 *  - App 自身 → 直接读。
 *
 * 若放在 App 私有 `/data/data/<pkg>/files`，uid 2000 读不到，shell 权限的脚本会全部失败。
 *
 * 目录结构：
 * ```
 * <extFiles>/scripts/<name>.sh     脚本本体
 * <extFiles>/scripts/<name>.sh.perm 运行身份（root / shell / app）
 * <extFiles>/scripts/<name>.sh.log  最近一次输出
 * ```
 */
object ScriptStore {

    private const val TAG = "ScriptStore"
    private const val DIR_NAME = "scripts"
    const val EXT = ".sh"
    private const val PERM_EXT = ".perm"
    private const val LOG_EXT = ".log"

    /** 激活时运行的标记文件后缀（存在 = 开启）。 */
    private const val AUTORUN_EXT = ".autorun"

    /** 脚本目录（不存在则创建）。 */
    fun dir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, DIR_NAME).apply {
            if (!exists()) runCatching { mkdirs() }
        }
    }

    /** 扫描全部脚本模块。 */
    fun list(context: Context): List<ScriptModule> = runCatching {
        dir(context).listFiles { f ->
            f.isFile && f.name.endsWith(EXT, ignoreCase = true) && !f.name.startsWith(".")
        }
            ?.mapNotNull { toModule(context, it) }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()
    }.getOrElse { t ->
        Log.w(TAG, "list failed: ${t.message}")
        emptyList()
    }

    /** 单个文件 → 模块对象（解析元数据）。 */
    fun toModule(context: Context, file: File): ScriptModule? = runCatching {
        val content = readTextSafely(file)
        val meta = ScriptMeta.parse(content)
        ScriptModule(
            id = file.name,
            name = if (file.name.endsWith(EXT, ignoreCase = true)) {
                file.name.dropLast(EXT.length)
            } else {
                file.name
            },
            author = meta[ScriptMeta.KEY_AUTHOR],
            version = meta[ScriptMeta.KEY_VERSION],
            description = meta[ScriptMeta.KEY_DESC],
            brand = meta[ScriptMeta.KEY_BRAND],
            permission = readPermission(context, file),
            path = file.absolutePath,
            size = file.length(),
            modifiedAt = file.lastModified(),
            autoRun = isAutoRun(file),
        )
    }.getOrNull()

    /**
     * 导入一个脚本文件。
     *
     * @param uri 用户选择的内容 Uri
     * @param permission 运行身份
     * @return 成功返回模块；读不到内容 / 空文件返回 null
     */
    fun importFromUri(context: Context, uri: Uri, permission: ScriptPermission): ScriptModule? = runCatching {
        val resolver = context.contentResolver
        val displayName = queryDisplayName(context, uri)
        val content = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        if (content.isEmpty()) return null

        // 文件名：优先用原文件名；没有就按时间戳生成。
        // 必须确保以 .sh 结尾，否则 list() 扫不到，导入后「看起来没反应」。
        val origin = displayName?.takeIf { it.isNotBlank() } ?: "script_${System.currentTimeMillis()}"
        val named = sanitize(origin).let {
            if (it.endsWith(EXT, ignoreCase = true)) it else it + EXT
        }
        val fileName = uniqueName(context, named)

        val file = File(dir(context), fileName)
        file.writeBytes(content)
        writePermission(context, file, permission)
        toModule(context, file)
    }.getOrElse { t ->
        Log.w(TAG, "import failed: ${t.message}")
        null
    }

    /**
     * 保存「写指令」得到的内联脚本。
     *
     * @param name 用户输入的名字（不含 .sh，内部补）
     */
    fun saveCommand(
        context: Context,
        name: String,
        content: String,
        permission: ScriptPermission,
    ): ScriptModule? = runCatching {
        val base = sanitize(name).removeSuffix(EXT)
        if (base.isBlank() || content.isBlank()) return null
        val fileName = uniqueName(context, base + EXT)
        val file = File(dir(context), fileName)
        file.writeText(content)
        writePermission(context, file, permission)
        toModule(context, file)
    }.getOrElse { t ->
        Log.w(TAG, "saveCommand failed: ${t.message}")
        null
    }

    /** 覆写脚本内容（编辑后保存）。 */
    fun writeContent(context: Context, module: ScriptModule, content: String): ScriptModule? =
        runCatching {
            val file = File(module.path)
            file.writeText(content)
            toModule(context, file)
        }.getOrNull()

    fun readContent(module: ScriptModule): String = readTextSafely(File(module.path))

    /**
     * 写一份「本次运行用」的临时副本（参数替换后的脚本）。
     *
     * 为什么需要副本：`#param:` 的 `{{KEY}}` 必须在执行前替换成真实值，
     * 但不能改用户的原脚本；副本执行完由调用方删除。
     */
    fun writeRunCopy(context: Context, module: ScriptModule, content: String): File? = runCatching {
        val file = File(dir(context), ".${module.id}.run.sh")
        file.writeText(content)
        file
    }.getOrNull()

    /** 删除脚本（连同权限 sidecar 与日志）。 */
    fun delete(context: Context, module: ScriptModule) {
        runCatching {
            val file = File(module.path)
            File(file.absolutePath + PERM_EXT).delete()
            File(file.absolutePath + LOG_EXT).delete()
            File(file.absolutePath + AUTORUN_EXT).delete()
            file.delete()
        }
    }

    /**
     * 开关「激活时运行」。
     *
     * 用 sidecar 标记文件而不是改脚本内容：脚本本体保持作者原样，随时可关。
     */
    fun setAutoRun(context: Context, module: ScriptModule, enabled: Boolean) {
        runCatching {
            val marker = File(module.path + AUTORUN_EXT)
            if (enabled) marker.writeText("1") else marker.delete()
        }
    }

    private fun isAutoRun(file: File): Boolean =
        runCatching { File(file.absolutePath + AUTORUN_EXT).exists() }.getOrDefault(false)

    /** 全部勾选了「激活时运行」的脚本（按名称排序，逐个跑）。 */
    fun autoRunList(context: Context): List<ScriptModule> =
        list(context).filter { it.autoRun }

    fun setPermission(context: Context, module: ScriptModule, permission: ScriptPermission) {
        runCatching { writePermission(context, File(module.path), permission) }
    }

    fun logFile(module: ScriptModule): File = File(module.path + LOG_EXT)

    // ================================ 内部 ================================

    private fun readPermission(context: Context, file: File): ScriptPermission {
        val sidecar = File(file.absolutePath + PERM_EXT)
        val raw = runCatching { sidecar.takeIf { it.exists() }?.readText()?.trim() }.getOrNull()
        return ScriptPermission.of(raw)
    }

    private fun writePermission(context: Context, file: File, permission: ScriptPermission) {
        runCatching { File(file.absolutePath + PERM_EXT).writeText(permission.key) }
    }

    private fun readTextSafely(file: File): String =
        runCatching { if (file.exists()) file.readText() else "" }.getOrDefault("")

    /** 只保留安全字符，避免路径穿越与奇怪文件名。 */
    private fun sanitize(name: String): String {
        val cleaned = name
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_")
            .trim()
        return cleaned.ifBlank { "script" }
    }

    /** 重名时追加 (1)、(2)…，不覆盖已有脚本。 */
    private fun uniqueName(context: Context, fileName: String): String {
        val dir = dir(context)
        if (!File(dir, fileName).exists()) return fileName
        val base = if (fileName.endsWith(EXT, ignoreCase = true)) {
            fileName.dropLast(EXT.length)
        } else {
            fileName
        }
        var i = 1
        while (true) {
            val candidate = "$base($i)$EXT"
            if (!File(dir, candidate).exists()) return candidate
            i++
            if (i > 999) return "$base(${System.currentTimeMillis()})$EXT"
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) c.getString(idx) else null
        }
    }.getOrNull()
}