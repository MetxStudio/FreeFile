package com.freefile.tools.richeditor

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.system.Os
import android.util.Base64
import android.webkit.MimeTypeMap
import com.freefile.R
import com.freefile.vfs.ArchiveEngine
import com.freefile.vfs.EngineSelector
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID

internal const val MAX_EDITOR_FILE_BYTES = 2 * 1024 * 1024
private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024

internal data class LoadedRichDocument(
    val text: String,
    val readOnly: Boolean,
    val tooLarge: Boolean
)

internal data class EmbeddedImage(
    val dataUri: String,
    val displayName: String
)

private class InputTooLargeException : IOException()

/** 最多读取 limit 字节，超出立即终止，避免无界 readBytes()。 */
@Throws(IOException::class)
private fun InputStream.readBounded(limit: Int): ByteArray {
    val output = ByteArrayOutputStream(minOf(limit + 1, 64 * 1024))
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        if (count == 0) continue
        if (output.size() + count > limit) {
            val remaining = limit - output.size()
            if (remaining > 0) output.write(buffer, 0, remaining)
            throw InputTooLargeException()
        }
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

internal suspend fun loadRichDocument(path: String): LoadedRichDocument {
    val readOnly = ArchiveEngine.isArchivePath(path) ||
        !path.startsWith("/") || path.startsWith("remote://")
    val engine = EngineSelector.select(path)
    val knownSize = runCatching { engine.stat(path)?.size ?: -1L }.getOrDefault(-1L)
    if (knownSize > MAX_EDITOR_FILE_BYTES) {
        return LoadedRichDocument("", readOnly = true, tooLarge = true)
    }
    return try {
        val raw = engine.openInputStream(path).use { it.readBounded(MAX_EDITOR_FILE_BYTES) }
        LoadedRichDocument(String(raw, Charsets.UTF_8), readOnly, tooLarge = false)
    } catch (_: InputTooLargeException) {
        LoadedRichDocument("", readOnly = true, tooLarge = true)
    }
}

private val bodyOpenTag = Regex("<body\\b[^>]*>", RegexOption.IGNORE_CASE)
private val bodyCloseTag = Regex("</body\\s*>", RegexOption.IGNORE_CASE)
private val headCloseTag = Regex("</head\\s*>", RegexOption.IGNORE_CASE)
private val htmlOpenTag = Regex("<html\\b[^>]*>", RegexOption.IGNORE_CASE)
private val htmlCloseTag = Regex("</html\\s*>", RegexOption.IGNORE_CASE)

/** 从完整 HTML 提取正文；无 html/body 标签的片段原样作为正文。 */
internal fun extractHtmlBody(html: String): String {
    val headClose = headCloseTag.find(html)
    val searchStart = headClose?.range?.last?.plus(1) ?: 0
    val open = bodyOpenTag.find(html, searchStart)
    if (open != null) {
        val close = bodyCloseTag.find(html, open.range.last + 1)
        if (close != null) return html.substring(open.range.last + 1, close.range.first)
    }
    val htmlClose = htmlCloseTag.find(html, searchStart) ?: return html
    val contentStart = headClose?.range?.last?.plus(1)
        ?: htmlOpenTag.find(html)?.range?.last?.plus(1)
        ?: return html
    return html.substring(contentStart, htmlClose.range.first)
}

/** 仅替换 body 内容，保留 doctype、head、body 属性及正文后的原始内容。 */
internal fun mergeHtmlBody(document: String, body: String): String {
    val headClose = headCloseTag.find(document)
    val searchStart = headClose?.range?.last?.plus(1) ?: 0
    val open = bodyOpenTag.find(document, searchStart)
    if (open != null) {
        val close = bodyCloseTag.find(document, open.range.last + 1)
        if (close != null) {
            return buildString(document.length + body.length) {
                append(document, 0, open.range.last + 1)
                append(body)
                append(document, close.range.first, document.length)
            }
        }
    }
    val htmlClose = htmlCloseTag.find(document, searchStart)
    if (htmlClose != null) {
        val contentStart = headClose?.range?.last?.plus(1)
            ?: htmlOpenTag.find(document)?.range?.last?.plus(1)
            ?: htmlClose.range.first
        return buildString(document.length + body.length + 16) {
            append(document, 0, contentStart)
            append("\n<body>\n")
            append(body)
            append("\n</body>\n")
            append(document, htmlClose.range.first, document.length)
        }
    }
    return body
}

internal fun plainTextToHtmlBody(text: String): String = buildString(text.length + 7) {
    append("<p>")
    text.forEach { char ->
        when (char) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '\n' -> append("<br>")
            else -> append(char)
        }
    }
    append("</p>")
}

@Throws(IOException::class)
internal fun readEmbeddedImage(context: Context, uri: Uri): EmbeddedImage {
    val displayName = queryDisplayName(context, uri) ?: "image"
    val mimeType = resolveImageMimeType(context, uri, displayName)
    val raw = try {
        context.contentResolver.openInputStream(uri)?.use { it.readBounded(MAX_IMAGE_BYTES) }
            ?: throw IOException("Unable to open image")
    } catch (_: InputTooLargeException) {
        throw IOException(context.getString(R.string.rich_editor_w1_image_too_large))
    }
    val encoded = Base64.encodeToString(raw, Base64.NO_WRAP)
    return EmbeddedImage("data:$mimeType;base64,$encoded", displayName)
}

private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(
        uri,
        arrayOf(OpenableColumns.DISPLAY_NAME),
        null,
        null,
        null
    )?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
}.getOrNull()

private fun resolveImageMimeType(context: Context, uri: Uri, displayName: String): String {
    val fromProvider = context.contentResolver.getType(uri)
        ?.lowercase()
        ?.takeIf { it.startsWith("image/") && it.none { c -> c == '\r' || c == '\n' || c == ';' } }
    if (fromProvider != null) return fromProvider
    val extension = displayName.substringAfterLast('.', "").lowercase()
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        ?.takeIf { it.startsWith("image/") }
        ?: "image/png"
}

/**
 * 同目录临时文件 + fd.sync + 原子 rename。任何写入或重命名失败都不会截断原文件。
 */
@Throws(IOException::class)
internal fun saveLocalFileAtomically(path: String, bytes: ByteArray) {
    val target = File(path)
    val parent = target.absoluteFile.parentFile
        ?: throw IOException("Missing parent directory")
    if (!parent.isDirectory) throw IOException("Parent directory does not exist")
    val temporary = File(parent, ".${target.name}.richeditor-${UUID.randomUUID()}.tmp")
    try {
        FileOutputStream(temporary).use { output ->
            output.write(bytes)
            output.flush()
            output.fd.sync()
        }
        if (temporary.length() != bytes.size.toLong()) {
            throw IOException("Temporary write incomplete")
        }
        try {
            Os.rename(temporary.absolutePath, target.absolutePath)
        } catch (e: Exception) {
            throw IOException(e.message ?: "Atomic rename failed", e)
        }
    } finally {
        if (temporary.exists()) temporary.delete()
    }
}
