package com.olbyine.music.data

import java.io.File
import java.io.RandomAccessFile

/**
 * 从实际音频文件读取采样率（Hz），只读文件头，不做任何音质档位推断。
 * 支持下载常见的 MP3 / FLAC / M4A(MP4) / WAV / OGG(Vorbis/Opus) / AAC(ADTS) / DSF。
 * 解析失败或格式不支持时返回 0，调用方会让文件名里的「采样率」模块整段跳过。
 *
 * 纯 Kotlin + java.io，方便在 JVM 上直接做回归测试。
 */
object AudioSampleRate {
    private val ADTS_RATES = intArrayOf(
        96000, 88200, 64000, 48000, 44100, 32000, 24000,
        22050, 16000, 12000, 11025, 8000, 7350,
    )
    private val MPEG1_RATES = intArrayOf(44100, 48000, 32000)
    private val MPEG2_RATES = intArrayOf(22050, 24000, 16000)
    private val MPEG25_RATES = intArrayOf(11025, 12000, 8000)

    @JvmStatic
    @JvmOverloads
    fun read(file: File, formatHint: String = ""): Int = runCatching {
        if (!file.exists() || file.length() < 12L) return 0
        RandomAccessFile(file, "r").use { raf ->
            val head = ByteArray(minOf(16L, raf.length()).toInt())
            raf.seek(0)
            raf.readFully(head)
            when {
                ascii(head, 0, 4) == "RIFF" && ascii(head, 8, 4) == "WAVE" -> readWav(raf)
                ascii(head, 0, 4) == "fLaC" -> readFlac(raf)
                ascii(head, 0, 4) == "OggS" -> readOgg(raf)
                ascii(head, 0, 4) == "DSD " -> readDsf(raf)
                isMp4(head) -> readM4a(raf)
                else -> when (formatHint.lowercase()) {
                    "wav" -> readWav(raf)
                    "flac" -> readFlac(raf)
                    "ogg", "opus" -> readOgg(raf)
                    "m4a", "mp4", "aac" -> if (formatHint.lowercase() == "aac") readAac(raf) else readM4a(raf)
                    "mp3" -> readMp3(raf)
                    "dsf" -> readDsf(raf)
                    else -> readMp3(raf).takeIf { it > 0 } ?: readAac(raf)
                }
            }
        }
    }.getOrDefault(0)

    private fun ascii(bytes: ByteArray, offset: Int, length: Int): String {
        if (offset < 0 || offset + length > bytes.size) return ""
        return String(bytes, offset, length, Charsets.ISO_8859_1)
    }

    private fun isMp4(head: ByteArray): Boolean {
        // ....ftyp 或直接以 moov / mdat 开头
        if (head.size >= 8 && ascii(head, 4, 4) == "ftyp") return true
        return head.size >= 8 && (ascii(head, 4, 4) == "moov" || ascii(head, 4, 4) == "mdat")
    }

    private fun u32le(bytes: ByteArray, offset: Int): Long {
        if (offset < 0 || offset + 4 > bytes.size) return 0L
        return (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)
    }

    private fun u32be(bytes: ByteArray, offset: Int): Long {
        if (offset < 0 || offset + 4 > bytes.size) return 0L
        return ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)
    }

    private fun readWav(raf: RandomAccessFile): Int {
        val length = raf.length()
        var pos = 12L
        var guard = 0
        while (pos + 8 <= length && guard++ < 512) {
            raf.seek(pos)
            val header = ByteArray(8)
            raf.readFully(header)
            val id = ascii(header, 0, 4)
            val size = u32le(header, 4)
            val body = pos + 8
            if (id == "fmt " && size >= 16 && body + 16 <= length) {
                raf.seek(body + 4)
                val rate = ByteArray(4)
                raf.readFully(rate)
                val hz = u32le(rate, 0)
                if (hz in 1L..Int.MAX_VALUE.toLong()) return hz.toInt()
            }
            pos = body + size + (size and 1L)
        }
        return 0
    }

    private fun readFlac(raf: RandomAccessFile): Int {
        if (raf.length() < 42L) return 0
        raf.seek(4)
        val header = ByteArray(4)
        raf.readFully(header)
        val type = header[0].toInt() and 0x7F
        val length = ((header[1].toLong() and 0xFF) shl 16) or
            ((header[2].toLong() and 0xFF) shl 8) or (header[3].toLong() and 0xFF)
        if (type != 0 || length < 34L) return 0
        raf.seek(8)
        val data = ByteArray(18)
        raf.readFully(data)
        val hz = ((data[10].toInt() and 0xFF) shl 12) or
            ((data[11].toInt() and 0xFF) shl 4) or
            ((data[12].toInt() and 0xF0) ushr 4)
        return hz
    }

    private fun readMp3(raf: RandomAccessFile): Int {
        val audioStart = skipId3v2(raf)
        val length = raf.length()
        val limit = minOf(length, audioStart + 1024L * 1024L)
        var pos = audioStart
        val buf = ByteArray(4096)
        while (pos < limit) {
            raf.seek(pos)
            val n = raf.read(buf)
            if (n < 4) break
            var i = 0
            while (i + 4 <= n) {
                val b0 = buf[i].toInt() and 0xFF
                val b1 = buf[i + 1].toInt() and 0xFF
                if (b0 == 0xFF && (b1 and 0xE0) == 0xE0) {
                    val b2 = buf[i + 2].toInt() and 0xFF
                    val b3 = buf[i + 3].toInt() and 0xFF
                    val version = (b1 ushr 3) and 0x03
                    val layer = (b1 ushr 1) and 0x03
                    val bitrateIndex = (b2 ushr 4) and 0x0F
                    val rateIndex = (b2 ushr 2) and 0x03
                    if (version != 1 && layer != 0 && bitrateIndex != 0 && bitrateIndex != 15 && rateIndex != 3) {
                        val rates = when (version) {
                            3 -> MPEG1_RATES
                            2 -> MPEG2_RATES
                            else -> MPEG25_RATES
                        }
                        // 简单确认下一帧也以 sync 开头，降低把封面/标签噪声当帧头的概率
                        val padding = (b3 ushr 1) and 0x01
                        val frameLen = mp3FrameLength(version, layer, bitrateIndex, rates[rateIndex], padding)
                        val next = i + frameLen
                        if (frameLen > 0 && next + 1 < n) {
                            val nb0 = buf[next].toInt() and 0xFF
                            val nb1 = buf[next + 1].toInt() and 0xFF
                            if (nb0 == 0xFF && (nb1 and 0xE0) == 0xE0) return rates[rateIndex]
                        }
                        // 文件末尾只剩一帧时没有下一帧可校验，直接采用合法帧头
                        if (pos + i + 4 >= limit - 4) return rates[rateIndex]
                    }
                }
                i++
            }
            pos += n
        }
        return 0
    }

    private fun skipId3v2(raf: RandomAccessFile): Long {
        if (raf.length() < 10L) return 0L
        raf.seek(0)
        val header = ByteArray(10)
        raf.readFully(header)
        if (ascii(header, 0, 3) != "ID3") return 0L
        val size = ((header[6].toLong() and 0x7F) shl 21) or
            ((header[7].toLong() and 0x7F) shl 14) or
            ((header[8].toLong() and 0x7F) shl 7) or
            (header[9].toLong() and 0x7F)
        val footer = if ((header[5].toInt() and 0x10) != 0) 10L else 0L
        return (10L + size + footer).coerceAtMost(raf.length())
    }

    private fun mp3FrameLength(version: Int, layer: Int, bitrateIndex: Int, sampleRate: Int, padding: Int): Int {
        if (sampleRate <= 0) return 0
        val mpeg1 = version == 3
        val bitrate = if (mpeg1) {
            when (layer) {
                3 -> intArrayOf(0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448)[bitrateIndex]
                2 -> intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384)[bitrateIndex]
                else -> intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)[bitrateIndex]
            }
        } else {
            when (layer) {
                3 -> intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256)[bitrateIndex]
                else -> intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)[bitrateIndex]
            }
        }
        if (bitrate <= 0) return 0
        return when (layer) {
            3 -> (12 * bitrate * 1000 / sampleRate + padding) * 4
            2 -> 144 * bitrate * 1000 / sampleRate + padding
            else -> (if (mpeg1) 144 else 72) * bitrate * 1000 / sampleRate + padding
        }
    }

    private fun readAac(raf: RandomAccessFile): Int {
        val audioStart = skipId3v2(raf)
        val limit = minOf(raf.length(), audioStart + 1024L * 1024L)
        var pos = audioStart
        val buf = ByteArray(4096)
        while (pos < limit) {
            raf.seek(pos)
            val n = raf.read(buf)
            if (n < 7) break
            var i = 0
            while (i + 7 <= n) {
                val b0 = buf[i].toInt() and 0xFF
                val b1 = buf[i + 1].toInt() and 0xFF
                if (b0 == 0xFF && (b1 and 0xF6) == 0xF0) {
                    val b2 = buf[i + 2].toInt() and 0xFF
                    val profile = (b2 ushr 6) and 0x03
                    val rateIndex = (b2 ushr 2) and 0x0F
                    val channelConfig = ((b2 and 0x01) shl 2) or ((buf[i + 3].toInt() and 0xC0) ushr 6)
                    if (profile != 3 && rateIndex in ADTS_RATES.indices && channelConfig != 0) {
                        return ADTS_RATES[rateIndex]
                    }
                }
                i++
            }
            pos += n
        }
        return 0
    }

    private fun readOgg(raf: RandomAccessFile): Int {
        val length = raf.length()
        val size = minOf(length, 128L * 1024L).toInt()
        val data = ByteArray(size)
        raf.seek(0)
        var readTotal = 0
        while (readTotal < size) {
            val n = raf.read(data, readTotal, size - readTotal)
            if (n <= 0) break
            readTotal += n
        }
        // Vorbis identification header: 0x01 "vorbis" ... sample_rate (4 LE) at +12
        val vorbisMark = byteArrayOf(0x01, 'v'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(), 'b'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte())
        var index = indexOf(data, vorbisMark, 0, readTotal)
        if (index >= 0) {
            if (index + 16 <= readTotal) {
                val hz = u32le(data, index + 12)
                if (hz in 1L..Int.MAX_VALUE.toLong()) return hz.toInt()
            }
        }
        val opusMark = "OpusHead".toByteArray(Charsets.ISO_8859_1)
        index = indexOf(data, opusMark, 0, readTotal)
        if (index >= 0) {
            // Opus 解码输出固定 48kHz；不把容器里可选的原始录制采样率当播放采样率
            return 48000
        }
        return 0
    }

    private fun indexOf(data: ByteArray, pattern: ByteArray, from: Int, until: Int): Int {
        if (pattern.isEmpty() || from < 0 || until > data.size) return -1
        val last = until - pattern.size
        var i = from
        outer@ while (i <= last) {
            if (data[i] == pattern[0]) {
                for (j in 1 until pattern.size) {
                    if (data[i + j] != pattern[j]) {
                        i++
                        continue@outer
                    }
                }
                return i
            }
            i++
        }
        return -1
    }

    private fun readDsf(raf: RandomAccessFile): Int {
        val length = raf.length()
        var pos = 0L
        var guard = 0
        val header = ByteArray(12)
        while (pos + 12 <= length && guard++ < 64) {
            raf.seek(pos)
            raf.readFully(header)
            val id = ascii(header, 0, 4)
            val size = u32le(header, 4) // 这里只需小端低 32 位，DSF 块通常很小
            if (id == "fmt " && size >= 24L && pos + 12 + 20 <= length) {
                val body = ByteArray(20)
                raf.readFully(body)
                val hz = u32le(body, 16)
                if (hz in 1L..Int.MAX_VALUE.toLong()) return hz.toInt()
            }
            if (size < 12L || pos + size > length) break
            pos += size
        }
        return 0
    }

    private fun readM4a(raf: RandomAccessFile): Int {
        val length = raf.length()
        val stsdRate = findBoxRate(raf, 0L, length, 0)
        if (stsdRate > 0) return stsdRate
        return findMdhdTimescale(raf, 0L, length, 0)
    }

    private fun findBoxRate(raf: RandomAccessFile, start: Long, end: Long, depth: Int): Int {
        if (depth > 8) return 0
        var pos = start
        val header = ByteArray(16)
        var guard = 0
        while (pos + 8 <= end && guard++ < 4096) {
            raf.seek(pos)
            raf.readFully(header, 0, 8)
            var size = u32be(header, 0)
            val type = ascii(header, 4, 4)
            var headerLen = 8L
            if (size == 1L) {
                if (pos + 16 > end) break
                raf.readFully(header, 8, 8)
                size = ((header[8].toLong() and 0xFF) shl 56) or
                    ((header[9].toLong() and 0xFF) shl 48) or
                    ((header[10].toLong() and 0xFF) shl 40) or
                    ((header[11].toLong() and 0xFF) shl 32) or
                    u32be(header, 12)
                headerLen = 16L
            } else if (size == 0L) {
                size = end - pos
            }
            if (size < headerLen) break
            val boxEnd = minOf(pos + size, end)
            if (type in setOf("moov", "trak", "mdia", "minf", "stbl")) {
                val found = findBoxRate(raf, pos + headerLen, boxEnd, depth + 1)
                if (found > 0) return found
            } else if (type == "stsd") {
                val rate = parseStsd(raf, pos + headerLen, boxEnd)
                if (rate > 0) return rate
            }
            if (boxEnd <= pos) break
            pos = boxEnd
        }
        return 0
    }

    private fun parseStsd(raf: RandomAccessFile, start: Long, end: Long): Int {
        if (start + 8 > end) return 0
        val meta = ByteArray(8)
        raf.seek(start)
        raf.readFully(meta)
        val entries = u32be(meta, 4).toInt()
        var pos = start + 8
        val header = ByteArray(8)
        var guard = 0
        while (pos + 8 <= end && guard++ < maxOf(entries, 1) + 8) {
            raf.seek(pos)
            raf.readFully(header)
            val size = u32be(header, 0)
            val type = ascii(header, 4, 4)
            if (size < 8L || pos + size > end) break
            // AudioSampleEntry（mp4a / alac / fLaC 等）的 sampleRate 在条目起始 +32 的 16.16 定点数
            if (pos + 36 <= end && type in setOf("mp4a", "alac", "fLaC", "Opus", "ac-3", "ec-3", "sowt", "lpcm", "twos", "in24", "in32", "fl32", "fl64", "raw ")) {
                val field = ByteArray(4)
                raf.seek(pos + 32)
                raf.readFully(field)
                val fixed = u32be(field, 0)
                val hz = fixed ushr 16
                if (hz > 0L && hz <= Int.MAX_VALUE.toLong()) return hz.toInt()
            }
            pos += size
        }
        return 0
    }

    private fun findMdhdTimescale(raf: RandomAccessFile, start: Long, end: Long, depth: Int): Int {
        if (depth > 8) return 0
        var pos = start
        val header = ByteArray(16)
        var guard = 0
        while (pos + 8 <= end && guard++ < 4096) {
            raf.seek(pos)
            raf.readFully(header, 0, 8)
            var size = u32be(header, 0)
            val type = ascii(header, 4, 4)
            var headerLen = 8L
            if (size == 1L) {
                if (pos + 16 > end) break
                raf.readFully(header, 8, 8)
                size = ((header[8].toLong() and 0xFF) shl 56) or
                    ((header[9].toLong() and 0xFF) shl 48) or
                    ((header[10].toLong() and 0xFF) shl 40) or
                    ((header[11].toLong() and 0xFF) shl 32) or
                    u32be(header, 12)
                headerLen = 16L
            } else if (size == 0L) {
                size = end - pos
            }
            if (size < headerLen) break
            val boxEnd = minOf(pos + size, end)
            if (type == "mdhd") {
                val bodyStart = pos + headerLen
                if (bodyStart + 4 <= boxEnd) {
                    val versionBytes = ByteArray(1)
                    raf.seek(bodyStart)
                    raf.readFully(versionBytes)
                    val version = versionBytes[0].toInt() and 0xFF
                    val offset = if (version == 1) 20 else 12
                    if (bodyStart + offset + 4 <= boxEnd) {
                        val field = ByteArray(4)
                        raf.seek(bodyStart + offset)
                        raf.readFully(field)
                        val timescale = u32be(field, 0)
                        if (timescale in 1L..Int.MAX_VALUE.toLong()) return timescale.toInt()
                    }
                }
            } else if (type in setOf("moov", "trak", "mdia")) {
                val found = findMdhdTimescale(raf, pos + headerLen, boxEnd, depth + 1)
                if (found > 0) return found
            }
            if (boxEnd <= pos) break
            pos = boxEnd
        }
        return 0
    }
}
