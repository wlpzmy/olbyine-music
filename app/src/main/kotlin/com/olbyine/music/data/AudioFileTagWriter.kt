package com.olbyine.music.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/** 实际从音频文件读出的标签快照，也用于写入前后对比和写入后核对。 */
data class AudioFileTagSnapshot(
    val format: String,
    val supported: Boolean,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val albumArtist: String = "",
    val trackNumber: Int = 0,
    val year: Int = 0,
    val coverBytes: Int = 0,
    val coverMime: String = "",
    val coverDigest: String = "",
    val coverData: ByteArray? = null,
    val lyrics: String = "",
    val timedLyrics: Boolean = false,
    val composer: String = "",
    val lyricist: String = "",
    val genre: String = "",
    val trackTotal: Int = 0,
    val discNumber: Int = 0,
)

/** 准备写入的字段；空白文本或 null 封面表示没有匹配到该项。 */
data class AudioFileTagValues(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val albumArtist: String = "",
    val trackNumber: Int = 0,
    val year: Int = 0,
    val cover: ByteArray? = null,
    val lyrics: String = "",
    val composer: String = "",
    val lyricist: String = "",
    val genre: String = "",
    val trackTotal: Int = 0,
    val discNumber: Int = 0,
)

data class AudioFileTagWriteOptions(
    val writeText: Boolean = true,
    val writeCover: Boolean = true,
    val writeLyrics: Boolean = true,
    val overwriteTags: Boolean = true,
    val overwriteCover: Boolean = true,
    val overwriteLyrics: Boolean = true,
)

data class AudioFileTagWriteResult(
    val success: Boolean,
    val message: String,
    val format: String = "",
    val supported: Boolean = true,
    val readback: AudioFileTagSnapshot? = null,
    val audioDigestBefore: String = "",
    val audioDigestAfter: String = "",
    val bytesBefore: Long = 0L,
    val bytesAfter: Long = 0L,
)

/**
 * 只改音频文件元数据，不重新编码音频。
 * MP3: ID3v2.3；FLAC: VORBIS_COMMENT + PICTURE；M4A: iTunes ilst（并修正 stco/co64）；
 * WAV: RIFF 内的 ID3 块（同时更新已有 LIST/INFO 冲突字段）；OGG/Opus 明确拒绝且不碰原文件。
 */
object AudioFileTagWriter {
    fun detectFormat(file: File, fallbackExtension: String = ""): String {
        val head = runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val bytes = ByteArray(12)
                val n = raf.read(bytes)
                bytes.copyOf(maxOf(n, 0))
            }
        }.getOrDefault(ByteArray(0))
        if (head.size >= 3 && head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) {
            val inner = runCatching {
                RandomAccessFile(file, "r").use { raf ->
                    val header = ByteArray(10)
                    if (raf.read(header) != 10) return@use null
                    val size = synchsafe(header, 6)
                    raf.seek(10L + size)
                    val magic = ByteArray(4)
                    if (raf.read(magic) == 4) magic else null
                }
            }.getOrNull()
            if (inner != null && inner.ascii(0, 4) == "fLaC") return "flac"
            return "mp3"
        }
        if (head.size >= 4) {
            return when {
                head.ascii(0, 4) == "fLaC" -> "flac"
                head.ascii(0, 4) == "OggS" -> "ogg"
                head.ascii(0, 4) == "RIFF" && head.size >= 12 && head.ascii(8, 4) == "WAVE" -> "wav"
                head.ascii(0, 4) == "FORM" -> "aiff"
                head.size >= 8 && head.ascii(4, 4) == "ftyp" -> "m4a"
                (head[0].toInt() and 0xFF) == 0xFF && (head[1].toInt() and 0xE0) == 0xE0 -> "mp3"
                else -> fallbackExtension.lowercase(Locale.ROOT)
            }
        }
        return fallbackExtension.lowercase(Locale.ROOT)
    }

    fun isSupported(format: String): Boolean = format == "mp3" || format == "flac" || format == "m4a" || format == "wav"

    fun read(file: File): AudioFileTagSnapshot? = runCatching {
        val format = detectFormat(file, file.extension)
        when (format) {
            "mp3" -> readMp3(file)
            "flac" -> readFlacSnapshot(file)
            "m4a" -> readM4a(file)
            "wav" -> readWav(file)
            "ogg" -> AudioFileTagSnapshot("ogg", false)
            else -> AudioFileTagSnapshot(format, false)
        }
    }.getOrNull()

    fun audioDigest(file: File): String = runCatching {
        val format = detectFormat(file, file.extension)
        val sha = MessageDigest.getInstance("SHA-256")
        RandomAccessFile(file, "r").use { raf ->
            val start = when (format) {
                "mp3" -> existingId3v2End(raf).let { if (it > 0) it else 0L }
                "flac" -> flacAudioOffset(raf)
                "m4a" -> 0L
                "wav" -> 0L
                else -> 0L
            }
            when (format) {
                "m4a" -> hashMdatPayload(raf, sha)
                "wav" -> hashWavData(raf, sha)
                "flac" -> hashRange(raf, start, raf.length(), sha)
                "mp3" -> hashRange(raf, start, raf.length(), sha)
                else -> hashRange(raf, 0L, raf.length(), sha)
            }
        }
        sha.digest().hex()
    }.getOrDefault("")

    fun write(
        target: File,
        values: AudioFileTagValues,
        options: AudioFileTagWriteOptions = AudioFileTagWriteOptions(),
    ): AudioFileTagWriteResult {
        val format = detectFormat(target, target.extension)
        val beforeBytes = target.length()
        val beforeDigest = audioDigest(target)
        if (!target.isFile) return AudioFileTagWriteResult(false, "文件不存在，无法写入", format, isSupported(format), bytesBefore = beforeBytes)
        if (!isSupported(format)) {
            val reason = when (format) {
                "ogg" -> "OGG/Opus 暂不支持写入标签（不会修改原文件）"
                "aiff" -> "AIFF 暂不支持写入标签（不会修改原文件）"
                else -> "不支持的音频格式 ${format.ifBlank { "未知" }}（不会修改原文件）"
            }
            return AudioFileTagWriteResult(false, reason, format, false, bytesBefore = beforeBytes)
        }
        if (!target.canWrite()) {
            return AudioFileTagWriteResult(false, "文件是只读权限，无法写入；原文件未改动", format, true, bytesBefore = beforeBytes, audioDigestBefore = beforeDigest)
        }
        val parent = target.parentFile ?: return AudioFileTagWriteResult(false, "无法定位文件目录，原文件未改动", format, true, bytesBefore = beforeBytes, audioDigestBefore = beforeDigest)
        if (!parent.canWrite()) {
            return AudioFileTagWriteResult(false, "所在目录不可写（可能是只读存储或未授权存储权限）；原文件未改动", format, true, bytesBefore = beforeBytes, audioDigestBefore = beforeDigest)
        }
        val temp = File(parent, ".${target.name}.olbyine-${UUID.randomUUID().toString().take(8)}.tmp")
        val backup = File(parent, ".${target.name}.olbyine-${UUID.randomUUID().toString().take(8)}.bak")
        try {
            val expected = when (format) {
                "mp3" -> writeMp3(target, temp, values, options)
                "flac" -> writeFlac(target, temp, values, options)
                "m4a" -> writeM4a(target, temp, values, options)
                "wav" -> writeWav(target, temp, values, options)
                else -> false
            }
            if (!expected) {
                temp.delete()
                return AudioFileTagWriteResult(false, "写入标签失败：文件结构异常，原文件未改动", format, true, bytesBefore = beforeBytes, audioDigestBefore = beforeDigest)
            }
            val tempDigest = audioDigest(temp)
            if (beforeDigest.isNotEmpty() && tempDigest != beforeDigest) {
                temp.delete()
                return AudioFileTagWriteResult(false, "校验失败：音频数据发生变化，已放弃写入，原文件未改动", format, true, bytesBefore = beforeBytes, audioDigestBefore = beforeDigest)
            }
            val tempSnapshot = read(temp)
            if (tempSnapshot == null) {
                temp.delete()
                return AudioFileTagWriteResult(false, "校验失败：临时文件标签无法读回，已放弃写入，原文件未改动", format, true, bytesBefore = beforeBytes, audioDigestBefore = beforeDigest)
            }
            if (!replaceAtomically(temp, target, backup)) {
                temp.delete()
                if (backup.exists() && !target.exists()) backup.renameTo(target)
                return AudioFileTagWriteResult(false, "写入失败：无法替换原文件（存储只读或空间不足），原文件保持完好", format, true, bytesBefore = beforeBytes, audioDigestBefore = beforeDigest)
            }
            backup.delete()
            val readback = read(target)
            val afterDigest = audioDigest(target)
            val ok = readback != null && afterDigest == beforeDigest
            return AudioFileTagWriteResult(
                success = ok,
                message = if (ok) "标签已写入并读回核对通过" else "文件已替换，但写入后核对未通过，请重试",
                format = format,
                supported = true,
                readback = readback,
                audioDigestBefore = beforeDigest,
                audioDigestAfter = afterDigest,
                bytesBefore = beforeBytes,
                bytesAfter = target.length(),
            )
        } catch (error: Throwable) {
            temp.delete()
            if (backup.exists() && !target.exists()) backup.renameTo(target)
            return AudioFileTagWriteResult(
                success = false,
                message = "写入失败：${error.message ?: error.javaClass.simpleName}；原文件未改动",
                format = format,
                supported = true,
                bytesBefore = beforeBytes,
                bytesAfter = target.length(),
                audioDigestBefore = beforeDigest,
            )
        }
    }

    private fun replaceAtomically(temp: File, target: File, backup: File): Boolean {
        return runCatching {
            try {
                Files.move(target.toPath(), backup.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Throwable) {
                if (!target.renameTo(backup)) return false
            }
            val moved = try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                true
            } catch (_: Throwable) {
                temp.renameTo(target)
            }
            if (!moved) {
                backup.renameTo(target)
                false
            } else true
        }.getOrDefault(false)
    }

    // ======================= ID3（MP3 / WAV 共用） =======================

    private data class Id3Frame(val id: String, val data: ByteArray)
    private data class ParsedId3(
        val version: Int,
        val frames: List<Id3Frame>,
        val endOffset: Long,
        val title: String,
        val artist: String,
        val album: String,
        val albumArtist: String,
        val track: Int,
        val year: Int,
        val cover: ByteArray?,
        val coverMime: String,
        val lyrics: String,
        val composer: String = "",
        val lyricist: String = "",
        val genre: String = "",
        val trackTotal: Int = 0,
        val discNumber: Int = 0,
    )

    private fun readId3FromFile(file: File): ParsedId3? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val header = ByteArray(10)
            if (raf.read(header) != 10) return@use null
            if (!(header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte())) return@use null
            parseId3Header(header, raf)
        }
    }.getOrNull()

    private fun parseId3Header(header: ByteArray, raf: RandomAccessFile): ParsedId3 {
        val version = header[3].toInt() and 0xFF
        val tagSize = synchsafe(header, 6)
        val footer = if ((header[5].toInt() and 0x10) != 0) 10 else 0
        val body = if (tagSize > 0 && tagSize < 64 * 1024 * 1024) {
            raf.readBytesCompat(tagSize)
        } else ByteArray(0)
        val frames = parseId3Frames(body, version)
        var title = ""
        var artist = ""
        var album = ""
        var albumArtist = ""
        var track = 0
        var year = 0
        var cover: ByteArray? = null
        var coverMime = ""
        var lyrics = ""
        var composer = ""; var lyricist = ""; var genre = ""
        var trackTotal = 0; var discNumber = 0
        frames.forEach { frame ->
            val text = decodeId3Text(frame.data)
            when (frame.id) {
                "TIT2" -> if (title.isBlank()) title = text
                "TPE1" -> if (artist.isBlank()) artist = text
                "TALB" -> if (album.isBlank()) album = text
                "TPE2" -> if (albumArtist.isBlank()) albumArtist = text
                "TRCK" -> {
                    if (track == 0) track = text.substringBefore('/').trim().toIntOrNull() ?: 0
                    if (trackTotal == 0) trackTotal = text.substringAfter('/', "").trim().toIntOrNull() ?: 0
                }
                "TCOM" -> if (composer.isBlank()) composer = text
                "TEXT" -> if (lyricist.isBlank()) lyricist = text
                "TCON" -> if (genre.isBlank()) genre = text
                "TPOS" -> if (discNumber == 0) discNumber = text.substringBefore('/').trim().toIntOrNull() ?: 0
                "TDRC", "TYER" -> if (year == 0) year = text.take(4).toIntOrNull() ?: 0
                "USLT", "ULT" -> if (lyrics.isBlank()) lyrics = decodeUslt(frame.data).orEmpty()
                "SYLT", "SLT" -> if (lyrics.isBlank()) lyrics = decodeSylt(frame.data).orEmpty()
                "APIC", "PIC" -> if (cover == null) {
                    parseApic(frame.data, frame.id == "PIC")?.let { (mime, bytes) ->
                        coverMime = mime
                        cover = bytes
                    }
                }
                "TXXX", "TXX" -> if (lyrics.isBlank()) {
                    val (key, value) = decodeTxxx(frame.data)
                    if (key.contains("lyric", ignoreCase = true) && value.isNotBlank()) lyrics = value
                }
            }
        }
        return ParsedId3(version, frames, 10L + tagSize + footer, title, artist, album, albumArtist, track, year, cover, coverMime, lyrics, composer, lyricist, genre, trackTotal, discNumber)
    }

    private fun parseId3Frames(body: ByteArray, version: Int): List<Id3Frame> {
        val out = ArrayList<Id3Frame>()
        var pos = 0
        val idLen = if (version == 2) 3 else 4
        val headerLen = if (version == 2) 6 else 10
        while (pos + headerLen <= body.size) {
            val idRaw = body.ascii(pos, idLen)
            if (idRaw.isEmpty() || idRaw[0] == '\u0000' || idRaw.any { it.code !in 48..57 && it.code !in 65..90 }) break
            val size = when (version) {
                2 -> ((body[pos + 3].toInt() and 0xFF) shl 16) or ((body[pos + 4].toInt() and 0xFF) shl 8) or (body[pos + 5].toInt() and 0xFF)
                4 -> synchsafe(body, pos + 4)
                else -> plainSizeBe(body, pos + 4)
            }
            if (size <= 0 || pos + headerLen + size > body.size) break
            val data = body.copyOfRange(pos + headerLen, pos + headerLen + size)
            val id = when (idRaw) {
                "TT2" -> "TIT2"
                "TP1" -> "TPE1"
                "TAL" -> "TALB"
                "TP2" -> "TPE2"
                "TRK" -> "TRCK"
                "TYE" -> "TYER"
                "ULT" -> "USLT"
                "SLT" -> "SYLT"
                "TXX" -> "TXXX"
                "PIC" -> "APIC"
                else -> idRaw
            }
            out += Id3Frame(id, if (idRaw == "PIC" && id == "APIC") convertPicToApic(data) else data)
            pos += headerLen + size
        }
        return out
    }

    private fun convertPicToApic(data: ByteArray): ByteArray {
        // v2.2 PIC: encoding + 3-byte mime + type + desc + data；转成 APIC 需要的 mime\0 结构
        if (data.size < 5) return data
        val enc = data[0]
        val mime = data.ascii(1, 3).let { if (it.equals("PNG", true)) "image/png" else "image/jpeg" }
        val out = ByteArrayOutputStream()
        out.write(enc.toInt())
        out.write(mime.toByteArray(StandardCharsets.ISO_8859_1))
        out.write(0)
        out.write(data.copyOfRange(4, data.size))
        return out.toByteArray()
    }

    private fun decodeId3Text(data: ByteArray): String {
        if (data.isEmpty()) return ""
        val enc = data[0].toInt() and 0xFF
        val text = decodeId3Bytes(data, 1, data.size, enc)
        return text.trim('\u0000').let { if ('\u0000' in it) it.substringBefore('\u0000') else it }.trim()
    }

    private fun decodeId3Bytes(data: ByteArray, from: Int, to: Int, enc: Int): String {
        if (from >= to) return ""
        val charset = when (enc) {
            1 -> StandardCharsets.UTF_16
            2 -> StandardCharsets.UTF_16BE
            3 -> StandardCharsets.UTF_8
            else -> StandardCharsets.ISO_8859_1
        }
        return String(data, from, to - from, charset).removePrefix("\uFEFF")
    }

    private fun terminatorLen(enc: Int) = if (enc == 1 || enc == 2) 2 else 1

    private fun findTerminator(data: ByteArray, from: Int, enc: Int): Int {
        val step = terminatorLen(enc)
        var i = from
        while (i + step - 1 < data.size) {
            if (step == 1 && data[i] == 0.toByte()) return i
            if (step == 2 && data[i] == 0.toByte() && data[i + 1] == 0.toByte()) return i
            i += step
        }
        return data.size
    }

    private fun decodeUslt(data: ByteArray): String? {
        if (data.size < 5) return null
        val enc = data[0].toInt() and 0xFF
        val descEnd = findTerminator(data, 4, enc)
        val start = (descEnd + terminatorLen(enc)).coerceAtMost(data.size)
        return decodeId3Bytes(data, start, data.size, enc).trim('\u0000').ifBlank { null }
    }

    private fun decodeSylt(data: ByteArray): String? {
        if (data.size < 7) return null
        val enc = data[0].toInt() and 0xFF
        if (data[4].toInt() != 2) return null
        var pos = (findTerminator(data, 6, enc) + terminatorLen(enc)).coerceAtMost(data.size)
        val sb = StringBuilder()
        while (pos < data.size) {
            val end = findTerminator(data, pos, enc)
            val text = decodeId3Bytes(data, pos, end, enc).trim('\n', '\r')
            pos = end + terminatorLen(enc)
            if (pos + 4 > data.size) break
            val ms = plainSizeBe(data, pos).toLong()
            pos += 4
            if (text.isNotBlank()) {
                val m = ms / 60000
                val s = (ms % 60000) / 1000
                val cs = (ms % 1000) / 10
                sb.append("[%02d:%02d.%02d]".format(m, s, cs)).append(text).append('\n')
            }
        }
        return sb.toString().ifBlank { null }
    }

    private fun decodeTxxx(data: ByteArray): Pair<String, String> {
        if (data.size < 2) return "" to ""
        val enc = data[0].toInt() and 0xFF
        val end = findTerminator(data, 1, enc)
        val key = decodeId3Bytes(data, 1, end, enc)
        val start = (end + terminatorLen(enc)).coerceAtMost(data.size)
        return key to decodeId3Bytes(data, start, data.size, enc).trim('\u0000')
    }

    private fun parseApic(data: ByteArray, legacyPic: Boolean = false): Pair<String, ByteArray>? {
        if (data.size < 4) return null
        val enc = data[0].toInt() and 0xFF
        var pos = 1
        val mime: String
        if (legacyPic) {
            val fmt = data.ascii(1, 3)
            mime = if (fmt.equals("PNG", true)) "image/png" else "image/jpeg"
            pos = 4
        } else {
            val end = findTerminator(data, 1, 0)
            mime = data.ascii(1, (end - 1).coerceAtLeast(0)).trim('\u0000').ifBlank { "image/jpeg" }
            pos = (end + 1).coerceAtMost(data.size)
        }
        if (pos >= data.size) return null
        pos++ // picture type
        val descEnd = findTerminator(data, pos, enc)
        pos = (descEnd + terminatorLen(enc)).coerceAtMost(data.size)
        if (pos >= data.size) return null
        val bytes = data.copyOfRange(pos, data.size)
        val realMime = when {
            bytes.size > 8 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() -> "image/png"
            mime.contains("png", ignoreCase = true) -> "image/png"
            else -> mime
        }
        return realMime to bytes
    }

    private fun existingId3v2End(raf: RandomAccessFile): Long {
        val save = raf.filePointer
        raf.seek(0)
        val header = ByteArray(10)
        val n = raf.read(header)
        raf.seek(save)
        if (n < 10 || header[0] != 'I'.code.toByte() || header[1] != 'D'.code.toByte() || header[2] != '3'.code.toByte()) return 0L
        val footer = if ((header[5].toInt() and 0x10) != 0) 10 else 0
        return 10L + synchsafe(header, 6) + footer
    }

    private fun writeMp3(target: File, temp: File, values: AudioFileTagValues, options: AudioFileTagWriteOptions): Boolean {
        val existing = readId3FromFile(target)
        val oldFrames = existing?.frames.orEmpty()
        val old = existing
        val frames = ArrayList<Id3Frame>()
        val removeTextIds = ArrayList<String>()
        val replaceTitle = options.writeText && values.title.isNotBlank() && (options.overwriteTags || old?.title.isNullOrBlank())
        val replaceArtist = options.writeText && values.artist.isNotBlank() && (options.overwriteTags || old?.artist.isNullOrBlank())
        val replaceAlbum = options.writeText && values.album.isNotBlank() && (options.overwriteTags || old?.album.isNullOrBlank())
        val replaceAlbumArtist = options.writeText && values.albumArtist.isNotBlank() && (options.overwriteTags || old?.albumArtist.isNullOrBlank())
        val replaceTrack = options.writeText && values.trackNumber > 0 && (options.overwriteTags || (old?.track ?: 0) <= 0)
        val replaceYear = options.writeText && values.year > 0 && (options.overwriteTags || (old?.year ?: 0) <= 0)
        val replaceComposer = options.writeText && values.composer.isNotBlank() && (options.overwriteTags || old?.composer.isNullOrBlank())
        val replaceLyricist = options.writeText && values.lyricist.isNotBlank() && (options.overwriteTags || old?.lyricist.isNullOrBlank())
        val replaceGenre = options.writeText && values.genre.isNotBlank() && (options.overwriteTags || old?.genre.isNullOrBlank())
        val replaceTrackTotal = options.writeText && values.trackTotal > 0 && (options.overwriteTags || (old?.trackTotal ?: 0) <= 0)
        val replaceDisc = options.writeText && values.discNumber > 0 && (options.overwriteTags || (old?.discNumber ?: 0) <= 0)
        if (replaceTitle) removeTextIds += "TIT2"
        if (replaceArtist) removeTextIds += "TPE1"
        if (replaceAlbum) removeTextIds += "TALB"
        if (replaceAlbumArtist) removeTextIds += "TPE2"
        if (replaceTrack) removeTextIds += "TRCK"
        if (replaceYear) removeTextIds += listOf("TDRC", "TYER")
        if (replaceComposer) removeTextIds += "TCOM"
        if (replaceLyricist) removeTextIds += "TEXT"
        if (replaceGenre) removeTextIds += "TCON"
        if (replaceTrack || replaceTrackTotal) removeTextIds += "TRCK"
        if (replaceDisc) removeTextIds += "TPOS"
        val replaceCover = options.writeCover && values.cover != null && (options.overwriteCover || old?.cover == null)
        val replaceLyrics = options.writeLyrics && values.lyrics.isNotBlank() && (options.overwriteLyrics || old?.lyrics.isNullOrBlank())
        oldFrames.forEach { frame ->
            val drop = when {
                frame.id in removeTextIds -> true
                replaceCover && (frame.id == "APIC" || frame.id == "PIC") -> true
                replaceLyrics && (frame.id == "USLT" || frame.id == "SYLT" || frame.id == "ULT" || frame.id == "SLT") -> true
                replaceLyrics && frame.id == "TXXX" && decodeTxxx(frame.data).first.contains("lyric", ignoreCase = true) -> true
                else -> false
            }
            if (!drop) frames += frame
        }
        if (replaceTitle) frames += Id3Frame("TIT2", encodeId3Text(values.title))
        if (replaceArtist) frames += Id3Frame("TPE1", encodeId3Text(values.artist))
        if (replaceAlbum) frames += Id3Frame("TALB", encodeId3Text(values.album))
        if (replaceAlbumArtist) frames += Id3Frame("TPE2", encodeId3Text(values.albumArtist))
        if (replaceTrack || replaceTrackTotal) {
            val total = values.trackTotal.takeIf { it > 0 } ?: (old?.trackTotal ?: 0)
            val num = values.trackNumber.takeIf { it > 0 } ?: (old?.track ?: 0)
            val text = when { num > 0 && total > 0 -> "$num/$total"; num > 0 -> num.toString(); total > 0 -> "0/$total"; else -> "" }
            if (text.isNotBlank()) frames += Id3Frame("TRCK", encodeId3Text(text))
        }
        if (replaceComposer) frames += Id3Frame("TCOM", encodeId3Text(values.composer))
        if (replaceLyricist) frames += Id3Frame("TEXT", encodeId3Text(values.lyricist))
        if (replaceGenre) frames += Id3Frame("TCON", encodeId3Text(values.genre))
        if (replaceDisc) frames += Id3Frame("TPOS", encodeId3Text(values.discNumber.toString()))
        if (replaceYear) frames += Id3Frame("TDRC", encodeId3Text(values.year.toString()))
        if (replaceCover) values.cover?.let { frames += Id3Frame("APIC", buildApic(it)) }
        if (replaceLyrics) frames += Id3Frame("USLT", buildUslt(values.lyrics))
        val id3 = buildId3(frames)
        val audioStart = existing?.endOffset ?: run {
            RandomAccessFile(target, "r").use { raf -> existingId3v2End(raf) }
        }
        RandomAccessFile(target, "r").use { input ->
            input.seek(audioStart)
            FileOutputStream(temp).use { out ->
                out.write(id3)
                copyRange(input, out, input.length() - audioStart)
                out.flush()
                out.fd.sync()
            }
        }
        return temp.length() > id3.size.toLong()
    }

    private fun encodeId3Text(value: String): ByteArray {
        val text = value.trim()
        return byteArrayOf(0x01) + byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(StandardCharsets.UTF_16LE)
    }

    private fun buildApic(cover: ByteArray): ByteArray {
        val mime = if (isPng(cover)) "image/png" else "image/jpeg"
        val out = ByteArrayOutputStream()
        out.write(0) // ISO-8859-1 description
        out.write(mime.toByteArray(StandardCharsets.ISO_8859_1))
        out.write(0)
        out.write(3) // front cover
        out.write(0) // empty description
        out.write(cover)
        return out.toByteArray()
    }

    private fun buildUslt(lyrics: String): ByteArray {
        val payload = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + lyrics.trim().toByteArray(StandardCharsets.UTF_16LE)
        // encoding(1)+lang(3)+empty descriptor terminator(2 for UTF-16)+text
        val result = ByteArrayOutputStream()
        result.write(0x01)
        result.write("chi".toByteArray(StandardCharsets.ISO_8859_1))
        result.write(0)
        result.write(0)
        result.write(payload)
        return result.toByteArray()
    }

    private fun buildId3(frames: List<Id3Frame>): ByteArray {
        val body = ByteArrayOutputStream()
        frames.forEach { frame ->
            if (frame.id.length != 4) return@forEach
            val header = ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN)
            header.put(frame.id.toByteArray(StandardCharsets.US_ASCII))
            header.putInt(frame.data.size)
            header.put(byteArrayOf(0, 0))
            body.write(header.array())
            body.write(frame.data)
        }
        body.write(ByteArray(1024))
        val bytes = body.toByteArray()
        val header = ByteArray(10)
        header[0] = 'I'.code.toByte(); header[1] = 'D'.code.toByte(); header[2] = '3'.code.toByte()
        header[3] = 3; header[4] = 0; header[5] = 0
        val size = bytes.size
        header[6] = ((size shr 21) and 0x7F).toByte()
        header[7] = ((size shr 14) and 0x7F).toByte()
        header[8] = ((size shr 7) and 0x7F).toByte()
        header[9] = (size and 0x7F).toByte()
        return header + bytes
    }

    private fun readMp3(file: File): AudioFileTagSnapshot {
        val id3 = readId3FromFile(file)
        val format = detectFormat(file, file.extension)
        return AudioFileTagSnapshot(
            format = format,
            supported = isSupported(format),
            title = id3?.title.orEmpty(),
            artist = id3?.artist.orEmpty(),
            album = id3?.album.orEmpty(),
            albumArtist = id3?.albumArtist.orEmpty(),
            trackNumber = id3?.track ?: 0,
            year = id3?.year ?: 0,
            coverBytes = id3?.cover?.size ?: 0,
            coverMime = id3?.coverMime.orEmpty(),
            coverDigest = id3?.cover?.let(::sha256Hex).orEmpty(),
            coverData = id3?.cover,
            lyrics = id3?.lyrics.orEmpty(),
            timedLyrics = id3?.lyrics?.let(::isTimedLrc) ?: false,
            composer = id3?.composer.orEmpty(),
            lyricist = id3?.lyricist.orEmpty(),
            genre = id3?.genre.orEmpty(),
            trackTotal = id3?.trackTotal ?: 0,
            discNumber = id3?.discNumber ?: 0,
        )
    }

    // ======================= FLAC =======================

    private data class FlacBlock(val type: Int, val data: ByteArray)

    private data class FlacParsed(
        val blocks: List<FlacBlock>,
        val audioOffset: Long,
        val title: String,
        val artist: String,
        val album: String,
        val albumArtist: String,
        val track: Int,
        val year: Int,
        val cover: ByteArray?,
        val coverMime: String,
        val lyrics: String,
        val composer: String = "",
        val lyricist: String = "",
        val genre: String = "",
        val trackTotal: Int = 0,
        val discNumber: Int = 0,
    )

    private fun parseFlac(file: File): FlacParsed? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val magic = ByteArray(4)
            if (raf.read(magic) != 4 || magic.ascii(0, 4) != "fLaC") return@use null
            val blocks = ArrayList<FlacBlock>()
            var last = false
            var guard = 0
            while (!last && guard++ < 512) {
                val head = ByteArray(4)
                if (raf.read(head) != 4) break
                last = (head[0].toInt() and 0x80) != 0
                val type = head[0].toInt() and 0x7F
                val length = ((head[1].toInt() and 0xFF) shl 16) or ((head[2].toInt() and 0xFF) shl 8) or (head[3].toInt() and 0xFF)
                val data = raf.readBytesCompat(length)
                if (data.size != length) return@use null
                blocks += FlacBlock(type, data)
            }
            val audioOffset = raf.filePointer
            var title = ""; var artist = ""; var album = ""; var albumArtist = ""
            var track = 0; var year = 0
            var cover: ByteArray? = null
            var coverMime = ""
            var lyrics = ""
            var composer = ""; var lyricist = ""; var genre = ""
            var trackTotal = 0; var discNumber = 0
            blocks.forEach { block ->
                if (block.type == 4) {
                    val vc = parseVorbisComment(block.data)
                    fun first(key: String): String = vc.entries.firstOrNull { it.substringBefore('=').uppercase(Locale.ROOT) == key }?.substringAfter('=', "").orEmpty()
                    if (title.isBlank()) title = first("TITLE")
                    if (artist.isBlank()) artist = first("ARTIST")
                    if (album.isBlank()) album = first("ALBUM")
                    if (albumArtist.isBlank()) albumArtist = first("ALBUMARTIST").ifBlank { first("ALBUM_ARTIST") }
                    if (track == 0) track = first("TRACKNUMBER").substringBefore('/').trim().toIntOrNull() ?: 0
                    if (trackTotal == 0) trackTotal = first("TRACKTOTAL").ifBlank { first("TOTALTRACKS") }.ifBlank { first("TRACKNUMBER").substringAfter('/', "") }.trim().toIntOrNull() ?: 0
                    if (composer.isBlank()) composer = first("COMPOSER")
                    if (lyricist.isBlank()) lyricist = first("LYRICIST")
                    if (genre.isBlank()) genre = first("GENRE")
                    if (discNumber == 0) discNumber = first("DISCNUMBER").substringBefore('/').trim().toIntOrNull() ?: 0
                    if (year == 0) year = first("DATE").take(4).toIntOrNull() ?: first("YEAR").take(4).toIntOrNull() ?: 0
                    if (lyrics.isBlank()) {
                        lyrics = listOf("SYNCEDLYRICS", "LYRICS", "UNSYNCEDLYRICS", "UNSYNCED LYRICS").firstNotNullOfOrNull { k ->
                            vc.entries.firstOrNull { it.substringBefore('=').uppercase(Locale.ROOT) == k }?.substringAfter('=', "")?.takeIf(String::isNotBlank)
                        }.orEmpty()
                    }
                } else if (block.type == 6 && cover == null) {
                    parseFlacPicture(block.data)?.let { (mime, bytes, picType) ->
                        if (picType == 3 || cover == null) {
                            coverMime = mime
                            cover = bytes
                        }
                    }
                }
            }
            FlacParsed(blocks, audioOffset, title, artist, album, albumArtist, track, year, cover, coverMime, lyrics, composer, lyricist, genre, trackTotal, discNumber)
        }
    }.getOrNull()

    private data class VorbisComment(val vendor: String, val entries: List<String>)

    private fun parseVorbisComment(data: ByteArray): VorbisComment {
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        if (buf.remaining() < 8) return VorbisComment("Olbyine", emptyList())
        val vendorLen = buf.int.coerceIn(0, buf.remaining())
        val vendor = String(ByteArray(vendorLen).also { buf.get(it) }, StandardCharsets.UTF_8)
        if (buf.remaining() < 4) return VorbisComment(vendor, emptyList())
        val count = buf.int
        val entries = ArrayList<String>()
        repeat(count.coerceIn(0, 100_000)) {
            if (buf.remaining() < 4) return@repeat
            val len = buf.int
            if (len < 0 || len > buf.remaining()) return@repeat
            val bytes = ByteArray(len).also { buf.get(it) }
            entries += String(bytes, StandardCharsets.UTF_8)
        }
        return VorbisComment(vendor, entries)
    }

    private fun parseFlacPicture(data: ByteArray): Triple<String, ByteArray, Int>? {
        if (data.size < 32) return null
        val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        val type = buf.int
        val mimeLen = buf.int
        if (mimeLen < 0 || mimeLen > buf.remaining()) return null
        val mimeBytes = ByteArray(mimeLen).also { buf.get(it) }
        val mime = String(mimeBytes, StandardCharsets.US_ASCII)
        val descLen = buf.int
        if (descLen < 0 || descLen > buf.remaining()) return null
        buf.position(buf.position() + descLen)
        if (buf.remaining() < 20) return null
        buf.int; buf.int; buf.int; buf.int // width height depth colors
        val picLen = buf.int
        if (picLen <= 0 || picLen > buf.remaining()) return null
        val pic = ByteArray(picLen).also { buf.get(it) }
        return Triple(mime, pic, type)
    }

    private fun writeFlac(target: File, temp: File, values: AudioFileTagValues, options: AudioFileTagWriteOptions): Boolean {
        val parsed = parseFlac(target) ?: return false
        val oldComment = parsed.blocks.firstOrNull { it.type == 4 }?.let { parseVorbisComment(it.data) }
        val entries = oldComment?.entries.orEmpty().toMutableList()
        val replaceTitle = options.writeText && values.title.isNotBlank() && (options.overwriteTags || parsed.title.isBlank())
        val replaceArtist = options.writeText && values.artist.isNotBlank() && (options.overwriteTags || parsed.artist.isBlank())
        val replaceAlbum = options.writeText && values.album.isNotBlank() && (options.overwriteTags || parsed.album.isBlank())
        val replaceAlbumArtist = options.writeText && values.albumArtist.isNotBlank() && (options.overwriteTags || parsed.albumArtist.isBlank())
        val replaceTrack = options.writeText && values.trackNumber > 0 && (options.overwriteTags || parsed.track <= 0)
        val replaceYear = options.writeText && values.year > 0 && (options.overwriteTags || parsed.year <= 0)
        val replaceComposer = options.writeText && values.composer.isNotBlank() && (options.overwriteTags || parsed.composer.isBlank())
        val replaceLyricist = options.writeText && values.lyricist.isNotBlank() && (options.overwriteTags || parsed.lyricist.isBlank())
        val replaceGenre = options.writeText && values.genre.isNotBlank() && (options.overwriteTags || parsed.genre.isBlank())
        val replaceTrackTotal = options.writeText && values.trackTotal > 0 && (options.overwriteTags || parsed.trackTotal <= 0)
        val replaceDisc = options.writeText && values.discNumber > 0 && (options.overwriteTags || parsed.discNumber <= 0)
        val replaceCover = options.writeCover && values.cover != null && (options.overwriteCover || parsed.cover == null)
        val replaceLyrics = options.writeLyrics && values.lyrics.isNotBlank() && (options.overwriteLyrics || parsed.lyrics.isBlank())
        val removeKeys = HashSet<String>()
        if (replaceTitle) removeKeys += "TITLE"
        if (replaceArtist) removeKeys += "ARTIST"
        if (replaceAlbum) removeKeys += "ALBUM"
        if (replaceAlbumArtist) removeKeys += setOf("ALBUMARTIST", "ALBUM_ARTIST")
        if (replaceTrack) removeKeys += "TRACKNUMBER"
        if (replaceTrackTotal) removeKeys += setOf("TRACKTOTAL", "TOTALTRACKS")
        if (replaceComposer) removeKeys += setOf("COMPOSER")
        if (replaceLyricist) removeKeys += setOf("LYRICIST")
        if (replaceGenre) removeKeys += setOf("GENRE")
        if (replaceDisc) removeKeys += setOf("DISCNUMBER", "DISC")
        if (replaceYear) removeKeys += "DATE"
        if (replaceLyrics) removeKeys += setOf("LYRICS", "SYNCEDLYRICS", "UNSYNCEDLYRICS", "UNSYNCED LYRICS")
        val kept = entries.filter { entry ->
            val key = entry.substringBefore('=').uppercase(Locale.ROOT)
            key !in removeKeys
        }.toMutableList()
        if (replaceTitle) kept += "TITLE=${values.title.trim()}"
        if (replaceArtist) kept += "ARTIST=${values.artist.trim()}"
        if (replaceAlbum) kept += "ALBUM=${values.album.trim()}"
        if (replaceAlbumArtist) kept += "ALBUMARTIST=${values.albumArtist.trim()}"
        if (replaceTrack) kept += "TRACKNUMBER=${values.trackNumber}"
        if (replaceTrackTotal) kept += "TRACKTOTAL=${values.trackTotal}"
        if (replaceComposer) kept += "COMPOSER=${values.composer.trim()}"
        if (replaceLyricist) kept += "LYRICIST=${values.lyricist.trim()}"
        if (replaceGenre) kept += "GENRE=${values.genre.trim()}"
        if (replaceDisc) kept += "DISCNUMBER=${values.discNumber}"
        if (replaceYear) kept += "DATE=${values.year}"
        if (replaceLyrics) kept += "LYRICS=${values.lyrics.trim()}"
        val vendor = oldComment?.vendor?.ifBlank { "Olbyine" } ?: "Olbyine"
        val newComment = FlacBlock(4, buildVorbisComment(vendor, kept))
        val newBlocks = ArrayList<FlacBlock>()
        var insertedComment = false
        parsed.blocks.forEach { block ->
            when {
                block.type == 4 -> {
                    if (!insertedComment) {
                        newBlocks += newComment
                        insertedComment = true
                    }
                }
                block.type == 6 && replaceCover -> Unit
                else -> newBlocks += block
            }
        }
        if (!insertedComment) {
            val idx = if (newBlocks.isNotEmpty() && newBlocks[0].type == 0) 1 else 0
            newBlocks.add(idx, newComment)
        }
        if (replaceCover) values.cover?.let {
            val picBlock = FlacBlock(6, buildFlacPicture(it))
            val idx = newBlocks.indexOfFirst { it.type == 6 }.let { if (it < 0) newBlocks.size else it + 1 }
            newBlocks.add(idx, picBlock)
        }
        RandomAccessFile(target, "r").use { input ->
            input.seek(parsed.audioOffset)
            FileOutputStream(temp).use { out ->
                out.write("fLaC".toByteArray(StandardCharsets.ISO_8859_1))
                newBlocks.forEachIndexed { index, block ->
                    val isLast = index == newBlocks.lastIndex
                    val head = byteArrayOf(
                        ((if (isLast) 0x80 else 0) or block.type).toByte(),
                        ((block.data.size shr 16) and 0xFF).toByte(),
                        ((block.data.size shr 8) and 0xFF).toByte(),
                        (block.data.size and 0xFF).toByte(),
                    )
                    out.write(head)
                    out.write(block.data)
                }
                copyRange(input, out, input.length() - parsed.audioOffset)
                out.flush()
                out.fd.sync()
            }
        }
        return true
    }

    private fun flacPictureType(data: ByteArray): Int = if (data.size >= 4) plainSizeBe(data, 0) else -1

    private fun buildVorbisComment(vendor: String, entries: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        val v = vendor.toByteArray(StandardCharsets.UTF_8)
        out.write(le32(v.size))
        out.write(v)
        out.write(le32(entries.size))
        entries.forEach {
            val b = it.toByteArray(StandardCharsets.UTF_8)
            out.write(le32(b.size))
            out.write(b)
        }
        return out.toByteArray()
    }

    private fun buildFlacPicture(cover: ByteArray): ByteArray {
        val mime = (if (isPng(cover)) "image/png" else "image/jpeg").toByteArray(StandardCharsets.US_ASCII)
        val buf = ByteBuffer.allocate(4 + 4 + mime.size + 4 + 4 * 4 + 4 + cover.size).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(3)
        buf.putInt(mime.size)
        buf.put(mime)
        buf.putInt(0) // desc
        buf.putInt(0); buf.putInt(0); buf.putInt(0); buf.putInt(0) // w h depth colors
        buf.putInt(cover.size)
        buf.put(cover)
        return buf.array()
    }

    private fun readFlacSnapshot(file: File): AudioFileTagSnapshot {
        val parsed = parseFlac(file)
        return AudioFileTagSnapshot(
            format = "flac",
            supported = true,
            title = parsed?.title.orEmpty(),
            artist = parsed?.artist.orEmpty(),
            album = parsed?.album.orEmpty(),
            albumArtist = parsed?.albumArtist.orEmpty(),
            trackNumber = parsed?.track ?: 0,
            year = parsed?.year ?: 0,
            coverBytes = parsed?.cover?.size ?: 0,
            coverMime = parsed?.coverMime.orEmpty(),
            coverDigest = parsed?.cover?.let(::sha256Hex).orEmpty(),
            coverData = parsed?.cover,
            lyrics = parsed?.lyrics.orEmpty(),
            timedLyrics = parsed?.lyrics?.let(::isTimedLrc) ?: false,
            composer = parsed?.composer.orEmpty(),
            lyricist = parsed?.lyricist.orEmpty(),
            genre = parsed?.genre.orEmpty(),
            trackTotal = parsed?.trackTotal ?: 0,
            discNumber = parsed?.discNumber ?: 0,
        )
    }

    private fun flacAudioOffset(raf: RandomAccessFile): Long {
        val save = raf.filePointer
        raf.seek(0)
        val magic = ByteArray(4)
        if (raf.read(magic) != 4 || magic.ascii(0, 4) != "fLaC") {
            raf.seek(save)
            return 0L
        }
        var last = false
        var guard = 0
        while (!last && guard++ < 512) {
            val head = ByteArray(4)
            if (raf.read(head) != 4) break
            last = (head[0].toInt() and 0x80) != 0
            val len = ((head[1].toInt() and 0xFF) shl 16) or ((head[2].toInt() and 0xFF) shl 8) or (head[3].toInt() and 0xFF)
            raf.seek(raf.filePointer + len)
        }
        val end = raf.filePointer
        raf.seek(save)
        return end
    }

    // ======================= M4A / MP4 =======================

    private data class Mp4Box(val type: String, val payload: ByteArray)

    private data class TopAtom(val type: String, val oldStart: Long, val headerLen: Int, val size: Long)

    private fun parseBoxes(data: ByteArray, start: Int = 0, end: Int = data.size): List<Mp4Box> {
        val out = ArrayList<Mp4Box>()
        var pos = start
        while (pos + 8 <= end) {
            var size = plainSizeBe(data, pos).toLong() and 0xFFFFFFFFL
            val type = data.ascii(pos + 4, 4)
            var header = 8
            if (size == 1L) {
                if (pos + 16 > end) break
                size = plainLongBe(data, pos + 8)
                header = 16
            } else if (size == 0L) {
                size = (end - pos).toLong()
            }
            if (size < header || pos + size > end) break
            out += Mp4Box(type, data.copyOfRange(pos + header, (pos + size).toInt()))
            pos += size.toInt()
        }
        return out
    }

    private fun parseMetaChildren(payload: ByteArray): List<Mp4Box> =
        if (payload.size < 4) emptyList() else parseBoxes(payload, 4, payload.size)

    private fun buildBox(type: String, payload: ByteArray): ByteArray {
        val out = ByteArray(8 + payload.size)
        out[0] = ((payload.size + 8) ushr 24).toByte()
        out[1] = ((payload.size + 8) ushr 16).toByte()
        out[2] = ((payload.size + 8) ushr 8).toByte()
        out[3] = (payload.size + 8).toByte()
        type.toByteArray(StandardCharsets.ISO_8859_1).copyInto(out, 4)
        payload.copyInto(out, 8)
        return out
    }

    private fun buildBoxes(boxes: List<Mp4Box>): ByteArray {
        val out = ByteArrayOutputStream()
        boxes.forEach { out.write(buildBox(it.type, it.payload)) }
        return out.toByteArray()
    }

    private fun readM4a(file: File): AudioFileTagSnapshot {
        val snapshot = runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val length = raf.length()
                var pos = 0L
                var ilst: List<Mp4Box>? = null
                while (pos + 8 <= length) {
                    raf.seek(pos)
                    val head = raf.readBytesCompat(8)
                    if (head.size < 8) break
                    var size = head.be32(0).toLong() and 0xFFFFFFFFL
                    val type = head.ascii(4, 4)
                    var header = 8
                    if (size == 1L) {
                        val ext = raf.readBytesCompat(8)
                        size = ext.be64(0)
                        header = 16
                    } else if (size == 0L) size = length - pos
                    if (size < header) break
                    if (type == "moov") {
                        val payload = raf.readBytesCompat((size - header).toInt())
                        ilst = findIlst(payload)
                    }
                    pos += size
                }
                ilst
            }
        }.getOrNull() ?: return AudioFileTagSnapshot("m4a", true)
        var title = ""; var artist = ""; var album = ""; var albumArtist = ""
        var track = 0; var year = 0
        var cover: ByteArray? = null
        var coverMime = ""
        var lyrics = ""
        snapshot.forEach { box ->
            val dataChild = parseBoxes(box.payload).firstOrNull { it.type == "data" } ?: return@forEach
            if (dataChild.payload.size < 8) return@forEach
            val indicator = dataChild.payload.be32(0)
            val content = dataChild.payload.copyOfRange(8, dataChild.payload.size)
            when (box.type) {
                "©nam" -> if (title.isBlank()) title = String(content, StandardCharsets.UTF_8)
                "©ART" -> if (artist.isBlank()) artist = String(content, StandardCharsets.UTF_8)
                "©alb" -> if (album.isBlank()) album = String(content, StandardCharsets.UTF_8)
                "aART" -> if (albumArtist.isBlank()) albumArtist = String(content, StandardCharsets.UTF_8)
                "©day" -> if (year == 0) year = String(content, StandardCharsets.UTF_8).take(4).toIntOrNull() ?: 0
                "trkn" -> if (track == 0 && content.size >= 4) track = ((content[2].toInt() and 0xFF) shl 8) or (content[3].toInt() and 0xFF)
                "©lyr" -> if (lyrics.isBlank()) lyrics = String(content, StandardCharsets.UTF_8)
                "covr" -> if (cover == null) {
                    cover = content
                    coverMime = if (indicator == 14 || isPng(content)) "image/png" else "image/jpeg"
                }
            }
        }
        return AudioFileTagSnapshot(
            format = "m4a",
            supported = true,
            title = title.trim(),
            artist = artist.trim(),
            album = album.trim(),
            albumArtist = albumArtist.trim(),
            trackNumber = track,
            year = year,
            coverBytes = cover?.size ?: 0,
            coverMime = coverMime,
            coverDigest = cover?.let(::sha256Hex).orEmpty(),
            coverData = cover,
            lyrics = lyrics,
            timedLyrics = isTimedLrc(lyrics),
        )
    }

    private fun findIlst(moovPayload: ByteArray): List<Mp4Box>? {
        val moov = parseBoxes(moovPayload)
        val udta = moov.firstOrNull { it.type == "udta" }
        val metaFromUdta = udta?.let { parseBoxes(it.payload).firstOrNull { b -> b.type == "meta" } }
        val meta = metaFromUdta ?: moov.firstOrNull { it.type == "meta" }
        val metaChildren = meta?.let { parseMetaChildren(it.payload) } ?: return null
        return metaChildren.firstOrNull { it.type == "ilst" }?.let { parseBoxes(it.payload) }
    }

    private fun writeM4a(target: File, temp: File, values: AudioFileTagValues, options: AudioFileTagWriteOptions): Boolean {
        val length = target.length()
        val top = ArrayList<TopAtom>()
        RandomAccessFile(target, "r").use { raf ->
            var pos = 0L
            while (pos + 8 <= length) {
                raf.seek(pos)
                val head = raf.readBytesCompat(8)
                if (head.size < 8) return false
                var size = head.be32(0).toLong() and 0xFFFFFFFFL
                val type = head.ascii(4, 4)
                var header = 8
                if (size == 1L) {
                    val ext = raf.readBytesCompat(8)
                    size = ext.be64(0)
                    header = 16
                } else if (size == 0L) size = length - pos
                if (size < header) return false
                top += TopAtom(type, pos, header, size)
                pos += size
            }
            val moovAtom = top.firstOrNull { it.type == "moov" } ?: return false
            raf.seek(moovAtom.oldStart + moovAtom.headerLen)
            val oldMoov = raf.readBytesCompat((moovAtom.size - moovAtom.headerLen).toInt())
            val oldSnapshot = readM4a(target)
            val oldIlst = findIlst(oldMoov).orEmpty()
            val replaceTitle = options.writeText && values.title.isNotBlank() && (options.overwriteTags || oldSnapshot.title.isBlank())
            val replaceArtist = options.writeText && values.artist.isNotBlank() && (options.overwriteTags || oldSnapshot.artist.isBlank())
            val replaceAlbum = options.writeText && values.album.isNotBlank() && (options.overwriteTags || oldSnapshot.album.isBlank())
            val replaceAlbumArtist = options.writeText && values.albumArtist.isNotBlank() && (options.overwriteTags || oldSnapshot.albumArtist.isBlank())
            val replaceTrack = options.writeText && values.trackNumber > 0 && (options.overwriteTags || oldSnapshot.trackNumber <= 0)
            val replaceYear = options.writeText && values.year > 0 && (options.overwriteTags || oldSnapshot.year <= 0)
            val replaceCover = options.writeCover && values.cover != null && (options.overwriteCover || oldSnapshot.coverBytes == 0)
            val replaceLyrics = options.writeLyrics && values.lyrics.isNotBlank() && (options.overwriteLyrics || oldSnapshot.lyrics.isBlank())
            val dropTypes = HashSet<String>()
            if (replaceTitle) dropTypes += "©nam"
            if (replaceArtist) dropTypes += "©ART"
            if (replaceAlbum) dropTypes += "©alb"
            if (replaceAlbumArtist) dropTypes += "aART"
            if (replaceTrack) dropTypes += "trkn"
            if (replaceYear) dropTypes += "©day"
            if (replaceCover) dropTypes += "covr"
            if (replaceLyrics) dropTypes += "©lyr"
            val newIlst = ArrayList<Mp4Box>()
            oldIlst.forEach { if (it.type !in dropTypes) newIlst += it }
            if (replaceTitle) newIlst += buildMp4Tag("©nam", 1, values.title.trim().toByteArray(StandardCharsets.UTF_8))
            if (replaceArtist) newIlst += buildMp4Tag("©ART", 1, values.artist.trim().toByteArray(StandardCharsets.UTF_8))
            if (replaceAlbum) newIlst += buildMp4Tag("©alb", 1, values.album.trim().toByteArray(StandardCharsets.UTF_8))
            if (replaceAlbumArtist) newIlst += buildMp4Tag("aART", 1, values.albumArtist.trim().toByteArray(StandardCharsets.UTF_8))
            if (replaceYear) newIlst += buildMp4Tag("©day", 1, values.year.toString().toByteArray(StandardCharsets.UTF_8))
            if (replaceTrack) {
                val trk = byteArrayOf(0, 0, ((values.trackNumber shr 8) and 0xFF).toByte(), (values.trackNumber and 0xFF).toByte(), 0, 0, 0, 0)
                newIlst += buildMp4Tag("trkn", 0, trk)
            }
            if (replaceLyrics) newIlst += buildMp4Tag("©lyr", 1, values.lyrics.trim().toByteArray(StandardCharsets.UTF_8))
            if (replaceCover) values.cover?.let { cover ->
                newIlst += buildMp4Tag("covr", if (isPng(cover)) 14 else 13, cover)
            }
            var newMoov = updateMoovIlst(oldMoov, newIlst)
            // 计算 mdat 新位置偏移并修正 stco/co64
            var oldPos = 0L
            var newPos = 0L
            var oldMdat = -1L
            var newMdat = -1L
            top.forEach { atom ->
                if (atom.type == "mdat") {
                    if (oldMdat < 0) oldMdat = atom.oldStart
                    if (newMdat < 0) newMdat = newPos
                }
                oldPos += atom.size
                newPos += if (atom.type == "moov") (newMoov.size + 8).toLong() else atom.size
            }
            if (oldMdat >= 0 && newMdat >= 0 && oldMdat != newMdat) {
                val delta = newMdat - oldMdat
                val adjustedMoov = adjustChunkOffsets(newMoov, delta)
                if (adjustedMoov != null) newMoov = adjustedMoov
            }
            FileOutputStream(temp).use { out ->
                top.forEach { atom ->
                    if (atom.type == "moov") {
                        out.write(buildBox("moov", newMoov))
                    } else {
                        raf.seek(atom.oldStart)
                        copyRange(raf, out, atom.size)
                    }
                }
                out.flush()
                out.fd.sync()
            }
        }
        return temp.length() > 0
    }

    private fun buildMp4Tag(type: String, dataType: Int, payload: ByteArray): Mp4Box {
        val dataPayload = ByteArray(8 + payload.size)
        dataPayload[0] = (dataType ushr 24).toByte(); dataPayload[1] = (dataType ushr 16).toByte()
        dataPayload[2] = (dataType ushr 8).toByte(); dataPayload[3] = dataType.toByte()
        payload.copyInto(dataPayload, 8)
        val dataBox = buildBox("data", dataPayload)
        return Mp4Box(type, dataBox)
    }

    private fun updateMoovIlst(moovPayload: ByteArray, newIlst: List<Mp4Box>): ByteArray {
        val moov = parseBoxes(moovPayload).toMutableList()
        val ilstBytes = buildBoxes(newIlst)
        var udtaIndex = moov.indexOfFirst { it.type == "udta" }
        if (udtaIndex >= 0) {
            val udtaChildren = parseBoxes(moov[udtaIndex].payload).toMutableList()
            var metaIndex = udtaChildren.indexOfFirst { it.type == "meta" }
            if (metaIndex >= 0) {
                val metaPayload = udtaChildren[metaIndex].payload
                val vflags = if (metaPayload.size >= 4) metaPayload.copyOfRange(0, 4) else ByteArray(4)
                val metaChildren = parseMetaChildren(metaPayload).toMutableList()
                val ilstIndex = metaChildren.indexOfFirst { it.type == "ilst" }
                val newIlstBox = Mp4Box("ilst", ilstBytes)
                if (ilstIndex >= 0) metaChildren[ilstIndex] = newIlstBox else metaChildren += newIlstBox
                val newMeta = vflags + buildBoxes(metaChildren)
                udtaChildren[metaIndex] = Mp4Box("meta", newMeta)
            } else {
                val newMetaChildren = ArrayList<Mp4Box>()
                newMetaChildren += Mp4Box("hdlr", buildHdlrPayload())
                newMetaChildren += Mp4Box("ilst", ilstBytes)
                udtaChildren += Mp4Box("meta", ByteArray(4) + buildBoxes(newMetaChildren))
            }
            moov[udtaIndex] = Mp4Box("udta", buildBoxes(udtaChildren))
        } else {
            val newMetaChildren = ArrayList<Mp4Box>()
            newMetaChildren += Mp4Box("hdlr", buildHdlrPayload())
            newMetaChildren += Mp4Box("ilst", ilstBytes)
            val meta = Mp4Box("meta", ByteArray(4) + buildBoxes(newMetaChildren))
            moov += Mp4Box("udta", buildBox("meta", meta.payload))
        }
        return buildBoxes(moov)
    }

    private fun buildHdlrPayload(): ByteArray {
        val out = ByteArray(25)
        // version/flags 0, pre_defined 0
        out[8] = 'm'.code.toByte(); out[9] = 'd'.code.toByte(); out[10] = 'i'.code.toByte(); out[11] = 'r'.code.toByte()
        // reserved 12 bytes + empty name
        return out
    }

    private fun adjustChunkOffsets(moovPayload: ByteArray, delta: Long): ByteArray? {
        val boxes = parseBoxes(moovPayload)
        val changed = adjustBoxList(boxes, delta) ?: return null
        return buildBoxes(changed)
    }

    private fun adjustBoxList(boxes: List<Mp4Box>, delta: Long): List<Mp4Box>? {
        val containers = setOf("moov", "trak", "mdia", "minf", "stbl", "edts", "udta", "wave", "mvex", "moof", "traf")
        return boxes.map { box ->
            when {
                box.type == "stco" -> {
                    if (box.payload.size < 8) box else {
                        val p = box.payload.copyOf()
                        val count = p.be32(4)
                        var off = 8
                        var i = 0
                        while (i < count && off + 4 <= p.size) {
                            val old = p.be32(off).toLong() and 0xFFFFFFFFL
                            val neu = (old + delta).coerceAtLeast(0L).toInt()
                            p[off] = (neu ushr 24).toByte(); p[off + 1] = (neu ushr 16).toByte()
                            p[off + 2] = (neu ushr 8).toByte(); p[off + 3] = neu.toByte()
                            off += 4; i++
                        }
                        Mp4Box("stco", p)
                    }
                }
                box.type == "co64" -> {
                    if (box.payload.size < 8) box else {
                        val p = box.payload.copyOf()
                        val count = p.be32(4)
                        var off = 8
                        var i = 0
                        while (i < count && off + 8 <= p.size) {
                            val old = p.be64(off)
                            val neu = old + delta
                            val b = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(neu).array()
                            b.copyInto(p, off)
                            off += 8; i++
                        }
                        Mp4Box("co64", p)
                    }
                }
                box.type in containers -> {
                    val children = parseBoxes(box.payload)
                    if (children.isEmpty()) box else {
                        val adjusted = adjustBoxList(children, delta) ?: return null
                        Mp4Box(box.type, buildBoxes(adjusted))
                    }
                }
                box.type == "meta" -> {
                    if (box.payload.size < 4) box else {
                        val children = parseMetaChildren(box.payload)
                        val adjusted = adjustBoxList(children, delta) ?: return null
                        Mp4Box("meta", box.payload.copyOfRange(0, 4) + buildBoxes(adjusted))
                    }
                }
                else -> box
            }
        }
    }

    private fun hashMdatPayload(raf: RandomAccessFile, sha: MessageDigest) {
        val length = raf.length()
        var pos = 0L
        raf.seek(0)
        while (pos + 8 <= length) {
            raf.seek(pos)
            val head = raf.readBytesCompat(8)
            if (head.size < 8) break
            var size = head.be32(0).toLong() and 0xFFFFFFFFL
            val type = head.ascii(4, 4)
            var header = 8
            if (size == 1L) {
                val ext = raf.readBytesCompat(8)
                size = ext.be64(0); header = 16
            } else if (size == 0L) size = length - pos
            if (size < header) break
            if (type == "mdat") hashRange(raf, pos + header, pos + size, sha)
            pos += size
        }
    }

    // ======================= WAV =======================

    private data class WavParsed(
        val chunks: List<WavChunk>,
        val id3: ParsedId3?,
        val info: Map<String, ByteArray>,
        val title: String,
        val artist: String,
        val album: String,
        val albumArtist: String,
        val track: Int,
        val year: Int,
        val cover: ByteArray?,
        val coverMime: String,
        val lyrics: String,
    )

    private data class WavChunk(val id: String, val offset: Long, val size: Long, val data: ByteArray?)

    private fun parseWav(file: File): WavParsed? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val length = raf.length()
            if (length < 12) return@use null
            val head = raf.readBytesCompat(12)
            if (head.ascii(0, 4) != "RIFF" || head.ascii(8, 4) != "WAVE") return@use null
            val chunks = ArrayList<WavChunk>()
            var pos = 12L
            while (pos + 8 <= length) {
                raf.seek(pos)
                val ch = raf.readBytesCompat(8)
                if (ch.size < 8) break
                val id = ch.ascii(0, 4)
                val size = ch.le32(4).toLong() and 0xFFFFFFFFL
                val dataStart = pos + 8
                if (size > length - dataStart) break
                val data = if (size <= 32L * 1024 * 1024 && id != "data") raf.readBytesCompat(size.toInt()) else null
                chunks += WavChunk(id, dataStart, size, data)
                pos = dataStart + size + (size and 1L)
            }
            var id3: ParsedId3? = null
            val info = HashMap<String, ByteArray>()
            chunks.forEach { chunk ->
                if ((chunk.id == "id3 " || chunk.id == "ID3 ") && chunk.data != null && id3 == null) {
                    val data = chunk.data
                    if (data.size >= 10 && data.ascii(0, 3) == "ID3") {
                        val header = data.copyOfRange(0, 10)
                        val tagSize = synchsafe(header, 6).coerceAtMost(data.size - 10)
                        val body = data.copyOfRange(10, 10 + tagSize)
                        val version = header[3].toInt() and 0xFF
                        val frames = parseId3Frames(body, version)
                        var title = ""; var artist = ""; var album = ""; var albumArtist = ""
                        var track = 0; var year = 0
                        var cover: ByteArray? = null; var coverMime = ""; var lyrics = ""
                        frames.forEach { frame ->
                            val text = decodeId3Text(frame.data)
                            when (frame.id) {
                                "TIT2" -> if (title.isBlank()) title = text
                                "TPE1" -> if (artist.isBlank()) artist = text
                                "TALB" -> if (album.isBlank()) album = text
                                "TPE2" -> if (albumArtist.isBlank()) albumArtist = text
                                "TRCK" -> if (track == 0) track = text.substringBefore('/').trim().toIntOrNull() ?: 0
                                "TDRC", "TYER" -> if (year == 0) year = text.take(4).toIntOrNull() ?: 0
                                "USLT", "ULT" -> if (lyrics.isBlank()) lyrics = decodeUslt(frame.data).orEmpty()
                                "SYLT", "SLT" -> if (lyrics.isBlank()) lyrics = decodeSylt(frame.data).orEmpty()
                                "APIC", "PIC" -> if (cover == null) parseApic(frame.data, frame.id == "PIC")?.let { (m, b) -> coverMime = m; cover = b }
                            }
                        }
                        id3 = ParsedId3(version, frames, 0L, title, artist, album, albumArtist, track, year, cover, coverMime, lyrics)
                    }
                } else if (chunk.id == "LIST" && chunk.data != null && chunk.data.size >= 4 && chunk.data.ascii(0, 4) == "INFO") {
                    parseInfo(chunk.data, info)
                }
            }
            val infoTitle = info["INAM"]?.let { decodeInfo(it) }.orEmpty()
            val infoArtist = info["IART"]?.let { decodeInfo(it) }.orEmpty()
            val infoAlbum = info["IPRD"]?.let { decodeInfo(it) }.orEmpty()
            val title = id3?.title?.takeIf(String::isNotBlank) ?: infoTitle
            val artist = id3?.artist?.takeIf(String::isNotBlank) ?: infoArtist
            val album = id3?.album?.takeIf(String::isNotBlank) ?: infoAlbum
            WavParsed(
                chunks, id3, info,
                title = title,
                artist = artist,
                album = album,
                albumArtist = id3?.albumArtist.orEmpty(),
                track = id3?.track ?: ((info["ITRK"] ?: info["IPRT"])?.let { decodeInfo(it) }?.takeWhile(Char::isDigit)?.toIntOrNull() ?: 0),
                year = id3?.year ?: info["ICRD"]?.let { Regex("\\d{4}").find(decodeInfo(it))?.value?.toIntOrNull() } ?: 0,
                cover = id3?.cover, coverMime = id3?.coverMime.orEmpty(), lyrics = id3?.lyrics.orEmpty(),
            )
        }
    }.getOrNull()

    private fun parseInfo(body: ByteArray, into: MutableMap<String, ByteArray>) {
        var pos = 4
        while (pos + 8 <= body.size) {
            val id = body.ascii(pos, 4)
            val size = body.le32(pos + 4).toLong() and 0xFFFFFFFFL
            val start = pos + 8
            if (size > body.size - start) break
            val end = start + size.toInt()
            if (id !in into) into[id] = body.copyOfRange(start, end)
            pos = end + (end and 1)
        }
    }

    private fun decodeInfo(bytes: ByteArray): String = bytes.decodeToString().trim('\u0000', ' ')

    private fun writeWav(target: File, temp: File, values: AudioFileTagValues, options: AudioFileTagWriteOptions): Boolean {
        val parsed = parseWav(target) ?: return false
        val old = parsed.id3
        val oldFrames = old?.frames.orEmpty()
        val replaceTitle = options.writeText && values.title.isNotBlank() && (options.overwriteTags || parsed.title.isBlank())
        val replaceArtist = options.writeText && values.artist.isNotBlank() && (options.overwriteTags || parsed.artist.isBlank())
        val replaceAlbum = options.writeText && values.album.isNotBlank() && (options.overwriteTags || parsed.album.isBlank())
        val replaceAlbumArtist = options.writeText && values.albumArtist.isNotBlank() && (options.overwriteTags || parsed.albumArtist.isBlank())
        val replaceTrack = options.writeText && values.trackNumber > 0 && (options.overwriteTags || parsed.track <= 0)
        val replaceYear = options.writeText && values.year > 0 && (options.overwriteTags || parsed.year <= 0)
        val replaceCover = options.writeCover && values.cover != null && (options.overwriteCover || parsed.cover == null)
        val replaceLyrics = options.writeLyrics && values.lyrics.isNotBlank() && (options.overwriteLyrics || parsed.lyrics.isBlank())
        if (!replaceTitle && !replaceArtist && !replaceAlbum && !replaceAlbumArtist && !replaceTrack && !replaceYear && !replaceCover && !replaceLyrics) {
            // 没有可写字段，仍生成原文件副本，保证后续验证一致
            target.inputStream().use { input -> FileOutputStream(temp).use { out -> input.copyTo(out, 256 * 1024) } }
            return true
        }
        val dropIds = HashSet<String>()
        if (replaceTitle) dropIds += "TIT2"
        if (replaceArtist) dropIds += "TPE1"
        if (replaceAlbum) dropIds += "TALB"
        if (replaceAlbumArtist) dropIds += "TPE2"
        if (replaceTrack) dropIds += "TRCK"
        if (replaceYear) dropIds += listOf("TDRC", "TYER")
        val newFrames = ArrayList<Id3Frame>()
        oldFrames.forEach { frame ->
            val drop = frame.id in dropIds ||
                (replaceCover && (frame.id == "APIC" || frame.id == "PIC")) ||
                (replaceLyrics && (frame.id == "USLT" || frame.id == "SYLT" || frame.id == "ULT" || frame.id == "SLT"))
            if (!drop) newFrames += frame
        }
        if (replaceTitle) newFrames += Id3Frame("TIT2", encodeId3Text(values.title))
        if (replaceArtist) newFrames += Id3Frame("TPE1", encodeId3Text(values.artist))
        if (replaceAlbum) newFrames += Id3Frame("TALB", encodeId3Text(values.album))
        if (replaceAlbumArtist) newFrames += Id3Frame("TPE2", encodeId3Text(values.albumArtist))
        if (replaceTrack) newFrames += Id3Frame("TRCK", encodeId3Text(values.trackNumber.toString()))
        if (replaceYear) newFrames += Id3Frame("TDRC", encodeId3Text(values.year.toString()))
        if (replaceCover) values.cover?.let { newFrames += Id3Frame("APIC", buildApic(it)) }
        if (replaceLyrics) newFrames += Id3Frame("USLT", buildUslt(values.lyrics))
        val id3Bytes = buildId3(newFrames)
        val infoUpdates = HashMap<String, String>()
        if (replaceTitle) infoUpdates["INAM"] = values.title.trim()
        if (replaceArtist) infoUpdates["IART"] = values.artist.trim()
        if (replaceAlbum) infoUpdates["IPRD"] = values.album.trim()
        if (replaceTrack) {
            if (parsed.info.containsKey("IPRT")) infoUpdates["IPRT"] = values.trackNumber.toString()
            if (parsed.info.containsKey("ITRK") || !parsed.info.containsKey("IPRT")) infoUpdates["ITRK"] = values.trackNumber.toString()
        }
        if (replaceYear) infoUpdates["ICRD"] = values.year.toString()
        val newInfo = if (parsed.info.isNotEmpty() && infoUpdates.isNotEmpty()) buildUpdatedInfo(parsed.info, infoUpdates) else null
        var wroteId3 = false
        var wroteList = false
        RandomAccessFile(target, "r").use { input ->
            FileOutputStream(temp).use { out ->
                out.write(ByteArray(12)) // 占位，最后回填 RIFF size
                parsed.chunks.forEach { chunk ->
                    if ((chunk.id == "id3 " || chunk.id == "ID3 ") && !wroteId3) {
                        writeWavChunk(out, "id3 ", id3Bytes)
                        wroteId3 = true
                    } else if (chunk.id == "id3 " || chunk.id == "ID3 ") {
                        // 丢弃额外重复 ID3 块
                    } else if (chunk.id == "LIST" && chunk.data != null && chunk.data.size >= 4 && chunk.data.ascii(0, 4) == "INFO" && newInfo != null && !wroteList) {
                        writeWavChunk(out, "LIST", newInfo)
                        wroteList = true
                    } else {
                        val chunkStart = chunk.offset - 8
                        input.seek(chunkStart)
                        val total = chunk.size + 8 + (chunk.size and 1L)
                        copyRange(input, out, total.coerceAtMost(input.length() - chunkStart))
                    }
                }
                if (!wroteId3) writeWavChunk(out, "id3 ", id3Bytes)
                out.flush()
                out.fd.sync()
            }
        }
        val total = temp.length()
        RandomAccessFile(temp, "rw").use { raf ->
            raf.seek(0)
            raf.write("RIFF".toByteArray(StandardCharsets.ISO_8859_1))
            raf.write(le32((total - 8).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()))
            raf.write("WAVE".toByteArray(StandardCharsets.ISO_8859_1))
        }
        return true
    }

    private fun writeWavChunk(out: FileOutputStream, id: String, data: ByteArray) {
        out.write(id.toByteArray(StandardCharsets.ISO_8859_1))
        out.write(le32(data.size))
        out.write(data)
        if (data.size and 1 == 1) out.write(0)
    }

    private fun buildUpdatedInfo(info: Map<String, ByteArray>, updates: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("INFO".toByteArray(StandardCharsets.ISO_8859_1))
        val done = HashSet<String>()
        info.forEach { (id, raw) ->
            val value = updates[id]
            if (value != null) {
                writeInfoSub(out, id, value)
                done += id
            } else {
                writeInfoSub(out, id, raw)
            }
        }
        updates.forEach { (id, value) -> if (id !in done) writeInfoSub(out, id, value) }
        return out.toByteArray()
    }

    private fun writeInfoSub(out: ByteArrayOutputStream, id: String, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8) + byteArrayOf(0)
        out.write(id.toByteArray(StandardCharsets.ISO_8859_1))
        out.write(le32(bytes.size))
        out.write(bytes)
        if (bytes.size and 1 == 1) out.write(0)
    }

    private fun writeInfoSub(out: ByteArrayOutputStream, id: String, raw: ByteArray) {
        out.write(id.toByteArray(StandardCharsets.ISO_8859_1))
        out.write(le32(raw.size))
        out.write(raw)
        if (raw.size and 1 == 1) out.write(0)
    }

    private fun readWav(file: File): AudioFileTagSnapshot {
        val parsed = parseWav(file)
        return AudioFileTagSnapshot(
            format = "wav",
            supported = true,
            title = parsed?.title.orEmpty(),
            artist = parsed?.artist.orEmpty(),
            album = parsed?.album.orEmpty(),
            albumArtist = parsed?.albumArtist.orEmpty(),
            trackNumber = parsed?.track ?: 0,
            year = parsed?.year ?: 0,
            coverBytes = parsed?.cover?.size ?: 0,
            coverMime = parsed?.coverMime.orEmpty(),
            coverDigest = parsed?.cover?.let(::sha256Hex).orEmpty(),
            coverData = parsed?.cover,
            lyrics = parsed?.lyrics.orEmpty(),
            timedLyrics = parsed?.lyrics?.let(::isTimedLrc) ?: false,
        )
    }

    private fun hashWavData(raf: RandomAccessFile, sha: MessageDigest) {
        val length = raf.length()
        var pos = 12L
        while (pos + 8 <= length) {
            raf.seek(pos)
            val ch = raf.readBytesCompat(8)
            if (ch.size < 8) break
            val id = ch.ascii(0, 4)
            val size = ch.le32(4).toLong() and 0xFFFFFFFFL
            val start = pos + 8
            if (size > length - start) break
            if (id == "data") hashRange(raf, start, start + size, sha)
            pos = start + size + (size and 1L)
        }
    }

    // ======================= 工具 =======================

    private fun isTimedLrc(text: String): Boolean = Regex("\\[\\d{1,2}:\\d{2}(?:[.:]\\d{1,3})?]").containsMatchIn(text)

    private fun isPng(bytes: ByteArray): Boolean = bytes.size > 8 &&
        bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() && bytes[2] == 'N'.code.toByte()

    private fun synchsafe(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 0x7F) shl 21) or
            ((bytes[at + 1].toInt() and 0x7F) shl 14) or
            ((bytes[at + 2].toInt() and 0x7F) shl 7) or
            (bytes[at + 3].toInt() and 0x7F)

    private fun plainSizeBe(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 0xFF) shl 24) or
            ((bytes[at + 1].toInt() and 0xFF) shl 16) or
            ((bytes[at + 2].toInt() and 0xFF) shl 8) or
            (bytes[at + 3].toInt() and 0xFF)

    private fun plainLongBe(bytes: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (bytes[at + i].toLong() and 0xFF)
        return v
    }

    private fun ByteArray.be32(at: Int): Int = plainSizeBe(this, at)
    private fun ByteArray.be64(at: Int): Long = plainLongBe(this, at)
    private fun ByteArray.le32(at: Int): Int =
        (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8) or
            ((this[at + 2].toInt() and 0xFF) shl 16) or ((this[at + 3].toInt() and 0xFF) shl 24)

    private fun le32(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(), ((value shr 24) and 0xFF).toByte(),
    )

    private fun ByteArray.ascii(start: Int, len: Int): String {
        if (start < 0 || len <= 0 || start + len > size) return ""
        return String(this, start, len, StandardCharsets.ISO_8859_1)
    }

    private fun RandomAccessFile.readBytesCompat(count: Int): ByteArray {
        if (count <= 0) return ByteArray(0)
        val out = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = read(out, read, count - read)
            if (n <= 0) return out.copyOf(read)
            read += n
        }
        return out
    }

    private fun copyRange(input: RandomAccessFile, out: FileOutputStream, count: Long) {
        val buffer = ByteArray(256 * 1024)
        var remaining = count
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read <= 0) break
            out.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun hashRange(raf: RandomAccessFile, start: Long, end: Long, sha: MessageDigest) {
        val save = raf.filePointer
        raf.seek(start)
        val buffer = ByteArray(256 * 1024)
        var remaining = (end - start).coerceAtLeast(0L)
        while (remaining > 0) {
            val read = raf.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read <= 0) break
            sha.update(buffer, 0, read)
            remaining -= read
        }
        raf.seek(save)
    }

    private fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}