package com.olbyine.music.data

import com.olbyine.music.OlbyineApplication
import org.json.JSONObject
import java.security.MessageDigest

/** 一首洛雪曲目（内置酷我或从洛雪歌单导入的网易云）下载所需的信息 */
data class LxDownloadTask(
    val key: Long,
    val mediaId: String,
    /** "kw" 或 "wy" */
    val source: String,
    val songId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val coverUrl: String?,
    val original: LxEntry? = null,
    /** 播放页曲目带过来的专辑艺人 / 年份 / 曲号；内置搜索任务拿不到时保持空值，下载命名会跳过 */
    val albumArtist: String = "",
    val year: Int = 0,
    val trackNumber: Int = 0,
)

data class LxDownloadSource(
    val url: String,
    val level: String,
    val coverUrl: String?,
    val lyrics: StoredLyrics?,
    /** 比对出来的真实体积，0 表示没探到 */
    val sizeBytes: Long = 0L,
    /** 这个直链来自哪个接口 */
    val origin: String = "",
    /** 参与比对的候选直链个数 */
    val candidates: Int = 0,
    /** 真实容器格式（flac/mp3/m4a…），用于决定落盘扩展名 */
    val type: String = "",
    /** 音源明确要求的请求头（内存传递，不写日志） */
    val headers: List<LinkHeader> = emptyList(),
    /** 直链前缀解析出的真实采样率（Hz），解析不到为 0 */
    val sampleRateHz: Int = 0,
)

object LxDownloads {
    /**
     * 下载记录与任务表的键。网易云歌曲 ID 是普通正整数，洛雪曲目用高位标记的合成 ID，
     * 保证同一个 Long 键空间里不会和网易云下载撞车。
     */
    fun keyOf(mediaId: String): Long {
        val bytes = MessageDigest.getInstance("SHA-256").digest(("lx-download:" + mediaId).toByteArray(Charsets.UTF_8))
        var value = 0L
        for (index in 0 until 8) value = (value shl 8) or (bytes[index].toLong() and 0xFFL)
        return (value and 0x3FFFFFFFFFFFFFFFL) or 0x4000000000000000L
    }

    fun taskOf(song: KuwoSong): LxDownloadTask? {
        if (!song.isMatched) return null
        val source = song.source.ifBlank { "kw" }
        // QQ / 酷狗搜索结果暂只支持通过自定义源播放，下载仍走酷我 / 网易云
        if (source == "tx" || source == "kg") return null
        val mediaId = if (source == "wy") "ncm:${song.id}" else "kw:${song.id}"
        return LxDownloadTask(
            key = keyOf(mediaId),
            mediaId = mediaId,
            source = source,
            songId = song.id,
            title = song.title.ifBlank { "未知歌曲" },
            artist = song.artist.ifBlank { "未知艺术家" },
            album = song.album.ifBlank { "未知专辑" },
            durationMs = song.durationMs,
            coverUrl = song.coverUrl,
            original = song.original,
        )
    }

    /** 播放页里的 Track 还原成洛雪下载任务：只认 kw: 曲目与带 lx=1 的网易云曲目 */
    fun taskOfTrack(app: OlbyineApplication, track: Track): LxDownloadTask? {
        val source: String
        val songId: Long
        when {
            track.id.startsWith("kw:") -> {
                source = "kw"
                songId = track.id.removePrefix("kw:").toLongOrNull() ?: return null
            }
            track.id.startsWith("ncm:") && track.uri.contains("lx=1") -> {
                source = "wy"
                songId = track.id.removePrefix("ncm:").toLongOrNull() ?: return null
            }
            else -> return null
        }
        val entry = app.lxPlaylists.all().asSequence().flatMap { it.songs.asSequence() }
            .firstOrNull { it.source == source && it.id == songId }?.original
        val known = if (source == "kw") app.kuwo.song(songId) else null
        val entryDuration = entry?.let { LxPlaylistParser.intervalToMs(it.interval) }?.takeIf { it > 0L }
        return LxDownloadTask(
            key = keyOf(track.id),
            mediaId = track.id,
            source = source,
            songId = songId,
            title = known?.title?.takeIf(String::isNotBlank) ?: entry?.name?.takeIf(String::isNotBlank) ?: track.title,
            artist = known?.artist?.takeIf(String::isNotBlank) ?: entry?.singer?.takeIf(String::isNotBlank) ?: track.artist,
            album = known?.album?.takeIf(String::isNotBlank) ?: entry?.albumName?.takeIf(String::isNotBlank) ?: track.album,
            durationMs = known?.durationMs?.takeIf { it > 0L } ?: entryDuration ?: track.durationMs,
            coverUrl = known?.coverUrl ?: entry?.cover ?: track.artworkUrl,
            original = entry ?: known?.original,
            albumArtist = track.albumArtist.orEmpty(),
            year = track.year.takeIf { it > 0 } ?: 0,
            trackNumber = track.trackNumber.takeIf { it > 0 } ?: 0,
        )
    }

    /** 与播放时传给自定义源的 musicInfo 保持同一套字段 */
    fun musicInfo(task: LxDownloadTask): JSONObject {
        val interval = task.original?.interval?.takeIf(String::isNotBlank) ?: LxUrlResolver.lxInterval(task.durationMs)
        val album = task.album.takeIf { it.isNotBlank() && it != "未知专辑" }.orEmpty()
        return if (task.source == "wy") {
            JSONObject()
                .put("source", "wy")
                .put("songmid", task.songId.toString())
                .put("songId", task.songId.toString())
                .put("id", "wy_${task.songId}")
                .put("name", task.title)
                .put("singer", task.artist)
                .put("albumName", album)
                .put("interval", interval)
                .put("meta", JSONObject().put("songId", task.songId.toString()).put("albumName", album))
        } else {
            JSONObject()
                .put("source", "kw")
                .put("songmid", task.songId.toString())
                .put("songId", task.songId)
                .put("id", task.songId.toString())
                .put("name", task.title)
                .put("singer", task.artist)
                .put("albumName", album)
                .put("interval", interval)
        }
    }

    /** 洛雪档位 → 网易云原生档位（自定义源失败、退回网易云直链时用） */
    fun neteaseLevelOf(quality: String): String = when (KuwoClient.normalizeQuality(quality)) {
        "128k" -> "standard"
        "192k" -> "higher"
        "320k" -> "exhigh"
        "flac" -> "lossless"
        "flac24bit" -> "hires"
        "hires" -> "hires"
        "atmos", "atmos_plus" -> "sky"
        "master" -> "jymaster"
        else -> "exhigh"
    }

    /** 封面与歌词：酷我缺封面时再补一次查询 */
    private suspend fun metadata(app: OlbyineApplication, task: LxDownloadTask): Pair<String?, StoredLyrics?> {
        var cover = task.coverUrl
        if (task.source == "kw" && cover.isNullOrBlank()) {
            cover = runCatching { app.kuwo.coverFor(task.songId, task.title, task.artist) }.getOrNull()
        }
        val lyrics = runCatching {
            if (task.source == "wy") app.netease.lyrics(task.songId) else app.kuwo.lyrics(task.songId)
        }.getOrNull()
        return cover to lyrics
    }

    /**
     * 下载专用的取源：把可用的接口与档位全问一遍，按真实体积取最大的那份，
     * 避免「标母带、实际 320k 转码」。比对全失败时退回单接口解析，保证还能下。
     */
    suspend fun resolveBest(app: OlbyineApplication, task: LxDownloadTask, quality: String): LxDownloadSource {
        val requested = KuwoClient.normalizeQuality(quality)
        val pick = runCatching { LxBestSource.best(app, task, requested) }.getOrNull()
            ?: return resolve(app, task, requested)
        val (cover, lyrics) = metadata(app, task)
        return LxDownloadSource(
            url = pick.candidate.url,
            level = LxBestSource.honestLevel(pick.candidate.level, pick.candidate, task.durationMs),
            coverUrl = cover,
            lyrics = lyrics,
            sizeBytes = pick.candidate.sizeBytes,
            origin = pick.candidate.origin,
            candidates = pick.probed,
            type = pick.candidate.audioType,
            headers = pick.candidate.headers,
            sampleRateHz = pick.candidate.sampleRateHz,
        )
    }

    /**
     * 解析最终下载地址。自定义源优先（按声明档位逐级降级），脚本没声明该源或取不到地址时
     * 回退到内置直链：kw 走酷我 anti 接口（最高 320k），wy 走网易云原生直链。
     */
    suspend fun resolve(app: OlbyineApplication, task: LxDownloadTask, quality: String): LxDownloadSource {
        val requested = KuwoClient.normalizeQuality(quality)
        val scripted = LxUrlResolver.resolveScriptUrl(app, task.source, requested, musicInfo(task))
        val url: String
        val servedLevel: String
        if (scripted != null) {
            url = scripted.url
            servedLevel = scripted.level
        } else if (task.source == "wy") {
            val native = neteaseLevelOf(requested)
            url = app.netease.playUrl(task.songId, native)
            servedLevel = native
        } else {
            url = app.kuwo.playUrlBlocking(task.songId, requested)
            servedLevel = KuwoClient.builtinQuality(requested)
        }
        val (cover, lyrics) = metadata(app, task)
        return LxDownloadSource(url, servedLevel, cover, lyrics)
    }
}