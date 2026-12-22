package com.olbyine.music.data

import android.net.Uri
import com.olbyine.music.OlbyineApplication
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class LxResolvedStream(
    val url: String,
    /** 实际拿到的档位（可能比请求的低） */
    val level: String,
    val scriptName: String = "",
)

/**
 * 洛雪自定义源取地址：播放与下载共用同一套解析逻辑。
 * 音质档位按 母带 → 全景声+ → 全景声 → Hi-Res → flac24bit → flac → 320k → 192k → 128k 的顺序降级。
 */
object LxUrlResolver {
    private const val SCRIPT_PREPARE_BUDGET_MS = 8_000L
    private const val SCRIPT_URL_BUDGET_MS = 12_000L
    const val SONG_INFO_BUDGET_MS = 3_000L

    private val ENCRYPTED_SUFFIXES = listOf(
        ".mgg", ".mflac", ".mfla", ".mmp4", ".m4a.lz", ".qmc0", ".qmc2", ".qmc3", ".qmcflac", ".qmcogg", ".tm0", ".tm2", ".tm3",
    )

    private val probeClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    /** 依次问启用中的自定义源；返回第一个通过校验的地址。全失败返回 null。 */
    fun resolveScriptUrl(app: OlbyineApplication, source: String, quality: String, musicInfo: JSONObject): LxResolvedStream? {
        val scripts = runCatching { app.lxScripts.enabled() }.getOrDefault(emptyList())
        val tried = HashSet<String>()
        scripts.forEach { script ->
            val info = runCatching {
                runBlocking {
                    withTimeoutOrNull(SCRIPT_PREPARE_BUDGET_MS) { app.lxRunner.prepare(script) }
                }
            }.onFailure { error ->
                app.lxScripts.markFailed(script.id, error.message ?: "初始化失败")
            }.getOrNull() ?: return@forEach
            if (!script.initialized) app.lxScripts.markInitialized(script.id, info)
            val available = info.firstOrNull { it.key == source } ?: return@forEach
            val level = KuwoClient.resolveQuality(quality, available.qualitys) ?: return@forEach
            val levels = KuwoClient.fallbackChain(level, available.qualitys)
            var problem = "脚本没有返回播放地址"
            levels.forEach { requestedLevel ->
                val url = try {
                    runBlocking {
                        withTimeoutOrNull(SCRIPT_URL_BUDGET_MS) {
                            app.lxRunner.musicUrl(script, source, requestedLevel, musicInfo)
                        }
                    }.also { if (it == null) problem = "脚本取地址超时" }
                } catch (error: Exception) {
                    problem = error.message?.takeIf(String::isNotBlank) ?: problem
                    null
                }
                if (!url.isNullOrBlank() && tried.add(url)) {
                    val failure = urlProblem(url)
                    if (failure == null) {
                        app.lxRunner.report(
                            script.id,
                            true,
                            listOf(available.name, musicInfo.optString("name"), requestedLevel)
                                .filter(String::isNotBlank).joinToString(" · "),
                        )
                        return LxResolvedStream(url, requestedLevel, available.name)
                    }
                    problem = failure
                }
            }
            app.lxRunner.report(script.id, false, "${available.name}：$problem")
        }
        return null
    }

    /** 自定义源给的地址能不能放/能不能下；能用返回 null，不能用返回原因。 */
    fun urlProblem(url: String): String? {
        val host = runCatching { Uri.parse(url).host }.getOrNull().orEmpty()
        if (!url.startsWith("http")) return "返回的不是播放地址"
        val path = url.substringBefore('#').substringBefore('?').lowercase()
        if (ENCRYPTED_SUFFIXES.any { path.endsWith(it) }) return "返回的是加密文件"
        return try {
            val request = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-2047")
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36")
                .build()
            probeClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use "$host 返回 HTTP ${response.code}"
                val type = response.header("Content-Type").orEmpty().lowercase()
                if (type.startsWith("text/") || type.contains("json") || type.contains("html") || type.contains("xml")) return@use "$host 返回的不是音频"
                if (type.startsWith("audio/") || type.contains("octet-stream") || type.contains("flac")) return@use null
                val bytes = response.body?.let { body -> runCatching { body.source().readByteArray(2048) }.getOrNull() }
                if (bytes != null && audioMagic(bytes)) null else "$host 返回的不是音频"
            }
        } catch (_: java.net.UnknownHostException) {
            "找不到服务器 $host，可能已经停用"
        } catch (_: Exception) {
            "连不上服务器 $host"
        }
    }

    fun audioMagic(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        val head = String(bytes, 0, 4, Charsets.ISO_8859_1)
        if (head.startsWith("ID3") || head == "fLaC" || head.startsWith("OggS") || head.startsWith("RIFF")) return true
        if (head.startsWith("#!AM")) return true
        if (bytes.size > 11 && String(bytes, 4, 4, Charsets.ISO_8859_1) == "ftyp") return true
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return b0 == 0xFF && (b1 and 0xE0) == 0xE0
    }

    /** 洛雪的时长写法：04:29 */
    fun lxInterval(durationMs: Long): String =
        if (durationMs <= 0L) "" else (durationMs / 1000).let { "%02d:%02d".format(java.util.Locale.ROOT, it / 60, it % 60) }
}