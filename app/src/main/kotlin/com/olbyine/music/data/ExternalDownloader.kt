package com.olbyine.music.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.util.Locale

/** 一个能接收 HTTP 链接的应用（安装时查询 PackageManager，不申请 QUERY_ALL_PACKAGES）。 */
data class DownloaderApp(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap?,
    val browserLike: Boolean,
)

/**
 * 外部下载工具发现与唤醒。
 *
 * 筛选口径：只查能处理 http/https ACTION_VIEW 的应用，以及带下载器特征名且支持 text/plain ACTION_SEND 的应用；
 * 排除本应用自身。浏览器类应用排在列表末尾（仍可手动选择），不把聊天/邮件等 SEND 应用无差别列出来。
 */
object ExternalDownloader {
    private val DOWNLOADER_HINTS = listOf(
        "mdm", "idm", "1dm", "adm", "aria", "download", "下载", "迅雷", "thunder", "xunlei",
        "qbittorrent", "motrix", "utorrent", "transmission", "fdm", "getflv", "video download",
    )
    private val BROWSER_HINTS = listOf(
        "browser", "chrome", "firefox", "edge", "opera", "brave", "vivaldi", "samsung internet",
        "uc browser", "quark", "夸克", "浏览器", "via", "yandex", "360", "搜狗",
    )

    private fun labelMatches(label: String, packageName: String, hints: List<String>): Boolean {
        val text = (label + " " + packageName).lowercase(Locale.ROOT)
        return hints.any { text.contains(it) }
    }

    @JvmStatic
    fun isBrowserLike(label: String, packageName: String): Boolean = labelMatches(label, packageName, BROWSER_HINTS)

    @JvmStatic
    fun priority(label: String, packageName: String): Int {
        val text = (label + " " + packageName).lowercase(Locale.ROOT)
        return when {
            listOf("mdm", "idm", "1dm").any { text.contains(it) } -> 100
            listOf("adm", "aria", "download", "下载", "迅雷", "thunder", "xunlei").any { text.contains(it) } -> 80
            listOf("qbittorrent", "motrix", "fdm", "transmission", "utorrent").any { text.contains(it) } -> 70
            else -> 0
        }
    }

    @JvmStatic
    fun candidates(context: Context): List<DownloaderApp> {
        val pm = context.packageManager
        val own = context.packageName
        val infoByPackage = LinkedHashMap<String, Triple<String, Int, Boolean>>() // pkg -> (label, priority, browser)

        fun record(pkg: String, activityInfo: android.content.pm.ResolveInfo) {
            if (pkg.isBlank() || pkg == own || infoByPackage.containsKey(pkg)) return
            val appInfo = activityInfo.activityInfo?.applicationInfo ?: return
            val label = runCatching { appInfo.loadLabel(pm).toString().trim() }.getOrNull()
                ?.ifBlank { null } ?: pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
            infoByPackage[pkg] = Triple(label, priority(label, pkg), isBrowserLike(label, pkg))
        }

        // 1) 能处理 http/https 链接的 VIEW 应用（下载器、浏览器等）
        listOf("https", "http").forEach { scheme ->
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("$scheme://example.com/song.flac")).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
            }
            val resolved = runCatching {
                pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }.getOrDefault(emptyList())
            resolved.forEach { record(it.activityInfo?.packageName.orEmpty(), it) }
        }

        // 2) 仅通过 ACTION_SEND text/plain 收链接的下载器（必须有下载器特征名，避免把聊天/邮件应用列出来）
        val sendIntent = Intent(Intent.ACTION_SEND).apply { type = "text/plain" }
        val sendResolved = runCatching {
            pm.queryIntentActivities(sendIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }.getOrDefault(emptyList())
        sendResolved.forEach { info ->
            val pkg = info.activityInfo?.packageName.orEmpty()
            if (pkg.isBlank() || pkg == own || infoByPackage.containsKey(pkg)) return@forEach
            val appInfo = info.activityInfo?.applicationInfo ?: return@forEach
            val label = runCatching { appInfo.loadLabel(pm).toString().trim() }.getOrNull().orEmpty()
            if (labelMatches(label, pkg, DOWNLOADER_HINTS)) record(pkg, info)
        }

        return infoByPackage.map { (pkg, meta) ->
            val appInfo = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
            val icon = appInfo?.let { runCatching { drawableToImageBitmap(it.loadIcon(pm)) }.getOrNull() }
            DownloaderApp(
                packageName = pkg,
                label = meta.first,
                icon = icon,
                browserLike = meta.third,
            ) to meta.second
        }.sortedWith(
            compareBy<Pair<DownloaderApp, Int>> { if (it.first.browserLike) 1 else 0 }
                .thenByDescending { it.second }
                .thenBy { it.first.label.lowercase(Locale.ROOT) },
        ).map { it.first }
    }

    private fun drawableToImageBitmap(drawable: Drawable): ImageBitmap? {
        val width = drawable.intrinsicWidth.takeIf { it > 0 }?.coerceAtMost(128) ?: 64
        val height = drawable.intrinsicHeight.takeIf { it > 0 }?.coerceAtMost(128) ?: 64
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap.asImageBitmap()
    }

    @JvmStatic
    fun isInstalled(context: Context, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return runCatching { context.packageManager.getApplicationInfo(packageName, 0) }.isSuccess
    }

    @JvmStatic
    fun labelOf(context: Context, packageName: String): String {
        if (packageName.isBlank()) return ""
        return runCatching {
            val pm = context.packageManager
            pm.getApplicationInfo(packageName, 0).loadLabel(pm).toString().trim()
        }.getOrNull().orEmpty()
    }

    private fun putFileNameExtras(intent: Intent, fileName: String, title: String) {
        if (fileName.isNotBlank()) {
            intent.putExtra(Intent.EXTRA_TITLE, fileName)
            intent.putExtra(Intent.EXTRA_SUBJECT, fileName)
            // 安卓没有官方「下载文件名」extra，下面两个是部分下载器会读取的通用字段；实际传了什么见交付说明
            intent.putExtra("android.intent.extra.download_filename", fileName)
            intent.putExtra("filename", fileName)
            intent.putExtra("suggested_filename", fileName)
            intent.putExtra("download_file_name", fileName)
            intent.putExtra("com.android.download.extra.FILE_NAME", fileName)
        }
        if (title.isNotBlank()) intent.putExtra("title", title)
    }

    /**
     * 用指定包名把直链交给外部下载器（不弹系统选择框）；失败返回明确原因，界面落回直链结果页。
     * 实际传参：优先 ACTION_VIEW + data=http(s) 直链 + CATEGORY_BROWSABLE + EXTRA_TITLE/EXTRA_SUBJECT/
     * android.intent.extra.download_filename/filename；若 VIEW 无处理者再退回 ACTION_SEND text/plain + EXTRA_TEXT。
     */
    @JvmStatic
    fun launch(context: Context, packageName: String, url: String, fileName: String, title: String): Result<Unit> {
        if (packageName.isBlank()) return Result.failure(IllegalStateException("还没有选择外部下载工具"))
        val pm = context.packageManager
        val appInfo = runCatching { pm.getApplicationInfo(packageName, 0) }.getOrNull()
            ?: return Result.failure(IllegalStateException("之前选择的下载工具已卸载或不可用，请重新选择"))
        val appLabel = runCatching { appInfo.loadLabel(pm).toString().trim() }.getOrNull()
            ?.ifBlank { null } ?: packageName

        var lastError: Throwable? = null
        val view = Intent(Intent.ACTION_VIEW).apply {
            setData(Uri.parse(url))
            addCategory(Intent.CATEGORY_BROWSABLE)
            setPackage(packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putFileNameExtras(this, fileName, title)
            if (fileName.isNotBlank()) clipData = ClipData.newUri(context.contentResolver, fileName, Uri.parse(url))
        }
        val viewResolved = runCatching {
            pm.queryIntentActivities(view, PackageManager.MATCH_DEFAULT_ONLY)
        }.getOrDefault(emptyList())
        if (viewResolved.isNotEmpty()) {
            val result = runCatching { context.startActivity(view) }
            if (result.isSuccess) return Result.success(Unit)
            lastError = result.exceptionOrNull()
        }

        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
            setPackage(packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putFileNameExtras(this, fileName, title)
            if (fileName.isNotBlank()) clipData = ClipData.newPlainText(fileName, url)
        }
        val sendResolved = runCatching {
            pm.queryIntentActivities(send, PackageManager.MATCH_DEFAULT_ONLY)
        }.getOrDefault(emptyList())
        if (sendResolved.isNotEmpty()) {
            val result = runCatching { context.startActivity(send) }
            if (result.isSuccess) return Result.success(Unit)
            lastError = result.exceptionOrNull() ?: lastError
        }
        val reason = lastError?.message?.takeIf { it.isNotBlank() }
            ?: "「$appLabel」拒绝接收链接或没有可处理 HTTP 直链的界面"
        return Result.failure(IllegalStateException("唤醒「$appLabel」失败：$reason"))
    }
}
