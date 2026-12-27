package com.olbyine.music.data

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 加速直链（Cloudflare Worker 流式中继）的本地令牌生成。
 *
 * 令牌用共享密钥做 AES-256-GCM 加密：目标直链、源站请求头、建议文件名、过期时间都在密文里，
 * 下载器只拿到一条短时效 URL，看不到请求头，也无法修改目标或延长有效期。
 * 这里只生成链接，不发送任何请求；中继地址与密钥由设置页填写或构建配置预留。
 */
object BestLinkRelay {
    const val TTL_SECONDS = 600L
    private const val IV_BYTES = 12

    fun isConfigured(baseUrl: String, secret: String): Boolean {
        val base = baseUrl.trim()
        val key = secret.trim()
        return (base.startsWith("https://") || base.startsWith("http://127.0.0.1") || base.startsWith("http://localhost")) &&
            key.length >= 16
    }

    /**
     * 生成加速直链。失败返回 null，不影响原始直链交付。
     * [nowSeconds] 可注入，便于单测过期逻辑；默认当前时间。
     */
    @JvmStatic
    @JvmOverloads
    fun acceleratedUrl(
        baseUrl: String,
        secret: String,
        targetUrl: String,
        headers: List<LinkHeader>,
        fileName: String,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
        ttlSeconds: Long = TTL_SECONDS,
    ): String? {
        if (!isConfigured(baseUrl, secret) || !targetUrl.startsWith("http")) return null
        return runCatching {
            val cleanHeaders = BestLinkFormat.normalizeHeaders(headers)
            val headerArray = JSONArray()
            cleanHeaders.forEach { headerArray.put(it.name + ": " + it.value) }
            val payload = JSONObject()
                .put("u", targetUrl)
                .put("e", nowSeconds + ttlSeconds)
                .put("h", headerArray)
                .put("f", fileName)
            val plain = payload.toString().toByteArray(Charsets.UTF_8)
            val key = SecretKeySpec(MessageDigest.getInstance("SHA-256").digest(secret.toByteArray(Charsets.UTF_8)), "AES")
            val iv = ByteArray(IV_BYTES).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            val sealed = cipher.doFinal(plain)
            val token = Base64.encodeToString(iv + sealed, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            // 文件名三重保险之一：URL 路径末段直接放建议文件名（UTF-8 百分号编码），token 只在 query。
            // 有些下载器不看 Content-Disposition/Intent extras，但会从 URL 末段取名。
            val pathName = java.net.URLEncoder.encode(fileName.trim(), "UTF-8").replace("+", "%20")
            baseUrl.trim().trimEnd('/') + "/v1/accelerate/" + pathName + "?t=" + token
        }.getOrNull()
    }

    /** 中继地址是否来自公网 HTTPS（非本机调试地址）。 */
    fun isPublicHttps(baseUrl: String): Boolean = baseUrl.trim().startsWith("https://")
}