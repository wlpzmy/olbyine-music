package com.olbyine.music.data

import com.olbyine.music.OlbyineApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class LxSearchArtist(
    val id: String,
    val name: String,
    val coverUrl: String? = null,
    val songCount: Int = 0,
    val albumCount: Int = 0,
    val description: String = "",
    val platform: String = "kw",
)

data class LxSearchAlbum(
    val id: String,
    val name: String,
    val artist: String = "",
    val coverUrl: String? = null,
    val songCount: Int = 0,
    val date: String = "",
    val description: String = "",
    val platform: String = "kw",
)

data class LxSearchPlaylist(
    val id: String,
    val name: String,
    val coverUrl: String? = null,
    val songCount: Int = 0,
    val playCount: Long = 0L,
    val creator: String = "",
    val description: String = "",
    val platform: String = "kw",
)

/** 洛雪音乐搜索：平台可选（酷我 / 网易云 / QQ / 酷狗），类型可选（歌曲 / 歌手 / 专辑 / 歌单）。 */
object LxPlatformSearch {
    const val KW = "kw"
    const val WY = "wy"
    const val TX = "tx"
    const val KG = "kg"
    const val MG = "mg"

    val PLATFORMS = listOf(
        KW to "酷我",
        WY to "网易云",
        TX to "QQ",
        KG to "酷狗",
    )

    val TYPES = listOf(
        "song" to "歌曲",
        "artist" to "歌手",
        "album" to "专辑",
        "playlist" to "歌单",
    )

    const val TYPE_SONG = "song"
    const val TYPE_ARTIST = "artist"
    const val TYPE_ALBUM = "album"
    const val TYPE_PLAYLIST = "playlist"

    private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun platformLabel(key: String): String = PLATFORMS.firstOrNull { it.first == key }?.second ?: "酷我"

    fun typeLabel(key: String): String = TYPES.firstOrNull { it.first == key }?.second ?: "歌曲"

    private fun stableId(key: String): Long {
        val bytes = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        var value = 0L
        for (i in 0 until 8) value = (value shl 8) or (bytes[i].toLong() and 0xFFL)
        return (value and 0x3FFFFFFFFFFFFFFFL) + 1L
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun get(url: String, headers: Map<String, String> = emptyMap()): String {
        val builder = Request.Builder().url(url).header("User-Agent", UA)
        headers.forEach { (k, v) -> builder.header(k, v) }
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) error("音源请求失败（HTTP ${response.code}）")
            return response.body?.string().orEmpty()
        }
    }

    private fun parseJson(body: String): JSONObject {
        val raw = body.trim()
        if (raw.startsWith("{")) return runCatching { JSONObject(raw) }.getOrElse { JSONObject(raw.replace('\'', '"')) }
        if (raw.startsWith("'")) return JSONObject(raw.replace('\'', '"'))
        return JSONObject(raw)
    }

    private fun cleanText(raw: String?): String = raw.orEmpty()
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace(Regex("<[^>]+>"), "")
        .trim()

    suspend fun searchSongs(app: OlbyineApplication, platform: String, keyword: String, limit: Int = 30): List<KuwoSong> =
        withContext(Dispatchers.IO) {
            if (keyword.isBlank()) return@withContext emptyList()
            when (platform) {
                WY -> app.netease.search(keyword, 1).songs.take(limit).map { it.toLxSong() }
                TX -> qqSongs(keyword, limit)
                KG -> kugouSongs(keyword, limit)
                MG -> miguSongs(keyword, limit)
                else -> app.kuwo.search(keyword, 0, limit)
            }
        }

    suspend fun searchArtists(app: OlbyineApplication, platform: String, keyword: String, limit: Int = 24): List<LxSearchArtist> =
        withContext(Dispatchers.IO) {
            if (keyword.isBlank()) return@withContext emptyList()
            when (platform) {
                WY -> runCatching { app.netease.search(keyword, 100).artists }.getOrDefault(emptyList()).take(limit).map { row ->
                    LxSearchArtist(row.id.toString(), row.name, row.pictureUrl, 0, row.albumCount, platform = WY)
                }
                TX -> runCatching { qqArtists(keyword, limit) }.getOrDefault(emptyList())
                KG -> runCatching { kugouArtists(keyword, limit) }.getOrDefault(emptyList())
                else -> runCatching { kuwoArtists(keyword, limit) }.getOrDefault(emptyList())
            }
        }

    suspend fun searchAlbums(app: OlbyineApplication, platform: String, keyword: String, limit: Int = 24): List<LxSearchAlbum> =
        withContext(Dispatchers.IO) {
            if (keyword.isBlank()) return@withContext emptyList()
            when (platform) {
                WY -> runCatching { app.netease.search(keyword, 10).albums }.getOrDefault(emptyList()).take(limit).map { row ->
                    LxSearchAlbum(row.id.toString(), row.name, row.creator, row.coverUrl, row.trackCount, row.note, platform = WY)
                }
                TX -> runCatching { qqAlbums(keyword, limit) }.getOrDefault(emptyList())
                KG -> runCatching { kugouAlbums(keyword, limit) }.getOrDefault(emptyList())
                else -> runCatching { kuwoAlbums(keyword, limit) }.getOrDefault(emptyList())
            }
        }

    suspend fun searchPlaylists(app: OlbyineApplication, platform: String, keyword: String, limit: Int = 24): List<LxSearchPlaylist> =
        withContext(Dispatchers.IO) {
            if (keyword.isBlank()) return@withContext emptyList()
            when (platform) {
                WY -> runCatching { app.netease.search(keyword, 1000).playlists }.getOrDefault(emptyList()).take(limit).map { row ->
                    LxSearchPlaylist(row.id.toString(), row.name, row.coverUrl, row.trackCount, row.playCount, row.creator, platform = WY)
                }
                TX -> runCatching { qqPlaylists(keyword, limit) }.getOrDefault(emptyList())
                KG -> runCatching { kugouPlaylists(keyword, limit) }.getOrDefault(emptyList())
                else -> app.kuwo.searchPlaylists(keyword, 0, limit).map { row ->
                    LxSearchPlaylist(row.id.toString(), row.name, row.coverUrl, row.songCount, row.playCount, row.creator, row.description, KW)
                }
            }
        }

    /** 打开搜索到的歌手 / 专辑 / 歌单：按平台拉取曲目列表，统一转成洛雪曲目。 */
    suspend fun collectionSongs(
        app: OlbyineApplication,
        platform: String,
        type: String,
        id: String,
        name: String,
        artist: String = "",
    ): List<KuwoSong> = withContext(Dispatchers.IO) {
        when (platform) {
            WY -> runCatching {
                when (type) {
                    TYPE_PLAYLIST -> app.netease.playlistSongs(id.toLongOrNull() ?: error("无效的歌单"))
                    TYPE_ALBUM -> app.netease.albumSongs(id.toLongOrNull() ?: error("无效的专辑"))
                    TYPE_ARTIST -> app.netease.artistTopSongs(id.toLongOrNull() ?: error("无效的歌手"))
                    else -> emptyList()
                }.map { it.toLxSong() }
            }.getOrDefault(emptyList())
            KW -> runCatching {
                when (type) {
                    TYPE_PLAYLIST -> app.kuwo.playlist(id.toLongOrNull() ?: error("无效的歌单")).songs
                    TYPE_ARTIST -> app.kuwo.search(name, 0, 50)
                    TYPE_ALBUM -> app.kuwo.search(listOf(name, artist).filter(String::isNotBlank).joinToString(" "), 0, 50)
                    else -> emptyList()
                }
            }.getOrDefault(emptyList())
            TX, KG -> {
                val keyword = when (type) {
                    TYPE_ARTIST -> name
                    TYPE_ALBUM -> listOf(name, artist).filter(String::isNotBlank).joinToString(" ")
                    TYPE_PLAYLIST -> name
                    else -> name
                }
                searchSongs(app, platform, keyword, 50)
            }
            else -> emptyList()
        }
    }

    // ---------- 酷我 ----------

    private fun kuwoArtists(keyword: String, limit: Int): List<LxSearchArtist> {
        val url = "http://search.kuwo.cn/r.s?client=kt&all=${encode(keyword)}&pn=0&rn=$limit" +
            "&uid=794762570&ver=kwplayer_ar_9.2.2.1&vipver=1&show_copyright_off=1&newver=1&ft=artist" +
            "&cluster=0&strategy=2012&encoding=utf8&rformat=json&vermerge=1&mobi=1&issubtitle=1"
        val rows = JSONObject(get(url, mapOf("Referer" to "http://www.kuwo.cn/"))).optJSONArray("abslist") ?: return emptyList()
        val out = ArrayList<LxSearchArtist>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val id = row.optString("ARTISTID").ifBlank { row.optString("DC_TARGETID") }
            val name = row.optString("ARTIST").ifBlank { row.optString("name") }
            if (id.isBlank() || name.isBlank()) continue
            val picPath = row.optString("PICPATH")
            val cover = picPath.takeIf { it.startsWith("http") }
                ?: picPath.takeIf { it.isNotBlank() }?.let { "https://img1.kuwo.cn/star/starheads/$it" }
            out += LxSearchArtist(
                id = id,
                name = name,
                coverUrl = cover,
                songCount = row.optString("SONGNUM").toIntOrNull() ?: 0,
                albumCount = row.optString("ALBUMNUM").toIntOrNull() ?: 0,
                description = cleanText(row.optString("desc")).take(120),
                platform = KW,
            )
        }
        return out
    }

    private fun kuwoAlbums(keyword: String, limit: Int): List<LxSearchAlbum> {
        val url = "http://search.kuwo.cn/r.s?all=${encode(keyword)}&ft=album&pn=0&rn=$limit&client=kt&encoding=utf8&rformat=json"
        val rows = parseJson(get(url, mapOf("Referer" to "http://www.kuwo.cn/"))).optJSONArray("albumlist") ?: return emptyList()
        val out = ArrayList<LxSearchAlbum>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val id = row.optString("albumid").ifBlank { row.optString("id") }.ifBlank { row.optString("DC_TARGETID") }
            val name = row.optString("name").ifBlank { row.optString("title") }
            if (id.isBlank() || name.isBlank()) continue
            var cover = row.optString("hts_img").ifBlank { row.optString("img") }.ifBlank { row.optString("pic") }
            if (cover.startsWith("http://")) cover = cover.replaceFirst("http://", "https://")
            out += LxSearchAlbum(
                id = id,
                name = cleanText(name),
                artist = cleanText(row.optString("artist").ifBlank { row.optString("fartist") }),
                coverUrl = cover.takeIf { it.startsWith("http") },
                songCount = row.optString("musiccnt").toIntOrNull() ?: row.optString("songnum").toIntOrNull() ?: 0,
                date = row.optString("showtime").ifBlank { row.optString("pub") },
                description = cleanText(row.optString("info")).take(120),
                platform = KW,
            )
        }
        return out
    }

    // ---------- 网易云 ----------

    private fun NeteaseSong.toLxSong(): KuwoSong = KuwoSong(
        id = id,
        title = title.ifBlank { "未知歌曲" },
        artist = artist,
        album = album.ifBlank { "未知专辑" },
        durationMs = durationMs,
        coverUrl = coverUrl,
        albumId = albumId,
        source = WY,
    )

    // ---------- 咪咕（仅用于最佳直链的跨平台查找，不暴露到普通搜索页） ----------

    /** 咪咕搜索接口：返回 contentId + copyrightId，供自定义源 musicInfo 使用；时长接口不返回，按 0 交给匹配时跳过时长。 */
    fun miguSongs(keyword: String, limit: Int): List<KuwoSong> {
        val searchSwitch = JSONObject()
            .put("song", 1).put("album", 0).put("singer", 0)
            .put("tagSong", 0).put("mvSong", 0).put("bestShow", 0)
        val url = "https://c.musicapp.migu.cn/v1.0/content/search_all.do?text=${encode(keyword)}&pageNo=1&pageSize=$limit" +
            "&isCopyright=1&sort=1&searchSwitch=${encode(searchSwitch.toString())}"
        val body = get(url, mapOf(
            "Referer" to "https://servicewechat.com/",
            "channel" to "0140210",
        ))
        val rows = JSONObject(body).optJSONObject("songResultData")?.optJSONArray("result") ?: return emptyList()
        val out = ArrayList<KuwoSong>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val contentId = row.optString("contentId").takeIf { it.isNotBlank() } ?: continue
            val copyrightId = row.optString("copyrightId")
            val singers = row.optJSONArray("singers") ?: JSONArray()
            val artist = (0 until singers.length())
                .mapNotNull { singers.optJSONObject(it)?.optString("name")?.takeIf(String::isNotBlank) }
                .joinToString("、")
            val album = row.optJSONArray("albums")?.optJSONObject(0)?.optString("name").orEmpty()
            val cover = row.optJSONArray("imgItems")?.optJSONObject(0)?.optString("img")?.takeIf { it.startsWith("http") }
            out += KuwoSong(
                id = stableId("mg:$contentId"),
                title = row.optString("name").ifBlank { "未知歌曲" },
                artist = artist,
                album = album.ifBlank { "未知专辑" },
                durationMs = 0L,
                coverUrl = cover,
                source = MG,
                code = "$contentId|$copyrightId",
            )
            if (out.size >= limit) break
        }
        return out
    }

    // ---------- QQ ----------

    private fun qqBody(keyword: String): JSONObject? {
        val payload = JSONObject().put(
            "req_1",
            JSONObject()
                .put("method", "DoSearchForQQMusicDesktop")
                .put("module", "music.search.SearchCgiService")
                .put("param", JSONObject().put("num_per_page", 30).put("page_num", 1).put("query", keyword).put("search_type", 0)),
        )
        val request = Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg")
            .header("User-Agent", UA)
            .header("Referer", "https://y.qq.com/")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                JSONObject(response.body?.string().orEmpty())
                    .optJSONObject("req_1")?.optJSONObject("data")?.optJSONObject("body")
            }
        }.getOrNull()
    }

    private fun qqFallbackSongs(keyword: String, limit: Int): List<KuwoSong> {
        val url = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp?p=1&n=$limit&cr=1&new_json=1&format=json&w=${encode(keyword)}"
        val list = parseJson(get(url, mapOf("Referer" to "https://y.qq.com/")))
            .optJSONObject("data")?.optJSONObject("song")?.optJSONArray("list") ?: return emptyList()
        val out = ArrayList<KuwoSong>()
        for (i in 0 until list.length()) {
            val row = list.optJSONObject(i) ?: continue
            val mid = row.optString("mid").ifBlank { row.optString("songmid") }
            if (mid.isBlank()) continue
            val singers = row.optJSONArray("singer") ?: JSONArray()
            val artist = (0 until singers.length()).mapNotNull { singers.optJSONObject(it)?.optString("name")?.takeIf(String::isNotBlank) }.joinToString("、")
            val album = row.optJSONObject("album")
            out += KuwoSong(
                id = stableId("tx:$mid"),
                title = row.optString("title").ifBlank { row.optString("name").ifBlank { row.optString("songname") } },
                artist = artist,
                album = album?.optString("name").orEmpty().ifBlank { album?.optString("title").orEmpty() },
                durationMs = row.optLong("interval") * 1000L,
                coverUrl = album?.optString("mid")?.takeIf(String::isNotBlank)?.let { "https://y.gtimg.cn/music/photo_new/T002R500x500M000$it.jpg" },
                source = TX,
                code = mid,
            )
        }
        return out
    }

    private fun qqSongs(keyword: String, limit: Int): List<KuwoSong> {
        val body = qqBody(keyword)
        val list = body?.optJSONObject("song")?.optJSONArray("list") ?: return qqFallbackSongs(keyword, limit)
        val out = ArrayList<KuwoSong>()
        for (i in 0 until list.length()) {
            val row = list.optJSONObject(i) ?: continue
            val mid = row.optString("mid").ifBlank { row.optString("songmid") }
            if (mid.isBlank()) continue
            val singers = row.optJSONArray("singer") ?: JSONArray()
            val artist = (0 until singers.length()).mapNotNull { singers.optJSONObject(it)?.optString("name")?.takeIf(String::isNotBlank) }.joinToString("、")
            val album = row.optJSONObject("album")
            val albumMid = album?.optString("mid").orEmpty()
            out += KuwoSong(
                id = stableId("tx:$mid"),
                title = row.optString("title").ifBlank { row.optString("name") },
                artist = artist,
                album = album?.optString("name").orEmpty().ifBlank { album?.optString("title").orEmpty() },
                durationMs = row.optLong("interval") * 1000L,
                coverUrl = albumMid.takeIf(String::isNotBlank)?.let { "https://y.gtimg.cn/music/photo_new/T002R500x500M000$it.jpg" },
                source = TX,
                code = mid,
            )
            if (out.size >= limit) break
        }
        if (out.isEmpty()) return qqFallbackSongs(keyword, limit)
        return out
    }

    private fun qqArtists(keyword: String, limit: Int): List<LxSearchArtist> {
        val list = qqBody(keyword)?.optJSONObject("singer")?.optJSONArray("list") ?: return emptyList()
        val out = ArrayList<LxSearchArtist>()
        for (i in 0 until list.length()) {
            val row = list.optJSONObject(i) ?: continue
            val mid = row.optString("mid")
            val name = row.optString("name").ifBlank { row.optString("title") }
            if (mid.isBlank() || name.isBlank()) continue
            out += LxSearchArtist(
                id = mid,
                name = name,
                coverUrl = row.optString("pic").takeIf { it.startsWith("http") }
                    ?: "https://y.gtimg.cn/music/photo_new/T001R500x500M000$mid.jpg",
                songCount = row.optInt("songNum").takeIf { it > 0 } ?: row.optInt("songnum"),
                albumCount = row.optInt("albumNum").takeIf { it > 0 } ?: row.optInt("albumnum"),
                description = cleanText(row.optString("brief").ifBlank { row.optString("desc") }).take(120),
                platform = TX,
            )
            if (out.size >= limit) break
        }
        return out
    }

    private fun qqAlbums(keyword: String, limit: Int): List<LxSearchAlbum> {
        val list = qqBody(keyword)?.optJSONObject("album")?.optJSONArray("list") ?: return emptyList()
        val out = ArrayList<LxSearchAlbum>()
        for (i in 0 until list.length()) {
            val row = list.optJSONObject(i) ?: continue
            val mid = row.optString("mid")
            val name = row.optString("name").ifBlank { row.optString("title") }
            if (mid.isBlank() || name.isBlank()) continue
            out += LxSearchAlbum(
                id = mid,
                name = name,
                artist = cleanText(row.optString("singername").ifBlank { row.optString("singerName") }),
                coverUrl = row.optString("pic").takeIf { it.startsWith("http") }
                    ?: "https://y.gtimg.cn/music/photo_new/T002R500x500M000$mid.jpg",
                songCount = row.optInt("song_count").takeIf { it > 0 } ?: row.optInt("songcount"),
                date = row.optString("publish_date").ifBlank { row.optString("public_time") },
                description = cleanText(row.optString("desc")).take(120),
                platform = TX,
            )
            if (out.size >= limit) break
        }
        return out
    }

    private fun qqPlaylists(keyword: String, limit: Int): List<LxSearchPlaylist> {
        val list = qqBody(keyword)?.optJSONObject("songlist")?.optJSONArray("list") ?: return emptyList()
        val out = ArrayList<LxSearchPlaylist>()
        for (i in 0 until list.length()) {
            val row = list.optJSONObject(i) ?: continue
            val id = row.optString("dissid").ifBlank { row.optString("diss_tid") }.ifBlank { row.optString("tid") }
            val name = row.optString("dissname").ifBlank { row.optString("title") }
            if (id.isBlank() || name.isBlank()) continue
            out += LxSearchPlaylist(
                id = id,
                name = cleanText(name),
                coverUrl = row.optString("logo").takeIf { it.startsWith("http") },
                songCount = row.optInt("song_count").takeIf { it > 0 } ?: row.optInt("songnum"),
                playCount = row.optLong("listennum").takeIf { it > 0 } ?: row.optLong("visitnum"),
                creator = cleanText(row.optString("nickname").ifBlank { row.optString("nick") }),
                description = cleanText(row.optString("desc")).take(120),
                platform = TX,
            )
            if (out.size >= limit) break
        }
        return out
    }

    // ---------- 酷狗 ----------

    private fun kugouInfo(path: String, keyword: String): JSONArray? {
        val url = "https://mobilecdn.kugou.com/api/v3/search/$path?format=json&page=1&pagesize=24&keyword=${encode(keyword)}"
        val root = parseJson(get(url))
        return root.optJSONObject("data")?.optJSONArray("info")
    }

    private fun kugouSongs(keyword: String, limit: Int): List<KuwoSong> {
        val info = kugouInfo("song", keyword) ?: return emptyList()
        val out = ArrayList<KuwoSong>()
        val seen = HashSet<String>()
        for (i in 0 until info.length()) {
            val row = info.optJSONObject(i) ?: continue
            val rows = ArrayList<JSONObject>().apply {
                add(row)
                row.optJSONArray("group")?.let { group -> for (g in 0 until group.length()) group.optJSONObject(g)?.let(::add) }
            }
            for (item in rows) {
                val hash = item.optString("hash").lowercase()
                if (!hash.matches(Regex("^[a-f0-9]{32}$")) || !seen.add(hash)) continue
                val rawDuration = item.optLong("duration")
                out += KuwoSong(
                    id = stableId("kg:$hash"),
                    title = item.optString("songname").ifBlank { item.optString("filename") },
                    artist = item.optString("singername"),
                    album = item.optString("album_name"),
                    durationMs = if (rawDuration > 10_000L) rawDuration else rawDuration * 1000L,
                    coverUrl = null,
                    albumId = item.optLong("album_id"),
                    source = KG,
                    code = hash,
                )
                if (out.size >= limit) break
            }
            if (out.size >= limit) break
        }
        return out
    }

    private fun kugouArtists(keyword: String, limit: Int): List<LxSearchArtist> {
        val info = kugouInfo("singer", keyword) ?: return emptyList()
        val out = ArrayList<LxSearchArtist>()
        for (i in 0 until info.length()) {
            val row = info.optJSONObject(i) ?: continue
            val id = row.optString("singerid")
            val name = row.optString("singername")
            if (id.isBlank() || name.isBlank()) continue
            out += LxSearchArtist(
                id = id,
                name = name,
                coverUrl = row.optString("imgurl").ifBlank { row.optString("img") }.takeIf { it.startsWith("http") },
                songCount = row.optInt("songcount"),
                albumCount = row.optInt("albumcount"),
                description = cleanText(row.optString("intro")).take(120),
                platform = KG,
            )
            if (out.size >= limit) break
        }
        return out
    }

    private fun kugouAlbums(keyword: String, limit: Int): List<LxSearchAlbum> {
        val info = kugouInfo("album", keyword) ?: return emptyList()
        val out = ArrayList<LxSearchAlbum>()
        for (i in 0 until info.length()) {
            val row = info.optJSONObject(i) ?: continue
            val id = row.optString("albumid")
            val name = row.optString("albumname")
            if (id.isBlank() || name.isBlank()) continue
            out += LxSearchAlbum(
                id = id,
                name = cleanText(name),
                artist = cleanText(row.optString("singername")),
                coverUrl = row.optString("imgurl").ifBlank { row.optString("img") }.takeIf { it.startsWith("http") },
                songCount = row.optInt("songcount").takeIf { it > 0 } ?: row.optInt("song_count"),
                date = row.optString("publish_time").ifBlank { row.optString("pubtime") },
                description = cleanText(row.optString("intro")).take(120),
                platform = KG,
            )
            if (out.size >= limit) break
        }
        return out
    }

    private fun kugouPlaylists(keyword: String, limit: Int): List<LxSearchPlaylist> {
        val info = kugouInfo("special", keyword) ?: return emptyList()
        val out = ArrayList<LxSearchPlaylist>()
        for (i in 0 until info.length()) {
            val row = info.optJSONObject(i) ?: continue
            val id = row.optString("specialid")
            val name = row.optString("specialname")
            if (id.isBlank() || name.isBlank()) continue
            out += LxSearchPlaylist(
                id = id,
                name = cleanText(name),
                coverUrl = row.optString("imgurl").ifBlank { row.optString("img") }.takeIf { it.startsWith("http") },
                songCount = row.optInt("songcount"),
                playCount = row.optLong("playcount"),
                creator = cleanText(row.optString("nickname")),
                description = cleanText(row.optString("intro")).take(120),
                platform = KG,
            )
            if (out.size >= limit) break
        }
        return out
    }
}