package com.olbyine.music.data

import com.olbyine.music.OlbyineApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** 一个候选直链：来自某个接口的某个档位，并已探明它的真实体积与真实格式。 */
data class LxCandidate(
    val url: String,
    val level: String,
    val origin: String,
    val sizeBytes: Long,
    val audioType: String,
)

/** 比对结果：胜出的直链，以及实际探明体积的候选个数。 */
data class LxBestPick(
    val candidate: LxCandidate,
    val probed: Int,
)

/**
 * 下载用的「真音质」比对：同一首歌把所有可用接口、所有档位都问一遍，
 * 逐个探明直链的真实字节数，取最大的那个。接口自报的档位标签只能当参考，
 * 实际体积才是硬指标——标着母带却给了 320k 转码的源，体积一比就露馅。
 */
object LxBestSource {
    private const val PROBE_BUDGET_MS = 7_000L
    private const val URL_BUDGET_MS = 12_000L
    private const val SCRIPT_PREPARE_BUDGET_MS = 8_000L
    private const val PROBE_PARALLEL = 6

    private val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    private val probeClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /** 请求档位决定了「可以接受的最差档」：要母带就把全部档位都翻一遍，要 320k 就只往下比。 */
    fun allowedLevels(requested: String): List<String> {
        val wanted = KuwoClient.normalizeQuality(requested)
        val index = KuwoClient.QUALITY_ORDER.indexOf(wanted)
        if (index <= 0) return KuwoClient.QUALITY_ORDER
        return KuwoClient.QUALITY_ORDER.drop(index)
    }

    /** 候选直链收集 + 体积探测，返回体积最大的可用候选；一个都没探到返回 null。 */
    suspend fun best(app: OlbyineApplication, task: LxDownloadTask, quality: String): LxBestPick? =
        withContext(Dispatchers.IO) {
            val allowed = allowedLevels(quality)
            val urls = LinkedHashMap<String, Pair<String, String>>() // url -> level to origin
            fun offer(url: String?, level: String, origin: String) {
                val clean = url?.trim().orEmpty()
                if (clean.startsWith("http") && clean !in urls) urls[clean] = level to origin
            }

            // 0. 跨平台找同一首歌：酷我、网易云、QQ、酷狗都搜一遍，拿到各平台的歌曲标识
            val tracks = runCatching { LxCrossSearch.find(app, task) }.getOrDefault(emptyList())
                .ifEmpty { listOf(PlatformTrack(if (task.source == "wy") "wy" else "kw", task.songId, task.songId.toString(), task.title, task.artist, task.album, task.durationMs, task.coverUrl)) }

            // 1. 所有启用中的自定义源：脚本声明了哪个平台，就按该平台逐个档位问
            runCatching { app.lxScripts.enabled() }.getOrDefault(emptyList()).forEach { script ->
                val info = runCatching {
                    runBlocking { withTimeoutOrNull(SCRIPT_PREPARE_BUDGET_MS) { app.lxRunner.prepare(script) } }
                }.getOrNull() ?: return@forEach
                if (!script.initialized) runCatching { app.lxScripts.markInitialized(script.id, info) }
                tracks.forEach { track ->
                    val available = info.firstOrNull { it.key == track.key } ?: return@forEach
                    val declared = available.qualitys.map(KuwoClient::normalizeQuality)
                    val music = LxCrossSearch.musicInfo(track, task)
                    KuwoClient.QUALITY_ORDER.filter { it in declared && it in allowed }.forEach { level ->
                        val url = runCatching {
                            runBlocking { withTimeoutOrNull(URL_BUDGET_MS) { app.lxRunner.musicUrl(script, track.key, level, music) } }
                        }.getOrNull()
                        offer(url, level, available.name.ifBlank { "自定义源" } + "·" + platformName(track.key))
                    }
                }
            }

            // 2. 内置直链：跨平台搜到的酷我/网易云曲目都问一遍（酷我 anti 按 br 逐个试，网易云按原生档位）
            tracks.forEach { track ->
                when (track.key) {
                    "kw" -> kuwoBrs(allowed).forEach { br ->
                        offer(kuwoAntiUrl(track.numericId, br), br, "酷我")
                    }
                    "wy" -> allowed.map(LxDownloads::neteaseLevelOf).distinct().forEach { native ->
                        val url = runCatching { app.netease.playUrl(track.numericId, native) }.getOrNull()
                        offer(url, native, "网易云")
                    }
                }
            }

            if (urls.isEmpty()) return@withContext null

            // 3. 并发探明每个直链的真实体积，取最大
            coroutineScope {
                val results = urls.entries.map { (url, tag) ->
                    async { probe(url, tag.first, tag.second) }
                }.awaitAll().filterNotNull()
                val winner = results.maxWithOrNull(
                    compareBy<LxCandidate> { it.sizeBytes }
                        .thenBy { -KuwoClient.QUALITY_ORDER.indexOf(it.level) },
                ) ?: return@coroutineScope null
                LxBestPick(winner, results.size)
            }
        }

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

    private fun platformName(key: String): String = when (key) {
        "kw" -> "酷我"
        "wy" -> "网易云"
        "tx" -> "QQ"
        "kg" -> "酷狗"
        "mg" -> "咪咕"
        else -> key
    }

    /** 用带 Range 的 GET 同时拿到文件头、真实总字节数和真实容器格式；拿不到总长再补一次 HEAD。 */
    private fun probe(url: String, level: String, origin: String): LxCandidate? = try {
        val request = Request.Builder()
            .url(url)
            .header("Range", "bytes=0-2047")
            .header("User-Agent", UA)
            .build()
        probeClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful && response.code != 206) return null
            val type = response.header("Content-Type").orEmpty().lowercase()
            if (type.startsWith("text/") || type.contains("json") || type.contains("html") || type.contains("xml")) return null
            var total = response.header("Content-Range")
                ?.substringAfterLast('/')?.trim()?.toLongOrNull()
                ?: response.header("Content-Length")?.trim()?.toLongOrNull()
                ?: 0L
            val bytes = response.body?.let { body -> runCatching { body.source().readByteArray(2048) }.getOrNull() }
                ?: return null
            if (!LxUrlResolver.audioMagic(bytes)) return null
            if (total <= 0L) total = headTotal(url)
            if (total <= 0L) return null
            LxCandidate(url, level, origin, total, audioTypeOf(bytes, type))
        }
    } catch (_: Exception) {
        null
    }

    private fun headTotal(url: String): Long = try {
        val request = Request.Builder().url(url).head().header("User-Agent", UA).build()
        probeClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) 0L
            else response.header("Content-Length")?.trim()?.toLongOrNull() ?: 0L
        }
    } catch (_: Exception) {
        0L
    }

    private fun audioTypeOf(bytes: ByteArray, contentType: String): String {
        val head = String(bytes, 0, 4, Charsets.ISO_8859_1)
        return when {
            head == "fLaC" -> "flac"
            head.startsWith("OggS") -> "ogg"
            head.startsWith("RIFF") -> "wav"
            bytes.size > 11 && String(bytes, 4, 4, Charsets.ISO_8859_1) == "ftyp" -> "m4a"
            contentType.contains("flac") -> "flac"
            contentType.contains("mpeg") || head.startsWith("ID3") -> "mp3"
            else -> ""
        }
    }

    /**
     * 把接口自报的档位换成经得起核对的标签：mp3 按实测码率说话，
     * FLAC 只有平均码率够高才算 Hi-Res，避免「标母带、实际 320k」。
     */
    fun honestLevel(declared: String, candidate: LxCandidate, durationMs: Long): String {
        val level = KuwoClient.normalizeQuality(declared)
        val kbps = if (durationMs > 0L) candidate.sizeBytes * 8.0 / durationMs else 0.0
        return when (candidate.audioType) {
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
