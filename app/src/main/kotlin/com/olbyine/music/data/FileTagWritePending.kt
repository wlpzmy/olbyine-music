package com.olbyine.music.data

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 一次待完成的本地文件标签写入任务。
 * 全部字段可序列化到 App 私有 filesDir，用于授权 Activity 返回、页面重组或进程被回收后的恢复续写。
 */
data class PendingFileTagWrite(
    val id: String,
    val trackId: String,
    val trackTitle: String,
    val trackUri: String,
    val displayPath: String,
    val displayName: String,
    val format: String,
    val values: AudioFileTagValues,
    val options: AudioFileTagWriteOptions,
    val old: AudioFileTagSnapshot,
    val workDirPath: String,
    val sourceFilePath: String,
    val tempFilePath: String,
    val backupFilePath: String,
    val sourceDigest: String,
    val tempDigest: String,
    val authKind: String? = null,
    val mediaUri: String? = null,
    val safDocumentId: String? = null,
    val safTreeUri: String? = null,
    val stage: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

class FileTagWritePendingStore(rootDir: File) {
    val rootDir: File = rootDir
    private val pendingDir = File(rootDir, "pending")
    val stateFile = File(pendingDir, "state.bin")
    val logFile = File(rootDir, "last_write.log")

    @Synchronized
    fun save(pending: PendingFileTagWrite): Boolean = runCatching {
        pendingDir.mkdirs()
        val tmp = File(pendingDir, "state.bin.tmp")
        FileOutputStream(tmp).use { stream ->
            DataOutputStream(stream).use { out -> writePending(out, pending) }
            runCatching { stream.fd.sync() }
        }
        val moved = runCatching {
            java.nio.file.Files.move(
                tmp.toPath(),
                stateFile.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            )
            true
        }.getOrElse {
            runCatching {
                if (stateFile.exists()) stateFile.delete()
                tmp.renameTo(stateFile) || run {
                    tmp.copyTo(stateFile, overwrite = true)
                    tmp.delete()
                    true
                }
            }.getOrDefault(false)
        }
        moved && stateFile.exists() && stateFile.length() > 0L
    }.getOrDefault(false)

    @Synchronized
    fun load(): PendingFileTagWrite? = runCatching {
        if (!stateFile.exists() || stateFile.length() == 0L) return null
        DataInputStream(stateFile.inputStream().buffered()).use { input -> readPending(input) }
    }.onFailure {
        // 损坏的状态文件不阻塞主流程，读取失败按无待写任务处理，原始媒体文件不会被动到。
    }.getOrNull()

    @Synchronized
    fun clear() {
        runCatching { if (stateFile.exists()) stateFile.delete() }
        runCatching { File(pendingDir, "state.bin.tmp").delete() }
    }

    private fun writePending(out: DataOutputStream, pending: PendingFileTagWrite) {
        out.writeInt(STATE_VERSION)
        out.writeText(pending.id)
        out.writeText(pending.trackId)
        out.writeText(pending.trackTitle)
        out.writeText(pending.trackUri)
        out.writeText(pending.displayPath)
        out.writeText(pending.displayName)
        out.writeText(pending.format)
        out.writeText(pending.workDirPath)
        out.writeText(pending.sourceFilePath)
        out.writeText(pending.tempFilePath)
        out.writeText(pending.backupFilePath)
        out.writeText(pending.sourceDigest)
        out.writeText(pending.tempDigest)
        out.writeText(pending.authKind)
        out.writeText(pending.mediaUri)
        out.writeText(pending.safDocumentId)
        out.writeText(pending.safTreeUri)
        out.writeText(pending.stage)
        out.writeLong(pending.createdAt)
        // values
        out.writeText(pending.values.title)
        out.writeText(pending.values.artist)
        out.writeText(pending.values.album)
        out.writeText(pending.values.albumArtist)
        out.writeInt(pending.values.trackNumber)
        out.writeInt(pending.values.year)
        out.writeByteArray(pending.values.cover)
        out.writeText(pending.values.lyrics)
        // options
        out.writeBoolean(pending.options.writeText)
        out.writeBoolean(pending.options.writeCover)
        out.writeBoolean(pending.options.writeLyrics)
        out.writeBoolean(pending.options.overwriteTags)
        out.writeBoolean(pending.options.overwriteCover)
        out.writeBoolean(pending.options.overwriteLyrics)
        // old snapshot
        val old = pending.old
        out.writeText(old.format)
        out.writeBoolean(old.supported)
        out.writeText(old.title)
        out.writeText(old.artist)
        out.writeText(old.album)
        out.writeText(old.albumArtist)
        out.writeInt(old.trackNumber)
        out.writeInt(old.year)
        out.writeInt(old.coverBytes)
        out.writeText(old.coverMime)
        out.writeText(old.coverDigest)
        out.writeText(old.lyrics)
        out.writeBoolean(old.timedLyrics)
    }

    private fun readPending(input: DataInputStream): PendingFileTagWrite {
        val version = input.readInt()
        require(version == STATE_VERSION) { "unsupported pending state version $version" }
        val id = input.readText().orEmpty()
        val trackId = input.readText().orEmpty()
        val trackTitle = input.readText().orEmpty()
        val trackUri = input.readText().orEmpty()
        val displayPath = input.readText().orEmpty()
        val displayName = input.readText().orEmpty()
        val format = input.readText().orEmpty()
        val workDirPath = input.readText().orEmpty()
        val sourceFilePath = input.readText().orEmpty()
        val tempFilePath = input.readText().orEmpty()
        val backupFilePath = input.readText().orEmpty()
        val sourceDigest = input.readText().orEmpty()
        val tempDigest = input.readText().orEmpty()
        val authKind = input.readText()
        val mediaUri = input.readText()
        val safDocumentId = input.readText()
        val safTreeUri = input.readText()
        val stage = input.readText().orEmpty()
        val createdAt = input.readLong()
        val values = AudioFileTagValues(
            title = input.readText().orEmpty(),
            artist = input.readText().orEmpty(),
            album = input.readText().orEmpty(),
            albumArtist = input.readText().orEmpty(),
            trackNumber = input.readInt(),
            year = input.readInt(),
            cover = input.readByteArray(),
            lyrics = input.readText().orEmpty(),
        )
        val options = AudioFileTagWriteOptions(
            writeText = input.readBoolean(),
            writeCover = input.readBoolean(),
            writeLyrics = input.readBoolean(),
            overwriteTags = input.readBoolean(),
            overwriteCover = input.readBoolean(),
            overwriteLyrics = input.readBoolean(),
        )
        val old = AudioFileTagSnapshot(
            format = input.readText().orEmpty(),
            supported = input.readBoolean(),
            title = input.readText().orEmpty(),
            artist = input.readText().orEmpty(),
            album = input.readText().orEmpty(),
            albumArtist = input.readText().orEmpty(),
            trackNumber = input.readInt(),
            year = input.readInt(),
            coverBytes = input.readInt(),
            coverMime = input.readText().orEmpty(),
            coverDigest = input.readText().orEmpty(),
            coverData = null,
            lyrics = input.readText().orEmpty(),
            timedLyrics = input.readBoolean(),
        )
        return PendingFileTagWrite(
            id = id,
            trackId = trackId,
            trackTitle = trackTitle,
            trackUri = trackUri,
            displayPath = displayPath,
            displayName = displayName,
            format = format,
            values = values,
            options = options,
            old = old,
            workDirPath = workDirPath,
            sourceFilePath = sourceFilePath,
            tempFilePath = tempFilePath,
            backupFilePath = backupFilePath,
            sourceDigest = sourceDigest,
            tempDigest = tempDigest,
            authKind = authKind,
            mediaUri = mediaUri,
            safDocumentId = safDocumentId,
            safTreeUri = safTreeUri,
            stage = stage,
            createdAt = createdAt,
        )
    }

    private fun DataOutputStream.writeText(value: String?) {
        writeBoolean(value != null)
        if (value != null) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            writeInt(bytes.size)
            write(bytes)
        }
    }

    private fun DataInputStream.readText(): String? {
        if (!readBoolean()) return null
        val size = readInt()
        require(size in 0..MAX_FIELD_BYTES) { "invalid text field size $size" }
        val bytes = ByteArray(size)
        readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun DataOutputStream.writeByteArray(value: ByteArray?) {
        writeInt(value?.size ?: -1)
        if (value != null && value.isNotEmpty()) write(value)
    }

    private fun DataInputStream.readByteArray(): ByteArray? {
        val size = readInt()
        if (size < 0) return null
        require(size <= MAX_FIELD_BYTES) { "invalid blob field size $size" }
        val bytes = ByteArray(size)
        readFully(bytes)
        return bytes
    }

    companion object {
        private const val STATE_VERSION = 1
        private const val MAX_FIELD_BYTES = 32 * 1024 * 1024
    }
}

class FileTagWriteLog(val logFile: File) {
    @Synchronized
    fun append(stage: String, detail: String = ""): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        val line = "$stamp 【$stage】${detail.trim()}"
        runCatching {
            logFile.parentFile?.mkdirs()
            FileOutputStream(logFile, true).use { stream ->
                stream.write((line + "\n").toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
        }
        return line
    }
}

object FileTagWriteMessages {
    const val STAGE_CONFIRM = "确认写入"
    const val STAGE_PREPARE = "生成临时文件"
    const val STAGE_RESTORE_STATE = "恢复待写状态"
    const val STAGE_SAVE_STATE = "保存待写状态"
    const val STAGE_AUTH = "申请系统授权"
    const val STAGE_AUTH_CALLBACK = "授权回调"
    const val STAGE_REGENERATE = "临时文件再生"
    const val STAGE_STREAM_WRITE = "流式写入"
    const val STAGE_VERIFY = "读回核对"
    const val STAGE_RESTORE_BACKUP = "备份恢复"
    const val STAGE_CLEANUP = "清理"
    const val STAGE_DIRECT_WRITE = "直写快路径"
    const val STAGE_DIRECT_VERIFY = "直写核对"
    const val STAGE_READ_SOURCE = "读取原文件"

    fun mediaPermissionDenied(): String =
        "未授权，未写入；原文件未改动。请再次点“确认写入”并在系统弹窗点“允许”，或到系统设置 → 应用 → Olbyine → 权限中允许“音乐和音频”。"

    fun mediaStoreWriteDenied(): String =
        "未授权，未写入；原文件未改动。请再次点“确认写入”并在系统“允许修改此文件”弹窗点“允许”。"

    fun safTreeDenied(): String =
        "未授权，未写入；原文件未改动。请再次点“确认写入”并选择包含该歌曲的“Music”或上级文件夹。"

    fun unauthorizedGeneric(): String = "未授权，未写入；原文件未改动"
}

/**
 * 纯 JVM 的临时文件准备/再生/核对逻辑，方便桌面沙箱直接测试授权延迟和临时文件丢失后的续写。
 * 所有文件都放在传入的 App 私有 workDir 下；不在目标媒体目录写任何临时文件。
 */
object FileTagWritePreparer {
    data class PreparedFiles(
        val tempFile: File,
        val backupFile: File,
        val sourceDigest: String,
        val tempDigest: String,
        val readback: AudioFileTagSnapshot,
    )

    data class EnsureResult(
        val pending: PendingFileTagWrite,
        val prepared: PreparedFiles,
        val regenerated: Boolean,
    )

    fun prepareFromSource(
        workDir: File,
        sourceFile: File,
        extension: String,
        values: AudioFileTagValues,
        options: AudioFileTagWriteOptions,
        old: AudioFileTagSnapshot,
        expectedSourceDigest: String? = null,
    ): Pair<PreparedFiles?, String> {
        try {
            if (!sourceFile.exists() || !sourceFile.isFile || sourceFile.length() <= 0L) {
                return null to "原文件不可读或为空"
            }
            if (!workDir.exists() && !workDir.mkdirs()) return null to "无法创建 App 私有工作目录"
            val backup = File(workDir, "backup.orig")
            sourceFile.inputStream().use { input ->
                backup.outputStream().use { output -> input.copyTo(output, 128 * 1024) }
            }
            if (!backup.exists() || backup.length() != sourceFile.length()) return null to "原文件备份不完整"
            val sourceDigest = sha256(backup)
            if (!expectedSourceDigest.isNullOrBlank() && expectedSourceDigest != sourceDigest) {
                return null to "原文件内容与待写任务记录不一致（可能已被外部修改），拒绝覆盖"
            }
            val ext = extension.ifBlank { sourceFile.extension }.ifBlank { "bin" }
            val temp = File(workDir, "modified.$ext")
            backup.copyTo(temp, overwrite = true)
            val result = AudioFileTagWriter.write(temp, values, options)
            if (!result.success) return null to result.message.ifBlank { "临时文件写入失败" }
            if (result.audioDigestBefore.isNotBlank() && result.audioDigestBefore != result.audioDigestAfter) {
                return null to "临时文件音频区校验不一致"
            }
            val readback = result.readback ?: AudioFileTagWriter.read(temp)
                ?: return null to "临时文件写入后无法读回标签"
            val mismatch = verifySnapshot(readback, values, options, old)
            if (mismatch != null) return null to "临时文件读回核对失败：$mismatch"
            return PreparedFiles(temp, backup, sourceDigest, sha256(temp), readback) to ""
        } catch (error: Throwable) {
            return null to "生成临时文件异常：${error.message ?: error.javaClass.simpleName}"
        }
    }

    /**
     * 授权回调/进程恢复时调用：检查备份与临时文件是否仍在、是否与记录一致；
     * 缺失或损坏时从原文件或备份重新生成并再次校验，不直接失败。
     */
    fun ensurePending(
        pending: PendingFileTagWrite,
        originalSourceFile: File? = null,
        onStage: ((String) -> Unit)? = null,
    ): Pair<EnsureResult?, String> {
        try {
            val workDir = File(pending.workDirPath)
            workDir.mkdirs()
            val backup = File(pending.backupFilePath.ifBlank { File(workDir, "backup.orig").absolutePath })
            val temp = File(pending.tempFilePath.ifBlank { File(workDir, "modified.${pending.format.ifBlank { "bin" }}").absolutePath })
            val sourceRecorded = File(pending.sourceFilePath)

            var sourceDigest = pending.sourceDigest
            var sourcePath = pending.sourceFilePath
            val backupOk = backup.exists() && backup.isFile && backup.length() > 0L &&
                (sourceDigest.isBlank() || sha256(backup) == sourceDigest)
            if (!backupOk) {
                onStage?.invoke("备份文件缺失或校验不一致，尝试从原文件重建备份")
                val candidate = originalSourceFile?.takeIf { it.exists() && it.isFile && it.length() > 0L }
                    ?: sourceRecorded.takeIf { it.exists() && it.isFile && it.length() > 0L }
                    ?: return null to "原文件不可读且备份文件缺失/损坏，无法重新生成临时文件"
                backup.parentFile?.mkdirs()
                candidate.inputStream().use { input ->
                    backup.outputStream().use { output -> input.copyTo(output, 128 * 1024) }
                }
                val newDigest = sha256(backup)
                if (sourceDigest.isNotBlank() && newDigest != sourceDigest) {
                    return null to "原文件当前内容与待写任务记录 SHA-256 不一致，无法安全续写"
                }
                sourceDigest = newDigest
                sourcePath = candidate.absolutePath
            }

            var tempDigest = pending.tempDigest
            var regenerated = false
            val tempValid = temp.exists() && temp.isFile && temp.length() > 0L &&
                (tempDigest.isBlank() || sha256(temp) == tempDigest) &&
                AudioFileTagWriter.read(temp)?.let { snap ->
                    verifySnapshot(snap, pending.values, pending.options, pending.old) == null
                } == true
            if (!tempValid) {
                regenerated = true
                onStage?.invoke("临时文件缺失或校验失败，从备份重新生成临时文件")
                temp.parentFile?.mkdirs()
                backup.copyTo(temp, overwrite = true)
                val result = AudioFileTagWriter.write(temp, pending.values, pending.options)
                if (!result.success) return null to "重新生成临时文件失败：${result.message}"
                if (result.audioDigestBefore.isNotBlank() && result.audioDigestBefore != result.audioDigestAfter) {
                    return null to "重新生成后音频区校验不一致"
                }
                val snap = result.readback ?: AudioFileTagWriter.read(temp)
                    ?: return null to "重新生成后无法读回标签"
                val mismatch = verifySnapshot(snap, pending.values, pending.options, pending.old)
                if (mismatch != null) return null to "重新生成后读回核对失败：$mismatch"
                tempDigest = sha256(temp)
            }
            val readback = AudioFileTagWriter.read(temp) ?: return null to "临时文件无法解析"
            val updated = pending.copy(
                sourceFilePath = sourcePath,
                backupFilePath = backup.absolutePath,
                tempFilePath = temp.absolutePath,
                sourceDigest = sourceDigest,
                tempDigest = tempDigest,
            )
            val prepared = PreparedFiles(temp, backup, sourceDigest, tempDigest, readback)
            return EnsureResult(updated, prepared, regenerated) to ""
        } catch (error: Throwable) {
            return null to "检查/再生临时文件异常：${error.message ?: error.javaClass.simpleName}"
        }
    }

    fun verifySnapshot(
        snapshot: AudioFileTagSnapshot,
        values: AudioFileTagValues,
        options: AudioFileTagWriteOptions,
        old: AudioFileTagSnapshot,
    ): String? {
        fun expected(oldValue: String, newValue: String): String =
            if (newValue.isNotBlank() && (options.overwriteTags || oldValue.isBlank())) newValue else oldValue
        fun compare(label: String, expectedValue: String, actualValue: String): String? {
            if (expectedValue.trim() != actualValue.trim()) {
                return "$label 不一致（应为“${expectedValue.trim().take(40)}”，实际“${actualValue.trim().take(40)}”）"
            }
            return null
        }
        if (options.writeText) {
            compare("歌名", expected(old.title, values.title), snapshot.title)?.let { return it }
            compare("歌手", expected(old.artist, values.artist), snapshot.artist)?.let { return it }
            compare("专辑", expected(old.album, values.album), snapshot.album)?.let { return it }
            compare("专辑艺人", expected(old.albumArtist, values.albumArtist), snapshot.albumArtist)?.let { return it }
            if (values.trackNumber > 0 && (options.overwriteTags || old.trackNumber <= 0)) {
                if (snapshot.trackNumber != values.trackNumber) return "曲目号不一致"
            }
            if (values.year > 0 && (options.overwriteTags || old.year <= 0)) {
                if (snapshot.year != values.year) return "年份不一致"
            }
        }
        if (options.writeCover && values.cover != null && (options.overwriteCover || old.coverBytes <= 0)) {
            if (snapshot.coverBytes <= 0) return "封面未写入"
            val digest = sha256(values.cover)
            if (snapshot.coverDigest.isNotBlank() && snapshot.coverDigest != digest) return "封面内容不一致"
        }
        if (options.writeLyrics && values.lyrics.isNotBlank() && (options.overwriteLyrics || old.lyrics.isBlank())) {
            if (snapshot.lyrics.isBlank()) return "歌词未写入"
            if (snapshot.lyrics.trim() != values.lyrics.trim()) return "歌词内容不一致"
            if (Regex("\\[\\d{1,2}:\\d{2}").containsMatchIn(values.lyrics) && !snapshot.timedLyrics) return "歌词时间轴丢失"
        }
        return null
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
}