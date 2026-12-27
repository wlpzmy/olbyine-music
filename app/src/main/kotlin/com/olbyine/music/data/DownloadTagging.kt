package com.olbyine.music.data

import java.io.File

enum class DownloadLyricStatus {
    WRITTEN_TIMED,
    WRITTEN_PLAIN,
    NO_LYRICS,
    DISABLED,
    FAILED,
    UNSUPPORTED;

    fun summary(detail: String = ""): String = when (this) {
        WRITTEN_TIMED -> "已写入歌词（带时间轴）"
        WRITTEN_PLAIN -> "已写入歌词（纯文本）"
        NO_LYRICS -> "无歌词，已跳过写入"
        DISABLED -> "未写入歌词（已关闭）"
        FAILED -> "歌词写入失败" + detail.trim().takeIf { it.isNotEmpty() }?.let { "：$it" }.orEmpty()
        UNSUPPORTED -> detail.trim().ifEmpty { "当前格式不支持内嵌歌词，音频已保留" }
    }
}

/** 下载落盘阶段的标签/封面/歌词写入结果，供下载器展示状态与测试直接验证。 */
data class DownloadTagOutcome(
    val supported: Boolean,
    val tagged: Boolean,
    val coverEmbedded: Boolean,
    val lyricsEmbedded: Boolean,
    val lyricsTimed: Boolean,
    val lyricsStatus: DownloadLyricStatus,
    val lyricsMessage: String,
    val snapshot: AudioFileTagSnapshot? = null,
)

/**
 * 下载文件的元数据落盘（不重新编码音频）：
 * MP3 -> ID3v2.3（含 USLT）；FLAC -> VORBIS_COMMENT LYRICS；M4A -> ©lyr；WAV -> RIFF id3 $USLT。
 * OGG/Opus 等不支持的格式只返回状态，不修改文件；歌词写入失败也保留已下载音频。
 */
object DownloadTagging {
    fun apply(
        file: File,
        values: AudioFileTagValues,
        cover: ByteArray?,
        lyricsPayload: DownloadLyricsPayload?,
        embedLyrics: Boolean,
    ): DownloadTagOutcome {
        val format = AudioFileTagWriter.detectFormat(file, file.extension)
        if (!AudioFileTagWriter.isSupported(format)) return unsupported(format)
        val lyricsText = if (embedLyrics) lyricsPayload?.text.orEmpty() else ""
        val result = AudioFileTagWriter.write(
            file,
            values.copy(cover = cover, lyrics = lyricsText),
            AudioFileTagWriteOptions(
                writeText = true,
                writeCover = true,
                writeLyrics = embedLyrics && lyricsText.isNotBlank(),
                overwriteTags = true,
                overwriteCover = true,
                overwriteLyrics = true,
            ),
        )
        val snapshot = result.readback ?: runCatching { AudioFileTagWriter.read(file) }.getOrNull()
        val success = result.success
        val normalizedExpected = lyricsPayload?.text?.trim()?.replace("\r\n", "\n").orEmpty()
        val normalizedReadback = snapshot?.lyrics?.trim()?.replace("\r\n", "\n").orEmpty()
        val lyricsEmbedded: Boolean
        val lyricsTimed: Boolean
        val status: DownloadLyricStatus
        val message: String
        when {
            !embedLyrics -> {
                lyricsEmbedded = false
                lyricsTimed = false
                status = DownloadLyricStatus.DISABLED
                message = ""
            }
            lyricsPayload == null -> {
                lyricsEmbedded = false
                lyricsTimed = false
                status = DownloadLyricStatus.NO_LYRICS
                message = ""
            }
            success && normalizedReadback == normalizedExpected -> {
                lyricsEmbedded = true
                lyricsTimed = lyricsPayload.timed
                status = if (lyricsPayload.timed) DownloadLyricStatus.WRITTEN_TIMED else DownloadLyricStatus.WRITTEN_PLAIN
                message = ""
            }
            else -> {
                lyricsEmbedded = false
                lyricsTimed = false
                status = DownloadLyricStatus.FAILED
                message = if (!success) {
                    result.message.takeIf(String::isNotBlank) ?: "写入标签时失败，原音频已保留"
                } else {
                    "写入后读回核对未找到一致的歌词"
                }
            }
        }
        return DownloadTagOutcome(
            supported = true,
            tagged = success && snapshot != null && (snapshot.title.isNotBlank() || snapshot.artist.isNotBlank()),
            coverEmbedded = success && (snapshot?.coverBytes ?: 0) > 0,
            lyricsEmbedded = lyricsEmbedded,
            lyricsTimed = lyricsTimed,
            lyricsStatus = status,
            lyricsMessage = message,
            snapshot = snapshot,
        )
    }

    fun unsupported(format: String): DownloadTagOutcome = DownloadTagOutcome(
        supported = false,
        tagged = false,
        coverEmbedded = false,
        lyricsEmbedded = false,
        lyricsTimed = false,
        lyricsStatus = DownloadLyricStatus.UNSUPPORTED,
        lyricsMessage = "${format.ifBlank { "当前格式" }.uppercase()} 暂不支持写入标签与歌词，音频文件已保留",
    )
}