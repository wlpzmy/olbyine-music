package com.olbyine.music.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.media.MediaExtractor
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * 本地歌曲的存储定位与系统授权写入。
 *
 * Android 分区存储下，/Music 里不是本 App 创建的文件即使能读到，也不能直接按路径写、也不能
 * 在目标目录创建临时文件做原子替换。因此这里把写入拆成两条路：
 *  1. App 自己创建/确实可直写的文件：继续走 AudioFileTagWriter 的同目录原子替换快路径；
 *  2. 直写被拒的文件：优先 MediaStore.createWriteRequest 对单首歌曲的 MediaStore URI 申请写权限，
 *     用户允许后通过 ContentResolver 流式截断重写；无法拿到 MediaStore URI 时回退到 SAF
 *     OpenDocumentTree 选择包含该歌曲的文件夹并持久化读写授权。全程不请求“所有文件访问权限”。
 */
data class LocalAudioFile(
    /** 能定位到的本地真实路径；分区存储下可能拿不到或不可直写，但仍可能经由系统授权写入。 */
    val file: File?,
    /** 曲库里保存的原始 URI（file:// 或 SAF content://）。 */
    val originalUri: Uri?,
    /** 系统媒体库中该歌曲的音频条目 URI，用于 MediaStore.createWriteRequest。 */
    val mediaUri: Uri?,
    /** SAF 文档 ID（如 primary:Music/xxx.flac），用于把用户新授权的文件夹映射回这首歌。 */
    val safDocumentId: String?,
    /** 原 URI 所属的 SAF tree URI（如之前通过文件夹导入的），可作文件选择器的初始位置。 */
    val safTreeUri: Uri?,
    val displayPath: String,
    val displayName: String,
    /** 直接按路径写 + 同目录原子替换是否可用。 */
    val directWritable: Boolean,
    val reason: String? = null,
    /** 需要 READ_MEDIA_AUDIO（或旧系统 READ_EXTERNAL_STORAGE）才能查询 MediaStore 条目 URI。 */
    val requiresMediaReadPermission: Boolean = false,
)

data class UriTransferResult(
    val success: Boolean,
    val message: String = "",
    /** 是否已经打开输出流并截断/写过内容；false 表示在改动原文件之前就失败了。 */
    val modified: Boolean = false,
)

object LocalFileTagStorage {
    private const val TAG_WRITE_DIR = "tag-write"

    fun resolve(context: Context, uriText: String): LocalAudioFile {
        val uri = runCatching { Uri.parse(uriText) }.getOrNull()
            ?: return LocalAudioFile(null, null, null, null, null, uriText, "", false, "歌曲地址无效，无法定位本地文件")
        if (uri.scheme == "file") {
            val path = uri.path ?: return LocalAudioFile(null, uri, null, null, null, uriText, "", false, "无法读取文件路径")
            val file = File(path)
            val displayName = file.name
            if (!file.exists() || !file.isFile) {
                return LocalAudioFile(file, uri, null, null, null, path, displayName, false, "本地文件不存在或已被移除，无法写入")
            }
            return buildEntry(context, uri, file, path, displayName)
        }
        if (uri.scheme != "content") {
            return LocalAudioFile(null, uri, null, null, null, uriText, "", false, "这不是本地文件（在线/流媒体歌曲不支持写入文件标签）")
        }

        val resolver = context.contentResolver
        var displayName = ""
        var path: String? = null
        var size = -1L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIndex >= 0) displayName = cursor.getString(nameIndex).orEmpty()
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                }
            }
        }
        // MediaStore 的 _data 列在有读取媒体权限/所有文件访问权限时可取到真实路径
        runCatching {
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) path = cursor.getString(0)
            }
        }
        val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
        val treeUri = deriveTreeUri(uri)
        if (path.isNullOrBlank()) path = documentPath(context, uri)
        val file = path?.takeIf(String::isNotBlank)?.let(::File)
        if (displayName.isBlank()) displayName = file?.name ?: docId?.substringAfterLast('/')?.substringAfterLast(':').orEmpty()
        val mediaOnly = uri.authority == "media" || uri.authority?.startsWith("media.") == true
        if (file == null && !mediaOnly && docId == null) {
            return LocalAudioFile(
                null,
                uri,
                null,
                null,
                treeUri,
                displayName.ifBlank { uriText },
                displayName,
                false,
                "该歌曲由系统文档提供器托管，拿不到路径或文档授权信息；未改动原文件。",
            )
        }
        return buildEntry(
            context = context,
            originalUri = uri,
            file = file,
            displayPath = path ?: displayName.ifBlank { uriText },
            displayName = displayName,
            safDocumentId = docId,
            safTreeUri = treeUri,
            knownSize = size,
            mediaOnly = mediaOnly,
        )
    }

    private fun buildEntry(
        context: Context,
        originalUri: Uri,
        file: File?,
        displayPath: String,
        displayName: String,
        directMediaUri: Uri? = null,
        safDocumentId: String? = null,
        safTreeUri: Uri? = null,
        knownSize: Long = -1L,
        mediaOnly: Boolean = false,
    ): LocalAudioFile {
        var mediaUri = directMediaUri
        if (mediaUri == null && mediaOnly) mediaUri = originalUri
        // `audio:123` 是系统“媒体文档提供器”的文档 ID，可直接还原成 MediaStore 音频条目 URI
        if (mediaUri == null) {
            val audioId = safDocumentId?.takeIf { it.startsWith("audio:") }?.removePrefix("audio:")?.toLongOrNull()
            if (audioId != null) {
                mediaUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, audioId)
            }
        }
        // MediaStore.createWriteRequest 从 Android 11 (API 30) 起提供；旧系统直接走可写路径或 SAF。
        if (mediaUri == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (file != null || displayName.isNotBlank()) {
                mediaUri = findMediaStoreUri(context, file, displayName, knownSize)
            }
        }
        val requiresPermission = mediaUri == null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            !hasAudioReadPermission(context)
        val directWritable = file != null && file.isFile && file.canWrite() &&
            (file.parentFile?.canWrite() == true)
        val reason = when {
            file == null && mediaUri == null && safDocumentId == null ->
                "无法定位本地文件或系统授权信息，无法写入；原文件未改动"
            file != null && !file.exists() && mediaUri == null && safDocumentId == null ->
                "本地文件不存在或已被移除，无法写入"
            else -> null
        }
        return LocalAudioFile(
            file = file,
            originalUri = originalUri,
            mediaUri = mediaUri,
            safDocumentId = safDocumentId,
            safTreeUri = safTreeUri,
            displayPath = displayPath,
            displayName = displayName,
            directWritable = directWritable,
            reason = reason,
            requiresMediaReadPermission = requiresPermission,
        )
    }

    private fun isMediaAuthority(uri: Uri): Boolean =
        uri.authority == "media" || uri.authority?.startsWith("media.") == true

    fun audioReadPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    fun hasAudioReadPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, audioReadPermission()) == PackageManager.PERMISSION_GRANTED

    private fun findMediaStoreUri(
        context: Context,
        file: File?,
        displayName: String,
        knownSize: Long,
    ): Uri? {
        val volumes = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                buildList {
                    add(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    MediaStore.getExternalVolumeNames(context).forEach { if (it != MediaStore.VOLUME_EXTERNAL_PRIMARY) add(it) }
                }
            } else {
                listOf(MediaStore.VOLUME_EXTERNAL)
            }
        }.getOrDefault(listOf(MediaStore.VOLUME_EXTERNAL))
        val path = file?.absolutePath
        val size = knownSize.takeIf { it >= 0 } ?: runCatching { file?.length() }.getOrNull()?.takeIf { it >= 0 }
        val resolver = context.contentResolver
        // 1) 先按 _data 精确匹配
        if (path != null) {
            volumes.forEach { volume ->
                val collection = MediaStore.Audio.Media.getContentUri(volume)
                val found = runCatching {
                    resolver.query(
                        collection,
                        arrayOf(MediaStore.Audio.Media._ID),
                        "${MediaStore.Audio.Media.DATA} = ?",
                        arrayOf(path),
                        null,
                    )?.use { cursor -> if (cursor.moveToFirst()) ContentUris.withAppendedId(collection, cursor.getLong(0)) else null }
                }.getOrNull()
                if (found != null) return found
            }
        }
        if (displayName.isBlank()) return null
        // 2) 再按文件名 + 大小匹配（避免同名不同歌误选）
        volumes.forEach { volume ->
            val collection = MediaStore.Audio.Media.getContentUri(volume)
            val found = runCatching {
                val selection: String
                val args: Array<String>
                if (size != null && size > 0) {
                    selection = "${MediaStore.Audio.Media.DISPLAY_NAME} = ? AND ${MediaStore.Audio.Media.SIZE} = ?"
                    args = arrayOf(displayName, size.toString())
                } else {
                    selection = "${MediaStore.Audio.Media.DISPLAY_NAME} = ?"
                    args = arrayOf(displayName)
                }
                resolver.query(collection, arrayOf(MediaStore.Audio.Media._ID), selection, args, null)?.use { cursor ->
                    if (cursor.moveToFirst()) ContentUris.withAppendedId(collection, cursor.getLong(0)) else null
                }
            }.getOrNull()
            if (found != null) return found
        }
        return null
    }

    private fun documentPath(context: Context, uri: Uri): String? {
        val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
        if (docId.startsWith("raw:")) return docId.removePrefix("raw:")
        val split = docId.indexOf(':')
        if (split <= 0) return null
        val volume = docId.substring(0, split)
        val relative = docId.substring(split + 1)
        return if (volume.equals("primary", ignoreCase = true)) {
            File(Environment.getExternalStorageDirectory(), relative).absolutePath
        } else {
            val candidate = File("/storage/$volume/$relative")
            if (candidate.exists()) candidate.absolutePath else {
                context.externalMediaDirs.firstOrNull { it != null }?.let { dir ->
                    val storageRoot = generateSequence(dir) { it.parentFile }.firstOrNull { it.name == "0" }?.parentFile
                    storageRoot?.let { File(it, "$volume/$relative").absolutePath }
                }
            }
        }
    }

    /** 从 tree/document 形式 URI 还原 tree URI，作为文件选择器初始目录。 */
    private fun deriveTreeUri(uri: Uri): Uri? {
        val treeId = uri.pathSegments?.let { segments ->
            val idx = segments.indexOf("tree")
            if (idx >= 0) segments.getOrNull(idx + 1) else null
        } ?: return null
        val authority = uri.authority ?: return null
        return Uri.Builder().scheme("content").authority(authority).appendPath("tree").appendPath(treeId).build()
    }

    /**
     * 优先从系统授权 URI 读取一份字节完全一致的工作副本到 App 私有目录；
     * 若真实路径可直接读则直接返回，避免额外复制。
     */
    fun readableSource(context: Context, local: LocalAudioFile, workDir: File): File? {
        val candidate = local.file
        if (candidate != null && candidate.exists() && candidate.isFile && runCatching {
                candidate.inputStream().use { it.read(ByteArray(1)) }
            }.isSuccess) {
            return candidate
        }
        val uri = listOf(local.originalUri, local.mediaUri).firstOrNull { it != null } ?: return null
        val name = local.displayName.ifBlank { "audio.bin" }
        val ext = name.substringAfterLast('.', "").let { if (it.isBlank() || it.length > 8) "bin" else it }
        val target = File(workDir, fileNameSafe("source-$name", ext))
        workDir.mkdirs()
        val ok = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output, 128 * 1024) }
            }
        }.isSuccess && target.length() > 0L
        return if (ok) target else null
    }

    private fun fileNameSafe(name: String, ext: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1F]"), "_").take(80)
        return if (cleaned.contains('.')) cleaned else "$cleaned.$ext"
    }

    /** 为确认页/写入前读标签创建一次性的 App 私有工作目录。 */
    fun createWorkDir(context: Context): File {
        val dir = File(File(context.filesDir, TAG_WRITE_DIR), UUID.randomUUID().toString())
        dir.mkdirs()
        return dir
    }

    fun cleanupWorkDir(dir: File?, keep: Boolean = false) {
        if (dir == null || keep) return
        runCatching { dir.deleteRecursively() }
    }

    fun sha256(file: File): String = file.inputStream().use { input ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(128 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n <= 0) break
            digest.update(buffer, 0, n)
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** 临时文件与授权后写回文件的解码校验：容器里必须能识别出音频轨道。 */
    fun isDecodable(context: Context, file: File): Boolean = runCatching {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            var hasAudio = false
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    hasAudio = true
                    break
                }
            }
            hasAudio && file.length() > 0L
        } finally {
            runCatching { extractor.release() }
        }
    }.getOrDefault(false)

    /** MediaStore.createWriteRequest：返回系统授权弹窗的 IntentSender；不支持时返回 null。 */
    fun createMediaStoreWriteRequest(context: Context, uri: Uri): IntentSender? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            MediaStore.createWriteRequest(context.contentResolver, listOf(uri)).intentSender
        }.onFailure {
            // 某些 ROM/URI 不接受 createWriteRequest（例如非 MediaStore 条目），交给 SAF 回退。
        }.getOrNull()
    }

    fun isMediaStoreItem(uri: Uri?): Boolean =
        uri != null && uri.scheme == "content" && isMediaAuthority(uri)

    /** 请求对选中文件夹的持久读写授权；成功返回 true。 */
    fun persistTreeWritePermission(context: Context, treeUri: Uri): Boolean = runCatching {
        context.contentResolver.takePersistableUriPermission(
            treeUri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        true
    }.getOrDefault(false)

    /**
     * 把“用户刚授权的文件夹 treeUri”映射到包含目标歌曲的 document URI。
     * 返回 null 表示所选文件夹不包含这首歌（或无法映射）。
     */
    fun resolveDocumentUriInTree(treeUri: Uri, local: LocalAudioFile): Uri? {
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return null
        val treeVolume = treeDocId.substringBefore(':', "")
        val treePath = treeDocId.substringAfter(':', "").trim('/')
        val candidates = ArrayList<String>()
        // 1) 原 SAF 文档 ID 最准确
        local.safDocumentId?.takeIf { it.isNotBlank() && it != treeDocId }?.let { candidates += it }
        // 2) 按真实路径 + 卷映射（file:// 或 MediaStore 路径）
        val file = local.file
        if (file != null) {
            val path = file.absolutePath
            val primaryRoot = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/') + "/"
            when {
                path.startsWith(primaryRoot) -> candidates += "primary:" + path.removePrefix(primaryRoot)
                path.startsWith("/storage/emulated/0/") -> candidates += "primary:" + path.removePrefix("/storage/emulated/0/")
                path.startsWith("/storage/") -> {
                    val rest = path.removePrefix("/storage/")
                    val vol = rest.substringBefore('/')
                    val rel = rest.substringAfter('/', "")
                    if (rel.isNotEmpty()) candidates += "$vol:$rel"
                }
            }
        }
        val chosen = candidates.firstOrNull { docId ->
            val volume = docId.substringBefore(':', "")
            val rel = docId.substringAfter(':', "").trim('/')
            val volumeMatches = treeVolume.isBlank() || volume == treeVolume
            val insideTree = treePath.isBlank() || rel == treePath || rel.startsWith("$treePath/")
            volumeMatches && insideTree
        } ?: return null
        return runCatching { DocumentsContract.buildDocumentUriUsingTree(treeUri, chosen) }.getOrNull()
    }

    /** 通过 ContentResolver 把 source 完整流式截断重写到目标 URI；失败返回错误信息。 */
    fun writeBytesToUri(context: Context, uri: Uri, source: File): UriTransferResult {
        val cr = context.contentResolver
        // 首选可读写 fd：先 truncate(0) 再整段写入，最后 fsync
        var viaFdModified = false
        val viaFd = runCatching {
            val pfd = cr.openFileDescriptor(uri, "rw") ?: error("openFileDescriptor(rw) 返回空")
            pfd.use { descriptor ->
                val fd = descriptor.fileDescriptor
                FileOutputStream(fd).use { output ->
                    runCatching { output.channel.truncate(0L) }.onFailure { error("无法截断目标文件：${it.message}") }
                    viaFdModified = true
                    runCatching { output.channel.position(0L) }
                    source.inputStream().use { input -> input.copyTo(output, 128 * 1024) }
                    output.flush()
                    runCatching { fd.sync() }
                }
            }
        }
        if (viaFd.isSuccess) return UriTransferResult(true, modified = true)
        // 某些 provider 只接受 OutputStream 的 "wt" 模式（truncate + write）
        var viaStreamModified = false
        val viaStream = runCatching {
            val output = cr.openOutputStream(uri, "wt") ?: error("openOutputStream(wt) 返回空")
            viaStreamModified = true
            output.use {
                source.inputStream().use { input -> input.copyTo(it, 128 * 1024) }
                it.flush()
                runCatching { if (it is FileOutputStream) it.fd.sync() }
            }
        }
        return if (viaStream.isSuccess) {
            UriTransferResult(true, modified = true)
        } else {
            UriTransferResult(
                false,
                viaFd.exceptionOrNull()?.message ?: viaStream.exceptionOrNull()?.message ?: "无法打开目标文件输出流",
                viaFdModified || viaStreamModified,
            )
        }
    }

    /** 把写入后的授权 URI 复制一份到私有目录，用于读回字段/封面/歌词核对和解码校验。 */
    fun copyUriToFile(context: Context, uri: Uri, target: File): Boolean {
        target.parentFile?.mkdirs()
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output, 128 * 1024) }
            }
        }.isSuccess && target.length() > 0L
    }

    fun notifyMediaChanged(context: Context, uri: Uri) {
        runCatching { context.contentResolver.notifyChange(uri, null) }
    }

    fun scanMedia(context: Context, file: File?, onDone: (() -> Unit)? = null) {
        if (file == null) {
            onDone?.invoke()
            return
        }
        runCatching {
            MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), null) { _, _ -> onDone?.invoke() }
        }.onFailure { onDone?.invoke() }
    }
}