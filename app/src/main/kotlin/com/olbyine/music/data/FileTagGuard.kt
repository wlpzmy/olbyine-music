package com.olbyine.music.data

import java.util.Locale

/**
 * 标签写入防破坏护栏（T19）：
 * 新值是 obj-…/长哈希/文件名样/空值/明显比旧值差时，绝不许把它当成新值提出，更不许默认覆盖文件内已有的好标签。
 * 宁可拦下不写，也不允许把「盲选」写回「obj-wo3D…703e」。
 */
object FileTagGuard {
    private val AUDIO_EXT = Regex("\\.(flac|mp3|m4a|wav|ogg|opus|aiff?|dsf)$", RegexOption.IGNORE_CASE)
    private val UUID_RE = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    private val HEX_RE = Regex("^[0-9a-f]{16,}$")
    private val HASH_TOKEN_RE = Regex("[0-9a-f]{16,}")
    private val BASE64ISH_RE = Regex("^[A-Za-z0-9_-]{20,}$")
    private val OBJ_PREFIX = Regex("^(obj|object|blob|file|audio|track|download|unknown|未知)[-_\\s]?", RegexOption.IGNORE_CASE)

    /** 乱码/哈希样文件名（如 obj-wo3D…703e.flac）或纯哈希、UUID 字符串。 */
    fun isGarbageName(value: String?): Boolean {
        val raw = value?.trim().orEmpty()
        if (raw.isEmpty()) return false
        val lower = raw.lowercase(Locale.ROOT)
        if (lower.startsWith("obj-") || lower.startsWith("obj_") || lower.startsWith("obj.")) return true
        if (OBJ_PREFIX.containsMatchIn(lower)) return true
        val stem = lower.replace(AUDIO_EXT, "")
        if (UUID_RE.matches(stem) || HEX_RE.matches(stem)) return true
        if (AUDIO_EXT.containsMatchIn(lower) && (HASH_TOKEN_RE.containsMatchIn(stem) || BASE64ISH_RE.matches(stem))) return true
        if (stem.length >= 16 && HASH_TOKEN_RE.containsMatchIn(stem) && stem.replace(Regex("[^0-9a-f]"), "").length >= 16) return true
        if (stem.length >= 20 && BASE64ISH_RE.matches(stem) && stem.any { it.isDigit() } && stem.any { it.isLetter() }) return true
        return false
    }

    /** 新值是否等于当前文件名/去掉扩展名的文件名（把文件名当歌名是破坏性来源之一）。 */
    fun isFileNameLike(value: String?, fileName: String?): Boolean {
        val v = value?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val f = fileName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (v.isEmpty() || f.isEmpty()) return false
        val fStem = AUDIO_EXT.replace(f, "")
        return v == f || v == fStem
    }

    /** 旧值是正常文字标签，新值却可疑/为空/文件名样 → 新值更差，禁止作为新值。 */
    fun suspiciousReplacement(label: String, old: String?, new: String?, fileName: String? = null): String? {
        val n = new?.trim().orEmpty()
        val o = old?.trim().orEmpty()
        if (n.isBlank()) return if (o.isNotBlank()) "$label：新值为空，保留旧值「$o」" else null
        if (isGarbageName(n)) return "$label：新值「$n」是乱码/哈希样文件名，已拦下，保留旧值" + if (o.isNotBlank()) "「$o」" else ""
        if (isFileNameLike(n, fileName)) return "$label：新值「$n」是文件名，不是正确标签，已拦下" + if (o.isNotBlank()) "，保留旧值「$o」" else ""
        if (o.isNotBlank() && o != n) {
            val oldGood = !isGarbageName(o) && !isFileNameLike(o, fileName) && o.length <= 120
            val newSuspicious = n.length > 120 || (n.count { it.isDigit() } > n.length * 0.5 && n.length >= 12)
            if (oldGood && newSuspicious) return "$label：新值「${n.take(40)}…」明显比旧值「$o」差，已拦下"
        }
        return null
    }

    /** 从文件名解析前，先判断文件名是否可信；obj- 哈希名返回 null，不当歌名。 */
    fun safeNameFromFilename(fileName: String?): String? {
        val stem = AUDIO_EXT.replace(fileName?.trim().orEmpty(), "").trim()
        if (stem.isBlank() || isGarbageName(stem)) return null
        return stem
    }

    /** 按模板从文件名解析「歌名 - 歌手」等常见格式；乱码名一律拒绝。 */
    fun parseFromFilename(fileName: String?, separator: String = " - "): Pair<String, String>? {
        val stem = safeNameFromFilename(fileName) ?: return null
        val parts = stem.split(separator).map { it.trim() }.filter { it.isNotBlank() }
        if (parts.isEmpty()) return null
        return if (parts.size >= 2) parts[0] to parts.drop(1).joinToString(separator) else parts[0] to ""
    }
}