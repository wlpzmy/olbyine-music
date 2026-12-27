package com.olbyine.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.olbyine.music.BatchTagUiState

internal val LocalBatchTagOpen = androidx.compose.runtime.staticCompositionLocalOf<((Collection<String>) -> Unit)?> { null }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BatchTagSheet(
    state: BatchTagUiState,
    onCommon: (album: String?, artist: String?, year: String?, genre: String?) -> Unit,
    onScrape: () -> Unit,
    onApply: (renameByTags: Boolean) -> Unit,
    onUndo: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!state.visible) return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    GlassBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 700.dp).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        ) {
            Text("批量标签（T21）", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text("批量改共同字段 / 逐首刮削 / 按标签重命名；写前预览、可疑乱码新值自动跳过、写后可撤销最近一次批量。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            if (state.message.isNotBlank()) {
                Text(state.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(6.dp))
            }
            Text("共同字段（留空＝不改；封面由批量刮削命中候选自动带入并在写前预览）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OlbyineTextField(state.commonAlbum, { onCommon(it, null, null, null) }, "专辑", Modifier.weight(1f))
                OlbyineTextField(state.commonArtist, { onCommon(null, it, null, null) }, "歌手", Modifier.weight(1f))
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OlbyineTextField(state.commonYear, { onCommon(null, null, it, null) }, "年份", Modifier.weight(1f))
                OlbyineTextField(state.commonGenre, { onCommon(null, null, null, it) }, "流派", Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(if (state.scraping) "刮削中…" else "批量刮削", onScrape, style = PillStyle.TONAL, enabled = !state.scraping && !state.loading, height = 40.dp)
                PillButton("写入所选改动", { onApply(false) }, enabled = !state.loading && !state.scraping && (state.preview?.changed ?: 0) > 0, height = 40.dp)
                PillButton("写入并重命名", { onApply(true) }, style = PillStyle.OUTLINED, enabled = !state.loading && !state.scraping && (state.preview?.total ?: 0) > 0, height = 40.dp)
            }
            if (state.failedScrape.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text("刮削失败/未匹配清单（再点「批量刮削」可重试）：", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                state.failedScrape.take(40).forEach { Text("· $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
            }
            state.preview?.let { p ->
                Spacer(Modifier.height(10.dp))
                Text("写前汇总预览：共 ${p.total} 首 · 将改 ${p.changed} 首 / ${p.changes} 个字段 · 可疑跳过 ${p.skipped} 首", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                p.rows.take(40).forEach { row ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .5f)).padding(8.dp)) {
                        Text("${row.title} · ${row.fileName}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        if (row.skippedReason.isNotBlank()) Text("可疑/跳过：${row.skippedReason}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        else if (row.changes.isEmpty()) Text("无改动", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else Text(row.changes.joinToString("；") { "${it.label}: ${it.oldValue.ifBlank { "空" }} → ${it.newValue}" }, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            state.report?.let { r ->
                Spacer(Modifier.height(10.dp))
                Text("结果报告：成功 ${r.okCount} 首 · 失败 ${r.failed} 首 · 跳过 ${r.skipped.size} 首", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                r.rows.take(30).forEach { row ->
                    Text("${row.title}：${if (row.ok) "成功" else "未写"} · ${row.message}", style = MaterialTheme.typography.labelSmall, color = if (row.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                }
                r.skipped.take(10).forEach { Text("跳过 · $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
            }
            state.undoReport?.let { r ->
                Spacer(Modifier.height(6.dp))
                Text("撤销结果：恢复 ${r.okCount} 首 · 失败 ${r.failed} 首", style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("撤销最近一次批量", onUndo, style = PillStyle.OUTLINED, enabled = state.canUndo, height = 40.dp)
                PillButton("关闭", onDismiss, height = 40.dp)
            }
            Spacer(Modifier.height(18.dp))
        }
    }
}
