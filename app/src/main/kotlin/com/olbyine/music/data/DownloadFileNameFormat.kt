package com.olbyine.music.data

/** 下载时使用的文件名格式设置（模块顺序 + 模块间分隔符），扩展名由实际下载格式自动附加。 */
data class DownloadFileNameConfig(
    val modules: List<String> = DownloadFileNameFormat.DEFAULT_MODULES,
    val separator: String = DownloadFileNameFormat.DEFAULT_SEPARATOR,
) {
    fun normalized(): DownloadFileNameConfig = DownloadFileNameConfig(
        modules = DownloadFileNameFormat.normalizeModules(modules),
        separator = DownloadFileNameFormat.normalizeSeparator(separator),
    )

    companion object {
        val DEFAULT = DownloadFileNameConfig()
    }
}

/**
 * 下载文件名模板的纯 Kotlin 逻辑：不依赖 Android，方便在 JVM 上直接回归测试。
 *
 * 规则：
 * - 默认「歌曲名-歌手」；模块为空或占位值（未知专辑/未知艺术家等）时跳过，不在首尾或中间留下多余分隔符；
 * - 多歌手统一把 / 和重复顿号整理成顿号「、」，写入音频的歌手标签也使用同一规则；
 * - 非法字符 / \ : * ? " < > | 和控制字符替换为 _；
 * - 按 UTF-8 字节安全截断主文件名（最多 [MAX_BASE_BYTES] 字节，给 " (999)" 冲突后缀和扩展名留余量），不丢扩展名；
 * - 同名冲突依次追加 " (1)"、" (2)"…，不覆盖旧文件。
 */
object DownloadFileNameFormat {
    data class Module(
        val id: String,
        val label: String,
        val description: String,
    )

    data class Fields @JvmOverloads constructor(
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val albumArtist: String = "",
        /** 原始音质档位，如 lossless / flac24bit / master / 320k，显示前会转成可读名称 */
        val quality: String = "",
        /** 实际取源平台或自定义源名称 */
        val source: String = "",
        /** 实际下到这首歌的已导入音源简称（音源管理里可自定义；拿不到为空，整段跳过） */
        val sourceShortName: String = "",
        val year: Int = 0,
        val trackNumber: Int = 0,
        /** 下载文件解析出的真实采样率（Hz）；0 表示拿不到，采样率模块会跳过 */
        val sampleRateHz: Int = 0,
    )

    const val DEFAULT_SEPARATOR = "-"
    const val MAX_BASE_BYTES = 180

    @JvmField
    val DEFAULT_MODULES: List<String> = listOf("title", "artist")

    @JvmField
    val SEPARATORS: List<Pair<String, String>> = listOf(
        "-" to "短横线 -",
        "_" to "下划线 _",
        " " to "空格",
        "." to "点 .",
        "·" to "间隔点 ·",
    )

    @JvmField
    val MODULES: List<Module> = listOf(
        Module("title", "歌曲名", "歌曲标题，例如「最美的太阳 (Live)」"),
        Module("artist", "歌手", "多位歌手统一用顿号「、」连接，与写入的歌手标签一致"),
        Module("album", "专辑", "歌曲所属专辑名，未知专辑自动跳过"),
        Module("albumArtist", "专辑艺人", "专辑艺人，来源未提供时自动跳过"),
        Module("quality", "音质档位", "按实际下载档位显示：无损、Hi-Res、母带等"),
        Module("sampleRate", "采样率", "按下载文件解析出的真实采样率显示，如 44.1kHz / 48kHz / 96kHz；拿不到自动跳过"),
        Module("sourceShortName", "音源", "实际下到这首歌的已导入音源简称（音源管理可自定义；不是平台名，拿不到自动跳过）"),
        Module("source", "来源平台", "实际取源的平台或自定义源名称"),
        Module("year", "年份", "仅当曲目或下载源提供年份时显示，拿不到自动跳过"),
        Module("trackNumber", "曲号", "仅当曲目或下载源提供曲号时显示，拿不到自动跳过"),
    )

    /** 编辑页实时预览用的示例字段；年份/曲号只是演示模块效果，真实下载拿不到时不会写入。 */
    @JvmField
    val SAMPLE_FIELDS: Fields = Fields(
        title = "最美的太阳 (Live)",
        artist = "李佳薇 / 黄霄云",
        album = "示例专辑",
        albumArtist = "李佳薇",
        quality = "master",
        sampleRateHz = 96000,
        source = "网易云音乐",
        sourceShortName = "示例源",
        year = 2024,
        trackNumber = 7,
    )

    private val VALID_IDS: Set<String> = MODULES.mapTo(HashSet()) { it.id }
    private val SEPARATOR_VALUES: Set<String> = SEPARATORS.mapTo(HashSet()) { it.first }
    private val ILLEGAL: Set<Char> = setOf('\\', '/', ':', '*', '?', '"', '<', '>', '|')
    private val UNKNOWN_ALBUM = setOf("未知专辑", "未知")
    private val UNKNOWN_ARTIST = setOf("未知艺术家", "未知艺人", "未知歌手", "未知")

    @JvmStatic
    fun moduleOf(id: String): Module = MODULES.firstOrNull { it.id == id } ?: MODULES.first()

    /** 过滤未知模块并去重；全空时回退默认「歌曲名-歌手」。 */
    @JvmStatic
    fun normalizeModules(raw: List<String>?): List<String> {
        val cleaned = raw.orEmpty().map { it.trim() }.filter { it in VALID_IDS }.distinct()
        return cleaned.ifEmpty { DEFAULT_MODULES }
    }

    @JvmStatic
    fun encodeModules(raw: List<String>?): String = normalizeModules(raw).joinToString(",")

    @JvmStatic
    fun decodeModules(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return DEFAULT_MODULES
        return normalizeModules(raw.split(','))
    }

    @JvmStatic
    fun normalizeSeparator(raw: String?): String =
        if (raw != null && raw in SEPARATOR_VALUES) raw else DEFAULT_SEPARATOR

    @JvmStatic
    fun moveModule(raw: List<String>?, index: Int, delta: Int): List<String> {
        val list = normalizeModules(raw).toMutableList()
        val target = index + delta
        if (index !in list.indices || target !in list.indices) return list
        val item = list.removeAt(index)
        list.add(target, item)
        return list
    }

    @JvmStatic
    fun addModule(raw: List<String>?, id: String): List<String> {
        if (id !in VALID_IDS) return normalizeModules(raw)
        return normalizeModules(normalizeModules(raw) + id)
    }

    /** 至少保留一个模块；只剩一个时移除操作无效。 */
    @JvmStatic
    fun removeModule(raw: List<String>?, id: String): List<String> {
        val list = normalizeModules(raw)
        if (list.size <= 1) return list
        val next = list.filter { it != id }
        return next.ifEmpty { list }
    }

    @JvmStatic
    fun normalizeArtist(raw: String?): String {
        val parts = raw.orEmpty()
            .replace('/', '、')
            .split('、')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return parts.joinToString("、")
    }

    @JvmStatic
    fun qualityLabel(level: String?): String {
        val text = level.orEmpty().trim()
        return when (text.lowercase()) {
            "standard" -> "标准"
            "higher" -> "较高"
            "exhigh" -> "极高"
            "128k" -> "128k"
            "192k" -> "192k"
            "320k" -> "320k"
            "lossless", "flac" -> "无损"
            "hires", "flac24bit", "hi-res" -> "Hi-Res"
            "jyeffect" -> "臻音"
            "sky" -> "沉浸声"
            "atmos" -> "全景声"
            "atmos_plus" -> "全景声+"
            "jymaster", "master" -> "母带"
            "dolby" -> "杜比全景声"
            else -> text
        }
    }

    /**
     * 采样率统一显示为 kHz：
     * - 整数 kHz 不带小数（48000 → 48kHz、192000 → 192kHz、384000 → 384kHz、768000 → 768kHz）；
     * - 非整数 kHz 保留一位小数（44100 → 44.1kHz、88200 → 88.2kHz、352800 → 352.8kHz）；
     * - DSD 的 MHz 级采样率也统一折算为 kHz（2822400 → 2822.4kHz），不设 192kHz 上限；
     * - 未知 / 非正数返回空字符串，调用方整段跳过。
     */
    @JvmStatic
    fun formatSampleRateHz(hz: Int): String {
        if (hz <= 0) return ""
        if (hz % 1000 == 0) return "${hz / 1000}kHz"
        // 以 0.1kHz 为单位四舍五入，避免浮点格式化误差；整数 kHz 只在 hz 能被 1000 整除时出现。
        val tenths = (hz.toLong() + 50L) / 100L
        return "${tenths / 10}.${tenths % 10}kHz"
    }

    private fun cleanText(raw: String?, ignored: Set<String> = emptySet()): String {
        val text = raw.orEmpty().trim()
        return if (text.isEmpty() || text in ignored) "" else text
    }

    private fun moduleValue(id: String, fields: Fields): String = when (id) {
        "title" -> cleanText(fields.title)
        "artist" -> normalizeArtist(fields.artist)
        "album" -> cleanText(fields.album, UNKNOWN_ALBUM)
        "albumArtist" -> cleanText(fields.albumArtist, UNKNOWN_ARTIST)
        "quality" -> qualityLabel(fields.quality)
        "sampleRate" -> formatSampleRateHz(fields.sampleRateHz)
        "source" -> cleanText(fields.source)
        "sourceShortName" -> cleanText(fields.sourceShortName)
        "year" -> if (fields.year > 0) fields.year.toString() else ""
        "trackNumber" -> if (fields.trackNumber > 0) fields.trackNumber.toString() else ""
        else -> ""
    }

    /** 清理单个字段值：非法字符与控制字符替换为 _，去掉首尾空白和点（避免隐藏文件或 Windows 末尾点问题）。 */
    @JvmStatic
    fun sanitizePart(raw: String?): String {
        val text = raw.orEmpty()
        if (text.isEmpty()) return ""
        val out = StringBuilder(text.length)
        text.forEach { ch ->
            out.append(if (ch in ILLEGAL || ch.code < 0x20 || ch.code == 0x7f) '_' else ch)
        }
        return out.toString().trim().trim('.', ' ').trimStart('.')
    }

    /** 按 UTF-8 字节截断，不拆开代理对，也不会留下半个汉字。 */
    @JvmStatic
    fun truncateUtf8(text: String, maxBytes: Int): String {
        if (maxBytes <= 0 || text.isEmpty()) return ""
        val out = StringBuilder()
        var used = 0
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val chunk = String(Character.toChars(codePoint))
            val bytes = chunk.toByteArray(Charsets.UTF_8).size
            if (used + bytes > maxBytes) break
            out.append(chunk)
            used += bytes
            index += Character.charCount(codePoint)
        }
        return out.toString()
    }

    @JvmStatic
    fun buildBaseName(
        fields: Fields,
        modules: List<String>?,
        separator: String?,
        maxBaseBytes: Int = MAX_BASE_BYTES,
    ): String {
        val cleanModules = normalizeModules(modules)
        val sep = normalizeSeparator(separator)
        val parts = ArrayList<String>()
        cleanModules.forEach { id ->
            val value = sanitizePart(moduleValue(id, fields))
            if (value.isNotEmpty()) parts += value
        }
        var base = sanitizePart(parts.joinToString(sep))
        if (base.isEmpty()) base = "未知歌曲"
        if (maxBaseBytes > 0) base = truncateUtf8(base, maxBaseBytes)
        // 截断后可能刚好落在分隔符/点上，去掉尾部残留，避免出现「xxx-.flac」或「xxx..flac」
        var guard = 0
        while (base.isNotEmpty() && guard++ < 8) {
            val before = base
            if (sep.isNotEmpty() && base.endsWith(sep)) base = base.removeSuffix(sep)
            base = base.trimEnd('.', ' ')
            if (base == before) break
        }
        if (base.isEmpty()) base = "未知歌曲"
        return base
    }

    @JvmStatic
    fun buildBase(
        title: String?,
        artist: String?,
        album: String?,
        albumArtist: String?,
        quality: String?,
        source: String?,
        year: Int,
        trackNumber: Int,
        modules: List<String>?,
        separator: String?,
        maxBaseBytes: Int = MAX_BASE_BYTES,
    ): String = buildBaseName(
        Fields(
            title = title.orEmpty(),
            artist = artist.orEmpty(),
            album = album.orEmpty(),
            albumArtist = albumArtist.orEmpty(),
            quality = quality.orEmpty(),
            source = source.orEmpty(),
            year = year,
            trackNumber = trackNumber,
        ),
        modules,
        separator,
        maxBaseBytes,
    )

    @JvmStatic
    fun cleanExtension(raw: String?): String =
        raw.orEmpty().trim().trimStart('.').lowercase().ifBlank { "bin" }

    @JvmStatic
    fun buildFileName(
        fields: Fields,
        modules: List<String>?,
        separator: String?,
        extension: String?,
        maxBaseBytes: Int = MAX_BASE_BYTES,
    ): String = buildBaseName(fields, modules, separator, maxBaseBytes) + "." + cleanExtension(extension)

    @JvmStatic
    fun buildName(
        title: String?,
        artist: String?,
        album: String?,
        albumArtist: String?,
        quality: String?,
        source: String?,
        year: Int,
        trackNumber: Int,
        extension: String?,
        modules: List<String>?,
        separator: String?,
        maxBaseBytes: Int = MAX_BASE_BYTES,
    ): String = buildBase(
        title = title,
        artist = artist,
        album = album,
        albumArtist = albumArtist,
        quality = quality,
        source = source,
        year = year,
        trackNumber = trackNumber,
        modules = modules,
        separator = separator,
        maxBaseBytes = maxBaseBytes,
    ) + "." + cleanExtension(extension)

    /**
     * 冲突命名：先试 base.ext，再按 (1)、(2)… 递增；大小写不敏感比较，避免某些存储上撞名。
     * 调用方必须把目录里已存在的文件名全部传进来，且写入端不得再按同名删除旧文件。
     */
    @JvmStatic
    fun uniqueFileName(base: String, extension: String?, existing: Collection<String>?): String {
        val stem = base.ifBlank { "未知歌曲" }
        val ext = cleanExtension(extension)
        val names = existing.orEmpty().mapTo(HashSet()) { it.lowercase() }
        val first = "$stem.$ext"
        if (first.lowercase() !in names) return first
        var index = 1
        while (index <= 9999) {
            val candidate = "$stem ($index).$ext"
            if (candidate.lowercase() !in names) return candidate
            index++
        }
        return "$stem (9999).$ext"
    }

    @JvmStatic
    fun uniqueName(base: String, extension: String?, existing: Collection<String>?): String =
        uniqueFileName(base, extension, existing)

    /** 当前格式的可读摘要，用于设置入口副标题等文案。 */
    @JvmStatic
    fun summary(modules: List<String>?, separator: String?): String {
        val sep = normalizeSeparator(separator)
        val labelSep = if (sep == " ") " 空格 " else sep
        return normalizeModules(modules).joinToString(labelSep) { moduleOf(it).label }
    }
}