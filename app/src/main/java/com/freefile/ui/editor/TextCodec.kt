package com.freefile.ui.editor

import com.freefile.vfs.FileEngine
import org.mozilla.universalchardet.UniversalDetector
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** 文本编码：显示名 + 字符集 + 原文件是否带 BOM。 */
class TextEncoding(val displayName: String, val charset: Charset, val bom: ByteArray) {

    companion object {
        val UTF8 = TextEncoding("UTF-8", Charsets.UTF_8, ByteArray(0))
    }
}

/**
 * 文本编解码与安全保存。
 *
 * 关键约束：打开时的编码会被记住，保存时按同一编码（含 BOM）写回，
 * 避免 UTF-16/GBK 文件被强制转成 UTF-8 造成乱码或数据损坏。
 */
object TextCodec {

    private val BOM_UTF8 = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private val BOM_UTF16_LE = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
    private val BOM_UTF16_BE = byteArrayOf(0xFE.toByte(), 0xFF.toByte())
    private val BOM_UTF32_LE = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x00)
    private val BOM_UTF32_BE = byteArrayOf(0x00, 0x00, 0xFE.toByte(), 0xFF.toByte())

    /** 探测编码：优先 BOM，其次严格 UTF-8 校验，最后交给 juniversalchardet 统计推断。 */
    fun detect(raw: ByteArray): TextEncoding {
        bomEncoding(raw)?.let { return it }
        if (raw.isEmpty()) return TextEncoding.UTF8
        if (isValidUtf8(raw)) return TextEncoding.UTF8
        val guess = runCatching {
            UniversalDetector(null).let { detector ->
                detector.handleData(raw, 0, raw.size)
                detector.dataEnd()
                detector.detectedCharset
            }
        }.getOrNull()
        val charset = guess?.let { name -> runCatching { Charset.forName(name) }.getOrNull() }
        if (charset == null || charset.name().equals("US-ASCII", ignoreCase = true)) {
            // 无法判定时退回 UTF-8，保证不丢字节可读性
            return TextEncoding.UTF8
        }
        return TextEncoding(charset.name(), charset, ByteArray(0))
    }

    /** 按已知编码解码，自动剥离 BOM。 */
    fun decode(raw: ByteArray, encoding: TextEncoding): String {
        val bom = encoding.bom
        val body = if (bom.isNotEmpty() && raw.size >= bom.size && bom.indices.all { raw[it] == bom[it] }) {
            raw.copyOfRange(bom.size, raw.size)
        } else {
            raw
        }
        return runCatching { String(body, encoding.charset) }
            .getOrElse { String(body, Charsets.UTF_8) }
    }

    /** 按加载时的编码编码，并保留原 BOM。 */
    fun encode(text: String, encoding: TextEncoding): ByteArray {
        val body = text.toByteArray(encoding.charset)
        if (encoding.bom.isEmpty()) return body
        val out = ByteArray(encoding.bom.size + body.size)
        System.arraycopy(encoding.bom, 0, out, 0, encoding.bom.size)
        System.arraycopy(body, 0, out, encoding.bom.size, body.size)
        return out
    }

    /**
     * 原子保存：先写同目录临时文件并校验长度，再重命名覆盖原文件；
     * 重命名失败（如部分远程协议不支持覆盖）才退化为直接写入。
     */
    suspend fun saveAtomically(engine: FileEngine, path: String, bytes: ByteArray) {
        val tempPath = "$path.freesave"
        try {
            engine.openOutputStream(tempPath).use { out ->
                out.write(bytes)
                out.flush()
            }
            val expected = bytes.size.toLong()
            val actual = runCatching { engine.stat(tempPath)?.size ?: expected }.getOrDefault(expected)
            if (actual != expected) throw IOException("temporary write incomplete")
            val moved = runCatching { engine.rename(tempPath, path) }.getOrDefault(false)
            if (!moved) {
                engine.openOutputStream(path).use { out ->
                    out.write(bytes)
                    out.flush()
                }
                runCatching { engine.delete(tempPath) }
            }
        } catch (e: Exception) {
            runCatching { engine.delete(tempPath) }
            throw e
        }
    }

    private fun bomEncoding(raw: ByteArray): TextEncoding? {
        fun startsWith(bom: ByteArray) = raw.size >= bom.size && bom.indices.all { raw[it] == bom[it] }
        return when {
            startsWith(BOM_UTF8) -> TextEncoding("UTF-8 (BOM)", Charsets.UTF_8, BOM_UTF8)
            startsWith(BOM_UTF32_LE) -> TextEncoding("UTF-32 LE", Charset.forName("UTF-32LE"), BOM_UTF32_LE)
            startsWith(BOM_UTF32_BE) -> TextEncoding("UTF-32 BE", Charset.forName("UTF-32BE"), BOM_UTF32_BE)
            startsWith(BOM_UTF16_LE) -> TextEncoding("UTF-16 LE", Charset.forName("UTF-16LE"), BOM_UTF16_LE)
            startsWith(BOM_UTF16_BE) -> TextEncoding("UTF-16 BE", Charset.forName("UTF-16BE"), BOM_UTF16_BE)
            else -> null
        }
    }

    private fun isValidUtf8(raw: ByteArray): Boolean {
        // 抽样校验：大文件全量校验代价过高，只检查前 256KB
        var end = if (raw.size <= 256 * 1024) raw.size else 256 * 1024
        // 避免把多字节字符截断在样本末尾，导致误判为非 UTF-8
        while (end in 1 until raw.size && (raw[end].toInt() and 0xC0) == 0x80) end--
        if (end <= 0) return true
        val sample = if (end == raw.size) raw else raw.copyOfRange(0, end)
        return runCatching {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(sample))
            true
        }.getOrDefault(false)
    }
}
