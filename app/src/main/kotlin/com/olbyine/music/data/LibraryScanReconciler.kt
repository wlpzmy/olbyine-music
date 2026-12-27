package com.olbyine.music.data

import java.io.File
import java.io.FileNotFoundException
import java.net.URLDecoder

/** 曲库对账时对单个本地文件是否存在的探测结果。 */
enum class ScanFileProbe { EXISTS, MISSING, UNKNOWN }

/** 某条本地曲库记录在扫描目录范围内的投影。 */
data class ScopedLibraryTrack(
    val id: String,
    val title: String,
    val uri: String,
    val volumeKey: String,
)

/**
 * 本地音乐扫描「增删对账」纯逻辑：
 * - 只移除确认 MISSING 的记录（删曲库记录，不删文件）；
 * - 存储卷不在 availableVolumes / 探测 UNKNOWN 时保留，避免卷临时不可用或权限收回时误删整库。
 */
object LibraryScanReconciler {
    /**
     * 判断曲库记录 URI 是否属于某次扫描的目录范围。
     * 普通 SAF 文档 id 以根 documentId 为前缀；DocumentsUI「下载」根目录
     * （com.android.providers.downloads.documents）的子文档是 MediaStore id（如 msf:17），
     * 不继承 "downloads" 前缀，同 tree URI 下的文档直接视为范围内。
     */
    fun isTrackInScope(trackUri: String, treeUriText: String, rootDocumentId: String): Boolean {
        val raw = trackUri.substringBefore("#cue=")
        val prefix = treeUriText.trimEnd('/') + "/document/"
        if (!raw.startsWith(prefix)) return false
        if (treeUriText.startsWith("content://com.android.providers.downloads.documents/tree/")) return true
        val encoded = raw.removePrefix(prefix)
        val decoded = runCatching {
            URLDecoder.decode(encoded.replace("+", "%2B"), "UTF-8")
        }.getOrDefault(encoded)
        val root = rootDocumentId.trimEnd('/')
        return decoded == root || decoded.startsWith("$root/")
    }
    /** DocumentsProvider 对已删除文档会抛 FileNotFoundException，可能被 ContentResolver 包成 IllegalStateException("java.io.FileNotFoundException: No item at ...")。 */
    fun isMissingDocumentError(error: Throwable?): Boolean {
        var current = error
        var depth = 0
        while (current != null && depth < 8) {
            if (current is FileNotFoundException) return true
            val message = current.message.orEmpty()
            if (message.contains("FileNotFoundException") && (message.contains("No item") || message.contains("not found") || message.contains("No such") || message.contains("Failed"))) return true
            current = current.cause
            depth++
        }
        return false
    }

    /** 比较扫描清单与曲库记录用的稳定键：去掉 cue 片段，保留原始编码。 */
    fun mediaUriKey(uri: String): String = uri.substringBefore("#cue=")

    data class Plan(
        val removeIds: List<String>,
        val keptIds: List<String>,
        val skippedUnknown: Int,
        val skippedUnavailableVolume: Int,
    ) {
        val removedCount: Int get() = removeIds.size
        val keptCount: Int get() = keptIds.size
    }

    fun plan(
        tracks: List<ScopedLibraryTrack>,
        availableVolumes: Set<String>,
        listedExistingUris: Set<String>? = null,
        probe: (String) -> ScanFileProbe,
    ): Plan {
        val remove = mutableListOf<String>()
        val keep = mutableListOf<String>()
        var unknown = 0
        var unavailable = 0
        tracks.forEach { track ->
            if (track.volumeKey !in availableVolumes) {
                unavailable++
                keep += track.id
                return@forEach
            }
            // 只要本次扫描完整列出了该范围的目录内容，清单就是权威：曲库记录的文件不在清单里 → 已删除/移走。
            // 不再逐条 query 已删文档（部分真机 DocumentsProvider 对已删文档抛非标准异常/空 cursor，会被误判为 UNKNOWN）。
            if (listedExistingUris != null) {
                if (mediaUriKey(track.uri) in listedExistingUris) keep += track.id else remove += track.id
                return@forEach
            }
            when (probe(track.uri)) {
                ScanFileProbe.MISSING -> remove += track.id
                ScanFileProbe.EXISTS -> keep += track.id
                ScanFileProbe.UNKNOWN -> {
                    unknown++
                    keep += track.id
                }
            }
        }
        return Plan(remove, keep, unknown, unavailable)
    }
}

/** 本地存储卷可用性检查（主卷 / 存储卡卷）；不可用或未挂载时返回 false，不参与删除对账。 */
internal object StorageVolumeCheck {
    fun volumeKeyOf(treeDocumentId: String, authority: String? = null): String {
        // DocumentsUI 的「下载」根目录由 downloads provider 提供：documentId 是 "downloads"（没有卷前缀），实际位于主存储。
        if (authority == "com.android.providers.downloads.documents") return "primary"
        val key = treeDocumentId.substringBefore(':').ifBlank { "primary" }
        return if (key == "downloads") "primary" else key
    }

    fun isAvailable(volumeKey: String): Boolean = isAvailable(volumeKey, null)

    fun isAvailable(volumeKey: String, context: android.content.Context?): Boolean {
        if (volumeKey == "primary") {
            // 以系统挂载状态为准：Android 10+ 分区存储下，未授 READ_EXTERNAL_STORAGE 的 app 对
            // /storage/emulated/0 调 listFiles() 会返回 null，不能据此把可用主卷误判为不可用（文件夹本身走 SAF 授权读取）。
            val state = runCatching { android.os.Environment.getExternalStorageState() }.getOrDefault("")
            return state == android.os.Environment.MEDIA_MOUNTED || state == android.os.Environment.MEDIA_MOUNTED_READ_ONLY
        }
        // 可移动卷（SD 卡/U 盘等）用 StorageManager 的挂载状态判断，不依赖 File.listFiles() 权限（分区存储下可能被拒）。
        if (context != null) {
            val viaSystem = runCatching {
                val sm = context.getSystemService(android.content.Context.STORAGE_SERVICE) as? android.os.storage.StorageManager
                val volume = sm?.storageVolumes?.firstOrNull { v ->
                    v.uuid?.equals(volumeKey, ignoreCase = true) == true ||
                        runCatching { v.getDescription(context) }.getOrNull()?.contains(volumeKey, ignoreCase = true) == true
                }
                volume?.state?.let { it == android.os.Environment.MEDIA_MOUNTED || it == android.os.Environment.MEDIA_MOUNTED_READ_ONLY }
            }.getOrNull()
            if (viaSystem != null) return viaSystem
        }
        val root = File("/storage", volumeKey)
        return root.exists() && root.canRead() && root.listFiles() != null
    }
}
