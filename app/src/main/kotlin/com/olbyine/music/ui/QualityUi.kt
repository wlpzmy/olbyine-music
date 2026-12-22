@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.olbyine.music.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.olbyine.music.data.HapticArea
import com.olbyine.music.data.NeteaseClient
import com.olbyine.music.data.Track
import com.olbyine.music.playback.AudioChainRuntime
import com.olbyine.music.playback.AudioEffects
import com.olbyine.music.playback.NowPlayingFormat
import com.olbyine.music.playback.usb.UsbAudioDriver
import com.olbyine.music.playback.usb.UsbDriverState
import com.olbyine.music.playback.usb.UsbDriverStatus
import java.util.Locale

internal val LocalNeteaseQuality = staticCompositionLocalOf<Pair<String, (String) -> Unit>?> { null }

internal val LocalKuwoQuality = staticCompositionLocalOf<Pair<String, (String) -> Unit>?> { null }

internal fun kuwoQualityBadge(level: String): String = when (com.olbyine.music.data.KuwoClient.normalizeQuality(level)) {
    "master" -> "母带"
    "atmos_plus" -> "全景声+"
    "atmos" -> "全景声"
    "hires" -> "Hi-Res"
    "flac24bit" -> "Hi-Res"
    "flac" -> "无损"
    "320k" -> "320k"
    "192k" -> "192k"
    else -> "128k"
}

/** 网易云与洛雪的音质档位名不同，下载记录里两种都会出现，按档位名自动挑选对应的徽章。 */
internal fun downloadQualityBadge(level: String): String {
    val normalized = com.olbyine.music.data.KuwoClient.normalizeQuality(level)
    return if (normalized in setOf("master", "atmos_plus", "atmos", "hires", "flac24bit", "flac", "320k", "192k", "128k")) {
        kuwoQualityBadge(normalized)
    } else {
        NeteaseClient.qualityBadge(level)
    }
}

@Composable
internal fun QualityBadge(track: Track, shine: Modifier, extras: AudioInfoExtras? = null) {
    var open by remember { mutableStateOf(false) }
    val haptics = rememberHaptics()
    val ncmId = track.id.removePrefix("ncm:").toLongOrNull()?.takeIf { track.id.startsWith("ncm:") }
    val kwId = track.id.removePrefix("kw:").toLongOrNull()?.takeIf { track.id.startsWith("kw:") }
    val quality = LocalNeteaseQuality.current
    val kuwoQuality = LocalKuwoQuality.current
    val streams by NowPlayingFormat.streams.collectAsState()
    val label = when {
        ncmId != null -> NeteaseClient.qualityBadge(streams[ncmId]?.level ?: quality?.first ?: "exhigh")
        kwId != null -> kuwoQualityBadge(kuwoQuality?.first ?: "320k")
        track.id.startsWith("sc:") -> null
        else -> track.formatLabel()
    } ?: return
    val picker = when {
        ncmId != null -> quality
        kwId != null -> kuwoQuality
        else -> null
    }
    Box(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable {
                haptics.light(HapticArea.MENUS)
                open = true
            }
            .padding(horizontal = 4.dp, vertical = 8.dp),
    ) {
        Badge(label, shine)
        if (picker != null) {
            OlbyineDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                if (ncmId == null) {
                    KuwoQualityMenu(current = picker.first, onPick = { level ->
                        open = false
                        if (level != picker.first) picker.second(level)
                    })
                } else NeteaseQualityMenu(
                    current = picker.first,
                    served = streams[ncmId]?.let { NeteaseClient.qualityBadge(it.level) + (it.bitrate.takeIf { br -> br > 0 }?.let { br -> " · ${br / 1000} kbps" } ?: "") },
                    onPick = { level ->
                        open = false
                        if (level != picker.first) picker.second(level)
                    },
                )
            }
        }
    }
    if (open && picker == null) AudioInfoDialog(track, extras) { open = false }
}


@Composable
private fun KuwoQualityMenu(current: String, onPick: (String) -> Unit) {
    Text(
        "无损及以上（Hi-Res / 全景声 / 母带）需要自定义源声明对应档位，内置直链最高 320k",
        Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    com.olbyine.music.data.KuwoClient.QUALITIES.forEach { (level, label) ->
        GlassMenuItem(label, onClick = { onPick(level) }, selected = level == current)
    }
}

@Composable
private fun NeteaseQualityMenu(current: String, served: String?, onPick: (String) -> Unit) {
    Text(
        served?.let { "正在播放 $it" } ?: "账号不支持的音质会自动降级",
        Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    NeteaseClient.QUALITIES.forEach { (level, label) ->
        GlassMenuItem(label, onClick = { onPick(level) }, selected = level == current)
    }
}