package com.olbyine.music.data

import java.io.File

/** T21 第二期：批量标签的纯逻辑引擎（预览、可疑跳过、批量写入、快照与撤销）。 */
data class BatchTagCommon(
    val album: String = "",
    val artist: String = "",
    val year: Int = 0,
    val genre: String = "",
    val cover: ByteArray? = null,
)

data class BatchTagChange(val label: String, val oldValue: String, val newValue: String)

data class BatchTagItem(
    val id: String,
    val file: File?,
    val fileName: String,
    val snapshot: AudioFileTagSnapshot,
)

data class BatchTagPreviewRow(
    val id: String,
    val title: String,
    val fileName: String,
    val changes: List<BatchTagChange>,
    val skippedReason: String = "",
)

data class BatchTagPreview(
    val rows: List<BatchTagPreviewRow>,
    val total: Int,
    val changed: Int,
    val skipped: Int,
) {
    val changes: Int get() = rows.sumOf { it.changes.size }
}

data class BatchTagResultRow(val id: String, val title: String, val ok: Boolean, val message: String)

data class BatchTagReport(val rows: List<BatchTagResultRow>, val okCount: Int, val failed: Int, val skipped: List<String>)

/** 每首歌写入前的原标签快照；撤销最近一次批量时按此恢复。 */
data class BatchUndoSnapshot(
    val id: String,
    val filePath: String,
    val originalFileName: String,
    val values: AudioFileTagValues,
    var currentPath: String = filePath,
) {
    fun toValues(snapshot: AudioFileTagSnapshot): AudioFileTagValues = snapshot.toValues()
}

fun AudioFileTagSnapshot.toValues(): AudioFileTagValues = AudioFileTagValues(
    title = title, artist = artist, album = album, albumArtist = albumArtist,
    trackNumber = trackNumber, year = year, cover = coverData, lyrics = lyrics,
    composer = composer, lyricist = lyricist, genre = genre, trackTotal = trackTotal, discNumber = discNumber,
)

object BatchTagEngine {
    /** 合并“批量共同字段 + 每首刮削匹配”，用 T19 护栏逐字段判断；可疑项整首跳过并列原因。 */
    fun preview(
        items: List<BatchTagItem>,
        common: BatchTagCommon = BatchTagCommon(),
        matches: Map<String, AudioFileTagValues> = emptyMap(),
    ): BatchTagPreview {
        val rows = items.map { item ->
            val old = item.snapshot
            val match = matches[item.id]
            val proposed = AudioFileTagValues(
                title = match?.title?.takeIf { it.isNotBlank() } ?: old.title,
                artist = common.artist.ifBlank { match?.artist?.takeIf { it.isNotBlank() } ?: old.artist },
                album = common.album.ifBlank { match?.album?.takeIf { it.isNotBlank() } ?: old.album },
                albumArtist = old.albumArtist,
                year = common.year.takeIf { it > 0 } ?: match?.year?.takeIf { it > 0 } ?: old.year,
                genre = common.genre.ifBlank { match?.genre?.takeIf { it.isNotBlank() } ?: old.genre },
                composer = old.composer, lyricist = old.lyricist,
                trackNumber = old.trackNumber, trackTotal = old.trackTotal, discNumber = old.discNumber,
                lyrics = old.lyrics,
            )
            val changes = ArrayList<BatchTagChange>()
            val suspicious = ArrayList<String>()
            fun consider(label: String, oldValue: String, newValue: String) {
                if (newValue.trim().isBlank() || newValue.trim() == oldValue.trim()) return
                val why = FileTagGuard.suspiciousReplacement(label, oldValue, newValue, item.fileName)
                if (why != null) suspicious += why else changes += BatchTagChange(label, oldValue, newValue.trim())
            }
            consider("歌名", old.title, proposed.title)
            consider("歌手", old.artist, proposed.artist)
            consider("专辑", old.album, proposed.album)
            consider("年份", old.year.takeIf { it > 0 }?.toString().orEmpty(), proposed.year.takeIf { it > 0 }?.toString().orEmpty())
            consider("流派", old.genre, proposed.genre)
            val newCover = common.cover ?: match?.cover
            if (newCover != null && newCover.isNotEmpty() && old.coverData?.contentEquals(newCover) != true) {
                changes += BatchTagChange("封面", if (old.coverBytes > 0) "已有封面" else "无", "新封面 ${newCover.size / 1024}KB")
            }
            BatchTagPreviewRow(
                id = item.id, title = old.title.ifBlank { item.fileName }, fileName = item.fileName,
                changes = if (suspicious.isNotEmpty()) emptyList() else changes,
                skippedReason = suspicious.joinToString("；"),
            )
        }
        return BatchTagPreview(
            rows = rows, total = rows.size,
            changed = rows.count { it.changes.isNotEmpty() && it.skippedReason.isBlank() },
            skipped = rows.count { it.skippedReason.isNotBlank() },
        )
    }

    /** 批量写入：逐首先快照，再写并读回；可疑项不写；失败原文件保留。 */
    fun apply(
        items: List<BatchTagItem>,
        preview: BatchTagPreview,
        common: BatchTagCommon = BatchTagCommon(),
        matches: Map<String, AudioFileTagValues> = emptyMap(),
        renameByTags: Boolean = false,
        fileNameConfig: DownloadFileNameConfig = DownloadFileNameConfig.DEFAULT,
        extension: String = "flac",
        onSnapshot: (BatchUndoSnapshot) -> Unit = {},
    ): BatchTagReport {
        val out = ArrayList<BatchTagResultRow>()
        val skipped = ArrayList<String>()
        preview.rows.forEach { row ->
            if (row.skippedReason.isNotBlank()) { skipped += "${row.title}：${row.skippedReason}"; out += BatchTagResultRow(row.id, row.title, false, "可疑已跳过：${row.skippedReason}"); return@forEach }
            if (row.changes.isEmpty() && !renameByTags) { skipped += "${row.title}：无需改动"; return@forEach }
            val item = items.firstOrNull { it.id == row.id } ?: return@forEach
            val file = item.file
            if (file == null || !file.isFile) { out += BatchTagResultRow(row.id, row.title, false, "文件路径不可访问，未改动"); return@forEach }
            val old = item.snapshot
            val snap = BatchUndoSnapshot(item.id, file.absolutePath, file.name, old.toValues())
            onSnapshot(snap)
            val match = matches[item.id]
            val values = AudioFileTagValues(
                title = match?.title?.takeIf { it.isNotBlank() } ?: old.title,
                artist = common.artist.ifBlank { match?.artist?.takeIf { it.isNotBlank() } ?: old.artist },
                album = common.album.ifBlank { match?.album?.takeIf { it.isNotBlank() } ?: old.album },
                albumArtist = old.albumArtist,
                year = common.year.takeIf { it > 0 } ?: match?.year?.takeIf { it > 0 } ?: old.year,
                genre = common.genre.ifBlank { match?.genre?.takeIf { it.isNotBlank() } ?: old.genre },
                composer = old.composer, lyricist = old.lyricist,
                trackNumber = old.trackNumber, trackTotal = old.trackTotal, discNumber = old.discNumber,
                lyrics = old.lyrics, cover = common.cover ?: match?.cover,
            )
            val written = AudioFileTagWriter.write(
                file, values,
                AudioFileTagWriteOptions(overwriteTags = true, overwriteCover = values.cover != null, overwriteLyrics = false),
            )
            if (!written.success) { out += BatchTagResultRow(row.id, row.title, false, "写入失败，原文件保留：${written.message}"); return@forEach }
            var finalFile = file
            if (renameByTags) {
                val ext = extension.ifBlank { file.extension }
                val suggested = DownloadFileNameFormat.buildFileName(
                    DownloadFileNameFormat.Fields(title = values.title, artist = values.artist, album = values.album,
                        albumArtist = values.albumArtist, year = values.year, trackNumber = values.trackNumber),
                    fileNameConfig.modules, fileNameConfig.separator, ext,
                )
                finalFile = renameSafely(file, suggested) ?: file
                if (finalFile.absolutePath != file.absolutePath) snap.currentPath = finalFile.absolutePath
            }
            out += BatchTagResultRow(row.id, row.title, true, if (finalFile.name != file.name) "已写入并重命名为 ${finalFile.name}" else "已写入并读回验证")
        }
        return BatchTagReport(out, out.count { it.ok }, out.count { !it.ok && !it.message.startsWith("可疑") && !it.message.startsWith("无需") }, skipped)
    }

    fun renameSafely(file: File, suggested: String): File? {
        val clean = suggested.replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), "_").trim().trimEnd('.')
        if (clean.isBlank() || clean == file.name) return file
        val dest = File(file.parentFile, clean)
        if (dest.exists() && dest.absolutePath != file.absolutePath) return null
        return if (file.renameTo(dest)) dest else null
    }

    /** 撤销最近一次批量写入：恢复原标签/封面/歌词，必要时恢复原文件名。 */
    fun undo(snapshots: List<BatchUndoSnapshot>): BatchTagReport {
        val rows = ArrayList<BatchTagResultRow>()
        snapshots.forEach { snap ->
            val current = when {
                File(snap.currentPath).isFile -> File(snap.currentPath)
                File(snap.filePath).isFile -> File(snap.filePath)
                else -> File(File(snap.filePath).parentFile, snap.originalFileName)
            }
            if (!current.isFile) { rows += BatchTagResultRow(snap.id, snap.originalFileName, false, "文件不存在，无法恢复"); return@forEach }
            val restore = AudioFileTagWriter.write(
                current, snap.values,
                AudioFileTagWriteOptions(writeText = true, writeCover = true, writeLyrics = true, overwriteTags = true, overwriteCover = true, overwriteLyrics = true),
            )
            if (!restore.success) { rows += BatchTagResultRow(snap.id, snap.originalFileName, false, "恢复失败，文件保留：${restore.message}"); return@forEach }
            val renamed = if (current.name != snap.originalFileName) renameSafely(current, snap.originalFileName) else current
            rows += BatchTagResultRow(snap.id, snap.originalFileName, true, if (renamed?.name == snap.originalFileName) "已恢复原标签/封面/歌词与文件名" else "已恢复标签，但文件名恢复失败")
        }
        return BatchTagReport(rows, rows.count { it.ok }, rows.count { !it.ok }, emptyList())
    }
}
