package com.freefile.tools.viewer

import android.content.Context
import com.freefile.tools.kit.ToolIo
import java.io.ByteArrayInputStream
import java.io.File
import java.io.StringReader
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource

/**
 * 查看器域的公共支撑：缓存副本、ZIP 内文档读取、DOM 解析与通用小工具。
 * 所有查看器都通过 VFS 读取文件，再落到应用缓存目录交给平台解析器处理，
 * 这样远程/压缩包内路径也能正常工作。
 */

/** 把任意 VFS 路径复制到应用缓存，返回本地文件。 */
internal suspend fun cacheCopy(context: Context, path: String, name: String): File =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val dir = File(context.cacheDir, "viewer").apply { mkdirs() }
        val target = File(dir, name)
        if (target.exists()) target.delete()
        ToolIo.openInput(path).use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        target
    }

/** 读取 ZIP 中指定名称的文本；找不到返回 null。 */
internal fun zipText(zip: ZipFile, name: String): String? {
    val entry = zip.getEntry(name)
        ?: zip.entries().asSequence().firstOrNull { it.name == name || it.name.endsWith("/$name") }
        ?: return null
    return zip.getInputStream(entry).use { input -> input.readBytes().toString(Charsets.UTF_8) }
}

/** 读取 ZIP 中指定名称的字节；找不到返回 null。 */
internal fun zipBytes(zip: ZipFile, name: String): ByteArray? {
    val entry = zip.getEntry(name)
        ?: zip.entries().asSequence().firstOrNull { it.name == name || it.name.endsWith("/$name") }
        ?: return null
    return zip.getInputStream(entry).use { input -> input.readBytes() }
}

internal fun zipNames(zip: ZipFile): List<String> =
    zip.entries().asSequence().map { it.name }.toList()

/** 解析 XML 为 DOM；命名空间感知，便于用 localName 比较。 */
internal fun parseDom(bytes: ByteArray): Document {
    val factory = DocumentBuilderFactory.newInstance()
    factory.isNamespaceAware = true
    factory.isExpandEntityReferences = false
    val builder = factory.newDocumentBuilder()
    return builder.parse(ByteArrayInputStream(bytes))
}

internal fun parseDom(text: String): Document = parseDom(text.toByteArray(Charsets.UTF_8))

internal fun parseXmlSource(source: InputSource): Document {
    val factory = DocumentBuilderFactory.newInstance()
    factory.isNamespaceAware = true
    factory.isExpandEntityReferences = false
    return factory.newDocumentBuilder().parse(source)
}

internal fun parseDomReader(text: String): Document =
    parseXmlSource(InputSource(StringReader(text)))

internal fun localName(node: Node): String =
    (node.localName ?: node.nodeName.substringAfter(':')).lowercase()

internal fun elementChildren(element: Element): List<Element> {
    val out = ArrayList<Element>()
    val nodes = element.childNodes
    for (i in 0 until nodes.length) {
        val node = nodes.item(i)
        if (node is Element) out.add(node)
    }
    return out
}

internal fun attr(element: Element, name: String): String? {
    val direct = element.getAttribute(name)
    if (direct.isNotEmpty()) return direct
    val attributes = element.attributes
    for (i in 0 until attributes.length) {
        val node = attributes.item(i)
        if (localName(node) == name.lowercase()) return node.nodeValue
    }
    return null
}

internal fun floatAttr(element: Element, name: String, fallback: Float = 0f): Float =
    attr(element, name)?.trim()?.toFloatOrNull() ?: fallback

/** 深度优先遍历元素。 */
internal fun walk(element: Element, visit: (Element) -> Unit) {
    visit(element)
    elementChildren(element).forEach { walk(it, visit) }
}

/** 解析页码表达式："1-3,5,8-" → 0 基页码集合。 */
internal fun parsePageRange(spec: String, pageCount: Int): List<Int> {
    if (pageCount <= 0) return emptyList()
    val text = spec.trim()
    if (text.isEmpty()) return (0 until pageCount).toList()
    val result = LinkedHashSet<Int>()
    text.split(',', '，', ' ').forEach { part ->
        val token = part.trim()
        if (token.isEmpty()) return@forEach
        when {
            token.contains('-') -> {
                val startText = token.substringBefore('-').trim()
                val endText = token.substringAfter('-').trim()
                val start = startText.toIntOrNull() ?: 1
                val end = endText.toIntOrNull() ?: pageCount
                if (start <= end) {
                    for (page in start..end) {
                        if (page in 1..pageCount) result.add(page - 1)
                    }
                }
            }
            else -> token.toIntOrNull()?.let { if (it in 1..pageCount) result.add(it - 1) }
        }
    }
    return result.toList()
}

/** 颜色字符串（#RRGGBB / RGB 三元组 / 颜色名）→ ARGB；无法识别返回 null。 */
internal fun parseColor(value: String?): Int? {
    val text = value?.trim()?.takeIf { it.isNotEmpty() && it != "none" } ?: return null
    if (text.startsWith("rgb", ignoreCase = true) && text.contains('(')) {
        val parts = text.substringAfter('(').substringBefore(')')
            .split(',', ' ').mapNotNull { it.trim().toFloatOrNull() }
        if (parts.size >= 3) {
            val a = if (parts.size >= 4) (parts[3] * 255).toInt() else 255
            return (a shl 24) or
                (parts[0].toInt().coerceIn(0, 255) shl 16) or
                (parts[1].toInt().coerceIn(0, 255) shl 8) or
                parts[2].toInt().coerceIn(0, 255)
        }
        return null
    }
    val triples = text.split(' ', ',').mapNotNull { it.trim().toIntOrNull() }
    if (triples.size >= 3) {
        return (255 shl 24) or
            (triples[0].coerceIn(0, 255) shl 16) or
            (triples[1].coerceIn(0, 255) shl 8) or
            triples[2].coerceIn(0, 255)
    }
    return runCatching { android.graphics.Color.parseColor(text) }.getOrNull()
}

internal fun escapeXml(text: String): String = buildString(text.length) {
    text.forEach { ch ->
        when (ch) {
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '&' -> append("&amp;")
            '"' -> append("&quot;")
            '\'' -> append("&apos;")
            else -> append(ch)
        }
    }
}

/** 带缓存目录清理的文件名（避免非法字符）。 */
internal fun safeFileName(name: String): String =
    name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "viewer" }
