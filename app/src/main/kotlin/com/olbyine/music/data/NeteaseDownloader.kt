package com.olbyine.music.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

data class NeteaseDownloadInfo(
    val url: String,
    val type: String,
    val sizeBytes: Long,
    val bitrate: Int,
    val level: String,
    val coverUrl: String = "",
)

/** 通用流下载请求：网易云直链、洛雪 / 酷我自定义源地址都转成它 */
data class StreamDownloadRequest(
    val key: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String = "",
    val durationMs: Long = 0L,
    val coverUrl: String = "",
    val url: String,
    val type: String = "",
    val level: String,
    val sizeBytes: Long = 0L,
    /** 用于「来源平台」文件名模块；拿不到真实来源时保持空 */
    val sourcePlatform: String = "",
    /** 用于「年份」「曲号」文件名模块；0 表示来源没有提供，模块会被跳过 */
    val year: Int = 0,
    val trackNumber: Int = 0,
)

data class DownloadedSong(
    val fileName: String,
    val folder: String,
    val bytes: Long,
    val level: String,
    val lyricsSaved: Boolean,
    val audioUri: String,
    val lyricsUri: String?,
    val coverUri: String?,
    val tagged: Boolean = false,
    val coverEmbedded: Boolean = false,
)

class NeteaseDownloader(private val context: Context) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun download(
        song: NeteaseSong,
        info: NeteaseDownloadInfo,
        lyrics: StoredLyrics?,
        saveLyrics: Boolean,
        saveCover: Boolean,
        fileNameConfig: DownloadFileNameConfig = DownloadFileNameConfig.DEFAULT,
        onProgress: (Long, Long) -> Unit,
    ): DownloadedSong = downloadStream(
        StreamDownloadRequest(
            key = song.id,
            title = song.title,
            artist = song.artist,
            album = song.album,
            albumArtist = song.artists.firstOrNull().orEmpty(),
            durationMs = song.durationMs,
            coverUrl = info.coverUrl,
            url = info.url,
            type = info.type,
            level = info.level,
            sizeBytes = info.sizeBytes,
            sourcePlatform = "网易云音乐",
        ),
        lyrics = lyrics,
        saveLyrics = saveLyrics,
        saveCover = saveCover,
        fileNameConfig = fileNameConfig,
        onProgress = onProgress,
    )

    /** 通用流下载：网易云、洛雪 / 酷我、自定义源只要给出最终地址，就走同一套落盘、写标签、存歌词流程。 */
    suspend fun downloadStream(
        request: StreamDownloadRequest,
        lyrics: StoredLyrics?,
        saveLyrics: Boolean,
        saveCover: Boolean,
        fileNameConfig: DownloadFileNameConfig = DownloadFileNameConfig.DEFAULT,
        onProgress: (Long, Long) -> Unit,
    ): DownloadedSong = withContext(Dispatchers.IO) {
        val extension = extensionFor(request)
        val extras = saveLyrics || saveCover
        val config = fileNameConfig.normalized()
        val nameFields = fileNameFields(request)
        val base = DownloadFileNameFormat.buildBaseName(nameFields, config.modules, config.separator)
        val displayArtist = DownloadFileNameFormat.normalizeArtist(request.artist)
        val relative = if (extras) "$FOLDER/$base/" else "$FOLDER/"
        val temp = File(workDir(), "pending-${request.key}.$extension")
        var written = 0L
        var completed = false
        try {
            var skip = if (temp.exists()) temp.length() else 0L
            if (request.sizeBytes > 0L && skip >= request.sizeBytes) {
                temp.delete()
                skip = 0L
            }
            val builder = Request.Builder()
                .url(request.url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
            if (skip > 0L) builder.header("Range", "bytes=$skip-")
            client.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) error("下载失败（HTTP ${response.code}）")
                val body = response.body ?: error("下载失败（服务器没有返回内容）")
                val partial = response.code == 206 && skip > 0L
                if (skip > 0L && !partial) {
                    temp.delete()
                    skip = 0L
                }
                val length = body.contentLength().takeIf { it > 0L } ?: 0L
                val total = request.sizeBytes.takeIf { it > 0L }
                    ?: if (partial) (skip + length).takeIf { length > 0L } ?: 0L else length
                written = skip
                if (skip > 0L) onProgress(written, total)
                body.byteStream().use { input ->
                    java.io.FileOutputStream(temp, skip > 0L).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var sinceCheck = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            written += read
                            onProgress(written, total)
                            sinceCheck += read
                            if (sinceCheck >= 256 * 1024) {
                                sinceCheck = 0L
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                            }
                        }
                        output.flush()
                    }
                }
            }
            if (written <= 0L) error("下载到的文件是空的")
            val actual = AudioTagWriter.detectExtension(temp, extension)
            val audioName = uniqueName(base, actual, relative)
            val stem = audioName.substringBeforeLast('.')
            val cover = if (request.coverUrl.isNotBlank()) fetchCover(request.coverUrl) else null
            val baseTags = AudioTags(
                title = request.title,
                artist = displayArtist,
                album = request.album,
                albumArtist = request.albumArtist,
                trackNumber = request.trackNumber.takeIf { it > 0 } ?: 0,
                year = request.year.takeIf { it > 0 } ?: 0,
                cover = null,
            )
            val pristine = File(temp.parentFile, temp.name + ".raw")
            val keepPristine = runCatching { temp.copyTo(pristine, overwrite = true); true }.getOrDefault(false)
            fun restore() {
                if (keepPristine) runCatching { pristine.copyTo(temp, overwrite = true) }
            }
            fun embed(bytes: ByteArray?): Boolean {
                restore()
                if (!AudioTagWriter.write(temp, actual, baseTags.copy(cover = bytes))) return false
                return bytes == null || AudioTagWriter.coverSize(temp, actual) > 0
            }
            if (AudioTagWriter.supports(actual)) {
                if (!embed(cover) && cover != null) {
                    val retry = fetchCover(request.coverUrl)
                    if (retry != null && !retry.contentEquals(cover)) embed(retry)
                }
            }
            runCatching { pristine.delete() }
            val tagged = AudioTagWriter.supports(actual) && AudioTagWriter.tagPresent(temp, actual)
            val coverEmbedded = AudioTagWriter.supports(actual) && AudioTagWriter.coverSize(temp, actual) > 0
            val uri = publishAudio(temp, audioName, actual, request, displayArtist, relative)
            val coverUri = if (saveCover && cover != null) {
                writeAux("$stem.jpg", "image/jpeg", cover, relative)
            } else {
                null
            }
            val lyricsText = if (saveLyrics && lyrics != null) lyricsText(lyrics) else ""
            val lyricsUri = if (lyricsText.isNotBlank()) {
                writeAux("$stem.lrc", MIME_LRC, lyricsText.toByteArray(Charsets.UTF_8), relative)
            } else {
                null
            }
            completed = true
            DownloadedSong(
                fileName = audioName,
                folder = relative.trimEnd('/'),
                bytes = written,
                level = request.level,
                lyricsSaved = lyricsUri != null,
                audioUri = uri.toString(),
                lyricsUri = lyricsUri,
                coverUri = coverUri,
                tagged = tagged,
                coverEmbedded = coverEmbedded,
            )
        } finally {
            if (completed) runCatching { temp.delete() }
            runCatching { File(temp.parentFile, temp.name + ".tag").delete() }
            runCatching { File(temp.parentFile, temp.name + ".bak").delete() }
            runCatching { File(temp.parentFile, temp.name + ".raw").delete() }
        }
    }

    private fun publishAudio(
        file: File,
        fileName: String,
        extension: String,
        request: StreamDownloadRequest,
        displayArtist: String,
        relative: String,
    ): Uri {
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val attempts = listOf(
            Triple(files, MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO, true),
            Triple(files, MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO, false),
            Triple(MediaStore.Downloads.EXTERNAL_CONTENT_URI, MediaStore.Files.FileColumns.MEDIA_TYPE_NONE, true),
        )
        var lastError: Throwable? = null
        attempts.forEach { (collection, mediaType, pending) ->
            try {
                return insertAudio(collection, mediaType, pending, file, fileName, extension, request, displayArtist, relative)
            } catch (error: Throwable) {
                lastError = error
            }
        }
        throw lastError ?: IllegalStateException("无法写入下载目录")
    }

    private fun insertAudio(
        collection: Uri,
        mediaType: Int,
        pending: Boolean,
        file: File,
        fileName: String,
        extension: String,
        request: StreamDownloadRequest,
        displayArtist: String,
        relative: String,
    ): Uri {
        // 冲突文件名已在 uniqueName 里避开；这里不再按同名删除旧文件，杜绝覆盖用户已有下载
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeFor(extension))
            put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
            put(MediaStore.MediaColumns.TITLE, request.title)
            put(MediaStore.MediaColumns.ARTIST, displayArtist)
            put(MediaStore.MediaColumns.ALBUM, request.album)
            put(MediaStore.MediaColumns.DURATION, request.durationMs)
            put(MediaStore.Files.FileColumns.MEDIA_TYPE, mediaType)
            if (pending) put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(collection, values)
            ?: error("无法在下载目录中创建文件")
        try {
            context.contentResolver.openOutputStream(uri)?.use { output ->
                file.inputStream().use { input -> input.copyTo(output, 128 * 1024) }
            } ?: error("无法写入下载文件")
            if (pending) {
                context.contentResolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null,
                    null,
                )
            }
            val size = context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L } ?: 0L
            if (size != file.length()) error("写入的文件不完整")
            return uri
        } catch (error: Throwable) {
            runCatching { context.contentResolver.delete(uri, null, null) }
            throw error
        }
    }

    private fun writeAux(displayName: String, mime: String, bytes: ByteArray, relative: String): String? {
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val attempts = listOf(
            Triple(files, relative, true),
            Triple(files, relative, false),
            Triple(MediaStore.Downloads.EXTERNAL_CONTENT_URI, relative, true),
        )
        attempts.forEach { (collection, path, pending) ->
            insertAux(collection, displayName, mime, bytes, path, pending)?.let { return it }
        }
        return null
    }

    private fun insertAux(
        collection: Uri,
        displayName: String,
        mime: String,
        bytes: ByteArray,
        relative: String,
        pending: Boolean,
    ): String? = runCatching {
        // 与音频一样不删除同名旧文件；同名音频已避开，辅助文件跟着使用同一 stem
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
            put(MediaStore.Files.FileColumns.MEDIA_TYPE, MediaStore.Files.FileColumns.MEDIA_TYPE_NONE)
            if (pending) put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(collection, values) ?: return@runCatching null
        context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return@runCatching null
        if (pending) {
            context.contentResolver.update(
                uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null,
                null,
            )
        }
        val written = context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L } ?: 0L
        if (written != bytes.size.toLong()) {
            runCatching { context.contentResolver.delete(uri, null, null) }
            return@runCatching null
        }
        uri.toString()
    }.getOrNull()

    

    private fun fetchCover(url: String): ByteArray? = runCatching {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            response.body?.bytes()?.takeIf { it.size > 1024 }
        }
    }.getOrNull()

    private fun workDir(): File = File(context.cacheDir, "downloads").apply { mkdirs() }

    suspend fun clearPending() = withContext(Dispatchers.IO) {
        runCatching {
            workDir().listFiles()?.forEach { file ->
                if (file.name.startsWith("pending-")) file.delete()
            }
        }
        Unit
    }

    suspend fun discard(songId: Long) = withContext(Dispatchers.IO) {
        runCatching {
            workDir().listFiles()?.forEach { file ->
                if (file.name.startsWith("pending-$songId.")) file.delete()
            }
        }
        Unit
    }

    /**
     * 这些歌里哪些已经下载过：下载记录里有、文件也还在的；
     * 记录清掉了但文件留着的，按下载目录里的文件名加时长认出来。
     */
    suspend fun alreadyDownloaded(
        songs: List<NeteaseSong>,
        records: List<DownloadRecord>,
        fileNameConfig: DownloadFileNameConfig = DownloadFileNameConfig.DEFAULT,
    ): Set<Long> = withContext(Dispatchers.IO) {
        val byId = records.associateBy(DownloadRecord::songId)
        val found = HashSet<Long>()
        val rest = ArrayList<NeteaseSong>()
        songs.forEach { song ->
            val uri = byId[song.id]?.audioUri?.takeIf(String::isNotBlank)
            if (uri != null && fileExists(uri)) found += song.id else rest += song
        }
        if (rest.isNotEmpty()) {
            val files = downloadedFiles()
            val config = fileNameConfig.normalized()
            rest.forEach { song ->
                // 优先按当前设置格式匹配；同时兼容旧版本「歌手 - 歌名」命名，改格式后旧文件仍能被认出。
                // 没记录时拿不到实际下载档位，就把所有常见档位都试一遍，避免格式里含「音质档位」时漏判。
                val candidates = LinkedHashSet<String>()
                listOf("standard", "higher", "exhigh", "lossless", "hires", "jyeffect", "sky", "jymaster").forEach { quality ->
                    candidates += DownloadFileNameFormat.buildBaseName(
                        DownloadFileNameFormat.Fields(
                            title = song.title,
                            artist = song.artist,
                            album = song.album,
                            albumArtist = song.artists.firstOrNull().orEmpty(),
                            quality = quality,
                            source = "网易云音乐",
                        ),
                        config.modules,
                        config.separator,
                    )
                }
                candidates += legacyBaseName(song.title, song.artist, song.id)
                val same = candidates.any { stem ->
                    files[stem].orEmpty().any { duration ->
                        duration <= 0L || song.durationMs <= 0L || kotlin.math.abs(duration - song.durationMs) <= 3_000L
                    }
                }
                if (same) found += song.id
            }
        }
        found
    }

    private fun fileExists(uri: String): Boolean = runCatching {
        context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.use { true } ?: false
    }.getOrDefault(false)

    /** 下载目录里的音频：去掉扩展名和「 (2)」后缀的文件名 → 时长 */
    private fun downloadedFiles(): Map<String, List<Long>> = runCatching {
        val files = HashMap<String, MutableList<Long>>()
        context.contentResolver.query(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DURATION),
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("$FOLDER/%"),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(0) ?: continue
                if (name.substringAfterLast('.', "").lowercase() !in AUDIO_EXTENSIONS) continue
                val duration = if (cursor.isNull(1)) 0L else cursor.getLong(1)
                val stem = name.substringBeforeLast('.')
                setOf(stem, stem.replace(COPY_SUFFIX, "")).forEach { files.getOrPut(it) { ArrayList() } += duration }
            }
        }
        files
    }.getOrDefault(emptyMap())

    private fun uniqueName(base: String, extension: String, relative: String): String =
        DownloadFileNameFormat.uniqueFileName(base, extension, existingNames(relative))

    private fun existingNames(relative: String): Set<String> {
        val names = HashSet<String>()
        runCatching {
            context.contentResolver.query(
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                arrayOf(relative),
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    cursor.getString(0)?.let(names::add)
                }
            }
        }
        // 有些机型媒体库索引滞后，尽量再看一眼公共下载目录里的真实文件（无权限时忽略）
        runCatching {
            val root = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
            val sub = relative.removePrefix("Download/").trim('/')
            val dir = if (sub.isEmpty()) root else File(root, sub)
            dir.listFiles()?.forEach { names += it.name }
        }
        return names
    }

    /** 旧版本命名（歌手 - 歌名），仅用于已经下载但没有下载记录的旧文件识别，不再用于新下载 */
    private fun legacyBaseName(title: String, artist: String, key: Long, fallbackPrefix: String = "netease"): String {
        val safeTitle = title.ifBlank { "未知歌曲" }
        val raw = "${artist.replace("/", "、").ifBlank { "未知艺术家" }} - $safeTitle"
        val cleaned = raw.map { character ->
            if (character in ILLEGAL || character.code < 0x20) '_' else character
        }.joinToString("").trim().trimEnd('.')
        return cleaned.take(96).ifBlank { "${fallbackPrefix}_$key" }
    }

    private fun fileNameFields(request: StreamDownloadRequest) = DownloadFileNameFormat.Fields(
        title = request.title,
        artist = request.artist,
        album = request.album,
        albumArtist = request.albumArtist,
        quality = request.level,
        source = request.sourcePlatform,
        year = request.year,
        trackNumber = request.trackNumber,
    )

    private fun extensionFor(request: StreamDownloadRequest): String {
        val type = request.type.lowercase()
        return when {
            type.contains("flac") -> "flac"
            type.contains("mp3") -> "mp3"
            type.contains("m4a") || type.contains("aac") || type.contains("mp4") -> "m4a"
            type.contains("wav") -> "wav"
            else -> {
                val path = request.url.substringBefore('?').lowercase()
                when {
                    path.endsWith(".flac") -> "flac"
                    path.endsWith(".mp3") -> "mp3"
                    path.endsWith(".m4a") || path.endsWith(".mp4") -> "m4a"
                    path.endsWith(".wav") -> "wav"
                    path.endsWith(".ogg") -> "ogg"
                    path.endsWith(".aac") -> "aac"
                    request.level == "lossless" || request.level == "hires" || request.level == "jymaster" -> "flac"
                    request.level in LX_LOSSLESS_LEVELS -> "flac"
                    else -> "mp3"
                }
            }
        }
    }

    private fun mimeFor(extension: String): String = when (extension) {
        "flac" -> "audio/flac"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "wav" -> "audio/wav"
        else -> "audio/*"
    }

    private fun lyricsText(lyrics: StoredLyrics): String {
        val base = lyrics.lyrics.ifBlank { lyrics.wordLyrics }
        val translation = lyrics.translationLyrics
        if (base.isBlank()) return ""
        if (translation.isBlank()) return base
        val translated = HashMap<String, String>()
        translation.lineSequence().forEach { line ->
            val stamp = stampOf(line)
            if (stamp.isNotEmpty()) {
                val text = line.removePrefix(stamp).trim()
                if (text.isNotEmpty()) translated[stamp] = text
            }
        }
        if (translated.isEmpty()) return base
        return buildString {
            base.lineSequence().forEach { line ->
                append(line)
                append('\n')
                translated[stampOf(line)]?.let { text ->
                    append(stampOf(line))
                    append(text)
                    append('\n')
                }
            }
        }
    }

    private fun stampOf(line: String): String {
        if (!line.startsWith("[")) return ""
        val end = line.indexOf(']')
        return if (end > 0) line.substring(0, end + 1) else ""
    }

    companion object {
        const val FOLDER = "Download/Olbyine"
        // text/plain 会让 MediaStore 把 .lrc 补成 .lrc.txt，octet-stream 不做扩展名推断
        const val MIME_LRC = "application/octet-stream"
        private val AUDIO_EXTENSIONS = setOf("flac", "mp3", "m4a", "wav", "ogg", "aac")
        /** 洛雪自定义源的母带 / 全景声 / Hi-Res 档位一般下发 FLAC 容器，具体格式仍以文件头探测为准 */
        private val LX_LOSSLESS_LEVELS = setOf("flac", "flac24bit", "hires", "atmos", "atmos_plus", "master")
        private val COPY_SUFFIX = Regex(" \\(\\d+\\)$")
        private val ILLEGAL = setOf('\\', '/', ':', '*', '?', '"', '<', '>', '|', '\u0000')
    }
}
