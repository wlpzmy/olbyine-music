package com.olbyine.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.olbyine.music.NeteaseDownloadState
import com.olbyine.music.data.LxDownloads
import com.olbyine.music.data.Track

/**
 * 全应用统一的下载入口胶囊（网易云各页、洛雪/酷我各页、播放器共用）：
 * 未下载时是「图标 + 下载」；下载中 / 找音质 / 合并 / 写标签各阶段显示转圈动画、阶段文字与百分比/速度；
 * 完成显示已下载，失败可点重试。所有入口读取同一份 NeteaseDownloadState。
 */
@Composable
internal fun DownloadInlinePill(
    state: NeteaseDownloadState?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val active = state != null && !state.done && !state.failed && !state.paused
    val paused = state?.paused == true && !state.done && !state.failed
    val done = state?.done == true
    val failed = state?.failed == true
    val tint = when {
        failed -> colors.error
        done -> colors.primary
        else -> colors.primary
    }
    val bg = when {
        failed -> colors.error.copy(alpha = .12f)
        else -> colors.primary.copy(alpha = .14f)
    }
    Row(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable(enabled = !active, onClick = onClick)
            .padding(horizontal = if (compact) 7.dp else 8.dp, vertical = if (compact) 6.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            active -> OlbyineSpinner(Modifier.size(16.dp), color = tint, strokeWidth = 2.dp)
            done -> Icon(Icons.Rounded.CheckCircle, null, Modifier.size(16.dp), tint = tint)
            failed -> Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(16.dp), tint = tint)
            paused -> Icon(Icons.Rounded.PauseCircleOutline, null, Modifier.size(16.dp), tint = tint)
            else -> Icon(Icons.Rounded.FileDownload, null, Modifier.size(17.dp), tint = tint)
        }
        Spacer(Modifier.width(4.dp))
        if (active || paused) {
            val stage = downloadInlineStageLabel(state)
            val percent = if (state.progress > 0f) " ${(state.progress * 100).toInt()}%" else ""
            Column(Modifier.widthIn(max = 107.dp)) {
                Text(
                    (if (paused) "已暂停" else stage) + percent,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = tint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    softWrap = false,
                )
                val detail = buildString {
                    if (state.totalBytes > 0L || state.bytes > 0L) append(formatDownloadSize(state.bytes))
                    if (!paused && state.speedBytesPerSec > 0L) {
                        if (isNotEmpty()) append(" · ")
                        append(formatDownloadSize(state.speedBytesPerSec)).append("/s")
                    }
                    if (isEmpty()) append(if (paused) "点按继续" else "请稍候…")
                }
                Text(
                    detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    softWrap = false,
                )
            }
        } else {
            Text(
                when {
                    done -> "已下载"
                    failed -> "重试"
                    else -> "下载"
                },
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = tint,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

internal fun downloadInlineStageLabel(state: NeteaseDownloadState?): String {
    val raw = state?.stage.orEmpty().trim()
    if (raw.isBlank()) return "准备中"
    return when {
        raw.contains("合并") -> "合并校验"
        raw.contains("标签") -> "写标签"
        raw.contains("保存到") -> "保存文件"
        raw.contains("解析") -> "解析音频"
        raw.contains("生成加速") -> "生成加速链接"
        raw.contains("下载中") || raw.contains("连接下载") -> "下载中"
        raw.contains("完成") -> "完成"
        else -> raw.take(8)
    }
}

/** 播放页 Track 对应统一下载状态表的键：与 performDirectDownload 的 key 规则保持一致。 */
internal fun trackDownloadKey(track: Track): Long? = when {
    track.id.startsWith("kw:") -> LxDownloads.keyOf(track.id)
    track.id.startsWith("ncm:") && track.uri.contains("lx=1") -> LxDownloads.keyOf(track.id)
    track.id.startsWith("ncm:") -> track.id.removePrefix("ncm:").toLongOrNull()
    else -> null
}

@Composable
internal fun LocalTrackDownloadState(track: Track): NeteaseDownloadState? {
    val key = trackDownloadKey(track) ?: return null
    return LocalNeteaseDownloads.current[key]
}
