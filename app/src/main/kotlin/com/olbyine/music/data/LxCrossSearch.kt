package com.olbyine.music.data

import com.olbyine.music.OlbyineApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

/** 跨平台搜到的同一首歌：key 为洛雪源标识 kw（酷我）/ wy（网易云）/ tx（QQ）/ kg（酷狗）。 */
data class PlatformTrack(
    val key: String,
    val numericId: Long = 0L,
    /** QQ 的 songmid、酷狗的 hash，酷我/网易云用数字 id 的字符串形式 */
    val code: String = "",
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val coverUrl: String? = null,
    val albumCode: String = "",
    val albumId: Long = 0L,
)

/**
 * 下载比对前的跨平台找歌：拿「歌名 + 歌手 + 时长」去酷我、网易云、QQ、酷狗各搜一遍，
 * 挑出对得上的同一首，这样自定义源声明了哪些平台就能把那些平台的音源都问一遍，
 * 而不是只问这首歌原本所在的平台。
 */
object LxCrossSearch {
    private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
    private const val MAX_DURATION_DIFF_MS = 12_000L

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    suspend fun find(app: OlbyineApplication, task: LxDownloadTask): List<PlatformTrack> = withContext(Dispatchers.IO) {
        val result = ArrayList<PlatformTrack>()
        val originalKey = if (task.source == "wy") "wy" else "kw"
        val original = PlatformTrack(
            key = originalKey,
            numericId = task.songId,
            code = task.songId.toString(),
            title = task.title,
            artist = task.artist,
            album = task.album,
            durationMs = task.durationMs,
            coverUrl = task.coverUrl,
        )
        result += original
        val keyword = "${task.title} ${task.artist}".trim()
        if (keyword.isBlank()) return@withContext result

        val (kuwo, netease, qq, kugou) = coroutineScope {
            val a = async { runCatching { app.kuwo.search(keyword, 0, 12) }.getOrDefault(emptyList()) }
            val b = async { runCatching { app.netease.search(keyword, 1).songs.take(15) }.getOrDefault(emptyList()) }
            val c = async { runCatching { qqSearch(keyword) }.getOrDefault(emptyList()) }
            val d = async { runCatching { kugouSearch(keyword) }.getOrDefault(emptyList()) }
            val out = a.await() to b.await()
            val out2 = c.await() to d.await()
            Quad(out.first, out.second, out2.first, out2.second)
        }

        fun pick(key: String, candidates: List<PlatformTrack>): PlatformTrack? =
            candidates.filter { isSameSong(task, it) }
                .maxByOrNull { score(task, it) }
                ?.takeIf { it.key != originalKey }

        listOf(
            "kw" to kuwo.map { PlatformTrack("kw", it.id, it.id.toString(), it.title, it.artist, it.album, it.durationMs, it.coverUrl, albumId = it.albumId) },
            "wy" to netease.map { PlatformTrack("wy", it.id, it.id.toString(), it.title, it.artist, it.album, it.durationMs, it.coverUrl) },
            "tx" to qq,
            "kg" to kugou,
        ).forEach { (key, candidates) ->
            pick(key, candidates)?.let { result += it }
        }
        result
    }

    /** musicInfo 按各平台洛雪自定义源约定拼装 */
    fun musicInfo(track: PlatformTrack, fallback: LxDownloadTask): JSONObject {
        val interval = LxUrlResolver.lxInterval(track.durationMs.takeIf { it > 0L } ?: fallback.durationMs)
        val name = track.title.ifBlank { fallback.title }
        val singer = track.artist.ifBlank { fallback.artist }
        val album = track.album.takeIf { it.isNotBlank() && it != "未知专辑" }.orEmpty()
        return when (track.key) {
            "wy" -> JSONObject()
                .put("source", "wy")
                .put("songmid", track.numericId.toString())
                .put("songId", track.numericId.toString())
                .put("id", "wy_${track.numericId}")
                .put("name", name)
                .put("singer", singer)
                .put("albumName", album)
                .put("interval", interval)
                .put("meta", JSONObject().put("songId", track.numericId.toString()).put("albumName", album))
            "tx" -> JSONObject()
                .put("source", "tx")
                .put("songmid", track.code)
                .put("strMediaMid", track.code)
                .put("songId", track.code)
                .put("id", "tx_${track.code}")
                .put("name", name)
                .put("singer", singer)
                .put("albumName", album)
                .put("albumMid", track.albumCode)
                .put("interval", interval)
            "kg" -> JSONObject()
                .put("source", "kg")
                .put("hash", track.code)
                .put("songmid", track.code)
                .put("songId", track.code)
                .put("id", "kg_${track.code}")
                .put("name", name)
                .put("singer", singer)
                .put("albumName", album)
                .put("albumId", track.albumId.toString())
                .put("interval", interval)
                .put("_interval", interval)
            else -> JSONObject()
                .put("source", "kw")
                .put("songmid", track.numericId.toString())
                .put("songId", track.numericId)
                .put("id", track.numericId.toString())
                .put("name", name)
                .put("singer", singer)
                .put("albumName", album)
                .put("interval", interval)
        }
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    // ---------- 跨平台搜索 ----------

    private fun qqSearch(keyword: String): List<PlatformTrack> {
        val url = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp?p=1&n=10&cr=1&new_json=1&format=json&w=" +
            URLEncoder.encode(keyword, "UTF-8")
        val request = Request.Builder().url(url)
            .header("User-Agent", UA)
            .header("Referer", "https://y.qq.com/")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val body = response.body?.string().orEmpty()
            val list = JSONObject(body).optJSONObject("data")?.optJSONObject("song")?.optJSONArray("list") ?: return emptyList()
            val out = ArrayList<PlatformTrack>()
            for (i in 0 until list.length()) {
                val row = list.optJSONObject(i) ?: continue
                val mid = row.optString("mid").takeIf { it.isNotBlank() } ?: row.optString("songmid")
                if (mid.isBlank()) continue
                val album = row.optJSONObject("album")
                val singers = row.optJSONArray("singer") ?: JSONArray()
                val artist = (0 until singers.length()).mapNotNull { singers.optJSONObject(it)?.optString("name")?.takeIf(String::isNotBlank) }
                    .joinToString("、")
                out += PlatformTrack(
                    key = "tx",
                    numericId = row.optLong("id"),
                    code = mid,
                    title = row.optString("title").ifBlank { row.optString("name") },
                    artist = artist,
                    album = album?.optString("name").orEmpty().ifBlank { album?.optString("title").orEmpty() },
                    durationMs = row.optLong("interval") * 1000L,
                    albumCode = album?.optString("mid").orEmpty(),
                )
            }
            return out
        }
    }

    private fun kugouSearch(keyword: String): List<PlatformTrack> {
        val url = "https://mobilecdn.kugou.com/api/v3/search/song?format=json&page=1&pagesize=8&showtype=1&keyword=" +
            URLEncoder.encode(keyword, "UTF-8")
        val request = Request.Builder().url(url).header("User-Agent", UA).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return emptyList()
            val info = JSONObject(body).optJSONObject("data")?.optJSONArray("info") ?: return emptyList()
            val out = ArrayList<PlatformTrack>()
            val seen = HashSet<String>()
            for (i in 0 until info.length()) {
                val row = info.optJSONObject(i) ?: continue
                val rows = ArrayList<JSONObject>().apply {
                    add(row)
                    row.optJSONArray("group")?.let { group -> for (g in 0 until group.length()) group.optJSONObject(g)?.let(::add) }
                }
                for (item in rows) {
                    val hash = item.optString("hash").lowercase(Locale.ROOT)
                    if (!hash.matches(Regex("^[a-f0-9]{32}$")) || !seen.add(hash)) continue
                    val rawDuration = item.optLong("duration")
                    out += PlatformTrack(
                        key = "kg",
                        code = hash,
                        title = item.optString("songname").ifBlank { item.optString("filename") },
                        artist = item.optString("singername"),
                        album = item.optString("album_name"),
                        durationMs = if (rawDuration > 10_000L) rawDuration else rawDuration * 1000L,
                        albumId = item.optLong("album_id"),
                    )
                    if (out.size >= 10) break
                }
                if (out.size >= 10) break
            }
            return out
        }
    }

    // ---------- 同名同歌手判定 ----------

    private val VERSION_WORDS = listOf("live", "现场", "伴奏", "纯音乐", "remix", "dj", "cover", "翻唱", "哼唱", "片段", "铃声")

    private fun normalizeTitle(raw: String): String {
        val lower = raw.lowercase(Locale.ROOT)
        val stripped = lower.replace(Regex("[（(【\\[].*?[)）】\\]]"), "")
        return stripped.replace(Regex("[\\s\\p{Punct}·・、，,。.!！?？'\"“”‘’《》<>-]"), "")
    }

    private fun artistTokens(raw: String): Set<String> =
        raw.lowercase(Locale.ROOT).split(Regex("[/、,，&＆\\s]+")).map { it.trim() }.filter { it.length >= 1 }.toSet()

    private fun isSameSong(task: LxDownloadTask, candidate: PlatformTrack): Boolean {
        val a = normalizeTitle(candidate.title)
        val b = normalizeTitle(task.title)
        if (a.isBlank() || b.isBlank()) return false
        val titleOk = a == b || ((a.contains(b) || b.contains(a)) && kotlin.math.abs(a.length - b.length) <= 3)
        if (!titleOk) return false
        val originalHasVersion = VERSION_WORDS.any { task.title.lowercase(Locale.ROOT).contains(it) }
        if (!originalHasVersion && VERSION_WORDS.any { candidate.title.lowercase(Locale.ROOT).contains(it) }) return false
        val artistOk = artistTokens(candidate.artist).any { token ->
            artistTokens(task.artist).any { other -> token.contains(other) || other.contains(token) }
        }
        if (!artistOk) return false
        if (task.durationMs > 0L && candidate.durationMs > 0L &&
            kotlin.math.abs(task.durationMs - candidate.durationMs) > MAX_DURATION_DIFF_MS
        ) return false
        return true
    }

    private fun score(task: LxDownloadTask, candidate: PlatformTrack): Int {
        val sameTitle = if (normalizeTitle(candidate.title) == normalizeTitle(task.title)) 100 else 0
        val duration = if (task.durationMs > 0L && candidate.durationMs > 0L) {
            (100 - kotlin.math.abs(task.durationMs - candidate.durationMs) / 1000L).coerceAtLeast(0L).toInt()
        } else 0
        return sameTitle + duration
    }
}