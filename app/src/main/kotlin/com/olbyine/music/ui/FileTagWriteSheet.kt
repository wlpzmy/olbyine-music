package com.olbyine.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.olbyine.music.FileTagWriteUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileTagWriteSheet(
    state: FileTagWriteUiState,
    onOverwrite: (tags: Boolean?, cover: Boolean?, lyrics: Boolean?) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onEditValues: (com.olbyine.music.data.AudioFileTagValues) -> Unit = {},
    onScrape: () -> Unit = {},
    onApplyCandidate: (com.olbyine.music.data.MetadataCandidate, Boolean, Boolean, Boolean) -> Unit = { _, _, _, _ -> },
    onRename: () -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    GlassBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 680.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Text("写入文件标签", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                buildString {
                    append(state.trackTitle.ifBlank { "本地歌曲" })
                    if (state.format.isNotBlank()) append(" · ").append(state.format.uppercase())
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            if (state.filePath.isNotBlank()) {
                Text("文件路径", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    state.filePath,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
            Spacer(Modifier.height(12.dp))

            when {
                state.loading || state.writing || state.waitingAuthorization -> Box(Modifier.fillMaxWidth().height(170.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        OlbyineSpinner()
                        Spacer(Modifier.height(10.dp))
                        Text(
                            if (state.writing || state.waitingAuthorization) {
                                if (state.waitingAuthorization) "等待系统授权，允许后会自动继续写入…" else "正在生成临时文件、校验并写入…"
                            } else "正在读取文件当前标签与匹配信息…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val recent = state.stageLog.lines().lastOrNull { it.isNotBlank() }
                        if (!recent.isNullOrBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                recent,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .8f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                state.resultSuccess != null -> {
                    val ok = state.resultSuccess
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background((if (ok) Color(0xFF2E7D32) else Color(0xFFC62828)).copy(alpha = .12f))
                            .padding(12.dp),
                    ) {
                        Column {
                            Text(
                                if (ok) "写入成功，已重新读取文件标签核对"
                                else if (state.resultOriginalIntact == false) "写入失败，原文件自动恢复失败"
                                else "写入失败，原文件未被修改",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (ok) Color(0xFF2E7D32) else Color(0xFFC62828),
                            )
                            if (!ok && !state.resultStage.isNullOrBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "失败阶段：${state.resultStage}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFFC62828),
                                )
                            }
                            state.resultMessage?.let {
                                Spacer(Modifier.height(3.dp))
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (!ok && state.stageLog.isNotBlank()) {
                                Spacer(Modifier.height(6.dp))
                                Text("阶段日志（最近 6 条）", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    state.stageLog.lines().filter { it.isNotBlank() }.takeLast(6).joinToString("\n"),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .85f),
                                )
                            }
                        }
                    }
                    state.resultSnapshot?.let { snap ->
                        Spacer(Modifier.height(12.dp))
                        Text("读回核对结果", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        VerifyLine("歌名", snap.title)
                        VerifyLine("歌手", snap.artist)
                        VerifyLine("专辑", snap.album)
                        VerifyLine("专辑艺人", snap.albumArtist)
                        if (snap.trackNumber > 0) VerifyLine("曲目号", snap.trackNumber.toString())
                        if (snap.year > 0) VerifyLine("年份", snap.year.toString())
                        VerifyLine("封面", if (snap.coverBytes > 0) "已嵌入（${snap.coverBytes / 1024} KB，${snap.coverMime.ifBlank { "图片" }}）" else "无")
                        VerifyLine("歌词", if (snap.lyrics.isNotBlank()) "${snap.lyrics.length} 字，${if (snap.timedLyrics) "带时间轴 LRC" else "无时间轴"}" else "无")
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        PillButton("完成", onDismiss, height = 42.dp)
                    }
                }

                state.error != null && state.values == null -> {
                    Text(
                        state.error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PillButton("关闭", onDismiss, style = PillStyle.OUTLINED, height = 42.dp)
                    }
                }

                else -> {
                    if (state.error != null) {
                        Text(state.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.height(8.dp))
                    }
                    if (state.guardWarning.isNotBlank()) {
                        Text("防破坏护栏：${state.guardWarning}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.height(8.dp))
                    }
                    val vals = state.values
                    if (vals != null) {
                        Text("标签编辑（字段齐全可改，乱码/可疑新值会被护栏拦截）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OlbyineTextField(vals.title, { onEditValues(vals.copy(title = it)) }, "歌名", Modifier.weight(1f))
                            OlbyineTextField(vals.artist, { onEditValues(vals.copy(artist = it)) }, "歌手", Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OlbyineTextField(vals.album, { onEditValues(vals.copy(album = it)) }, "专辑", Modifier.weight(1f))
                            OlbyineTextField(vals.albumArtist, { onEditValues(vals.copy(albumArtist = it)) }, "专辑艺人", Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OlbyineTextField(vals.composer, { onEditValues(vals.copy(composer = it)) }, "作曲", Modifier.weight(1f))
                            OlbyineTextField(vals.lyricist, { onEditValues(vals.copy(lyricist = it)) }, "作词", Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OlbyineTextField(vals.genre, { onEditValues(vals.copy(genre = it)) }, "流派", Modifier.weight(1f))
                            OlbyineTextField(vals.year.takeIf { it > 0 }?.toString().orEmpty(), { onEditValues(vals.copy(year = it.toIntOrNull() ?: 0)) }, "年份", Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OlbyineTextField(vals.trackNumber.takeIf { it > 0 }?.toString().orEmpty(), { onEditValues(vals.copy(trackNumber = it.toIntOrNull() ?: 0)) }, "曲号", Modifier.weight(1f))
                            OlbyineTextField(vals.trackTotal.takeIf { it > 0 }?.toString().orEmpty(), { onEditValues(vals.copy(trackTotal = it.toIntOrNull() ?: 0)) }, "总曲号", Modifier.weight(1f))
                            OlbyineTextField(vals.discNumber.takeIf { it > 0 }?.toString().orEmpty(), { onEditValues(vals.copy(discNumber = it.toIntOrNull() ?: 0)) }, "碟号", Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(6.dp))
                        OlbyineTextField(vals.lyrics, { onEditValues(vals.copy(lyrics = it)) }, "歌词（LRC 带时间轴可编辑）", Modifier.fillMaxWidth())
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("封面：${if (vals.cover != null) "新封面 ${vals.cover.size / 1024} KB" else "未选择"}", style = MaterialTheme.typography.bodySmall)
                            PillButton("删除封面", { onEditValues(vals.copy(cover = null)) }, style = PillStyle.OUTLINED, height = 34.dp)
                            PillButton(if (state.scraping) "刮削中…" else "在线刮削", onScrape, style = PillStyle.TONAL, height = 34.dp, enabled = !state.scraping)
                        }
                        if (state.scrapeMessage.isNotBlank()) {
                            Text(state.scrapeMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (state.scrapeCandidates.isNotEmpty()) {
                            var applyCover by remember { mutableStateOf(true) }
                            var applyText by remember { mutableStateOf(true) }
                            var applyDetails by remember { mutableStateOf(true) }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OverwriteRow("封面", applyCover) { applyCover = it }
                                OverwriteRow("歌名/歌手/专辑", applyText) { applyText = it }
                                OverwriteRow("年份/流派", applyDetails) { applyDetails = it }
                            }
                            state.scrapeCandidates.take(6).forEach { cand ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    UrlImage(cand.coverUrl, Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)), edge = 128)
                                    Spacer(Modifier.width(8.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(cand.title.ifBlank { "（无歌名）" }, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${cand.artist} · ${cand.album} · ${cand.source}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    PillButton("应用所选字段", { onApplyCandidate(cand, applyCover, applyText, applyDetails) }, style = PillStyle.TONAL, height = 34.dp)
                                }
                            }
                        }
                        if (state.suggestedFileName.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("建议文件名：${state.suggestedFileName}", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                                PillButton("按建议文件名重命名", onRename, style = PillStyle.TONAL, height = 34.dp)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    Text(
                        "将写入以下匹配到的字段（只改元数据，不重新编码音频；先在私有目录生成临时文件并校验，必要时弹出系统授权框，点“允许”后会自动继续写入，拒绝则不改动原文件）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    state.fields.forEach { field ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .55f))
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                        ) {
                            Text(field.label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(4.dp))
                            Text("旧值：${field.oldValue}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(2.dp))
                            Text("新值：${field.newValue}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("覆盖选项", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    OverwriteRow("覆盖已有文字标签", state.overwriteTags) { onOverwrite(it, null, null) }
                    OverwriteRow("覆盖已有封面", state.overwriteCover) { onOverwrite(null, it, null) }
                    OverwriteRow("覆盖已有歌词", state.overwriteLyrics) { onOverwrite(null, null, it) }
                    Text(
                        "不勾选时保留文件原有对应内容；未被覆盖的其他标签会尽量保留；重复写入不会叠加歌词或封面。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        PillButton(
                            "确认写入",
                            onConfirm,
                            enabled = state.fields.isNotEmpty() && !state.loading && !state.writing,
                            height = 44.dp,
                        )
                        PillButton("取消", onDismiss, style = PillStyle.OUTLINED, height = 44.dp)
                    }
                }
            }
            Spacer(Modifier.navigationBarsPadding().height(16.dp))
        }
    }
}

@Composable
private fun VerifyLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text("$label：", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value.ifBlank { "（空）" }, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun OverwriteRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassCheck(checked, onChange)
        Spacer(Modifier.height(0.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}