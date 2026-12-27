package com.olbyine.music.data

import java.util.Locale

/** 准备写入下载文件的歌词：优先带时间轴的 LRC，其次纯文本。 */
data class DownloadLyricsPayload(
    val text: String,
    val timed: Boolean,
)

/**
 * 下载落盘时的歌词文本整理：
 * 1. 行级 LRC 时间戳完整保留（优先）；
 * 2. 没有行级 LRC 时，把逐字 YRC 转成行级 LRC；
 * 3. 两者都没有时间轴时才退回纯文本；
 * 4. 有翻译且同一时间戳时按原顺序追加在原文行后，不另起偏离时间轴的结构。
 */
object DownloadLyrics {
    private val TIMED_LINE = Regex("(?m)^\\s*\\[\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?]")
    private val TIMED_STAMP = Regex("^\\[\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?]")
    private val YRC_LINE = Regex("^\\[(\\d{1,12}),(\\d{1,12})](.*)$")
    private val WORD_TAG = Regex("<\\d+,\\d+(?:,-?\\d+)?>")
    private val QRC_WORD_TAG = Regex("\\(\\d+,\\d+(?:,-?\\d+)?\\)")

    fun format(lyrics: StoredLyrics?): DownloadLyricsPayload? {
        if (lyrics == null) return null
        val lineText = lyrics.lyrics.trim()
        val wordRaw = lyrics.wordLyrics.trim()

        var base = ""
        var timed = false
        if (lineText.isNotBlank() && hasTimedLrc(lineText)) {
            base = lineText
            timed = true
        } else if (wordRaw.isNotBlank()) {
            val normalized = normalizeSyncedLyrics(wordRaw)
            if (normalized.isNotBlank() && hasTimedLrc(normalized)) {
                base = normalized
                timed = true
            }
        }
        if (base.isBlank()) {
            base = when {
                lineText.isNotBlank() -> lineText
                wordRaw.isNotBlank() -> plainFromSynced(wordRaw)
                else -> ""
            }.trim()
            timed = hasTimedLrc(base)
        }
        if (base.isBlank()) return null

        val merged = if (timed && lyrics.translationLyrics.isNotBlank()) {
            mergeTranslations(base, lyrics.translationLyrics.trim())
        } else {
            base
        }
        val text = merged.trim()
        if (text.isBlank()) return null
        return DownloadLyricsPayload(text = text, timed = timed)
    }

    fun hasTimedLrc(text: String): Boolean = TIMED_LINE.containsMatchIn(text)

    /** 逐字 YRC / QRC 转成带行时间戳的 LRC；本身已是 LRC 时原样返回。 */
    private fun normalizeSyncedLyrics(raw: String): String {
        if (hasTimedLrc(raw)) return raw.trim()
        val lines = ArrayList<String>()
        var converted = 0
        raw.lineSequence().forEach { original ->
            val line = original.trim()
            if (line.isEmpty()) return@forEach
            val yrc = YRC_LINE.matchEntire(line)
            if (yrc != null) {
                val start = yrc.groupValues[1].toLongOrNull()
                val text = stripWordTags(yrc.groupValues[3]).trim()
                if (start != null && text.isNotBlank()) {
                    lines += "[${lrcTime(start)}]$text"
                    converted++
                }
                return@forEach
            }
            if (line.startsWith("[") && !hasTimedLrc(line)) {
                // 保留 [ar:歌手] / [ti:标题] 等 LRC 元数据行
                if (Regex("^\\[[a-zA-Z][a-zA-Z0-9_-]*:[^\\]]*]$").matches(line)) lines += line
                return@forEach
            }
            val text = stripWordTags(line).trim()
            if (text.isNotBlank()) lines += text
        }
        return if (converted > 0) lines.joinToString("\n") else ""
    }

    private fun plainFromSynced(raw: String): String = raw.lineSequence()
        .map { line ->
            val trimmed = line.trim()
            val yrc = YRC_LINE.matchEntire(trimmed)
            val body = if (yrc != null) yrc.groupValues[3] else trimmed
            if (body.isBlank() || (body.startsWith("[") && Regex("^\\[[a-zA-Z][a-zA-Z0-9_-]*:.*]$").matches(body))) {
                ""
            } else {
                stripWordTags(body).trim()
            }
        }
        .filter(String::isNotBlank)
        .joinToString("\n")

    private fun stripWordTags(text: String): String = text
        .replace(WORD_TAG, "")
        .replace(QRC_WORD_TAG, "")
        .trim()

    private fun lrcTime(ms: Long): String {
        val minutes = ms / 60_000L
        val seconds = (ms % 60_000L) / 1_000L
        val hundredths = (ms % 1_000L) / 10L
        return String.format(Locale.ROOT, "%02d:%02d.%02d", minutes, seconds, hundredths)
    }

    private fun stampOf(line: String): String {
        val trimmed = line.trimStart()
        return TIMED_STAMP.find(trimmed)?.value.orEmpty()
    }

    private fun mergeTranslations(base: String, translation: String): String {
        val translated = HashMap<String, String>()
        translation.lineSequence().forEach { original ->
            val line = original.trim()
            val stamp = stampOf(line)
            if (stamp.isNotEmpty()) {
                val text = line.removePrefix(stamp).trim()
                if (text.isNotEmpty()) translated[stamp] = text
            }
        }
        if (translated.isEmpty()) return base
        val out = ArrayList<String>()
        base.lineSequence().forEach { line ->
            out += line
            val stamp = stampOf(line)
            if (stamp.isNotEmpty()) {
                translated[stamp]?.let { text -> out += "$stamp$text" }
            }
        }
        return out.joinToString("\n")
    }
}