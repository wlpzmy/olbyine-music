package com.olbyine.music.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** 音源明确要求随直链一起发送的请求头（只在内存和用户主动复制时使用，不写日志）。 */
data class LinkHeader(
    val name: String,
    val value: String,
)

/** 一首在线歌曲在某个来源的某个档位上返回的直链，以及探明的真实文件信息。 */
data class BestLinkCandidate @JvmOverloads constructor(
    val url: String,
    /** 经真实文件体积/格式校正后的档位，如 flac / hires / master / 320k */
    val level: String,
    val declaredLevel: String,
    val origin: String,
    val format: String,
    val sizeBytes: Long,
    val sampleRateHz: Int = 0,
    val bitrateKbps: Int = 0,
    val headers: List<LinkHeader> = emptyList(),
    /** 来源平台（kw/wy/tx/kg/mg 的展示名或 key），用于结果页平台分布 */
    val platform: String = "",
    /** 小段 Range 实测速度（字节/秒），0 表示未测到 */
    val speedBytesPerSec: Long = 0L,
    /** 是否确认支持 Range 分段下载；null 表示未确认 */
    val rangeSupported: Boolean? = null,
    /** 建议下载器开的连接数：确认支持 Range 时为 8，否则 1 */
    val connectionsHint: Int = 1,
    /** 加速直链（中继签名链接）；空表示未配置或未生成 */
    val acceleratedUrl: String = "",
    /** 实际产出该直链的已导入音源（LxScript）id；内置平台直链为空 */
    val scriptId: String = "",
    /** 实际下到这首歌的已导入音源简称（用于「音源」文件名模块；空则整段跳过） */
    val sourceShortName: String = "",
)

data class BestLinkSearchResult @JvmOverloads constructor(
    val title: String,
    val artist: String,
    val album: String,
    val best: BestLinkCandidate,
    val otherCandidates: List<BestLinkCandidate>,
    val otherTotal: Int,
    val suggestedFileName: String,
    val generatedAt: Long,
    val checkedSources: Int,
    val totalSources: Int,
    /** 每个已检查平台的覆盖情况（含未找到/超时/失败原因） */
    val platformCoverage: List<PlatformCoverage> = emptyList(),
    /** 实际发起搜索的平台数 */
    val checkedPlatforms: Int = 0,
    /** 最终有可用直链候选的平台数 */
    val matchedPlatforms: Int = 0,
    /** 最佳直链实测速度（字节/秒），0 表示未测 */
    val bestSpeedBytesPerSec: Long = 0L,
    /** 加速直链（默认推荐）；配置了中继时非空 */
    val relayUrl: String = "",
    /** 是否需要请求头（加速中继在服务端带上，不暴露给下载器） */
    val relayHasHeaders: Boolean = false,
    /** 各平台最佳（含短板平台） */
    val platformBests: List<PlatformBest> = emptyList(),
)

/** 一个平台在本次查找里的覆盖状态。status: matched / no_match / timeout / error / unsupported */
/** T25 健康全扫：每个平台的最佳候选（档位/出自音源/大小），至少无损视为健康。 */
data class PlatformBest @JvmOverloads constructor(
    val platform: String,
    val label: String,
    val level: String = "",
    val qualityLabel: String = "",
    val origin: String = "",
    val sizeBytes: Long = 0L,
    val healthy: Boolean = false,
    val note: String = "",
)

data class PlatformCoverage(
    val platform: String,
    val label: String,
    val status: String,
    val detail: String = "",
    val candidateCount: Int = 0,
)

/** 请求缓存/校验上下文用的小类型，避免把界面状态写进纯逻辑。 */
enum class LinkRequestKind { NETEASE, LX, TRACK }

/**
 * 找最佳直链时用的严格同名同版本判定：
 * 歌名（去括号后主标题必须相等）、版本特征集合必须完全一致、主要歌手必须对得上、时长误差不超过 5 秒。
 * 翻唱 / Live / Remix / 伴奏等版本不一致的候选会被拒绝，拿不准宁可不选。
 */
object SongMatch {
    const val MAX_DURATION_DIFF_MS = 5_000L

    private val VERSION_ALIASES: List<Pair<String, List<String>>> = listOf(
        "live" to listOf("live", "现场", "现场版", "演唱会", "concert", "unplugged"),
        "remix" to listOf("remix", "混音", "重混"),
        "dj" to listOf("dj版", "dj"),
        "cover" to listOf("cover", "翻唱", "翻自"),
        "instrumental" to listOf("伴奏", "纯音乐", "instrumental", "inst", "karaoke", "消音", "哼唱"),
        "acoustic" to listOf("acoustic", "不插电"),
        "ringtone" to listOf("铃声", "片段", "试听"),
        "speed" to listOf("加速版", "减速版", "加速", "减速", "慢速", "变速", "nightcore", "8d"),
        "demo" to listOf("demo", "小样"),
        "remaster" to listOf("重制版", "重制"),
    )

    private val BRACKET_GROUPS = Regex("[（(【\\[].*?[)）】\\]]")
    private val FEAT_SUFFIX = Regex("(?i)[\\s\\-–—]*\\b(feat\\.?|ft\\.?|featuring)\\b.*$")
    private val PUNCT = Regex("[\\s\\p{Punct}·・、，,。.!！?？'\"“”‘’《》<>\\-–—_~&＆]")
    private val ARTIST_SPLIT = Regex("[/、,，&＆;；]+|\\s+(?:feat\\.?|ft\\.?|featuring|x|×)\\s+", RegexOption.IGNORE_CASE)
    private val FEAT_JUNK = Regex("(?i)\\b(feat\\.?|ft\\.?|featuring)\\b.*$")

    @JvmStatic
    fun versionTokens(rawTitle: String): Set<String> {
        val lower = rawTitle.lowercase(Locale.ROOT)
        val out = LinkedHashSet<String>()
        for ((canonical, aliases) in VERSION_ALIASES) {
            if (aliases.any { alias -> containsAlias(lower, alias) }) out += canonical
        }
        return out
    }

    private fun containsAlias(lowerTitle: String, alias: String): Boolean {
        if (alias.all { it.code < 128 }) {
            val pattern = Regex("(?<![a-z0-9])" + Regex.escape(alias) + "(?![a-z0-9])")
            return pattern.containsMatchIn(lowerTitle)
        }
        return lowerTitle.contains(alias)
    }

    @JvmStatic
    fun normalizeTitle(raw: String): String {
        var text = raw.lowercase(Locale.ROOT)
        // 括号里的 feat. 信息先保留在主标题外，统一去掉括号内容后再做标点归一
        text = BRACKET_GROUPS.replace(text, "")
        text = FEAT_SUFFIX.replace(text, "")
        return PUNCT.replace(text, "").trim()
    }

    @JvmStatic
    fun artistTokens(raw: String): Set<String> {
        val cleaned = FEAT_JUNK.replace(raw.lowercase(Locale.ROOT), "")
        return cleaned.split(ARTIST_SPLIT)
            .map { it.trim().trim('.', '。', '・', '-') }
            .filter { it.isNotEmpty() && it != "未知艺术家" && it != "unknown artist" }
            .toSet()
    }

    private fun tokensMatch(a: String, b: String): Boolean {
        if (a == b) return true
        if (a.length < 2 || b.length < 2) return false
        return a.contains(b) || b.contains(a)
    }

    @JvmStatic
    fun artistsMatch(original: String, candidate: String): Boolean {
        val o = artistTokens(original)
        val c = artistTokens(candidate)
        if (o.isEmpty() || c.isEmpty()) return false
        // 原曲列出的每位歌手（或组合）都必须在候选里找到对应，避免只对上其中一位的拼盘/翻唱混进来
        return o.all { ot -> c.any { ct -> tokensMatch(ot, ct) } }
    }

    @JvmStatic
    fun isSameSong(
        title: String,
        artist: String,
        durationMs: Long,
        candidateTitle: String,
        candidateArtist: String,
        candidateDurationMs: Long,
    ): Boolean {
        val a = normalizeTitle(title)
        val b = normalizeTitle(candidateTitle)
        if (a.isBlank() || b.isBlank()) return false
        if (a != b) return false
        if (versionTokens(title) != versionTokens(candidateTitle)) return false
        if (!artistsMatch(artist, candidateArtist)) return false
        if (durationMs > 0L && candidateDurationMs > 0L &&
            abs(durationMs - candidateDurationMs) > MAX_DURATION_DIFF_MS
        ) return false
        return true
    }
}

/** 直链文本格式化：文件名、大小、采样率、复制给下载器的 curl 命令等纯逻辑。 */
object BestLinkFormat {
    const val MAX_OTHER_CANDIDATES = 5

    private val QUALITY_RANK = mapOf(
        "master" to 9,
        "atmos_plus" to 8,
        "atmos" to 7,
        "hires" to 6,
        "flac24bit" to 5,
        "flac" to 4,
        "320k" to 3,
        "192k" to 2,
        "128k" to 1,
    )

    @JvmStatic
    fun normalizeLevel(raw: String): String {
        val lower = raw.trim().lowercase(Locale.ROOT)
        return when (lower) {
            "flac24bit", "flac_24bit", "flac24", "flac 24bit" -> "flac24bit"
            "hires", "hi_res", "hi-res", "hi res", "jyeffect", "高清臻音" -> "hires"
            "atmos_plus", "atmosplus", "atmos+" -> "atmos_plus"
            "sky", "沉浸环绕声" -> "atmos"
            "jymaster", "超清母带", "母带" -> "master"
            "全景声" -> "atmos"
            "lossless", "无损", "flac" -> "flac"
            "exhigh", "极高" -> "320k"
            "higher", "较高" -> "192k"
            "standard", "标准" -> "128k"
            else -> lower
        }
    }

    @JvmStatic
    fun levelRank(level: String): Int = QUALITY_RANK[normalizeLevel(level)] ?: 0

    @JvmStatic
    fun qualityLabel(level: String): String = when (normalizeLevel(level)) {
        "master" -> "母带（master）"
        "atmos_plus" -> "全景声+（atmos_plus）"
        "atmos" -> "全景声（atmos）"
        "hires" -> "Hi-Res（hires）"
        "flac24bit" -> "Hi-Res（flac24bit）"
        "flac" -> "无损（FLAC）"
        "320k" -> "320k"
        "192k" -> "192k"
        "128k" -> "128k"
        else -> level.ifBlank { "未知档位" }
    }

    @JvmStatic
    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return ""
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.2f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.1f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    /** 采样率统一用 kHz 表示，沿用 v1.5.1-mod2 的通用格式化规则（DSD 也统一写成 kHz）。 */
    @JvmStatic
    fun formatSampleRate(sampleRateHz: Int): String = DownloadFileNameFormat.formatSampleRateHz(sampleRateHz)

    @JvmStatic
    fun formatBitrate(kbps: Int): String = if (kbps > 0) "$kbps kbps" else ""

    @JvmStatic
    fun formatTime(timestampMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(timestampMs))

    @JvmStatic
    fun extensionFor(format: String, url: String): String {
        val type = format.lowercase(Locale.ROOT)
        return when {
            type.contains("flac") -> "flac"
            type.contains("mp3") -> "mp3"
            type.contains("m4a") || type.contains("mp4") || type.contains("aac") -> "m4a"
            type.contains("wav") -> "wav"
            type.contains("ogg") || type.contains("opus") -> "ogg"
            type.contains("dsf") || type.contains("dsd") -> "dsf"
            else -> {
                val path = url.substringBefore('?').lowercase(Locale.ROOT)
                when {
                    path.endsWith(".flac") -> "flac"
                    path.endsWith(".mp3") -> "mp3"
                    path.endsWith(".m4a") || path.endsWith(".mp4") -> "m4a"
                    path.endsWith(".wav") -> "wav"
                    path.endsWith(".ogg") || path.endsWith(".opus") -> "ogg"
                    path.endsWith(".dsf") -> "dsf"
                    else -> "mp3"
                }
            }
        }
    }

    @JvmStatic
    fun normalizeHeaders(headers: List<LinkHeader>): List<LinkHeader> {
        val out = ArrayList<LinkHeader>()
        val seen = HashSet<String>()
        headers.forEach { header ->
            val name = header.name.trim().replace(Regex("[\\r\\n]"), "")
            val value = header.value.trim().replace(Regex("[\\r\\n]+"), " ")
            if (name.isEmpty() || value.isEmpty()) return@forEach
            if (!name.matches(Regex("^[A-Za-z0-9!#$%&'*+.^_`|~-]+$"))) return@forEach
            if (name.lowercase(Locale.ROOT) == "range") return@forEach
            if (!seen.add(name.lowercase(Locale.ROOT))) return@forEach
            out += LinkHeader(name, value)
        }
        return out
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    /** 「复制给下载器」内容：标准 curl 命令（-L 跟随跳转，重复 -H 'Name: Value' 携带必需请求头）。 */
    @JvmStatic
    fun downloaderCopyText(candidate: BestLinkCandidate): String {
        val headers = normalizeHeaders(candidate.headers)
        if (headers.isEmpty()) return candidate.url
        val parts = ArrayList<String>()
        parts += "curl -L"
        headers.forEach { parts += "-H " + shellQuote("${it.name}: ${it.value}") }
        parts += shellQuote(candidate.url)
        return parts.joinToString(" ")
    }

    @JvmStatic
    fun needsHeaders(candidate: BestLinkCandidate): Boolean = normalizeHeaders(candidate.headers).isNotEmpty()

    @JvmStatic
    fun headerNames(candidate: BestLinkCandidate): String =
        normalizeHeaders(candidate.headers).joinToString("、") { it.name }

    @JvmStatic
    fun suggestedFileName(
        title: String,
        artist: String,
        album: String,
        albumArtist: String,
        year: Int,
        trackNumber: Int,
        candidate: BestLinkCandidate,
        config: DownloadFileNameConfig,
    ): String {
        val normalized = config.normalized()
        val base = DownloadFileNameFormat.buildBaseName(
            DownloadFileNameFormat.Fields(
                title = title,
                artist = artist,
                album = album,
                albumArtist = albumArtist,
                quality = candidate.level,
                source = candidate.origin,
                sourceShortName = candidate.sourceShortName,
                year = year,
                trackNumber = trackNumber,
                sampleRateHz = candidate.sampleRateHz,
            ),
            normalized.modules,
            normalized.separator,
        )
        return base + "." + extensionFor(candidate.format, candidate.url)
    }

    /** 纯音质排序：无损容器优先，其次按真实平均码率、采样率、格式、体积、档位；速度不参与选链。 */
    @JvmStatic
    @JvmOverloads
    fun sortCandidates(candidates: List<BestLinkCandidate>, durationMs: Long = 0L): List<BestLinkCandidate> =
        candidates.sortedWith(Comparator { a, b -> compareQuality(a, b, durationMs) })

    @JvmStatic
    fun sortLx(candidates: List<LxCandidate>, durationMs: Long = 0L): List<LxCandidate> =
        candidates.sortedWith(Comparator { a, b -> compareQualityLx(a, b, durationMs) })

    private fun losslessFormat(format: String): Boolean {
        val f = format.lowercase(Locale.ROOT)
        return f == "flac" || f == "wav" || f == "dsf"
    }

    private fun formatRank(format: String): Int = when (format.lowercase(Locale.ROOT)) {
        "dsf" -> 6
        "wav" -> 5
        "flac" -> 4
        "ogg" -> 3
        "m4a", "mp4" -> 2
        "mp3" -> 1
        else -> 0
    }

    private fun effectiveKbps(sizeBytes: Long, providedKbps: Int, durationMs: Long): Int =
        providedKbps.takeIf { it > 0 } ?: averageBitrateKbps(sizeBytes, durationMs)

    @JvmStatic
    fun compareQuality(a: BestLinkCandidate, b: BestLinkCandidate, durationMs: Long): Int {
        val aLoss = losslessFormat(a.format)
        val bLoss = losslessFormat(b.format)
        if (aLoss != bLoss) return if (aLoss) -1 else 1
        val aKbps = effectiveKbps(a.sizeBytes, a.bitrateKbps, durationMs)
        val bKbps = effectiveKbps(b.sizeBytes, b.bitrateKbps, durationMs)
        if (aKbps != bKbps) return bKbps.compareTo(aKbps)
        if (a.sampleRateHz != b.sampleRateHz) return b.sampleRateHz.compareTo(a.sampleRateHz)
        val aFmt = formatRank(a.format)
        val bFmt = formatRank(b.format)
        if (aFmt != bFmt) return bFmt.compareTo(aFmt)
        if (a.sizeBytes != b.sizeBytes) return b.sizeBytes.compareTo(a.sizeBytes)
        val aRank = levelRank(a.level)
        val bRank = levelRank(b.level)
        if (aRank != bRank) return bRank.compareTo(aRank)
        return a.origin.compareTo(b.origin)
    }

    @JvmStatic
    fun compareQualityLx(a: LxCandidate, b: LxCandidate, durationMs: Long): Int {
        val aLoss = losslessFormat(a.audioType)
        val bLoss = losslessFormat(b.audioType)
        if (aLoss != bLoss) return if (aLoss) -1 else 1
        val aKbps = effectiveKbps(a.sizeBytes, a.bitrateKbps, durationMs)
        val bKbps = effectiveKbps(b.sizeBytes, b.bitrateKbps, durationMs)
        if (aKbps != bKbps) return bKbps.compareTo(aKbps)
        if (a.sampleRateHz != b.sampleRateHz) return b.sampleRateHz.compareTo(a.sampleRateHz)
        val aFmt = formatRank(a.audioType)
        val bFmt = formatRank(b.audioType)
        if (aFmt != bFmt) return bFmt.compareTo(aFmt)
        if (a.sizeBytes != b.sizeBytes) return b.sizeBytes.compareTo(a.sizeBytes)
        val aRank = levelRank(a.level)
        val bRank = levelRank(b.level)
        if (aRank != bRank) return bRank.compareTo(aRank)
        return a.platform.compareTo(b.platform)
    }

    @JvmStatic
    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return ""
        val mb = bytesPerSec / 1024.0 / 1024.0
        return if (mb >= 1.0) String.format(Locale.US, "%.2f MB/s", mb)
        else String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1024.0)
    }

    @JvmStatic
    fun platformLabel(key: String): String = when (key.trim().lowercase(Locale.ROOT)) {
        "kw" -> "酷我"
        "wy" -> "网易云"
        "tx" -> "QQ"
        "kg" -> "酷狗"
        "mg" -> "咪咕"
        "all" -> "全部平台"
        else -> key.ifBlank { "未知平台" }
    }

    @JvmStatic
    fun platformKeyFromLabel(raw: String): String {
        val low = raw.lowercase(Locale.ROOT)
        return when {
            low.contains("咪咕") || low.contains("migu") || low.contains("·mg") -> "mg"
            low.contains("酷狗") || low.contains("kugou") || low.contains("·kg") -> "kg"
            low.contains("qq") || low.contains("·tx") -> "tx"
            low.contains("网易") || low.contains("netease") || low.contains("·wy") -> "wy"
            low.contains("酷我") || low.contains("kuwo") || low.contains("·kw") -> "kw"
            else -> low.trim()
        }
    }

    /** 平台覆盖摘要（核心结果版）：便于纯逻辑测试与日志复核。 */
    @JvmStatic
    fun platformSummary(pick: LxBestPick): String {
        val checked = pick.checkedPlatforms.coerceAtLeast(pick.coverage.count { it.status != "unsupported" })
        if (checked <= 0) return ""
        val withLinks = pick.coverage.filter { it.candidateCount > 0 }
        val matched = withLinks.size.coerceAtLeast(pick.matchedPlatforms)
        return if (matched <= 1) {
            val only = withLinks.firstOrNull()?.label?.let { "（$it）" }.orEmpty()
            "已查 $checked 个平台，仅 $matched 平台有匹配$only"
        } else {
            val detail = withLinks.joinToString("、") { "${it.label} ${it.candidateCount} 条" }
            "已查 $checked 个平台，$matched 个平台有匹配：$detail"
        }
    }

    /** 平台覆盖摘要：只有一个平台有候选时，明确写「已查 X 个平台，仅 Y 平台有匹配」。 */
    @JvmStatic
    fun platformSummary(result: BestLinkSearchResult): String {
        val checked = result.checkedPlatforms.coerceAtLeast(result.platformCoverage.count { it.status != "unsupported" })
        if (checked <= 0) return ""
        val withLinks = result.platformCoverage.filter { it.candidateCount > 0 }
        val matched = withLinks.size.coerceAtLeast(result.matchedPlatforms)
        return if (matched <= 1) {
            val only = withLinks.firstOrNull()?.label?.let { "（$it）" }.orEmpty()
            "已查 $checked 个平台，仅 $matched 平台有匹配$only"
        } else {
            val detail = withLinks.joinToString("、") { "${it.label} ${it.candidateCount} 条" }
            "已查 $checked 个平台，$matched 个平台有匹配：$detail"
        }
    }

    /** 平台覆盖逐行文案：即使没找到也写清状态与原因。 */
    @JvmStatic
    fun coverageText(cov: PlatformCoverage): String {
        val base = when (cov.status) {
            "matched" -> if (cov.candidateCount > 0) "有匹配 · ${cov.candidateCount} 条候选" else "搜到曲目但未取到可用直链"
            "no_match" -> "未找到同一首"
            "timeout" -> "超时已跳过"
            "error" -> "搜索失败"
            "unsupported" -> "无搜索接口"
            else -> cov.status
        }
        return cov.label + " · " + base + if (cov.detail.isNotBlank()) "（${cov.detail}）" else ""
    }

    /** 给外部多线程下载器的 aria2c 命令：同音质原直链，连接数按建议值拉满。 */
    @JvmStatic
    fun aria2Command(candidate: BestLinkCandidate, url: String, connections: Int): String {
        val n = connections.coerceIn(1, 16)
        val sb = StringBuilder("aria2c -x ").append(n).append(" -s ").append(n).append(" -k 1M -c")
        if (candidate.headers.isNotEmpty()) {
            normalizeHeaders(candidate.headers).forEach { header ->
                sb.append(" --header=").append(shellQuote(header.name + ": " + header.value))
            }
        }
        sb.append(' ').append(shellQuote(url))
        return sb.toString()
    }

    @JvmStatic
    fun aria2CommandCandidate(candidate: BestLinkCandidate, url: String, connections: Int): String =
        aria2Command(candidate, url, connections)

    @JvmStatic
    @JvmOverloads
    fun toSearchResult(
        title: String,
        artist: String,
        album: String,
        albumArtist: String,
        year: Int,
        trackNumber: Int,
        durationMs: Long,
        bestCandidate: BestLinkCandidate,
        allCandidates: List<BestLinkCandidate>,
        config: DownloadFileNameConfig,
        generatedAt: Long,
        checkedSources: Int,
        totalSources: Int,
        platformCoverage: List<PlatformCoverage> = emptyList(),
        checkedPlatforms: Int = 0,
        matchedPlatforms: Int = 0,
        relayUrl: String = "",
        relayHasHeaders: Boolean = false,
    ): BestLinkSearchResult {
        val deduped = sortCandidates(
            allCandidates.filter { it.url.isNotBlank() }.distinctBy { it.url + "|" + it.level + "|" + it.sizeBytes },
            durationMs,
        )
        val best = deduped.firstOrNull { it.url == bestCandidate.url && it.sizeBytes == bestCandidate.sizeBytes }
            ?: bestCandidate
        val others = deduped.filterNot { it.url == best.url }.take(MAX_OTHER_CANDIDATES)
        val suggested = suggestedFileName(
            title = title,
            artist = artist,
            album = album,
            albumArtist = albumArtist,
            year = year,
            trackNumber = trackNumber,
            candidate = best,
            config = config,
        )
        // 最快只作信息展示：若最快不是最佳，在 otherCandidates 中保证能看到它（不改变最佳选择）
        val fastest = deduped.filter { it.speedBytesPerSec > 0L }.maxByOrNull { it.speedBytesPerSec }
        val othersWithFastest = others.toMutableList()
        if (fastest != null && fastest.url != best.url && othersWithFastest.none { it.url == fastest.url }) {
            if (othersWithFastest.size >= MAX_OTHER_CANDIDATES) othersWithFastest[othersWithFastest.lastIndex] = fastest
            else othersWithFastest.add(fastest)
        }
        val bests = platformCoverage.map { cov ->
            val pool = deduped.filter { it.platform == cov.platform || it.platform == cov.label || (it.platform.isBlank() && cov.platform == best.platform) }
            val top = pool.firstOrNull()
            val healthy = top != null && levelRank(top.level) >= levelRank("flac") && !isFakeLossless(top.declaredLevel, top.format, top.sizeBytes, durationMs)
            PlatformBest(
                platform = cov.platform,
                label = cov.label,
                level = top?.level.orEmpty(),
                qualityLabel = top?.let { KuwoClient.qualityShortLabel(it.level) }.orEmpty(),
                origin = top?.origin.orEmpty(),
                sizeBytes = top?.sizeBytes ?: 0L,
                healthy = healthy,
                note = when {
                    top != null -> if (healthy) "健康" else "短板（未到无损）"
                    cov.status == "unsupported" -> "无搜索接口"
                    else -> "短板（未取到直链）"
                },
            )
        }
        return BestLinkSearchResult(
            title = title,
            artist = artist,
            album = album,
            best = best,
            otherCandidates = othersWithFastest,
            otherTotal = (deduped.size - 1).coerceAtLeast(0),
            platformBests = bests,
            suggestedFileName = suggested,
            generatedAt = generatedAt,
            checkedSources = checkedSources,
            totalSources = totalSources,
            platformCoverage = platformCoverage,
            checkedPlatforms = checkedPlatforms,
            matchedPlatforms = matchedPlatforms,
            bestSpeedBytesPerSec = best.speedBytesPerSec,
            relayUrl = relayUrl,
            relayHasHeaders = relayHasHeaders,
        )
    }

    @JvmStatic
    fun averageBitrateKbps(sizeBytes: Long, durationMs: Long): Int {
        if (sizeBytes <= 0L || durationMs <= 0L) return 0
        return ((sizeBytes * 8.0 / durationMs)).roundToInt().coerceAtLeast(0)
    }

    /** 假无损判断：宣称无损 / Hi-Res / 母带，但平均码率明显不达标，或容器根本不是无损音质。 */
    @JvmStatic
    fun isFakeLossless(declaredLevel: String, format: String, sizeBytes: Long, durationMs: Long): Boolean {
        val level = normalizeLevel(declaredLevel)
        val claimsLossless = level in setOf("flac", "flac24bit", "hires", "master", "atmos", "atmos_plus")
        if (!claimsLossless || durationMs <= 0L || sizeBytes <= 0L) return false
        val kbps = sizeBytes * 8.0 / durationMs
        val type = format.lowercase(Locale.ROOT)
        val losslessContainer = type == "flac" || type == "wav" || type == "dsf"
        if (!losslessContainer) return kbps < 500.0
        val floor = if (level in setOf("master", "hires", "flac24bit")) 700.0 else 400.0
        return kbps < floor
    }
}

/** 从直链前缀字节解析真实采样率（只读文件头，绝不按档位猜；解析不到返回 0）。 */
object AudioHeaderParse {
    private val MPEG1_RATES = intArrayOf(44100, 48000, 32000)
    private val MPEG2_RATES = intArrayOf(22050, 24000, 16000)
    private val MPEG25_RATES = intArrayOf(11025, 12000, 8000)
    private val ADTS_RATES = intArrayOf(
        96000, 88200, 64000, 48000, 44100, 32000, 24000,
        22050, 16000, 12000, 11025, 8000, 7350,
    )

    @JvmStatic
    fun parse(bytes: ByteArray, formatHint: String = ""): Int {
        if (bytes.size < 8) return 0
        return when {
            ascii(bytes, 0, 4) == "fLaC" -> flac(bytes)
            ascii(bytes, 0, 4) == "RIFF" && ascii(bytes, 8, 4) == "WAVE" -> wav(bytes)
            ascii(bytes, 0, 4) == "OggS" -> ogg(bytes)
            ascii(bytes, 0, 4) == "DSD " -> dsf(bytes)
            bytes.size >= 8 && ascii(bytes, 4, 4) == "ftyp" -> m4a(bytes)
            ascii(bytes, 0, 3) == "ID3" || (bytes[0].toInt() and 0xFF) == 0xFF -> mp3(bytes)
            formatHint.lowercase(Locale.ROOT) == "aac" -> adts(bytes)
            else -> mp3(bytes).takeIf { it > 0 } ?: adts(bytes)
        }
    }

    private fun ascii(bytes: ByteArray, offset: Int, length: Int): String {
        if (offset < 0 || offset + length > bytes.size) return ""
        return String(bytes, offset, length, Charsets.ISO_8859_1)
    }

    private fun u32le(bytes: ByteArray, offset: Int): Long {
        if (offset < 0 || offset + 4 > bytes.size) return 0L
        return (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)
    }

    private fun flac(bytes: ByteArray): Int {
        if (bytes.size < 42) return 0
        val blockType = bytes[4].toInt() and 0x7F
        if (blockType != 0) return 0
        val blockLen = ((bytes[5].toInt() and 0xFF) shl 16) or
            ((bytes[6].toInt() and 0xFF) shl 8) or (bytes[7].toInt() and 0xFF)
        if (blockLen < 34) return 0
        return ((bytes[18].toInt() and 0xFF) shl 12) or
            ((bytes[19].toInt() and 0xFF) shl 4) or
            ((bytes[20].toInt() and 0xF0) ushr 4)
    }

    private fun wav(bytes: ByteArray): Int {
        var pos = 12
        var guard = 0
        while (pos + 8 <= bytes.size && guard++ < 64) {
            val id = ascii(bytes, pos, 4)
            val size = u32le(bytes, pos + 4)
            val body = pos + 8
            if (id == "fmt " && size >= 16 && body + 8 <= bytes.size) {
                val rate = u32le(bytes, body + 4)
                if (rate in 1L..Int.MAX_VALUE.toLong()) return rate.toInt()
            }
            if (size <= 0L) break
            val next = body + size + (size and 1L)
            if (next <= pos || next > Int.MAX_VALUE) break
            pos = next.toInt()
        }
        return 0
    }

    private fun dsf(bytes: ByteArray): Int {
        if (bytes.size < 60) return 0
        val rate = u32le(bytes, 56)
        return if (rate in 1L..Int.MAX_VALUE.toLong()) rate.toInt() else 0
    }

    private fun ogg(bytes: ByteArray): Int {
        val marker = byteArrayOf(1, 'v'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(), 'b'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte())
        val vorbis = indexOf(bytes, marker)
        if (vorbis >= 0 && vorbis + 16 <= bytes.size) {
            val rate = u32le(bytes, vorbis + 12)
            if (rate in 1L..Int.MAX_VALUE.toLong()) return rate.toInt()
        }
        val opus = "OpusHead".toByteArray(Charsets.ISO_8859_1)
        if (indexOf(bytes, opus) >= 0) return 48000 // Opus 固定输出 48kHz
        return 0
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || haystack.size < needle.size) return -1
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    /** MP3/ADTS 采样率：跳过 ID3v2 后在开头 4KB 里找合法帧头。 */
    private fun mp3(bytes: ByteArray): Int {
        var pos = 0
        if (ascii(bytes, 0, 3) == "ID3" && bytes.size >= 10) {
            val size = ((bytes[6].toInt() and 0x7F) shl 21) or
                ((bytes[7].toInt() and 0x7F) shl 14) or
                ((bytes[8].toInt() and 0x7F) shl 7) or (bytes[9].toInt() and 0x7F)
            pos = 10 + size + if ((bytes[5].toInt() and 0x10) != 0) 10 else 0
        }
        val end = minOf(bytes.size - 4, pos + 4096)
        var i = pos.coerceAtLeast(0)
        while (i <= end) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = bytes[i + 1].toInt() and 0xFF
            if (b0 == 0xFF && (b1 and 0xE0) == 0xE0) {
                val version = (b1 ushr 3) and 0x03
                val layer = (b1 ushr 1) and 0x03
                val b2 = bytes[i + 2].toInt() and 0xFF
                val bitrateIndex = (b2 ushr 4) and 0x0F
                val rateIndex = (b2 ushr 2) and 0x03
                if (version != 1 && layer != 0 && bitrateIndex != 0x0F && rateIndex != 0x03) {
                    val table = when (version) {
                        3 -> MPEG1_RATES
                        2 -> MPEG2_RATES
                        else -> MPEG25_RATES
                    }
                    return table[rateIndex]
                }
            }
            i++
        }
        return 0
    }

    private fun adts(bytes: ByteArray): Int {
        val limit = minOf(bytes.size - 4, 4096)
        var i = 0
        while (i <= limit) {
            if ((bytes[i].toInt() and 0xFF) == 0xFF && (bytes[i + 1].toInt() and 0xF0) == 0xF0) {
                val idx = ((bytes[i + 2].toInt() and 0xFC) ushr 2) and 0x0F
                if (idx < ADTS_RATES.size) return ADTS_RATES[idx]
            }
            i++
        }
        return 0
    }

    /** M4A/MP4 若开头就是 moov，可从 AudioSpecificConfig(0x05) 读取 samplingFrequencyIndex。 */
    private fun m4a(bytes: ByteArray): Int {
        // 只做无风险的常见路径：moov 在文件开头时 moov->trak->mdia->minf->stbl->stsd 里的 mp4a/esds
        // 到 esds 的 DecoderSpecificInfo(0x05) 的 ASC 前 2 字节，取 4bit frequencyIndex。
        var i = 4
        val limit = minOf(bytes.size - 32, 4096)
        while (i < limit) {
            if (ascii(bytes, i, 4) == "esds") {
                var p = i + 4
                val end = minOf(bytes.size, p + 256)
                while (p < end - 8) {
                    if ((bytes[p].toInt() and 0xFF) == 0x05) {
                        val size = bytes[p + 1].toInt() and 0xFF
                        if (size in 2..8 && p + 2 + size <= bytes.size) {
                            val b0 = bytes[p + 2].toInt() and 0xFF
                            val index = (b0 ushr 1) and 0x0F
                            if (index < ADTS_RATES.size) return ADTS_RATES[index]
                            if (index == 0x0F && p + 6 <= bytes.size) {
                                val explicit = ((b0 and 0x01) shl 24) or
                                    ((bytes[p + 3].toInt() and 0xFF) shl 16) or
                                    ((bytes[p + 4].toInt() and 0xFF) shl 8) or
                                    (bytes[p + 5].toInt() and 0xFF)
                                if (explicit > 0) return explicit
                            }
                        }
                    }
                    p++
                }
            }
            i++
        }
        return 0
    }
}
/** 下载方式设置与选项（纯 Kotlin，方便持久化与回归测试）。 */
object DownloadMethod {
    const val PERFECT = "perfect"
    const val ASK = "ask"
    const val IN_APP = "inapp"
    const val COPY_LINK = "copy"
    const val EXTERNAL = "external"

    @JvmField
    val OPTIONS: List<Pair<String, String>> = listOf(
        PERFECT to "一键完美下载（默认：加速直链+多线程+自动标签）",
        ASK to "每次询问（结果页手动选）",
        IN_APP to "软件内下载",
        COPY_LINK to "复制直链",
        EXTERNAL to "唤醒外部下载器",
    )

    @JvmStatic
    fun normalize(value: String?): String = value?.takeIf { it in OPTIONS.map { option -> option.first } } ?: PERFECT

    @JvmStatic
    fun label(value: String?): String = OPTIONS.firstOrNull { it.first == normalize(value) }?.second ?: OPTIONS.first().second
}
