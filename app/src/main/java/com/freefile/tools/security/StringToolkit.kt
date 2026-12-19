package com.freefile.tools.security

import android.util.Base64
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 字符串/密码工具箱的纯计算内核：与 UI 完全解耦，便于单测与复用。
 * 全部方法为同步，调用方负责放到 IO 线程（数据量小时可直接调用）。
 */
object StringToolkit {

    // ==================== 编码转换 ====================

    fun base64Encode(text: String): String =
        Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    fun base64Decode(text: String): String = runCatching {
        String(Base64.decode(text.trim(), Base64.DEFAULT), Charsets.UTF_8)
    }.getOrElse { "解码失败：不是有效的 Base64 文本（${it.message}）" }

    fun urlEncode(text: String): String = URLEncoder.encode(text, "UTF-8")

    fun urlDecode(text: String): String =
        runCatching { URLDecoder.decode(text, "UTF-8") }.getOrElse { "解码失败：${it.message}" }

    fun hexEncode(text: String): String =
        text.toByteArray(Charsets.UTF_8).joinToString(" ") { "%02X".format(it) }

    fun hexDecode(text: String): String = runCatching {
        val clean = text.replace(Regex("[^0-9a-fA-F]"), "")
        require(clean.length % 2 == 0) { "十六进制长度必须为偶数" }
        val bytes = ByteArray(clean.length / 2) {
            clean.substring(it * 2, it * 2 + 2).toInt(16).toByte()
        }
        String(bytes, Charsets.UTF_8)
    }.getOrElse { "解码失败：${it.message}" }

    fun unicodeEscape(text: String): String = buildString(text.length) {
        text.forEach { ch ->
            if (ch.code in 32..126) append(ch) else append("\\u%04X".format(ch.code))
        }
    }

    fun unicodeUnescape(text: String): String = runCatching {
        Regex("\\\\u([0-9a-fA-F]{4})").replace(text) {
            it.groupValues[1].toInt(16).toChar().toString()
        }
    }.getOrElse { text }

    fun htmlEncode(text: String): String = text
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&#39;")

    fun htmlDecode(text: String): String {
        var result = text
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'").replace("&nbsp;", " ")
        result = Regex("&#(\\d+);").replace(result) {
            runCatching { it.groupValues[1].toInt().toChar().toString() }.getOrDefault(it.value)
        }
        result = Regex("&#[xX]([0-9a-fA-F]+);").replace(result) {
            runCatching { it.groupValues[1].toInt(16).toChar().toString() }.getOrDefault(it.value)
        }
        return result
    }

    // ==================== 哈希 ====================

    fun hash(algorithm: String, text: String): String = runCatching {
        val digest = MessageDigest.getInstance(algorithm)
        digest.digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }.getOrElse { "计算失败：${it.message}" }

    fun hmacSha256(key: String, text: String): String = runCatching {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        mac.doFinal(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }.getOrElse { "计算失败：${it.message}" }

    // ==================== 时间 / UUID ====================

    fun timestampToDate(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(millis))

    fun dateToTimestamp(text: String): String = runCatching {
        val pattern = if (text.contains(':')) "yyyy-MM-dd HH:mm:ss" else "yyyy-MM-dd"
        val date = SimpleDateFormat(pattern, Locale.US).parse(text.trim())
            ?: error("无法解析日期")
        "${date.time}"
    }.getOrElse { "解析失败：请使用 yyyy-MM-dd 或 yyyy-MM-dd HH:mm:ss（${it.message}）" }

    fun uuid(): String = UUID.randomUUID().toString()

    // ==================== 古典密码 ====================

    fun caesar(text: String, shift: Int): String = buildString(text.length) {
        text.forEach { ch ->
            when {
                ch in 'a'..'z' -> append((((ch - 'a' + shift) % 26 + 26) % 26 + 'a'.code).toChar())
                ch in 'A'..'Z' -> append((((ch - 'A' + shift) % 26 + 26) % 26 + 'A'.code).toChar())
                else -> append(ch)
            }
        }
    }

    fun rot13(text: String): String = caesar(text, 13)

    fun atbash(text: String): String = buildString(text.length) {
        text.forEach { ch ->
            when {
                ch in 'a'..'z' -> append(('z' - (ch - 'a')))
                ch in 'A'..'Z' -> append(('Z' - (ch - 'A')))
                else -> append(ch)
            }
        }
    }

    /** 维吉尼亚密码；key 非字母时原样输出。 */
    fun vigenere(text: String, key: String, decrypt: Boolean): String {
        val cleanKey = key.filter { it.isLetter() }
        if (cleanKey.isEmpty()) return "密钥必须包含字母"
        var index = 0
        return buildString(text.length) {
            text.forEach { ch ->
                if (ch.isLetter()) {
                    val shift = (cleanKey[index % cleanKey.length].lowercaseChar() - 'a').let {
                        if (decrypt) -it else it
                    }
                    index++
                    val base = if (ch.isUpperCase()) 'A' else 'a'
                    append((((ch - base + shift) % 26 + 26) % 26 + base.code).toChar())
                } else {
                    append(ch)
                }
            }
        }
    }

    // ==================== AES-GCM 文本加解密 ====================

    fun aesEncrypt(text: String, password: String): String {
        require(password.isNotEmpty()) { "密码不能为空" }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
        val cipherText = cipher.doFinal(text.toByteArray(Charsets.UTF_8))
        val payload = salt + nonce + cipherText
        return Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    fun aesDecrypt(payload: String, password: String): String = runCatching {
        val raw = Base64.decode(payload.trim(), Base64.DEFAULT)
        require(raw.size > 28) { "密文长度不足" }
        val salt = raw.copyOfRange(0, 16)
        val nonce = raw.copyOfRange(16, 28)
        val body = raw.copyOfRange(28, raw.size)
        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce))
        String(cipher.doFinal(body), Charsets.UTF_8)
    }.getOrElse { "解密失败：密码错误或密文已损坏" }

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, 10_000, 256)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val bytes = factory.generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(bytes, "AES")
    }

    // ==================== TOTP ====================

    private const val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun base32Decode(input: String): ByteArray {
        val clean = input.trim().replace(" ", "").replace("=", "").uppercase(Locale.US)
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        clean.forEach { ch ->
            val value = BASE32_ALPHABET.indexOf(ch)
            require(value >= 0) { "非法 Base32 字符：$ch" }
            buffer = (buffer shl 5) or value
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out.write((buffer shr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    fun totp(secret: String, digits: Int = 6, period: Int = 30, counter: Long = System.currentTimeMillis() / 1000 / period): String = runCatching {
        val key = base32Decode(secret)
        require(key.isNotEmpty()) { "密钥为空" }
        val data = ByteArray(8)
        var value = counter
        for (i in 7 downTo 0) {
            data[i] = (value and 0xFF).toByte()
            value = value shr 8
        }
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(key, "HmacSHA1"))
        val hash = mac.doFinal(data)
        val offset = hash[hash.size - 1].toInt() and 0x0F
        val binary = ((hash[offset].toInt() and 0x7F) shl 24) or
            ((hash[offset + 1].toInt() and 0xFF) shl 16) or
            ((hash[offset + 2].toInt() and 0xFF) shl 8) or
            (hash[offset + 3].toInt() and 0xFF)
        val code = binary % Math.pow(10.0, digits.toDouble()).toInt()
        return@runCatching code.toString().padStart(digits, '0')
    }.getOrElse { "生成失败：${it.message}" }

    // ==================== JWT ====================

    /** 解析 JWT 的 header 与 payload（不做签名校验，仅展示）。 */
    fun decodeJwt(token: String): String = runCatching {
        val parts = token.trim().split('.')
        require(parts.size >= 2) { "JWT 至少包含两段" }
        fun decodePart(part: String): String {
            val normalized = part.replace('-', '+').replace('_', '/')
            val padded = normalized + "=".repeat((4 - normalized.length % 4) % 4)
            return String(Base64.decode(padded, Base64.DEFAULT), Charsets.UTF_8)
        }
        "Header:\n${prettyJson(decodePart(parts[0]))}\n\nPayload:\n${prettyJson(decodePart(parts[1]))}"
    }.getOrElse { "解析失败：${it.message}" }

    /** 轻量 JSON 美化（不引入解析库，按括号缩进）。 */
    fun prettyJson(json: String): String {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) return trimmed
        val builder = StringBuilder()
        var indent = 0
        var inString = false
        var escaped = false
        trimmed.forEach { ch ->
            when {
                inString -> {
                    builder.append(ch)
                    if (escaped) escaped = false
                    else if (ch == '\\') escaped = true
                    else if (ch == '"') inString = false
                }
                ch == '"' -> { inString = true; builder.append(ch) }
                ch == '{' || ch == '[' -> {
                    indent++
                    builder.append(ch).append('\n')
                    builder.append("  ".repeat(indent))
                }
                ch == '}' || ch == ']' -> {
                    indent--
                    builder.append('\n').append("  ".repeat(indent.coerceAtLeast(0))).append(ch)
                }
                ch == ',' -> builder.append(ch).append('\n').append("  ".repeat(indent))
                ch == ':' -> builder.append(": ")
                ch.isWhitespace() -> Unit
                else -> builder.append(ch)
            }
        }
        return builder.toString()
    }

    // ==================== PEM ====================

    private val PEM_REGEX = Regex(
        "-----BEGIN ([A-Z0-9 ]+)-----([\\s\\S]*?)-----END \\1-----"
    )

    /** 列出 PEM 块类型与解码后的字节长度。 */
    fun inspectPem(text: String): String {
        val blocks = PEM_REGEX.findAll(text).toList()
        if (blocks.isEmpty()) return "未发现 PEM 块（需要 -----BEGIN xxx-----）"
        return blocks.mapIndexed { index, match ->
            val type = match.groupValues[1]
            val body = match.groupValues[2].filter { !it.isWhitespace() }
            val bytes = runCatching { Base64.decode(body, Base64.DEFAULT).size }.getOrDefault(0)
            "#${index + 1} $type · Base64 ${body.length} 字符 · 解码后 $bytes 字节"
        }.joinToString("\n")
    }
}
