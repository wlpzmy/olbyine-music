package com.olbyine.music.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.olbyine.music.MainViewModel
import com.olbyine.music.data.BestLinkCandidate
import com.olbyine.music.data.BestLinkFormat
import com.olbyine.music.data.BestLinkSearchResult
import com.olbyine.music.data.DownloadMethod
import com.olbyine.music.data.ExternalDownloader
import java.util.Locale

/** 直链结果页、查找进度页、本地文件提示页、唤醒确认页与工具选择弹窗的统一宿主。 */
@Composable
internal fun BestLinkHost(viewModel: MainViewModel, downloadMethod: String) {
    val state by viewModel.bestLinkState.collectAsState()
    val picker by viewModel.toolPicker.collectAsState()
    val allSettings by viewModel.userSettings.collectAsState()
    val externalTagNotice by viewModel.externalTagNotice.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current

    when (val current = state) {
        is com.olbyine.music.BestLinkUiState.Idle -> Unit
        is com.olbyine.music.BestLinkUiState.Searching -> BestLinkSearchingDialog(
            title = current.title,
            progress = current.progress,
            preview = current.preview,
            onCancel = viewModel::cancelBestLinkLookup,
        )
        is com.olbyine.music.BestLinkUiState.Found -> BestLinkFoundDialog(
            result = current.result,
            notice = current.notice,
            externalTagNotice = externalTagNotice,
            onScanExternalTags = viewModel::scanPendingExternalTagsNow,
            showPickTool = DownloadMethod.normalize(downloadMethod) == DownloadMethod.EXTERNAL,
            onCopyUrl = { viewModel.copyBestUrl() },
            onCopyDownloader = { viewModel.copyBestToDownloader() },
            onShareExternal = { shareLink(context, current.result.best.url, "${current.result.title} - ${current.result.artist}") { viewModel.showMessage(it) } },
            onInAppDownload = viewModel::downloadCurrentBestLink,
            onPickTool = viewModel::openToolPickerForCurrentResult,
            onCopyAccelerated = { viewModel.copyAcceleratedLink() },
            onCopyAcceleratedDownloader = { viewModel.copyAcceleratedToDownloader() },
            onWakeAccelerated = viewModel::launchAcceleratedDownloader,
            onCopyCandidate = viewModel::copyCandidateUrl,
            onClose = viewModel::dismissBestLink,
        )
        is com.olbyine.music.BestLinkUiState.ConfirmWake -> BestLinkConfirmWakeDialog(
            result = current.result,
            appLabel = current.appLabel,
            onCopyDownloader = viewModel::copyBestToDownloader,
            onInAppDownload = viewModel::downloadCurrentBestLink,
            onWakeAnyway = viewModel::confirmWakeWithHeaders,
            onClose = viewModel::dismissBestLink,
        )
        is com.olbyine.music.BestLinkUiState.LocalFile -> LocalFileDownloadDialog(
            title = current.title,
            artist = current.artist,
            path = current.path,
            onCopyPath = { viewModel.copyLocalPath(current.path) },
            onClose = viewModel::dismissBestLink,
        )
        is com.olbyine.music.BestLinkUiState.Failed -> BestLinkFailedDialog(
            title = current.title,
            message = current.message,
            onRetry = viewModel::retryBestLink,
            onClose = viewModel::dismissBestLink,
        )
    }

    picker?.let { prompt ->
        val selected = allSettings.externalDownloaderPackage
        DownloaderPickerDialog(
            title = prompt.title,
            message = prompt.message,
            selectedPackage = selected,
            onPick = { app -> viewModel.chooseExternalDownloaderFromPrompt(app.packageName, app.label) },
            onClear = { viewModel.clearExternalDownloader() },
            onCancel = viewModel::cancelToolPick,
        )
    }
}

@Composable
private fun BestLinkSearchingDialog(title: String, progress: String, preview: List<String>, onCancel: () -> Unit) {
    OlbyineDialog(
        onDismissRequest = {},
        title = "正在寻找最佳音质",
        confirmButton = { GlassTextButton(onClick = onCancel) { Text("取消查找") } },
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(
                "「$title」",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                progress,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (preview.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                preview.forEach { line ->
                    Text(
                        line,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "正在跨所有已启用音源支持的平台并发查找，逐档解析并小请求验活；单个平台超时会跳过并继续，不会下载整首歌。可随时取消。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BestLinkFoundDialog(
    result: BestLinkSearchResult,
    notice: String?,
    externalTagNotice: String,
    onScanExternalTags: () -> Unit,
    showPickTool: Boolean,
    onCopyUrl: () -> Boolean,
    onCopyDownloader: () -> Boolean,
    onShareExternal: () -> Unit,
    onInAppDownload: () -> Unit,
    onPickTool: () -> Unit,
    onCopyAccelerated: () -> Boolean,
    onCopyAcceleratedDownloader: () -> Boolean,
    onWakeAccelerated: () -> Unit,
    onCopyCandidate: (String) -> Unit,
    onClose: () -> Unit,
) {
    val best = result.best
    val needsHeaders = BestLinkFormat.needsHeaders(best)
    val fastestUrl = (listOf(best) + result.otherCandidates)
        .filter { it.speedBytesPerSec > 0L }
        .maxByOrNull { it.speedBytesPerSec }?.url.orEmpty()
    OlbyineDialog(
        onDismissRequest = onClose,
        title = "最佳音质直链",
        confirmButton = { GlassTextButton(onClick = onClose) { Text("关闭") } },
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "${result.title} - ${result.artist}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!notice.isNullOrBlank()) {
                NoticeBox(notice, warning = true)
            }
            InfoLine("最佳音质档位", BestLinkFormat.qualityLabel(best.level))
            InfoLine("来源平台", BestLinkFormat.platformLabel(best.platform) + " · " + best.origin)
            InfoLine("格式", best.format.uppercase(Locale.ROOT))
            if (best.sizeBytes > 0L) InfoLine("文件大小", BestLinkFormat.formatBytes(best.sizeBytes))
            val rate = BestLinkFormat.formatSampleRate(best.sampleRateHz)
            val bitrate = BestLinkFormat.formatBitrate(best.bitrateKbps)
            val audioSpec = listOf(rate, bitrate).filter { it.isNotBlank() }.joinToString(" · ")
            if (audioSpec.isNotBlank()) InfoLine("采样率 / 平均码率", audioSpec)
            val speed = BestLinkFormat.formatSpeed(best.speedBytesPerSec)
            InfoLine("最高档实测速度", if (speed.isNotBlank()) "$speed（256KB 小段 Range 测速，仅展示，不参与选链）" else "未测到（不支持 Range 或超时）")
            InfoLine(
                "多连接信息",
                if (best.rangeSupported == true) "支持 Range 分段；建议下载器开 ${best.connectionsHint} 线程、分段 4M（16-32 线程足够，更多只增加请求数）"
                else "未确认支持 Range，多线程可能无效；加速直链可代带请求头，但源站不支持 Range 时只能单连接转发，无法分段提速"
            )
            InfoLine("建议文件名", result.suggestedFileName)
            InfoLine("链接生成时间", BestLinkFormat.formatTime(result.generatedAt))
            if (result.platformCoverage.isNotEmpty()) {
                InfoLine("平台覆盖", BestLinkFormat.platformSummary(result))
                result.platformCoverage.forEach { cov ->
                    Text(
                        "· " + BestLinkFormat.coverageText(cov),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (result.platformBests.isNotEmpty()) {
                    Text("各平台最佳（至少无损为健康）", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    result.platformBests.forEach { pb ->
                        Text(
                            "· ${pb.label}：" + (pb.qualityLabel.ifBlank { "无直链" }) +
                                (if (pb.origin.isNotBlank()) " · 出自 ${pb.origin}" else "") +
                                (if (pb.sizeBytes > 0L) " · ${BestLinkFormat.formatBytes(pb.sizeBytes)}" else "") +
                                " · ${pb.note}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (pb.healthy) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            if (externalTagNotice.isNotBlank()) {
                NoticeBox(externalTagNotice, warning = false)
                PillButton(
                    text = "立即扫描补标签（本地）",
                    onClick = onScanExternalTags,
                    modifier = Modifier.fillMaxWidth(),
                    icon = Icons.Rounded.Cloud,
                    style = PillStyle.OUTLINED,
                    height = 38.dp,
                )
            }

            NoticeBox(
                "原始直链文件名由源站决定（可能是 obj-… 这类乱码），推荐用下方加速直链：文件名由 URL 路径末段 + Content-Disposition 双重下发。" +
                    "下载完成后补标签任务在手机本地自动补写，不经过 Worker。",
                warning = true,
            )
            if (needsHeaders) {
                NoticeBox(
                    "此链接需要请求头（${BestLinkFormat.headerNames(best)}）；直接粘贴给外部工具可能返回 403，请用「复制给下载器」或走加速直链（中继服务端代带请求头）。",
                    warning = true,
                )
            }

            Text(
                "直链（可长按选中）",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SelectionContainer {
                Text(
                    best.url,
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .padding(10.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                "直链可能随音源鉴权过期，过期后请重新点击歌曲下载生成新链接。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(4.dp))
            Text(
                "原始直链",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(
                    text = "复制直链",
                    onClick = { onCopyUrl() },
                    modifier = Modifier.weight(1f),
                    icon = Icons.Rounded.ContentCopy,
                    height = 40.dp,
                    horizontalPadding = 8.dp,
                )
                PillButton(
                    text = "用外部下载器打开/分享",
                    onClick = onShareExternal,
                    modifier = Modifier.weight(1f),
                    icon = Icons.Rounded.Share,
                    style = PillStyle.OUTLINED,
                    height = 40.dp,
                    horizontalPadding = 8.dp,
                )
            }
            PillButton(
                text = "复制给下载器（aria2 -x 16 -s 16）",
                onClick = { onCopyDownloader() },
                modifier = Modifier.fillMaxWidth(),
                icon = Icons.Rounded.ContentCopy,
                style = if (needsHeaders) PillStyle.FILLED else PillStyle.OUTLINED,
                height = 40.dp,
            )
            Text(
                "外部工具分段说明：aria2 用上面命令（-x 16 -s 16）；1DM/IDM 的 Intent 接口不支持传入线程数/分段大小，请在下载器设置里手动开多线程。1DM 不识别 Intent 建议文件名，原始直链可能显示源站 obj-…；加速直链由中继 Content-Disposition 下发建议文件名。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "加速直链（推荐）",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (result.relayUrl.isNotBlank()) {
                NoticeBox(
                    "经公子自有 Cloudflare Worker 流式中继：只听本机生成短时效签名直链，Range 透传、不存文件；源站请求头由中继在服务端带上，不暴露给下载器。" +
                        (if (result.relayHasHeaders) "此链需要请求头，已由中继代带。" else "") +
                        "建议下载器 16-32 线程、分段 4M；线程再多速度不涨，只多耗 Worker 请求额度（仍可正常下）。",
                    warning = false,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(
                        text = "复制加速直链",
                        onClick = { onCopyAccelerated() },
                        modifier = Modifier.weight(1f),
                        icon = Icons.Rounded.ContentCopy,
                        height = 40.dp,
                        horizontalPadding = 8.dp,
                    )
                    PillButton(
                        text = "唤醒下载器（加速）",
                        onClick = onWakeAccelerated,
                        modifier = Modifier.weight(1f),
                        icon = Icons.Rounded.OpenInNew,
                        style = PillStyle.OUTLINED,
                        height = 40.dp,
                        horizontalPadding = 8.dp,
                    )
                }
                PillButton(
                    text = "复制加速直链给下载器（aria2 -x 16 -s 16）",
                    onClick = { onCopyAcceleratedDownloader() },
                    modifier = Modifier.fillMaxWidth(),
                    icon = Icons.Rounded.ContentCopy,
                    height = 40.dp,
                )
            } else {
                Text(
                    "未配置加速中继。公子部署 Worker 后，在 设置 → 下载 → 加速中继 填入地址和密钥即可在此并列生成加速直链。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(
                    text = "仍用软件内下载",
                    onClick = onInAppDownload,
                    modifier = Modifier.weight(1f),
                    icon = Icons.Rounded.FileDownload,
                    style = PillStyle.TONAL,
                    height = 40.dp,
                    horizontalPadding = 8.dp,
                )
                if (showPickTool) {
                    PillButton(
                        text = "换下载工具",
                        onClick = onPickTool,
                        modifier = Modifier.weight(1f),
                        icon = Icons.Rounded.OpenInNew,
                        style = PillStyle.OUTLINED,
                        height = 40.dp,
                        horizontalPadding = 8.dp,
                    )
                }
            }

            if (result.otherCandidates.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "其他候选（按音质从高到低，最多列 ${BestLinkFormat.MAX_OTHER_CANDIDATES} 条；共 ${result.otherTotal} 条；速度仅展示不参与排序）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                result.otherCandidates.forEachIndexed { index, candidate ->
                    CandidateRow(index + 1, candidate, fastest = candidate.url == fastestUrl, onCopy = { onCopyCandidate(candidate.url) })
                }
                if (result.otherTotal > result.otherCandidates.size) {
                    Text(
                        "另有 ${result.otherTotal - result.otherCandidates.size} 条较低候选未展开。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun CandidateRow(index: Int, candidate: BestLinkCandidate, fastest: Boolean = false, onCopy: () -> Unit) {
    val meta = buildString {
        append(index + 1).append(". ")
        if (fastest) append("【实测最快】")
        append(BestLinkFormat.qualityLabel(candidate.level))
        append(" · ").append(BestLinkFormat.platformLabel(candidate.platform))
        append(" · ").append(candidate.origin)
        append(" · ").append(candidate.format.uppercase(Locale.ROOT))
        if (candidate.sizeBytes > 0L) append(" · ").append(BestLinkFormat.formatBytes(candidate.sizeBytes))
        val rate = BestLinkFormat.formatSampleRate(candidate.sampleRateHz)
        if (rate.isNotBlank()) append(" · ").append(rate)
        val bitrate = BestLinkFormat.formatBitrate(candidate.bitrateKbps)
        if (bitrate.isNotBlank()) append(" · ").append(bitrate)
        val speed = BestLinkFormat.formatSpeed(candidate.speedBytesPerSec)
        if (speed.isNotBlank()) append(" · 约 ").append(speed)
        if (BestLinkFormat.needsHeaders(candidate)) append(" · 需请求头")
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            meta,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        GlassTextButton(onClick = onCopy) { Text("复制直链", maxLines = 1) }
    }
}

@Composable
private fun BestLinkConfirmWakeDialog(
    result: BestLinkSearchResult,
    appLabel: String,
    onCopyDownloader: () -> Boolean,
    onInAppDownload: () -> Unit,
    onWakeAnyway: () -> Unit,
    onClose: () -> Unit,
) {
    val best = result.best
    OlbyineDialog(
        onDismissRequest = onClose,
        title = "此链接需要请求头",
        confirmButton = { GlassTextButton(onClick = onClose) { Text("关闭") } },
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            NoticeBox(
                "「${result.title}」的最佳直链需要请求头（${BestLinkFormat.headerNames(best)}）。直接唤醒「$appLabel」时，外部下载工具很可能拿不到完整请求头而返回 403 或下载失败。",
                warning = true,
            )
            InfoLine("建议优先", "复制给下载器（含直链与必需请求头的 curl 命令）")
            InfoLine("或", "仍用软件内下载（文件名格式、标签、封面、歌词照常）")
            PillButton(
                text = "复制给下载器",
                onClick = { onCopyDownloader() },
                modifier = Modifier.fillMaxWidth(),
                icon = Icons.Rounded.ContentCopy,
                height = 40.dp,
            )
            PillButton(
                text = "仍用软件内下载",
                onClick = onInAppDownload,
                modifier = Modifier.fillMaxWidth(),
                icon = Icons.Rounded.FileDownload,
                style = PillStyle.TONAL,
                height = 40.dp,
            )
            PillButton(
                text = "仍要唤醒「$appLabel」",
                onClick = onWakeAnyway,
                modifier = Modifier.fillMaxWidth(),
                icon = Icons.Rounded.Warning,
                style = PillStyle.OUTLINED,
                height = 40.dp,
            )
        }
    }
}

@Composable
private fun LocalFileDownloadDialog(
    title: String,
    artist: String,
    path: String,
    onCopyPath: () -> Unit,
    onClose: () -> Unit,
) {
    OlbyineDialog(
        onDismissRequest = onClose,
        title = "本地歌曲",
        confirmButton = { GlassTextButton(onClick = onClose) { Text("关闭") } },
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "$title - $artist",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            NoticeBox("这是手机里的本地文件，没有在线下载直链，不会生成假链接。可直接复制下面的文件路径。", warning = false)
            SelectionContainer {
                Text(
                    path,
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .padding(10.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            PillButton(
                text = "复制文件路径",
                onClick = onCopyPath,
                modifier = Modifier.fillMaxWidth(),
                icon = Icons.Rounded.FolderOpen,
                height = 40.dp,
            )
        }
    }
}

@Composable
private fun BestLinkFailedDialog(title: String, message: String, onRetry: () -> Unit, onClose: () -> Unit) {
    OlbyineDialog(
        onDismissRequest = onClose,
        title = "没有找到可用直链",
        confirmButton = { GlassTextButton(onClick = onClose) { Text("关闭") } },
        dismissButton = { GlassTextButton(onClick = onRetry) { Text("重试") } },
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "「$title」",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            NoticeBox(message, warning = true)
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    if (value.isBlank()) return
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            label,
            Modifier.width(112.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun NoticeBox(text: String, warning: Boolean) {
    val bg = if (warning) MaterialTheme.colorScheme.errorContainer.copy(alpha = .72f)
    else MaterialTheme.colorScheme.secondaryContainer.copy(alpha = .72f)
    val fg = if (warning) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(bg).padding(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (warning) {
            Icon(Icons.Rounded.Warning, null, Modifier.size(18.dp), tint = fg)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.bodySmall, color = fg)
    }
}

private fun shareLink(context: Context, url: String, title: String, onFailure: (String) -> Unit) {
    runCatching {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TITLE, title)
        }
        context.startActivity(Intent.createChooser(intent, "选择下载器或分享方式").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { onFailure("无法唤起系统分享：${it.message ?: "没有可用应用"}") }
}

/** 列出能接收链接的已安装应用（图标 + 应用名），选中即保存；支持重选与清除。 */
@Composable
internal fun DownloaderPickerDialog(
    title: String,
    message: String,
    selectedPackage: String,
    onPick: (com.olbyine.music.data.DownloaderApp) -> Unit,
    onClear: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val apps = remember(context, selectedPackage) { ExternalDownloader.candidates(context) }
    OlbyineDialog(
        onDismissRequest = onCancel,
        title = title.ifBlank { "选择下载工具" },
        confirmButton = { GlassTextButton(onClick = onCancel) { Text("取消") } },
        dismissButton = if (selectedPackage.isNotBlank()) {
            { GlassTextButton(onClick = onClear) { Text("清除选择") } }
        } else null,
    ) {
        Column(Modifier.fillMaxWidth()) {
            if (message.isNotBlank()) {
                Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
            }
            if (apps.isEmpty()) {
                NoticeBox("没有发现已安装且能接收 HTTP 链接的应用。请先安装下载工具，再回来重试。", warning = true)
            } else {
                Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    apps.forEach { app ->
                        val selected = app.packageName == selectedPackage
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primary.copy(alpha = .10f) else Color.Transparent,
                                )
                                .clickable { onPick(app) }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (app.icon != null) {
                                Image(
                                    bitmap = app.icon,
                                    contentDescription = app.label,
                                    modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)),
                                )
                            } else {
                                Box(
                                    Modifier.size(36.dp).clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Rounded.FileDownload, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    app.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    if (app.browserLike) "浏览器 / 可接收链接（已排在下载器之后）" else app.packageName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (selected) {
                                Icon(Icons.Rounded.CheckCircle, "当前选择", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}
