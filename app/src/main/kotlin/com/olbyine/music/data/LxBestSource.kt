package com.olbyine.music.data

import android.util.Log
import com.olbyine.music.OlbyineApplication
import com.olbyine.music.data.LxCrossSearch.toLinkTrack
import com.olbyine.music.data.LxCrossSearch.toPlatformTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** 一个候选直链：来自某个接口的某个档位，并已探明它的真实体积与真实格式。 */
data class LxCandidate @JvmOverloads constructor(
    val url: String,
    val level: String,
    val origin: String,
    val sizeBytes: Long,
    val audioType: String,
    /** 音源明确要求的请求头；空表示不需要额外请求头 */
    val headers: List<LinkHeader> = emptyList(),
    /** 从直链前缀字节解析出的真实采样率（Hz），解析不到为 0 */
    val sampleRateHz: Int = 0,
    /** 平均码率（kbps），拿不到为 0 */
    val bitrateKbps: Int = 0,
    /** 平台 key：kw/wy/tx/kg/mg */
    val platform: String = "",
    /** 小段 Range 实测速度（字节/秒）；仅展示，不参与音质排序 */
    val speedBytesPerSec: Long = 0L,
    /** 是否确认支持 Range 分段；null 表示未确认 */
    val rangeSupported: Boolean? = null,
    /** 建议下载器连接数：支持 Range 为 8，否则 1 */
    val connectionsHint: Int = 1,
    /** 实际产出该直链的已导入音源（LxScript）id；内置平台直链为空 */
    val scriptId: String = "",
)

/** 比对结果：胜出的直链、实际验活的候选数、按音质从高到低排好的全部可用候选与平台覆盖情况。 */
data class LxBestPick @JvmOverloads constructor(
    val candidate: LxCandidate,
    val probed: Int,
    val all: List<LxCandidate> = emptyList(),
    val coverage: List<PlatformCoverage> = emptyList(),
    val checkedPlatforms: Int = 0,
    val matchedPlatforms: Int = 0,
)

/** 直链查找的时间戳日志：只写阶段/平台/计数/耗时，不写直链、请求头、令牌。 */
object BestLinkTrace {
    private val tag = "OlbyineBestLink"

    @Volatile
    var sink: ((String) -> Unit)? = null

    fun emit(line: String) {
        runCatching { Log.i(tag, line) }
        runCatching { sink?.invoke(line) }
    }
}

/**
 * 下载用的最佳直链入口：把 Android / WebView / OkHttp 适配进纯 Kotlin 的 [BestLinkCore]。
 * 全平台并发搜索、逐档并发解析与验活由核心完成；本类只负责脚本、搜索和网络细节。
 */
object LxBestSource {
    private const val SCRIPT_PREPARE_BUDGET_MS = 6_000L
    private const val RESOLVE_BUDGET_MS = 2_000L
    private const val PROBE_RANGE = "bytes=0-4095"
    private const val SPEED_RANGE = "bytes=65536-327679" // 拉 256KB 小段测速，不下整首

    private val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    private val probeClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val speedClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /** 请求档位决定了「可以接受的最差档」：找最佳直链时请求 master，全部档位都会翻一遍。 */
    fun allowedLevels(requested: String): List<String> {
        val wanted = BestLinkFormat.normalizeLevel(requested)
        val index = KuwoClient.QUALITY_ORDER.indexOf(wanted)
        if (index <= 0) return KuwoClient.QUALITY_ORDER
        return KuwoClient.QUALITY_ORDER.drop(index)
    }

    /** 兼容原有调用：只返回胜出候选。 */
    suspend fun best(app: OlbyineApplication, task: LxDownloadTask, quality: String): LxBestPick? =
        search(app, task, quality)

    /**
     * 全平台找同一首歌的最佳音质直链。
     * [clickStartedAt] 是点下载的毫秒时间戳，用于把各阶段耗时统一成「点击后 +Xms」。
     */
    suspend fun search(
        app: OlbyineApplication,
        task: LxDownloadTask,
        quality: String,
        onProgress: (String) -> Unit = {},
        onCandidate: (List<LxCandidate>) -> Unit = {},
        isCancelled: () -> Boolean = { false },
        clickStartedAt: Long = System.currentTimeMillis(),
    ): LxBestPick? = withContext(Dispatchers.IO) {
        val originalKey = if (task.source == "wy") "wy" else "kw"
        val originalTrack = PlatformTrack(
            key = originalKey,
            numericId = task.songId,
            code = task.songId.toString(),
            title = task.title,
            artist = task.artist,
            album = task.album,
            durationMs = task.durationMs,
            coverUrl = task.coverUrl,
        ).toLinkTrack()

        val includeDisabled = runCatching { app.settings.settings.value.allSourcesSearch }.getOrDefault(true)
        val allScripts = runCatching { app.lxScripts.all() }.getOrDefault(emptyList())
        // 临时启用：未启用音源只复制进本次查找列表，不写回 LxScriptStore，不永久改任何设置
        val scripts = if (includeDisabled) allScripts else allScripts.filter { it.enabled }
        val tempEnabled = allScripts.count { !it.enabled }
        val scriptById = scripts.associateBy { it.id }
        runCatching { BestLinkTrace.emit("+0ms | multi_source_plan included=${scripts.size} totalImported=${allScripts.size} tempEnabled=$tempEnabled includeDisabled=$includeDisabled") }
        val specs = scripts.map { script ->
            LinkScriptSpec(
                id = script.id,
                name = script.name.ifBlank { "自定义源" },
                declared = script.sources.map { LinkPlatformDecl(it.key, it.name, it.qualitys) },
            )
        }
        fun trace(line: String) {
            BestLinkTrace.emit("+${(System.currentTimeMillis() - clickStartedAt).coerceAtLeast(0)}ms | $line")
        }

        val core = BestLinkCore(
            scripts = specs,
            original = originalTrack,
            allowedLevels = allowedLevels(quality),
            durationMs = task.durationMs,
            searchBudgetMs = 8_000L,
            prepareBudgetMs = SCRIPT_PREPARE_BUDGET_MS,
            resolveBudgetMs = RESOLVE_BUDGET_MS,
            retryBudgetMs = RESOLVE_BUDGET_MS,
            speedBudgetMs = 5_000L,
            emit = onProgress,
            trace = { line -> trace("core $line") },
            onCandidate = onCandidate,
            isCancelled = isCancelled,
            prepareScript = { scriptId ->
                val script = scriptById[scriptId] ?: return@BestLinkCore emptyList<LinkPlatformDecl>()
                val info = app.lxSearchRunner(script.id).prepare(script)
                // 只更新初始化缓存（sources/initialized），绝不改 enabled 状态
                if (info.isNotEmpty() && script.sources != info) runCatching { app.lxScripts.update(script.copy(sources = info, initialized = true, lastError = "")) }
                info.map { LinkPlatformDecl(it.key, it.name, it.qualitys) }
            },
            searchPlatform = { platform, _ -> LxCrossSearch.searchPlatform(app, platform, task) },
            resolveScript = { scriptId, platform, level, track ->
                val script = scriptById[scriptId] ?: return@BestLinkCore null
                val cacheKey = BestLinkCache.SuccessKey(scriptId, platform, level, "${track.platform}:${track.id}")
                val cached = BestLinkCache.getSuccess(cacheKey)
                if (cached != null) {
                    trace("缓存命中 script=$scriptId platform=$platform level=$level")
                    return@BestLinkCore cached.copy(level = level, sourceId = scriptId)
                }
                if (BestLinkCache.isFailure(cacheKey)) {
                    trace("失败缓存跳过 script=$scriptId platform=$platform level=$level")
                    return@BestLinkCore null
                }
                val music = LxCrossSearch.musicInfo(track.toPlatformTrack(), task)
                val started = System.nanoTime()
                val result = runCatching { app.lxSearchRunner(scriptId).musicUrlResult(script, platform, level, music) }.getOrNull()
                if (result == null || !result.url.startsWith("http")) {
                    BestLinkCache.putFailure(cacheKey)
                    trace("取流失败 script=$scriptId platform=$platform level=$level elapsed=${(System.nanoTime() - started) / 1_000_000L}ms")
                    return@BestLinkCore null
                }
                trace("取流成功 script=$scriptId platform=$platform level=$level elapsed=${(System.nanoTime() - started) / 1_000_000L}ms")
                val resolved = LinkResolved(result.url, level, result.headers, scriptId)
                BestLinkCache.putSuccess(cacheKey, resolved)
                resolved
            },
            resolveBuiltin = { platform, level, track ->
                val id = track.id.toLongOrNull() ?: return@BestLinkCore null
                val url = when (platform) {
                    "kw" -> kuwoAntiUrl(id, level)
                    "wy" -> app.netease.playUrl(id, level)
                    else -> null
                }
                url?.let { LinkResolved(it, level) }
            },
            builtinLevels = { platform ->
                when (platform) {
                    "kw" -> kuwoBrs(allowedLevels(quality))
                    "wy" -> allowedLevels(quality).map(LxDownloads::neteaseLevelOf).distinct()
                    else -> emptyList()
                }
            },
            verify = { url, platform, level, origin, headers ->
                verify(
                    OfferedUrl(url, level, origin, headers, platform),
                    task.durationMs,
                )
            },
            speedTest = { candidate -> measureSpeed(candidate.url, candidate.headers) },
        )
        core.search()
    }

    private data class OfferedUrl(
        val url: String,
        val level: String,
        val origin: String,
        val headers: List<LinkHeader>,
        val platform: String,
    )

    private data class Verified(
        val total: Long,
        val bytes: ByteArray,
        val contentType: String,
        val audioType: String,
        val rangeSupported: Boolean,
    )

    private fun buildRequest(
        url: String,
        headers: List<LinkHeader>,
        range: String?,
        head: Boolean = false,
    ): Request {
        val builder = Request.Builder().url(url)
        var hasUserAgent = false
        for (header in BestLinkFormat.normalizeHeaders(headers)) {
            if (header.name.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
            if (header.name.equals("Range", ignoreCase = true)) continue
            builder.header(header.name, header.value)
        }
        if (!hasUserAgent) builder.header("User-Agent", UA)
        builder.header("Accept-Encoding", "identity")
        if (range != null) builder.header("Range", range)
        return if (head) builder.head().build() else builder.get().build()
    }

    private fun verify(offered: OfferedUrl, durationMs: Long): LxCandidate? {
        val headers = BestLinkFormat.normalizeHeaders(offered.headers)
        var knownTotal = 0L
        val rangeResult = runCatching {
            probeClient.newCall(buildRequest(offered.url, headers, PROBE_RANGE)).execute().use { response ->
                val code = response.code
                if (code != 200 && code != 206 && !response.isSuccessful) return@use null
                val type = response.header("Content-Type").orEmpty().lowercase()
                if (isTextType(type)) return@use null
                val body = response.body ?: return@use null
                val bytes = runCatching { body.source().readByteArray(4096) }.getOrNull() ?: return@use null
                if (bytes.isEmpty()) return@use null
                val head = String(bytes, 0, minOf(4, bytes.size), Charsets.ISO_8859_1)
                val hasMagic = LxUrlResolver.audioMagic(bytes) || head.startsWith("DSD ")
                if (!hasMagic) return@use null
                var total = response.header("Content-Range")?.substringAfterLast('/')?.trim()?.toLongOrNull() ?: 0L
                if (total <= 0L) {
                    val lengthHeader = response.header("Content-Length")?.trim()?.toLongOrNull() ?: 0L
                    if (code == 200) total = lengthHeader
                }
                if (total <= 0L) total = headTotal(offered.url, headers)
                if (total < 1024L) return@use null
                knownTotal = total
                val audioType = audioTypeOf(bytes, type, offered.url)
                if (audioType.isBlank()) return@use null
                val acceptRanges = response.header("Accept-Ranges").orEmpty().contains("bytes", ignoreCase = true)
                val rangeOk = (code == 206 && (response.header("Content-Range") != null || acceptRanges)) || acceptRanges
                Verified(total, bytes, type, audioType, rangeOk)
            }
        }.getOrNull()

        var rangeSupported: Boolean? = rangeResult?.rangeSupported
        val verified = rangeResult ?: runCatching {
            probeClient.newCall(buildRequest(offered.url, headers, null, head = true)).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val type = response.header("Content-Type").orEmpty().lowercase()
                if (isTextType(type)) return@use null
                val length = response.header("Content-Length")?.trim()?.toLongOrNull() ?: 0L
                if (length < 1024L) return@use null
                val audioType = audioTypeOf(ByteArray(0), type, offered.url)
                if (audioType.isBlank()) return@use null
                if (type.isNotBlank() && !type.contains("audio") && !type.contains("flac") &&
                    !type.contains("mpeg") && !type.contains("mp4") && !type.contains("octet-stream") &&
                    !type.contains("ogg") && !type.contains("wav")
                ) return@use null
                val acceptRanges = response.header("Accept-Ranges").orEmpty().contains("bytes", ignoreCase = true)
                rangeSupported = acceptRanges
                Verified(length, ByteArray(0), type, audioType, acceptRanges)
            }
        }.getOrNull() ?: return null

        // 只有 Range 测速时拿不到 Content-Range 总长时才额外 HEAD；避免每个候选多一次请求
        if (knownTotal <= 0L && verified.total > 0L) {
            val headLen = runCatching {
                probeClient.newCall(buildRequest(offered.url, headers, null, head = true)).execute().use { response ->
                    if (!response.isSuccessful) 0L
                    else response.header("Content-Length")?.trim()?.toLongOrNull() ?: 0L
                }
            }.getOrDefault(0L)
            if (headLen > 0L) {
                val diff = kotlin.math.abs(headLen - verified.total)
                if (diff > maxOf(4096L, verified.total / 100L)) return null
            }
        }

        val sampleRateHz = if (verified.bytes.isNotEmpty()) AudioHeaderParse.parse(verified.bytes, verified.audioType) else 0
        val bitrateKbps = BestLinkFormat.averageBitrateKbps(verified.total, durationMs)
        return LxCandidate(
            url = offered.url,
            level = offered.level,
            origin = offered.origin,
            sizeBytes = verified.total,
            audioType = verified.audioType,
            headers = headers,
            sampleRateHz = sampleRateHz,
            bitrateKbps = bitrateKbps,
            platform = offered.platform,
            rangeSupported = rangeSupported,
            connectionsHint = if (rangeSupported == true) 8 else 1,
        )
    }

    /** 小段 Range 测速：只读 256KB 计时，不下整首；Range 不支持/超时返回 0。 */
    private fun measureSpeed(url: String, headers: List<LinkHeader>): Long {
        val started = System.nanoTime()
        return runCatching {
            speedClient.newCall(buildRequest(url, headers, SPEED_RANGE)).execute().use { response ->
                if (response.code != 206) return@use 0L
                val body = response.body ?: return@use 0L
                val input = body.byteStream()
                val buffer = ByteArray(32 * 1024)
                var total = 0L
                val limit = 256 * 1024L
                while (total < limit) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                }
                if (total < 16 * 1024L) return@use 0L
                val elapsedNs = (System.nanoTime() - started).coerceAtLeast(1L)
                total * 1_000_000_000L / elapsedNs
            }
        }.getOrDefault(0L)
    }

    private fun isTextType(type: String): Boolean =
        type.startsWith("text/") || type.contains("json") || type.contains("html") || type.contains("xml")

    private fun headTotal(url: String, headers: List<LinkHeader>): Long = runCatching {
        probeClient.newCall(buildRequest(url, headers, null, head = true)).execute().use { response ->
            if (!response.isSuccessful) 0L
            else response.header("Content-Length")?.trim()?.toLongOrNull() ?: 0L
        }
    }.getOrDefault(0L)

    private fun audioTypeOf(bytes: ByteArray, contentType: String, url: String): String {
        if (bytes.size >= 4) {
            val head = String(bytes, 0, 4, Charsets.ISO_8859_1)
            when {
                head == "fLaC" -> return "flac"
                head.startsWith("OggS") -> return "ogg"
                head.startsWith("RIFF") -> return "wav"
                head.startsWith("DSD ") -> return "dsf"
                bytes.size > 11 && String(bytes, 4, 4, Charsets.ISO_8859_1) == "ftyp" -> return "m4a"
                head.startsWith("ID3") -> return "mp3"
                (bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xE0) == 0xE0 -> return "mp3"
            }
        }
        val type = contentType.lowercase()
        return when {
            type.contains("flac") -> "flac"
            type.contains("mpeg") || type.contains("mp3") -> "mp3"
            type.contains("mp4") || type.contains("m4a") || type.contains("aac") -> "m4a"
            type.contains("wav") -> "wav"
            type.contains("ogg") || type.contains("opus") -> "ogg"
            type.contains("dsd") || type.contains("dsf") -> "dsf"
            else -> when (url.substringBefore('?').lowercase().substringAfterLast('.')) {
                "flac" -> "flac"
                "mp3" -> "mp3"
                "m4a", "mp4", "aac" -> "m4a"
                "wav" -> "wav"
                "ogg", "opus" -> "ogg"
                "dsf" -> "dsf"
                else -> ""
            }
        }
    }

    /** 假无损过滤：宣称无损/母带但平均码率明显不达标，或容器根本不是无损，直接排除。 */
    fun isFakeLossless(candidate: LxCandidate, durationMs: Long): Boolean =
        BestLinkFormat.isFakeLossless(candidate.level, candidate.audioType, candidate.sizeBytes, durationMs)

    /** 内置酷我接口能问的 br：无损及以上先试 flac，再试 mp3 各码率。 */
    private fun kuwoBrs(allowed: List<String>): List<String> {
        val brs = ArrayList<String>()
        if ("flac" in allowed) brs += "flac"
        if ("320k" in allowed) brs += "320k"
        if ("192k" in allowed) brs += "192k"
        if ("128k" in allowed) brs += "128k"
        return brs.distinct()
    }

    /** 酷我 anti 接口原始查询：flac 档要同时试 format=flac 与 format=mp3 两种写法。 */
    private fun kuwoAntiUrl(id: Long, br: String): String? {
        val formats = if (br == "flac") listOf("flac", "mp3") else listOf("mp3")
        formats.forEach { format ->
            val url = "http://antiserver.kuwo.cn/anti.s?type=convert_url&br=$br&format=$format&response=url&rid=MUSIC_$id"
            val body = runCatching {
                val request = Request.Builder().url(url).header("User-Agent", UA).build()
                probeClient.newCall(request).execute().use { response -> response.body?.string()?.trim().orEmpty() }
            }.getOrNull().orEmpty()
            if (body.startsWith("http")) return body
        }
        return null
    }

    /**
     * 把接口自报的档位换成经得起核对的标签：mp3 按实测码率说话，
     * FLAC 只有平均码率够高才算 Hi-Res，避免「标母带、实际 320k」。
     */
    fun honestLevel(declared: String, candidate: LxCandidate, durationMs: Long): String {
        val level = BestLinkFormat.normalizeLevel(declared)
        val kbps = if (durationMs > 0L) candidate.sizeBytes * 8.0 / durationMs else 0.0
        return when (candidate.audioType.lowercase()) {
            "mp3", "m4a" -> when {
                level == "atmos" || level == "atmos_plus" -> level
                kbps >= 256 -> "320k"
                kbps >= 160 -> "192k"
                else -> "128k"
            }
            "flac" -> when {
                level == "master" || level == "hires" || level == "flac24bit" ->
                    if (kbps >= 1_400) "hires" else "flac"
                else -> "flac"
            }
            else -> level
        }
    }
}