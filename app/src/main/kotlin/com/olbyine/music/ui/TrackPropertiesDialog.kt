package com.olbyine.music.ui

import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.olbyine.music.data.Track
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 歌曲属性：本地文件显示位置、格式、采样率、位深、码率、体积等；在线曲目显示来源与地址。 */
@Composable
internal fun TrackPropertiesDialog(track: Track, onDismiss: () -> Unit) {
    val rows = remember(track) { propertiesOf(track) }
    OlbyineDialog(
        onDismissRequest = onDismiss,
        title = "属性信息",
        confirmButton = { GlassTextButton(onClick = onDismiss) { Text("关闭") } },
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
        ) {
            rows.forEachIndexed { index, (label, value) ->
                if (index > 0) Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        label,
                        Modifier.padding(end = 12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        value,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.End,
                        maxLines = if (label == "位置" || label == "地址") 4 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun propertiesOf(track: Track): List<Pair<String, String>> {
    val out = ArrayList<Pair<String, String>>()
    fun add(label: String, value: String?) {
        if (!value.isNullOrBlank()) out += label to value
    }
    add("标题", track.title)
    add("艺术家", track.artist)
    add("专辑", track.album)
    if (track.albumArtist?.isNotBlank() == true && track.albumArtist != track.artist) add("专辑艺术家", track.albumArtist)
    if (track.composer?.isNotBlank() == true) add("作曲", track.composer)
    if (track.trackNumber > 0) {
        add("曲序", track.trackNumber.toString() + if (track.discNumber > 0) "（第 ${track.discNumber} 碟）" else "")
    }
    if (track.year > 0) add("年份", track.year.toString())
    if (track.durationMs > 0L) add("时长", formatPropertyDuration(track.durationMs))

    val local = !track.isOnline
    val mime = track.mimeType.orEmpty()
    val ext = track.displayName.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.length <= 6 } ?: extensionFromMime(mime)
    val formatText = formatLabel(ext, mime)
    add("格式", listOfNotNull(formatText, mime.takeIf { it.isNotBlank() }).distinct().joinToString(" · "))
    if (track.sampleRate > 0) {
        add("采样率", if (track.sampleRate % 1000 == 0) "${track.sampleRate / 1000} kHz" else "%.1f kHz".format(Locale.ROOT, track.sampleRate / 1000.0))
    }
    if (track.bitsPerSample > 0) add("位深", "${track.bitsPerSample} bit")
    val kbps = when {
        track.bitrate > 10_000 -> track.bitrate / 1000
        track.bitrate > 0 -> track.bitrate
        track.sizeBytes > 0 && track.durationMs > 0 -> (track.sizeBytes * 8 / track.durationMs).toInt()
        else -> 0
    }
    if (kbps > 0) add("比特率", "$kbps kbps")
    if (track.sizeBytes > 0) add("文件大小", formatPropertyBytes(track.sizeBytes))

    if (local) {
        add("位置", localPathOf(track))
    } else {
        add("来源", when {
            track.id.startsWith("kw:") || track.uri.contains("lx=1") -> "洛雪音乐"
            track.id.startsWith("ncm:") -> "网易云音乐"
            track.id.startsWith("sc:") -> "SoundCloud"
            track.id.startsWith("nd:") -> "Navidrome"
            else -> null
        })
        val rawUri = track.uri.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        add("地址", rawUri)
    }
    if (track.favorite) out += "收藏" to "是"
    if (track.playCount > 0) add("播放次数", track.playCount.toString())
    if (track.addedAt > 0L) add("加入时间", SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(track.addedAt)))
    if (track.lastPlayedAt > 0L) add("上次播放", SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(track.lastPlayedAt)))
    return out
}

private fun localPathOf(track: Track): String {
    val folder = track.folderPath?.takeIf { it.isNotBlank() }
    if (folder != null) return folder.trimEnd('/') + "/" + track.displayName
    val uri = track.uri
    return if (uri.startsWith("file://")) Uri.decode(uri.removePrefix("file://")) else uri
}

private fun extensionFromMime(mime: String): String? = when (mime.lowercase(Locale.ROOT)) {
    "audio/flac", "audio/x-flac" -> "flac"
    "audio/mpeg", "audio/mp3" -> "mp3"
    "audio/mp4", "audio/x-m4a", "audio/m4a", "audio/aac" -> "m4a"
    "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
    "audio/ogg", "audio/opus" -> "ogg"
    "audio/ape", "audio/x-ape" -> "ape"
    else -> null
}

private fun formatLabel(ext: String?, mime: String): String? {
    val e = ext?.lowercase(Locale.ROOT).orEmpty()
    return when (e) {
        "flac" -> "FLAC 无损"
        "mp3" -> "MP3"
        "m4a", "mp4", "aac" -> "AAC / M4A"
        "wav" -> "WAV 无损"
        "ogg", "oga", "opus" -> "OGG"
        "ape" -> "APE 无损"
        "wv" -> "WavPack 无损"
        "dsf", "dff" -> "DSD"
        "alac" -> "ALAC 无损"
        else -> null
    }
}

private fun formatPropertyDuration(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(Locale.ROOT, h, m, s) else "%d:%02d".format(Locale.ROOT, m, s)
}

private fun formatPropertyBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.2f GB".format(Locale.ROOT, bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 -> "%.2f MB".format(Locale.ROOT, bytes / 1024.0 / 1024)
    bytes >= 1024L -> "%.1f KB".format(Locale.ROOT, bytes / 1024.0)
    else -> "$bytes B"
}