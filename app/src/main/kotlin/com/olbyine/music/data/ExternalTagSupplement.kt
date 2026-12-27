package com.olbyine.music.data

import android.content.Context
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * 外部下载器下载完成后的补写标签任务。
 *
 * 原始直链只是源站文件地址，链接本身无法改变文件内容；Worker 中继做“改文件头 + 多连接 Range 偏移重映射”
 * 风险高（改长度后每个分段偏移、Content-Length、尾部音频都要重算，任一环节出错就会得到坏文件），
 * 因此本版本采用下载后补写：外部下载器落盘后，按建议文件名 + 文件大小匹配，复用手机端已有
 * 的 AudioFileTagWriter 直接改元数据，音频字节不动（写入前后 SHA-256 比对音频数据）。
 *
 * 限制：MP3/FLAC/M4A/WAV 可写；OGG/Opus、AIFF 等暂不支持，明确提示且不改原文件。
 */
data class ExternalTagTask(
    val id: String = UUID.randomUUID().toString(),
    val fileName: String,
    val sizeBytes: Long,
    val createdAt: Long,
    val title: String,
    val artist: String,
    val album: String = "",
    val albumArtist: String = "",
    val year: Int = 0,
    val trackNumber: Int = 0,
    val coverUrl: String = "",
    val source: String = "",
    val songId: Long = 0L,
    val originPlatform: String = "",
    val level: String = "",
    val accelerated: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("fileName", fileName).put("sizeBytes", sizeBytes).put("createdAt", createdAt)
        .put("title", title).put("artist", artist).put("album", album).put("albumArtist", albumArtist)
        .put("year", year).put("trackNumber", trackNumber).put("coverUrl", coverUrl)
        .put("source", source).put("songId", songId).put("originPlatform", originPlatform)
        .put("level", level).put("accelerated", accelerated)

    companion object {
        fun fromJson(o: JSONObject): ExternalTagTask? = runCatching {
            ExternalTagTask(
                id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                fileName = o.optString("fileName"),
                sizeBytes = o.optLong("sizeBytes"),
                createdAt = o.optLong("createdAt"),
                title = o.optString("title"),
                artist = o.optString("artist"),
                album = o.optString("album"),
                albumArtist = o.optString("albumArtist"),
                year = o.optInt("year"),
                trackNumber = o.optInt("trackNumber"),
                coverUrl = o.optString("coverUrl"),
                source = o.optString("source"),
                songId = o.optLong("songId"),
                originPlatform = o.optString("originPlatform"),
                level = o.optString("level"),
                accelerated = o.optBoolean("accelerated"),
            ).takeIf { it.fileName.isNotBlank() && it.sizeBytes > 0L }
        }.getOrNull()
    }
}

object ExternalTagStore {
    private const val PREFS = "external_tag_pending_v1"
    private const val KEY = "tasks"
    @Volatile private var cache: List<ExternalTagTask>? = null

    @Synchronized
    fun all(context: Context): List<ExternalTagTask> {
        cache?.let { return it }
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty()
        val list = runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(ExternalTagTask::fromJson) }
        }.getOrDefault(emptyList())
        cache = list
        return list
    }

    @Synchronized
    fun save(context: Context, tasks: List<ExternalTagTask>) {
        cache = tasks
        val arr = JSONArray()
        tasks.forEach { arr.put(it.toJson()) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }

    @Synchronized
    fun add(context: Context, task: ExternalTagTask) {
        // 同一文件名 + 同一大小只保留最新一条，避免重复点下载制造重复任务
        val kept = all(context).filterNot { it.fileName == task.fileName && it.sizeBytes == task.sizeBytes }
        save(context, (kept + task).takeLast(8))
    }

    @Synchronized
    fun remove(context: Context, id: String) {
        save(context, all(context).filterNot { it.id == id })
    }
}

object ExternalTagScanner {
    private val AUDIO_EXT = setOf("flac", "mp3", "m4a", "wav", "ogg", "opus", "aiff", "dsf")

    fun audioExtensions(): Set<String> = AUDIO_EXT

    private fun roots(context: Context): List<File> {
        val out = LinkedHashSet<File>()
        runCatching { out += Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) }
        runCatching { out += Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC) }
        runCatching { out += File(Environment.getExternalStorageDirectory(), "Download") }
        runCatching { out += File(Environment.getExternalStorageDirectory(), "Music") }
        runCatching { out += File(Environment.getExternalStorageDirectory(), "1DM") }
        runCatching { context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { out += it } }
        return out.filter { it.isDirectory }.distinctBy { it.absolutePath }
    }

    private fun sanitizeName(name: String): String =
        name.replace('\\', '/').substringAfterLast('/').trim().lowercase(Locale.ROOT)

    private fun normTitle(s: String): String = s.lowercase(Locale.ROOT)
        .replace(Regex("[\\s\\-_./]+"), "")
        .replace(Regex("[(（\\[【].*?[)）\\]】]"), "")

    /**
     * 在 Download / Music / 1DM 目录查找匹配文件：
     * 1) 文件名完全等于建议文件名（忽略大小写）且大小严格等于预期；
     * 2) 下载器不认 Intent/Content-Disposition 文件名时（如 1DM 的 obj-….flac），
     *    退而匹配“下载开始后修改、音频扩展名、大小严格等于预期”的唯一文件；
     * 3) 多个同大小候选时不猜，返回 ambiguous 由调用方明确提示。
     */
    data class MatchResult(
        val file: File? = null,
        val ambiguous: List<File> = emptyList(),
        val nameMatched: Boolean = false,
        val reason: String = "",
    )

    fun find(context: Context, task: ExternalTagTask, maxAgeMs: Long = 7L * 24 * 3600 * 1000): MatchResult {
        if (task.sizeBytes <= 0L) return MatchResult(reason = "预期文件大小未知，无法可靠匹配")
        val wantName = sanitizeName(task.fileName)
        val minTime = (task.createdAt - 10 * 60 * 1000L).coerceAtLeast(System.currentTimeMillis() - maxAgeMs)
        val byName = ArrayList<File>()
        val bySize = ArrayList<File>()
        for (root in roots(context)) {
            walk(root, 0, 4) { file ->
                val ext = file.extension.lowercase(Locale.ROOT)
                if (ext !in AUDIO_EXT) return@walk
                if (!file.isFile || file.length() != task.sizeBytes) return@walk
                if (file.lastModified() < minTime) return@walk
                val n = sanitizeName(file.name)
                if (wantName.isNotBlank() && n == wantName) byName += file
                else bySize += file
            }
        }
        if (byName.isNotEmpty()) return MatchResult(file = byName.first(), nameMatched = true, reason = "文件名+大小精确匹配")
        if (bySize.size == 1) return MatchResult(file = bySize.first(), nameMatched = false, reason = "大小精确匹配（下载器文件名被保留为源站名）")
        if (bySize.size > 1) return MatchResult(ambiguous = bySize, reason = "找到 ${bySize.size} 个大小相同的音频文件，无法确认是哪一个")
        return MatchResult(reason = "未在 Download/Music/1DM 找到大小 ${BestLinkFormat.formatBytes(task.sizeBytes)} 的下载文件")
    }

    private fun walk(dir: File, depth: Int, maxDepth: Int, visit: (File) -> Unit) {
        if (depth > maxDepth) return
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return
        for (f in children) {
            if (f.name.startsWith(".")) continue
            if (f.isDirectory) walk(f, depth + 1, maxDepth, visit) else visit(f)
        }
    }

    /** 文件是否已经具备标题、封面、歌词（用于重复扫描时不重复写）。 */
    fun alreadyComplete(file: File, needCover: Boolean, needLyrics: Boolean): Boolean {
        val snap = AudioFileTagWriter.read(file) ?: return false
        return snap.supported && snap.title.isNotBlank() &&
            (!needCover || snap.coverBytes > 0) && (!needLyrics || snap.lyrics.isNotBlank())
    }
}