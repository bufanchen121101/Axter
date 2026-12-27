package frb.axeron.server.shellapi

/**
 * 【v1.6.4 · Shell API 授权管理】`newProcess` 的命令级策略。
 *
 * `newProcess` 一旦允许，客户端就能执行任意 shell 命令（`sh -c`、重定向、管道、`$()`），
 * 只按 API 名管不住命令内容，因此这里给它加上命令级判定：
 *
 *  1. 没有配置任何命令规则（[ShellClientPolicy.deniedCommands] 为空）→
 *     不做命令级限制（与旧行为完全一致）；
 *  2. 有命令规则时：先把 `sh -c "<cmd>"` / `bash -c` / `toybox sh -c` 解包，
 *     只有能**安全解析为简单命令**（可执行文件 + 参数，不含元字符）才逐条匹配；
 *  3. 含 shell 元字符（`; | & > < $( ) \`` 换行 变量展开 等）或解析不出来的 →
 *     拒绝，除非策略里开了 [ShellClientPolicy.allowRawShell]（只放行「解析不了」，
 *     已列出的禁用命令仍按原串匹配）。
 *
 * 返回 null = 放行；否则返回拒绝原因。
 */
object ShellCommandPolicy {

    /** shell 元字符 / 展开符：出现即视为「复杂命令」。 */
    private val META_CHARS = charArrayOf(
        ';', '|', '&', '>', '<', '`', '$', '(', ')', '{', '}',
        '\n', '\r', '\\', '"', '\'', '~', '*', '?', '[', ']', '!'
    )

    private val SHELLS = setOf("sh", "bash", "ash", "mksh", "dash")

    /**
     * 校验命令数组。
     *
     * @param cmd    newProcess 的 argv
     * @param policy 调用方策略（可为 null）
     */
    @JvmStatic
    fun verify(cmd: Array<out String?>?, policy: ShellClientPolicy?): String? {
        if (cmd == null || cmd.isEmpty()) return null
        // 没有任何命令规则 → 不做命令级限制（兼容旧行为）。
        if (policy == null || policy.deniedCommands.isEmpty()) return null

        val argv = cmd.mapNotNull { it }.filter { it.isNotEmpty() }
        if (argv.isEmpty()) return null

        // 解包 sh -c "<cmd>"；拿不到脚本内容说明是直接 argv 调用（如 ["pm","grant",...]）。
        val script = unwrapShell(argv)
        val simple: List<String>? = if (script != null) {
            parseSimple(script)
        } else {
            // 非 shell -c 形式：直接按 argv 本身当简单命令（argv 天然不含元字符语义）。
            argv
        }

        if (simple == null) {
            // 复杂 / 无法安全解析的命令。
            val raw = script ?: argv.joinToString(" ")
            if (matchesDenied(raw, policy.deniedCommands)) {
                return "shell command forbidden: $raw"
            }
            if (policy.allowRawShell) return null
            return "complex shell command is not allowed (allowRawShell=false): $raw"
        }

        if (matchesDenied(simple.joinToString(" "), policy.deniedCommands)) {
            return "shell command forbidden: ${simple.joinToString(" ")}"
        }
        return null
    }

    /** 把 `sh -c "<cmd>"` / `bash -c` / `toybox sh -c` 解成脚本字符串；不是这种形式返回 null。 */
    private fun unwrapShell(argv: List<String>): String? {
        val head = baseName(argv[0])
        if (SHELLS.contains(head)) {
            val idx = argv.indexOf("-c")
            if (idx >= 0 && idx + 1 < argv.size) return argv[idx + 1]
            return null
        }
        if (head == "toybox" && argv.size > 1 && SHELLS.contains(baseName(argv[1]))) {
            return unwrapShell(argv.drop(1))
        }
        return null
    }

    private fun baseName(path: String): String =
        path.substringAfterLast('/').lowercase()

    /**
     * 把脚本解析成简单命令（按空白切词）。
     * 含任何元字符 / 变量展开 / 引号 → 返回 null（无法安全解析）。
     */
    private fun parseSimple(script: String): List<String>? {
        if (script.isBlank()) return emptyList()
        for (c in script) {
            if (META_CHARS.contains(c)) return null
        }
        val tokens = script.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        // 第一个 token 作为可执行文件不允许带路径穿越式的空串
        if (tokens[0].isEmpty()) return null
        return tokens
    }

    /**
     * 命令是否命中禁止规则。
     *
     * 规则写法：`pm grant`、`cmd package`、`settings put`（按 token 前缀匹配）;
     * 也支持尾部通配（`pm *` / `pm*`）与全通配 `*`。
     */
    private fun matchesDenied(command: String, denied: Set<String>): Boolean {
        val tokens = command.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return false
        for (raw in denied) {
            val d = raw.trim()
            if (d.isEmpty()) continue
            if (d == "*") return true
            if (d.endsWith("*")) {
                val prefix = d.dropLast(1)
                if (prefix.isNotEmpty() && command.startsWith(prefix)) return true
                // `pm *` 这种写法：按 token 前缀比较
                val dt = prefix.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                if (dt.isNotEmpty() && tokens.size >= dt.size &&
                    dt.indices.all { tokens[it] == dt[it] }
                ) {
                    return true
                }
                continue
            }
            val dt = d.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (dt.isNotEmpty() && tokens.size >= dt.size &&
                dt.indices.all { tokens[it] == dt[it] }
            ) {
                return true
            }
        }
        return false
    }
}