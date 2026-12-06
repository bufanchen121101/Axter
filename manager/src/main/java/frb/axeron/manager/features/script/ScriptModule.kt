package frb.axeron.manager.features.script

/**
 * 【脚本模块】一个 .sh 文件就是一个模块。
 *
 * 设计口径（v2.1.0 起替代原「运行时模块」）：
 *  - 模块 = 单个脚本文件，不再有 module.prop / runtime.json / entry.sh 那一套；
 *  - 名称 = 文件名去掉 `.sh`；
 *  - 作者 / 版本 / 描述 / 适用品牌 从脚本内的注释行解析（见 [ScriptMeta]），
 *    解析不到就是 null，界面显示「未知」，**不影响安装与运行**；
 *  - 运行身份由 [ScriptPermission] 决定（root / shell / app 自身）。
 *
 * @param id 文件名（含 .sh），作为唯一标识，同时决定日志文件名
 * @param name 展示名 = id 去掉 .sh
 * @param author 解析到的作者，null 表示未知
 * @param version 解析到的版本，null 表示未知
 * @param description 解析到的描述，null 表示未知
 * @param brand 解析到的适用品牌，null 表示未声明
 * @param permission 运行身份
 * @param path 脚本绝对路径
 * @param size 文件字节数
 * @param modifiedAt 最后修改时间（毫秒）
 * @param autoRun 是否「激活时运行」（导入时勾选，可在卡片上随时改）
 */
data class ScriptModule(
    val id: String,
    val name: String,
    val author: String?,
    val version: String?,
    val description: String?,
    val brand: String?,
    val permission: ScriptPermission,
    val path: String,
    val size: Long,
    val modifiedAt: Long,
    val autoRun: Boolean = false,
)

/**
 * 脚本的运行身份。
 *
 * - [ROOT]：`su -c`，能挂载 / setprop / 写 /data/adb；
 * - [SHELL]：Axeron server 或 Shizuku（uid 2000），能改 secure settings、am / pm；
 * - [APP]：App 自身沙箱身份，只能操作自己域内的文件。
 */
enum class ScriptPermission(val key: String) {
    ROOT("root"),
    SHELL("shell"),
    APP("app"),
    ;

    companion object {
        /** 容错解析：不认识的值一律按 root（脚本模块最常见的用法）。 */
        fun of(key: String?): ScriptPermission =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: ROOT
    }
}

/**
 * 脚本内元数据的解析规则（对齐幻·实验室的 `# name: / # author: / # brand: / # description:`）。
 *
 * 同时兼容几种常见写法，减少作者踩坑：
 * ```
 * # author: 小陈
 * #author:小陈
 * // @author 小陈
 * author=小陈
 * ```
 */
object ScriptMeta {

    const val KEY_NAME = "name"
    const val KEY_AUTHOR = "author"
    const val KEY_VERSION = "version"
    const val KEY_DESC = "description"
    const val KEY_BRAND = "brand"

    /** 只看脚本头部与尾部，避免大脚本里正文注释误命中。 */
    private const val HEAD_LINES = 40
    private const val TAIL_LINES = 20

    private val META_REGEX = Regex(
        """^[^\p{L}\p{N}]*(@?)(name|author|version|desc|description|brand)\s*[:=：]\s*(.+?)\s*$""",
        RegexOption.IGNORE_CASE
    )

    /**
     * 解析脚本文本里的元数据。
     *
     * @return key 已归一到 [KEY_NAME] / [KEY_AUTHOR] / [KEY_VERSION] / [KEY_DESC] / [KEY_BRAND]
     */
    fun parse(content: String): Map<String, String> {
        val lines = content.split('\n')
        val candidates = buildList {
            addAll(lines.take(HEAD_LINES))
            if (lines.size > HEAD_LINES) addAll(lines.takeLast(TAIL_LINES))
        }

        val out = LinkedHashMap<String, String>()
        candidates.forEach { raw ->
            val line = raw.trim().trimStart('\uFEFF')
            META_REGEX.find(line)?.let { m ->
                val key = when (m.groupValues[2].lowercase()) {
                    KEY_NAME -> KEY_NAME
                    KEY_AUTHOR -> KEY_AUTHOR
                    KEY_VERSION -> KEY_VERSION
                    KEY_DESC, "desc" -> KEY_DESC
                    KEY_BRAND -> KEY_BRAND
                    else -> return@let
                }
                val value = m.groupValues[3].trim()
                // 先出现的优先；空白值视为未声明
                if (value.isNotEmpty() && !out.containsKey(key)) out[key] = value
            }
        }
        return out
    }
}

/**
 * 运行前参数：`#param: KEY|标签|默认值`（幻·实验室同款写法）。
 *
 * 脚本里用 `{{KEY}}` 占位，运行前弹表单收集，再把占位替换成真实值。
 * 没有 `#param:` 的脚本不弹表单，直接运行。
 *
 * @param key 占位名（`{{key}}` 里的 key）
 * @param label 表单上显示的标签，缺省用 key
 * @param default 预填值，可为空
 */
data class ScriptParam(
    val key: String,
    val label: String,
    val default: String,
)

object ScriptParams {

    /** `#param: KEY|标签|默认值`，容错 `param=KEY|…`、`@param`、全角冒号。 */
    private val PARAM_REGEX = Regex(
        """^[^\p{L}\p{N}]*(@?)param\s*[:=：]\s*(.+?)\s*$""",
        RegexOption.IGNORE_CASE
    )

    /** 只看头部，避免正文注释误命中。 */
    private const val HEAD_LINES = 60

    fun parse(content: String): List<ScriptParam> {
        val out = LinkedHashMap<String, ScriptParam>()
        content.lineSequence().take(HEAD_LINES).forEach { raw ->
            val line = raw.trim().trimStart('\uFEFF')
            PARAM_REGEX.find(line)?.let { m ->
                val parts = m.groupValues[2].split('|')
                val key = parts.getOrNull(0)?.trim().orEmpty()
                if (key.isBlank()) return@let
                val label = parts.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() } ?: key
                val default = parts.getOrNull(2)?.trim().orEmpty()
                if (!out.containsKey(key)) out[key] = ScriptParam(key, label, default)
            }
        }
        return out.values.toList()
    }

    /** 把 `{{KEY}}` 占位替换成用户填的值（含 `{{ KEY }}` 这种带空格的写法）。 */
    fun apply(content: String, values: Map<String, String>): String {
        if (values.isEmpty()) return content
        var result = content
        values.forEach { (key, value) ->
            result = result.replace("{{$key}}", value).replace("{{ $key }}", value)
        }
        return result
    }
}
