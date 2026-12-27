package com.olbyine.music.data

/**
 * 「已导入音源简称」的纯逻辑：默认从音源名生成合理简称，用户自定义后做文件名安全清理并限长。
 * 清空自定义值时回退默认简称；非法字符不会进入下载文件名。
 */
object SourceShortNames {
    const val MAX_CHARS = 8
    private val ILLEGAL = setOf('\\', '/', ':', '*', '?', '"', '<', '>', '|')
    private val BRACKETS = Regex("[（(\\[【].*?[)）\\]】]")
    private val COMMON_WORDS = Regex("(?i)(自定义源|音乐源|音源|脚本|插件|plugin|script|source|music)")
    private val SPACES = Regex("\\s+")
    private val UNDERSCORES = Regex("_+")

    @JvmStatic
    fun sanitize(raw: String?): String {
        val text = raw.orEmpty().trim()
        if (text.isEmpty()) return ""
        val out = StringBuilder(text.length)
        text.forEach { ch ->
            out.append(
                when {
                    ch in ILLEGAL || ch.code < 0x20 || ch.code == 0x7f -> '_'
                    else -> ch
                },
            )
        }
        val cleaned = out.toString()
            .replace(UNDERSCORES, "_")
            .trim()
            .trim('.', '_', ' ')
            .trimStart('.', '_')
        if (cleaned.isEmpty()) return ""
        return truncate(cleaned, MAX_CHARS)
    }

    private fun truncate(text: String, maxChars: Int): String {
        if (maxChars <= 0) return ""
        val out = StringBuilder()
        var index = 0
        var count = 0
        while (index < text.length && count < maxChars) {
            val cp = text.codePointAt(index)
            out.appendCodePoint(cp)
            index += Character.charCount(cp)
            count++
        }
        return out.toString().trim().trim('.', '_', ' ')
    }

    /** 从导入的音源名生成默认简称（去掉括号说明、常见后缀词与空白，再清理限长）。 */
    @JvmStatic
    fun defaultFor(sourceName: String?): String {
        val raw = sourceName.orEmpty().trim().removeSuffix(".js").removeSuffix(".JS")
        val noBracket = raw.replace(BRACKETS, " ")
        val simplified = noBracket.replace(COMMON_WORDS, " ")
        val compact = simplified.replace(SPACES, "")
        val primary = sanitize(compact)
        if (primary.isNotEmpty()) return primary
        val fallback = sanitize(raw.replace(SPACES, ""))
        return fallback.ifEmpty { "音源" }
    }

    /** 自定义简称优先；为空或全是非法字符时恢复默认。 */
    @JvmStatic
    fun effective(sourceName: String?, custom: String?): String {
        val customClean = sanitize(custom)
        return if (customClean.isNotEmpty()) customClean else defaultFor(sourceName)
    }

    @JvmStatic
    fun isCustom(custom: String?): Boolean = sanitize(custom).isNotEmpty()

    /** 用音源脚本 id（实际产出最佳直链的已导入音源）解析最终写入文件名的简称。 */
    @JvmStatic
    fun resolve(scripts: List<LxScript>?, scriptId: String?): String {
        val id = scriptId.orEmpty()
        if (id.isBlank()) return ""
        val script = scripts.orEmpty().firstOrNull { it.id == id } ?: return ""
        return effective(script.name, script.shortName)
    }
}
