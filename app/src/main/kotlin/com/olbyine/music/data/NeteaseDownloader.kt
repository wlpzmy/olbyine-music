package com.olbyine.music.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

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
    /** 用于「音源」文件名模块：实际下到这首歌的已导入音源简称；拿不到为空，整段跳过 */
    val sourceShortName: String = "",
    /** 用于「年份」「曲号」文件名模块；0 表示来源没有提供，模块会被跳过 */
    val year: Int = 0,
    val trackNumber: Int = 0,
    /** 下载源明确给出的采样率（Hz）；0 表示来源未提供，仍以实际下载文件解析结果优先 */
    val sampleRateHz: Int = 0,
    /** 音源明确要求的请求头（如 Referer / User-Agent），下载时随直链发送；不写日志 */
    val headers: List<LinkHeader> = emptyList(),
    /** 最高档直链是否确认支持 Range；支持时软件内下载也走多连接分段拉同一文件 */
    val rangeSupported: Boolean = false,
    /** 建议连接数（最高 8） */
    val connectionsHint: Int = 1,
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
    val lyricsEmbedded: Boolean = false,
    val lyricsTimed: Boolean = false,
    val lyricsStatus: DownloadLyricStatus = DownloadLyricStatus.DISABLED,
    val lyricsMessage: String = "",
) {
    fun lyricsSummary(): String = lyricsStatus.summary(lyricsMessage)
}

class NeteaseDownloader(private val context: Context) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    // 分段下载：放开 OkHttp 每主机并发上限，否则 8 条连接会被默认的 5 条挡住
    private val multiClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .dispatcher(okhttp3.Dispatcher().apply {
                maxRequests = 64
                maxRequestsPerHost = 32
            })
            .build()
    }

    suspend fun download(
        song: NeteaseSong,
        info: NeteaseDownloadInfo,
        lyrics: StoredLyrics?,
        saveLyrics: Boolean,
        saveCover: Boolean,
        embedLyrics: Boolean = true,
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
        embedLyrics = embedLyrics,
        fileNameConfig = fileNameConfig,
        onProgress = onProgress,
    )

    /** 通用流下载：网易云、洛雪 / 酷我、自定义源只要给出最终地址，就走同一套落盘、写标签、存歌词流程。 */
    suspend fun downloadStream(
        request: StreamDownloadRequest,
        lyrics: StoredLyrics?,
        saveLyrics: Boolean,
        saveCover: Boolean,
        embedLyrics: Boolean = true,
        fileNameConfig: DownloadFileNameConfig = DownloadFileNameConfig.DEFAULT,
        threads: Int = 16,
        onStage: (String) -> Unit = {},
        onProgress: (Long, Long) -> Unit,
    ): DownloadedSong = withContext(Dispatchers.IO) {
        val extension = extensionFor(request)
        val extras = saveLyrics || saveCover
        val config = fileNameConfig.normalized()
        val displayArtist = DownloadFileNameFormat.normalizeArtist(request.artist)
        val temp = File(workDir(), "pending-${request.key}.$extension")
        var written = 0L
        var completed = false
        try {
            val threadSetting = threads.coerceIn(1, 32)
            val canMulti = request.rangeSupported && request.sizeBytes >= 4L * 1024 * 1024 && threadSetting > 1
            if (canMulti) {
                onStage("多线程下载中（$threadSetting 线程，分段并发）")
                val multi = runCatching {
                    downloadRangeParallel(temp, request, request.sizeBytes, threadSetting) { done, total ->
                        onProgress(done, total)
                    }
                }
                if (multi.isSuccess) {
                    written = multi.getOrThrow()
                    onStage("合并校验分片…")
                    if (written != request.sizeBytes || temp.length() != request.sizeBytes) {
                        error("合并校验失败：期望 ${request.sizeBytes} 字节，实际 ${temp.length()} 字节")
                    }
                } else {
                    // 服务器声称支持 Range 却返回非 206/416：自动降级单连接并明示
                    runCatching { temp.delete() }
                    runCatching { File(temp.absolutePath + ".state").delete() }
                    onStage("源站多段请求失败，已自动降为单连接")
                    written = downloadSingle(temp, request, onProgress)
                }
            } else {
                onStage(if (threadSetting <= 1) "单连接下载（设置线程数为 1）" else if (request.rangeSupported) "文件较小，单连接下载" else "源站不支持 Range，已自动降为单连接")
                written = downloadSingle(temp, request, onProgress)
            }
            if (written <= 0L) error("下载到的文件是空的")
            onStage("解析音频并生成文件名…")
            val actual = AudioFileTagWriter.detectFormat(temp, extension).ifBlank { extension }
            // 采样率模块必须用实际下载文件解析出的真实采样率（拿不到时才用下载源明确给出的值，仍拿不到就自动跳过）
            val parsedSampleRate = AudioSampleRate.read(temp, actual)
            val sampleRateHz = when {
                parsedSampleRate > 0 -> parsedSampleRate
                request.sampleRateHz > 0 -> request.sampleRateHz
                else -> 0
            }
            val nameFields = fileNameFields(request).copy(sampleRateHz = sampleRateHz)
            val base = DownloadFileNameFormat.buildBaseName(nameFields, config.modules, config.separator)
            val relative = if (extras) "$FOLDER/$base/" else "$FOLDER/"
            val audioName = uniqueName(base, actual, relative)
            val stem = audioName.substringBeforeLast('.')
            val cover = if (request.coverUrl.isNotBlank()) fetchCover(request.coverUrl) else null
            val lyricsPayload = DownloadLyrics.format(lyrics)
            val embedLyricsText = if (embedLyrics) lyricsPayload?.text.orEmpty() else ""
            val baseValues = AudioFileTagValues(
                title = request.title,
                artist = displayArtist,
                album = request.album,
                albumArtist = request.albumArtist,
                trackNumber = request.trackNumber.takeIf { it > 0 } ?: 0,
                year = request.year.takeIf { it > 0 } ?: 0,
                cover = null,
                lyrics = embedLyricsText,
            )
            val pristine = File(temp.parentFile, temp.name + ".raw")
            val keepPristine = runCatching { temp.copyTo(pristine, overwrite = true); true }.getOrDefault(false)
            fun restore() {
                if (keepPristine) runCatching { pristine.copyTo(temp, overwrite = true) }
            }
            onStage("写入标签、封面与歌词…")
            val outcome = if (AudioFileTagWriter.isSupported(actual)) {
                var current = DownloadTagging.apply(temp, baseValues, cover, lyricsPayload, embedLyrics)
                if (cover != null && (!current.coverEmbedded || !current.tagged)) {
                    val retry = fetchCover(request.coverUrl)
                    if (retry != null && !retry.contentEquals(cover)) {
                        restore()
                        val retryOutcome = DownloadTagging.apply(temp, baseValues, retry, lyricsPayload, embedLyrics)
                        if (retryOutcome.coverEmbedded || !current.tagged) current = retryOutcome
                    }
                }
                current
            } else {
                DownloadTagging.unsupported(actual)
            }
            runCatching { pristine.delete() }
            onStage("保存到音乐库…")
            val uri = publishAudio(temp, audioName, actual, request, displayArtist, relative)
            val coverUri = if (saveCover && cover != null) {
                writeAux("$stem.jpg", "image/jpeg", cover, relative)
            } else {
                null
            }
            val lyricsText = if (saveLyrics) lyricsPayload?.text.orEmpty() else ""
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
                tagged = outcome.tagged,
                coverEmbedded = outcome.coverEmbedded,
                lyricsEmbedded = outcome.lyricsEmbedded,
                lyricsTimed = outcome.lyricsTimed,
                lyricsStatus = outcome.lyricsStatus,
                lyricsMessage = outcome.lyricsMessage,
            )
        } finally {
            if (completed) runCatching { temp.delete() }
            runCatching { File(temp.parentFile, temp.name + ".tag").delete() }
            runCatching { File(temp.parentFile, temp.name + ".bak").delete() }
            runCatching { File(temp.parentFile, temp.name + ".raw").delete() }
        }
    }

    /**
     * 同一文件多连接分段下载：把文件按连接数切段，每段一个 Range 请求写到文件对应偏移，
     * 每个连接只拉自己那一段，进度按已写入总字节上报。直链不支持 Range 时调用方走单连接。
     */

    private suspend fun downloadSingle(
        temp: File,
        request: StreamDownloadRequest,
        onProgress: (Long, Long) -> Unit,
    ): Long {
        var written = 0L
    var skip = if (temp.exists()) temp.length() else 0L
    if (request.sizeBytes > 0L && skip >= request.sizeBytes) {
        temp.delete()
        skip = 0L
    }
    val builder = Request.Builder()
        .url(request.url)
    var hasUserAgent = false
    BestLinkFormat.normalizeHeaders(request.headers).forEach { header ->
        if (header.name.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
        if (header.name.equals("Range", ignoreCase = true)) return@forEach
        builder.header(header.name, header.value)
    }
    if (!hasUserAgent) builder.header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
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
        return written
    }

    private suspend fun downloadRangeParallel(
        temp: File,
        request: StreamDownloadRequest,
        total: Long,
        connections: Int,
        onProgress: (Long, Long) -> Unit,
    ): Long = coroutineScope {
        val workers = connections.coerceIn(1, 32)
        val chunkSize = 1024L * 1024L
        val chunkCount = ((total + chunkSize - 1) / chunkSize).toInt()
        val stateFile = File(temp.absolutePath + ".state")
        val completed = java.util.Collections.synchronizedSet(HashSet<Int>())
        val canResume = temp.exists() && temp.length() == total && stateFile.exists()
        if (canResume) {
            runCatching { stateFile.readLines().forEach { it.trim().toIntOrNull()?.takeIf { i -> i in 0 until chunkCount }?.let(completed::add) } }
        }
        if (!canResume) {
            runCatching { temp.delete() }
            runCatching { stateFile.delete() }
        }
        fun persist() {
            runCatching {
                val tmp = File(stateFile.absolutePath + ".tmp")
                tmp.writeText(completed.toList().sorted().joinToString("\n"))
                if (!tmp.renameTo(stateFile)) { stateFile.writeText(tmp.readText()); tmp.delete() }
            }
        }
        fun report() {
            val doneBytes = (completed.size.toLong() * chunkSize).coerceAtMost(total)
            onProgress(doneBytes, total)
        }
        if (completed.isNotEmpty()) report()
        RandomAccessFile(temp, "rw").use { raf ->
            raf.setLength(total)
            (0 until workers).map { workerIndex ->
                async(Dispatchers.IO) {
                    var chunk = workerIndex
                    while (chunk < chunkCount) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        if (!completed.contains(chunk)) {
                            val start = chunk * chunkSize
                            val end = minOf(total - 1, (chunk + 1) * chunkSize - 1)
                            var attempt = 0
                            while (true) {
                                try {
                                    val builder = Request.Builder().url(request.url)
                                    var hasUserAgent = false
                                    BestLinkFormat.normalizeHeaders(request.headers).forEach { header ->
                                        if (header.name.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
                                        if (header.name.equals("Range", ignoreCase = true)) return@forEach
                                        builder.header(header.name, header.value)
                                    }
                                    if (!hasUserAgent) builder.header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
                                    builder.header("Range", "bytes=$start-$end")
                                    multiClient.newCall(builder.build()).execute().use { response ->
                                        if (response.code != 206) error("分段下载失败（HTTP ${response.code}）")
                                        val body = response.body ?: error("分段下载没有返回内容")
                                        val input = body.byteStream()
                                        val buffer = ByteArray(64 * 1024)
                                        var pos = start
                                        while (pos <= end) {
                                            val need = minOf(buffer.size.toLong(), end - pos + 1L).toInt()
                                            val read = input.read(buffer, 0, need)
                                            if (read <= 0) error("分段下载提前结束（${pos - start}/${end - start + 1} 字节）")
                                            raf.channel.write(ByteBuffer.wrap(buffer, 0, read), pos)
                                            pos += read
                                            kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                        }
                                    }
                                    completed.add(chunk)
                                    persist()
                                    report()
                                    break
                                } catch (e: Throwable) {
                                    if (e is CancellationException) throw e
                                    attempt++
                                    if (attempt >= 3) throw e
                                    kotlinx.coroutines.delay(400L * attempt)
                                }
                            }
                        }
                        chunk += workers
                    }
                }
            }.awaitAll()
        }
        if (completed.size != chunkCount) error("分段不完整（${completed.size}/$chunkCount）")
        runCatching { stateFile.delete() }
        onProgress(total, total)
        total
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
                val rateCandidates = if ("sampleRate" in config.modules) {
                    listOf(0, 44100, 48000, 88200, 96000, 176400, 192000, 352800, 384000, 768000, 2822400, 5644800)
                } else {
                    listOf(0)
                }
                listOf("standard", "higher", "exhigh", "lossless", "hires", "jyeffect", "sky", "jymaster").forEach { quality ->
                    rateCandidates.forEach { rate ->
                        candidates += DownloadFileNameFormat.buildBaseName(
                            DownloadFileNameFormat.Fields(
                                title = song.title,
                                artist = song.artist,
                                album = song.album,
                                albumArtist = song.artists.firstOrNull().orEmpty(),
                                quality = quality,
                                source = "网易云音乐",
                                sampleRateHz = rate,
                            ),
                            config.modules,
                            config.separator,
                        )
                    }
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
        sourceShortName = request.sourceShortName,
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
