package com.freefile.tools.viewer

import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.BusyRow
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.ToolIo
import com.freefile.tools.kit.ToolWorkspace
import com.freefile.tools.kit.WorkChip
import com.freefile.tools.kit.WorkEmpty
import com.freefile.tools.kit.WorkIconButton
import com.freefile.tools.kit.WorkStatus
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.w3c.dom.Document
import org.w3c.dom.Element

// =====================================================================================
// F91 Office 版式预览：OOXML → 安全本地 HTML → WebView
// =====================================================================================

private const val XLSX_MAX_ROWS = 500
private const val XLSX_MAX_COLUMNS = 100
private const val MAX_MEDIA_FILE_BYTES = 32 * 1024 * 1024
private const val MAX_MEDIA_TOTAL_BYTES = 128 * 1024 * 1024

private data class OfficePreviewResult(
    val html: String,
    val text: String,
    val info: List<Pair<String, String>>,
    val baseUrl: String,
    val cacheDir: File
)

private data class ParsedOffice(
    val body: String,
    val text: String,
    val info: List<Pair<String, String>>
)

private data class OfficeRelationship(
    val id: String,
    val target: String,
    val type: String,
    val external: Boolean
)

private class OfficeMediaStore(zip: ZipFile, documentDir: File) {
    private val values = HashMap<String, String>()
    private val mediaDir = File(documentDir, "media").apply { mkdirs() }
    private var totalBytes = 0L

    val count: Int get() = values.size
    val root: File get() = mediaDir

    init {
        val entries = zip.entries()
        var index = 0
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (entry.isDirectory || !isSupportedImage(entry.name)) continue
            val normalized = normalizeOfficePart(entry.name) ?: continue
            if (!normalized.startsWith("word/media/") &&
                !normalized.startsWith("xl/media/") &&
                !normalized.startsWith("ppt/media/")
            ) continue
            if (totalBytes >= MAX_MEDIA_TOTAL_BYTES) break
            index++
            val extension = normalized.substringAfterLast('.', "bin")
                .lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
            val target = File(mediaDir, "image_$index.$extension")
            val canonicalRoot = mediaDir.canonicalPath + File.separator
            if (!target.canonicalPath.startsWith(canonicalRoot)) continue
            val copied = copyMedia(zip, entry.name, target)
            if (copied) values[normalized] = "media/${target.name}"
        }
    }

    private fun copyMedia(zip: ZipFile, entryName: String, target: File): Boolean {
        var written = 0L
        return try {
            zip.getInputStream(zip.getEntry(entryName)).use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        written += read
                        if (written > MAX_MEDIA_FILE_BYTES ||
                            totalBytes + written > MAX_MEDIA_TOTAL_BYTES
                        ) {
                            target.delete()
                            return false
                        }
                        output.write(buffer, 0, read)
                    }
                }
            }
            totalBytes += written
            true
        } catch (_: Throwable) {
            target.delete()
            false
        }
    }

    fun uri(partName: String?): String? {
        val normalized = normalizeOfficePart(partName ?: return null) ?: return null
        return values[normalized]
    }
}

private fun isSupportedImage(name: String): Boolean {
    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    // SVG/EMF/WMF 不作为 HTML 图片解出，避免主动内容和平台解码差异。
    return extension in setOf("png", "jpg", "jpeg", "gif", "bmp", "webp")
}

private object OfficeToolkit {
    fun preview(context: Context, path: String): OfficePreviewResult {
        val name = ToolIo.fileName(path)
        val extension = ToolIo.extensionOf(name)
        require(extension in setOf("docx", "docm", "xlsx", "xlsm", "pptx", "pptm")) {
            "请选择 docx/docm、xlsx/xlsm 或 pptx/pptm 文件"
        }
        val documentDir = File(
            File(context.cacheDir, "office_layout"),
            UUID.randomUUID().toString()
        ).apply { mkdirs() }
        val source = File(documentDir, "source.$extension")
        try {
            ToolIo.openInput(path).use { input ->
                source.outputStream().use { output -> input.copyTo(output) }
            }
            val outcome = ZipFile(source).use { zip ->
                val media = OfficeMediaStore(zip, documentDir)
                val parsed = when (extension) {
                    "docx", "docm" -> DocxRenderer(zip, media).render()
                    "xlsx", "xlsm" -> XlsxRenderer(zip, media).render()
                    else -> PptxRenderer(zip, media).render()
                }
                parsed to media.count
            }
            val parsed = outcome.first
            val info = parsed.info + listOf("本地图片" to "${outcome.second} 张")
            return OfficePreviewResult(
                html = officeHtml(parsed.body),
                text = parsed.text,
                info = info,
                baseUrl = File(documentDir, "preview.html").toURI().toString(),
                cacheDir = documentDir
            )
        } catch (t: Throwable) {
            documentDir.deleteRecursively()
            throw t
        } finally {
            source.delete()
        }
    }
}

private fun officeDocument(zip: ZipFile, name: String): Document {
    val xml = zipText(zip, name) ?: error("缺少 $name，可能不是有效的 Office 文档")
    if (Regex("<!(?:DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE).containsMatchIn(xml)) {
        error("Office XML 含不支持的外部实体声明")
    }
    return parseDomReader(xml)
}

private fun optionalOfficeDocument(zip: ZipFile, name: String): Document? {
    if (zipNames(zip).none { it == name }) return null
    return runCatching { officeDocument(zip, name) }.getOrNull()
}

private fun oa(element: Element?, name: String): String? =
    element?.let { attr(it, name) }

private fun children(element: Element?, name: String): List<Element> {
    if (element == null) return emptyList()
    return elementChildren(element).filter { localName(it).equals(name, ignoreCase = true) }
}

private fun child(element: Element?, name: String): Element? {
    if (element == null) return null
    return elementChildren(element).firstOrNull { localName(it).equals(name, ignoreCase = true) }
}

private fun descendant(element: Element?, name: String): Element? {
    if (element == null) return null
    if (localName(element).equals(name, ignoreCase = true)) return element
    elementChildren(element).forEach { descendant(it, name)?.let { hit -> return hit } }
    return null
}

private fun descendants(element: Element?, name: String): List<Element> {
    val result = ArrayList<Element>()
    walk(element ?: return result) {
        if (localName(it).equals(name, ignoreCase = true)) result.add(it)
    }
    return result
}

private fun relationshipId(element: Element): String? {
    val direct = element.getAttribute("r:id")
    if (direct.isNotEmpty()) return direct
    val attributes = element.attributes
    for (index in 0 until attributes.length) {
        val item = attributes.item(index)
        if (localName(item) == "id" && item.nodeName != "id") return item.nodeValue
    }
    return null
}

private fun relationships(zip: ZipFile, sourcePart: String): Map<String, OfficeRelationship> {
    val directory = sourcePart.substringBeforeLast('/', "")
    val file = sourcePart.substringAfterLast('/')
    val relsName = (if (directory.isEmpty()) "" else "$directory/") + "_rels/$file.rels"
    val document = optionalOfficeDocument(zip, relsName) ?: return emptyMap()
    val result = HashMap<String, OfficeRelationship>()
    elementChildren(document.documentElement).forEach { relation ->
        if (localName(relation) != "relationship") return@forEach
        val id = oa(relation, "Id") ?: return@forEach
        val target = oa(relation, "Target") ?: return@forEach
        result[id] = OfficeRelationship(
            id = id,
            target = target,
            type = oa(relation, "Type").orEmpty(),
            external = oa(relation, "TargetMode").equals("External", ignoreCase = true)
        )
    }
    return result
}

private fun normalizeOfficePart(raw: String): String? {
    if (raw.isBlank() || raw.contains('\u0000')) return null
    var value = raw.replace('\\', '/').substringBefore('#')
    if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(value)) return null
    value = value.trimStart('/')
    val parts = ArrayList<String>()
    value.split('/').forEach { part ->
        when (part) {
            "", "." -> Unit
            ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.lastIndex)
            else -> parts.add(part)
        }
    }
    return parts.joinToString("/").takeIf { it.isNotEmpty() }
}

private fun resolveOfficePart(sourcePart: String, relationship: OfficeRelationship): String? {
    if (relationship.external) return null
    val target = relationship.target.trim()
    if (target.isEmpty()) return null
    val combined = if (target.startsWith("/")) target else {
        sourcePart.substringBeforeLast('/', "").let { directory ->
            if (directory.isEmpty()) target else "$directory/$target"
        }
    }
    return normalizeOfficePart(combined)
}

private fun relatedImage(
    sourcePart: String,
    relationships: Map<String, OfficeRelationship>,
    id: String?,
    media: OfficeMediaStore
): String? {
    val relation = relationships[id ?: return null] ?: return null
    if (!relation.type.endsWith("/image")) return null
    return media.uri(resolveOfficePart(sourcePart, relation))
}

private fun readThemeColors(zip: ZipFile, partName: String): Map<String, String> {
    val defaults = linkedMapOf(
        "dk1" to "#000000", "lt1" to "#ffffff", "dk2" to "#44546a", "lt2" to "#e7e6e6",
        "accent1" to "#4472c4", "accent2" to "#ed7d31", "accent3" to "#a5a5a5",
        "accent4" to "#ffc000", "accent5" to "#5b9bd5", "accent6" to "#70ad47",
        "hlink" to "#0563c1", "folhlink" to "#954f72"
    )
    val document = optionalOfficeDocument(zip, partName) ?: return defaults
    val scheme = descendant(document.documentElement, "clrScheme") ?: return defaults
    elementChildren(scheme).forEach { entry ->
        officeColor(entry, defaults)?.let { defaults[localName(entry)] = it }
    }
    return defaults
}

private fun officeColor(parent: Element?, theme: Map<String, String>): String? {
    val color = elementChildren(parent ?: return null).firstOrNull {
        localName(it) in setOf("srgbclr", "schemeclr", "sysclr", "scrgbclr", "prstclr")
    } ?: return null
    val raw = when (localName(color)) {
        "srgbclr" -> oa(color, "val")
        "schemeclr" -> oa(color, "val")?.let(theme::get)
        "sysclr" -> oa(color, "lastClr") ?: oa(color, "val")
        "prstclr" -> presetColor(oa(color, "val"))
        "scrgbclr" -> {
            val r = oa(color, "r")?.toDoubleOrNull()
            val g = oa(color, "g")?.toDoubleOrNull()
            val b = oa(color, "b")?.toDoubleOrNull()
            if (r != null && g != null && b != null) {
                fun channel(value: Double): String =
                    (value.coerceIn(0.0, 100.0) * 2.55).toInt().toString(16).padStart(2, '0')
                "${channel(r)}${channel(g)}${channel(b)}"
            } else null
        }
        else -> null
    }
    return validHexColor(raw)
}

private fun validHexColor(raw: String?): String? {
    val value = raw?.trim()?.removePrefix("#") ?: return null
    val hex = when {
        value.matches(Regex("[0-9a-fA-F]{6}")) -> value
        value.matches(Regex("[0-9a-fA-F]{8}")) -> value.substring(2)
        else -> return null
    }
    return "#${hex.lowercase(Locale.ROOT)}"
}

private fun presetColor(name: String?): String? = when (name?.lowercase(Locale.ROOT)) {
    "black" -> "#000000"
    "white" -> "#ffffff"
    "red" -> "#ff0000"
    "green" -> "#008000"
    "blue" -> "#0000ff"
    "yellow" -> "#ffff00"
    "gray", "grey" -> "#808080"
    else -> null
}

private fun number(value: Double): String {
    val safe = if (value.isFinite()) value else 0.0
    return String.format(Locale.US, "%.3f", safe).trimEnd('0').trimEnd('.').ifEmpty { "0" }
}

private fun twips(raw: String?): Double? = raw?.toDoubleOrNull()?.let { it / 15.0 }
private fun emu(raw: String?): Double? = raw?.toDoubleOrNull()?.let { it / 9525.0 }
private fun onOff(element: Element?, default: Boolean = true): Boolean {
    if (element == null) return false
    val value = oa(element, "val") ?: return default
    return value !in setOf("0", "false", "off", "no", "none")
}

private fun safeFont(raw: String?): String? {
    val value = raw?.filter { it.isLetterOrDigit() || it == ' ' || it == '-' || it == '_' }
        ?.trim()?.take(80)?.takeIf { it.isNotEmpty() } ?: return null
    return "\"$value\",sans-serif"
}

private fun cssText(values: Map<String, String>): String =
    values.entries.joinToString("") { "${it.key}:${it.value};" }

private fun setDecoration(css: MutableMap<String, String>, decoration: String, enabled: Boolean) {
    val values = css["text-decoration"]?.split(' ')?.filter { it.isNotBlank() }?.toMutableSet()
        ?: mutableSetOf()
    if (enabled) values.add(decoration) else values.remove(decoration)
    if (values.isEmpty()) css.remove("text-decoration")
    else css["text-decoration"] = values.sorted().joinToString(" ")
}

// ------------------------------------------------------------- DOCX / DOCM

private data class DocxStyle(
    val basedOn: String?,
    val paragraphProperties: Element?,
    val runProperties: Element?
)

private class DocxStyles(zip: ZipFile) {
    private val styles = HashMap<String, DocxStyle>()
    var defaultParagraphProperties: Element? = null
    var defaultRunProperties: Element? = null

    init {
        optionalOfficeDocument(zip, "word/styles.xml")?.let { document ->
            val root = document.documentElement
            val defaults = child(root, "docDefaults")
            defaultParagraphProperties = descendant(child(defaults, "pPrDefault"), "pPr")
            defaultRunProperties = descendant(child(defaults, "rPrDefault"), "rPr")
            children(root, "style").forEach { style ->
                val id = oa(style, "styleId") ?: return@forEach
                styles[id] = DocxStyle(
                    basedOn = oa(child(style, "basedOn"), "val"),
                    paragraphProperties = child(style, "pPr"),
                    runProperties = child(style, "rPr")
                )
            }
        }
    }

    fun chain(id: String?): List<DocxStyle> {
        val result = ArrayList<DocxStyle>()
        val seen = HashSet<String>()
        var current = id
        while (current != null && seen.add(current)) {
            val style = styles[current] ?: break
            result.add(style)
            current = style.basedOn
        }
        return result.reversed()
    }

    fun paragraphStyleId(properties: Element?): String? = oa(child(properties, "pStyle"), "val")
    fun runStyleId(properties: Element?): String? = oa(child(properties, "rStyle"), "val")
}

private data class DocxPageSetup(
    val width: Double = 793.7,
    val height: Double = 1122.5,
    val marginTop: Double = 96.0,
    val marginRight: Double = 96.0,
    val marginBottom: Double = 96.0,
    val marginLeft: Double = 96.0
) {
    fun from(section: Element): DocxPageSetup {
        val size = child(section, "pgSz")
        val margin = child(section, "pgMar")
        var pageWidth = twips(oa(size, "w")) ?: width
        var pageHeight = twips(oa(size, "h")) ?: height
        if (oa(size, "orient").equals("landscape", true) && pageHeight > pageWidth) {
            val swap = pageWidth
            pageWidth = pageHeight
            pageHeight = swap
        }
        return copy(
            width = pageWidth.coerceIn(200.0, 2400.0),
            height = pageHeight.coerceIn(200.0, 3200.0),
            marginTop = twips(oa(margin, "top"))?.coerceIn(0.0, 600.0) ?: marginTop,
            marginRight = twips(oa(margin, "right"))?.coerceIn(0.0, 600.0) ?: marginRight,
            marginBottom = twips(oa(margin, "bottom"))?.coerceIn(0.0, 600.0) ?: marginBottom,
            marginLeft = twips(oa(margin, "left"))?.coerceIn(0.0, 600.0) ?: marginLeft
        )
    }
}

private class DocxRenderer(
    private val zip: ZipFile,
    private val media: OfficeMediaStore
) {
    private val sourcePart = "word/document.xml"
    private val relationships = relationships(zip, sourcePart)
    private val theme = readThemeColors(zip, "word/theme/theme1.xml")
    private val styles = DocxStyles(zip)
    private val pages = ArrayList<String>()
    private var pageSetup = DocxPageSetup()
    private var current = StringBuilder()
    private var imageCount = 0

    fun render(): ParsedOffice {
        val document = officeDocument(zip, sourcePart)
        val body = child(document.documentElement, "body") ?: error("DOCX 缺少正文")
        elementChildren(body).forEach { block ->
            if (localName(block) == "sectpr") {
                pageSetup = pageSetup.from(block)
                finishPage()
            } else renderBlock(block, null)
        }
        finishPage()
        val plain = StringBuilder()
        appendPlain(body, plain)
        val info = listOf(
            "类型" to "Word 版式文档",
            "页面" to "${pages.size} 页",
            "图片引用" to "$imageCount 处"
        )
        return ParsedOffice(
            body = pages.joinToString(""),
            text = plain.toString().trim().ifEmpty { "（文档无文字内容）" },
            info = info
        )
    }

    private fun finishPage() {
        if (current.isEmpty() && pages.isNotEmpty()) return
        val setup = pageSetup
        val style = cssText(
            linkedMapOf(
                "width" to "${number(setup.width)}px",
                "min-height" to "${number(setup.height)}px",
                "padding" to "${number(setup.marginTop)}px ${number(setup.marginRight)}px " +
                    "${number(setup.marginBottom)}px ${number(setup.marginLeft)}px"
            )
        )
        pages.add("<section class=\"docx-page\" style=\"$style\">$current</section>")
        current = StringBuilder()
    }

    private fun renderBlock(element: Element, output: StringBuilder?) {
        when (localName(element)) {
            "p" -> renderParagraph(element, output)
            "tbl" -> renderTable(element, output ?: current)
            "sdt", "sdtcontent", "customxml", "ins" -> elementChildren(element).forEach {
                renderBlock(it, output)
            }
            "sectpr" -> if (output == null) {
                pageSetup = pageSetup.from(element)
                finishPage()
            }
            else -> if (output != null) elementChildren(element).forEach { renderBlock(it, output) }
        }
    }

    private fun renderParagraph(paragraph: Element, output: StringBuilder?) {
        val properties = child(paragraph, "pPr")
        val paragraphCss = paragraphCss(properties)
        if (output == null && onOff(child(properties, "pageBreakBefore"))) finishPage()
        fun buffer(): StringBuilder = output ?: current
        buffer().append("<p class=\"docx-p\" style=\"$paragraphCss\">")
        elementChildren(paragraph).forEach { inline ->
            if (localName(inline) != "ppr") renderInline(inline, properties, output, null, paragraphCss)
        }
        buffer().append("</p>")
        if (output == null) {
            child(properties, "sectPr")?.let { section ->
                pageSetup = pageSetup.from(section)
                finishPage()
            }
        }
    }

    private fun renderInline(
        element: Element,
        paragraphProperties: Element?,
        output: StringBuilder?,
        inheritedRunCss: String?,
        paragraphCss: String
    ) {
        fun buffer(): StringBuilder = output ?: current
        when (localName(element)) {
            "r" -> {
                val runProperties = child(element, "rPr")
                val runCss = runCss(paragraphProperties, runProperties)
                elementChildren(element).forEach { runChild ->
                    if (localName(runChild) != "rpr") {
                        renderInline(runChild, paragraphProperties, output, runCss, paragraphCss)
                    }
                }
            }
            "t", "deltext" -> buffer().append(
                "<span style=\"${inheritedRunCss.orEmpty()}white-space:pre-wrap;\">" +
                    escapeXml(element.textContent) + "</span>"
            )
            "tab" -> buffer().append(
                "<span class=\"docx-tab\" style=\"${inheritedRunCss.orEmpty()}\">&#9;</span>"
            )
            "br", "cr" -> {
                val pageBreak = localName(element) == "br" && oa(element, "type") == "page"
                if (pageBreak && output == null) {
                    buffer().append("</p>")
                    finishPage()
                    current.append("<p class=\"docx-p\" style=\"$paragraphCss\">")
                } else buffer().append("<br>")
            }
            "nobreakhyphen" -> buffer().append("&#8209;")
            "softhyphen" -> buffer().append("&shy;")
            "drawing", "pict", "object" -> imageTag(element)?.let(buffer()::append)
            "instrtext", "delinstrtext" -> Unit
            else -> elementChildren(element).forEach {
                renderInline(it, paragraphProperties, output, inheritedRunCss, paragraphCss)
            }
        }
    }

    private fun imageTag(container: Element): String? {
        val blip = descendant(container, "blip")
        val imageData = descendant(container, "imagedata")
        val id = blip?.let { oa(it, "embed") } ?: imageData?.let { oa(it, "id") }
        val source = relatedImage(sourcePart, relationships, id, media) ?: return null
        imageCount++
        val extent = descendant(container, "extent")
        val width = emu(oa(extent, "cx"))
        val height = emu(oa(extent, "cy"))
        val dimensions = StringBuilder("max-width:100%;")
        if (width != null && width > 0) dimensions.append("width:${number(width)}px;")
        if (height != null && height > 0) dimensions.append("height:${number(height)}px;")
        dimensions.append("object-fit:contain;")
        val properties = descendant(container, "docPr") ?: descendant(container, "cNvPr")
        val alt = oa(properties, "descr") ?: oa(properties, "name") ?: "文档图片"
        return "<img class=\"docx-image\" src=\"$source\" alt=\"${escapeXml(alt)}\" " +
            "style=\"$dimensions\">"
    }

    private fun paragraphCss(properties: Element?): String {
        val css = linkedMapOf("margin" to "0")
        applyParagraphProperties(css, styles.defaultParagraphProperties)
        styles.chain(styles.paragraphStyleId(properties)).forEach {
            applyParagraphProperties(css, it.paragraphProperties)
        }
        applyParagraphProperties(css, properties)
        applyRunProperties(css, styles.defaultRunProperties)
        styles.chain(styles.paragraphStyleId(properties)).forEach { applyRunProperties(css, it.runProperties) }
        applyRunProperties(css, child(properties, "rPr"))
        return cssText(css)
    }

    private fun runCss(paragraphProperties: Element?, runProperties: Element?): String {
        val css = LinkedHashMap<String, String>()
        applyRunProperties(css, styles.defaultRunProperties)
        styles.chain(styles.paragraphStyleId(paragraphProperties)).forEach {
            applyRunProperties(css, it.runProperties)
        }
        applyRunProperties(css, child(paragraphProperties, "rPr"))
        styles.chain(styles.runStyleId(runProperties)).forEach { applyRunProperties(css, it.runProperties) }
        applyRunProperties(css, runProperties)
        return cssText(css)
    }

    private fun applyParagraphProperties(css: MutableMap<String, String>, properties: Element?) {
        if (properties == null) return
        child(properties, "jc")?.let {
            css["text-align"] = when (oa(it, "val")?.lowercase(Locale.ROOT)) {
                "center" -> "center"
                "right", "end" -> "right"
                "both", "distribute" -> "justify"
                else -> "left"
            }
        }
        child(properties, "ind")?.let { indent ->
            twips(oa(indent, "left") ?: oa(indent, "start"))?.let {
                css["margin-left"] = "${number(it)}px"
            }
            twips(oa(indent, "right") ?: oa(indent, "end"))?.let {
                css["margin-right"] = "${number(it)}px"
            }
            twips(oa(indent, "firstLine"))?.let { css["text-indent"] = "${number(it)}px" }
            twips(oa(indent, "hanging"))?.let { css["text-indent"] = "-${number(it)}px" }
        }
        child(properties, "spacing")?.let { spacing ->
            twips(oa(spacing, "before"))?.let { css["margin-top"] = "${number(it)}px" }
            twips(oa(spacing, "after"))?.let { css["margin-bottom"] = "${number(it)}px" }
            val line = oa(spacing, "line")?.toDoubleOrNull()
            if (line != null) {
                when (oa(spacing, "lineRule")) {
                    "exact", "atLeast" -> css["line-height"] = "${number(line / 15.0)}px"
                    else -> css["line-height"] = number(line / 240.0)
                }
            }
        }
        child(properties, "shd")?.let { shading ->
            validHexColor(oa(shading, "fill"))?.let { css["background"] = it }
        }
        child(properties, "pBdr")?.let { borders -> applyBorders(css, borders) }
    }

    private fun applyRunProperties(css: MutableMap<String, String>, properties: Element?) {
        if (properties == null) return
        child(properties, "b")?.let { css["font-weight"] = if (onOff(it)) "700" else "400" }
        child(properties, "i")?.let { css["font-style"] = if (onOff(it)) "italic" else "normal" }
        child(properties, "u")?.let {
            setDecoration(css, "underline", oa(it, "val") != "none")
        }
        child(properties, "strike")?.let { setDecoration(css, "line-through", onOff(it)) }
        child(properties, "dstrike")?.let { setDecoration(css, "line-through", onOff(it)) }
        val size = oa(child(properties, "sz"), "val")?.toDoubleOrNull()
            ?: oa(child(properties, "szCs"), "val")?.toDoubleOrNull()
        if (size != null && size > 0) css["font-size"] = "${number(size / 2.0)}pt"
        child(properties, "color")?.let { color ->
            validHexColor(oa(color, "val"))?.let { css["color"] = it }
                ?: oa(color, "themeColor")?.let(theme::get)?.let { css["color"] = it }
        }
        child(properties, "rFonts")?.let { fonts ->
            safeFont(
                oa(fonts, "ascii") ?: oa(fonts, "hAnsi") ?: oa(fonts, "eastAsia")
            )?.let { css["font-family"] = it }
        }
        child(properties, "shd")?.let { shading ->
            validHexColor(oa(shading, "fill"))?.let { css["background"] = it }
        }
        child(properties, "highlight")?.let { highlight ->
            wordHighlight(oa(highlight, "val"))?.let { css["background"] = it }
        }
        child(properties, "vertAlign")?.let {
            when (oa(it, "val")) {
                "superscript" -> {
                    css["vertical-align"] = "super"
                    css["font-size"] = "0.75em"
                }
                "subscript" -> {
                    css["vertical-align"] = "sub"
                    css["font-size"] = "0.75em"
                }
            }
        }
        child(properties, "caps")?.let { if (onOff(it)) css["text-transform"] = "uppercase" }
        child(properties, "smallCaps")?.let { if (onOff(it)) css["font-variant"] = "small-caps" }
        child(properties, "spacing")?.let {
            twips(oa(it, "val"))?.let { value -> css["letter-spacing"] = "${number(value)}px" }
        }
        child(properties, "vanish")?.let { if (onOff(it)) css["display"] = "none" }
    }

    private fun applyBorders(css: MutableMap<String, String>, borders: Element) {
        elementChildren(borders).forEach { border ->
            val side = when (localName(border)) {
                "top", "left", "bottom", "right" -> localName(border)
                else -> return@forEach
            }
            if (oa(border, "val") in setOf("nil", "none")) {
                css["border-$side"] = "none"
            } else {
                val width = (oa(border, "sz")?.toDoubleOrNull()?.div(8.0) ?: 1.0).coerceAtLeast(0.5)
                val color = validHexColor(oa(border, "color")) ?: "#808080"
                val style = if (oa(border, "val")?.contains("dash", true) == true) "dashed" else "solid"
                css["border-$side"] = "${number(width)}px $style $color"
            }
        }
    }

    private fun renderTable(table: Element, output: StringBuilder) {
        val properties = child(table, "tblPr")
        val tableCss = linkedMapOf("border-collapse" to "collapse", "margin" to "6px 0")
        child(properties, "tblW")?.let { width ->
            when (oa(width, "type")) {
                "dxa" -> twips(oa(width, "w"))?.let { tableCss["width"] = "${number(it)}px" }
                "pct" -> oa(width, "w")?.toDoubleOrNull()?.let {
                    tableCss["width"] = "${number(it / 50.0)}%"
                }
                else -> tableCss["width"] = "100%"
            }
        } ?: tableCss.put("width", "100%")
        child(properties, "tblBorders")?.let { borders -> applyBorders(tableCss, borders) }
        child(properties, "shd")?.let { shading ->
            validHexColor(oa(shading, "fill"))?.let { tableCss["background"] = it }
        }
        output.append("<table class=\"docx-table\" style=\"${cssText(tableCss)}\">")
        val grid = child(table, "tblGrid")
        if (grid != null) {
            output.append("<colgroup>")
            elementChildren(grid).forEach { column ->
                val width = twips(oa(column, "w")) ?: 80.0
                output.append("<col style=\"width:${number(width)}px\">")
            }
            output.append("</colgroup>")
        }
        val rows = children(table, "tr")
        val verticalSpans = verticalSpans(rows)
        rows.forEachIndexed { rowIndex, row ->
            output.append("<tr>")
            children(row, "tc").forEachIndexed { cellIndex, cell ->
                val cellProperties = child(cell, "tcPr")
                val span = oa(child(cellProperties, "gridSpan"), "val")?.toIntOrNull()
                    ?.coerceIn(1, 100) ?: 1
                val merge = child(cellProperties, "vMerge")
                val continuation = merge != null && oa(merge, "val") != "restart"
                if (!continuation) {
                    val cellCss = linkedMapOf("vertical-align" to "top")
                    val rowspan = verticalSpans[rowIndex to cellIndex]
                    if (rowspan != null && rowspan > 1) cellCss["min-height"] = "${rowspan * 12}px"
                    child(cellProperties, "tcW")?.let { width ->
                        if (oa(width, "type") == "dxa") {
                            twips(oa(width, "w"))?.let { cellCss["width"] = "${number(it)}px" }
                        }
                    }
                    child(cellProperties, "vAlign")?.let {
                        cellCss["vertical-align"] = when (oa(it, "val")) {
                            "center" -> "middle"
                            "bottom" -> "bottom"
                            else -> "top"
                        }
                    }
                    child(cellProperties, "shd")?.let { shading ->
                        validHexColor(oa(shading, "fill"))?.let { cellCss["background"] = it }
                    }
                    child(cellProperties, "tcBorders")?.let { borders -> applyBorders(cellCss, borders) }
                    child(cellProperties, "tcMar")?.let { margins ->
                        val top = twips(oa(child(margins, "top"), "w")) ?: 5.0
                        val right = twips(oa(child(margins, "right"), "w")) ?: 5.0
                        val bottom = twips(oa(child(margins, "bottom"), "w")) ?: 5.0
                        val left = twips(oa(child(margins, "left"), "w")) ?: 5.0
                        cellCss["padding"] = "${number(top)}px ${number(right)}px " +
                            "${number(bottom)}px ${number(left)}px"
                    }
                    output.append("<td")
                    if (span > 1) output.append(" colspan=\"$span\"")
                    if (rowspan != null && rowspan > 1) output.append(" rowspan=\"$rowspan\"")
                    output.append(" style=\"${cssText(cellCss)}\">")
                    elementChildren(cell).forEach { renderBlock(it, output) }
                    output.append("</td>")
                }
            }
            output.append("</tr>")
        }
        output.append("</table>")
    }

    private fun verticalSpans(rows: List<Element>): Map<Pair<Int, Int>, Int> {
        val layouts = rows.map { row ->
            var logicalColumn = 0
            children(row, "tc").map { cell ->
                val properties = child(cell, "tcPr")
                val span = oa(child(properties, "gridSpan"), "val")?.toIntOrNull()
                    ?.coerceIn(1, 100) ?: 1
                val layout = Triple(logicalColumn, span, cell)
                logicalColumn += span
                layout
            }
        }
        val result = HashMap<Pair<Int, Int>, Int>()
        layouts.forEachIndexed { rowIndex, cells ->
            cells.forEachIndexed cellLoop@ { cellIndex, layout ->
                val properties = child(layout.third, "tcPr")
                val merge = child(properties, "vMerge")
                if (merge == null || oa(merge, "val") != "restart") return@cellLoop
                var count = 1
                for (nextRow in rowIndex + 1 until layouts.size) {
                    val next = layouts[nextRow].firstOrNull { it.first == layout.first } ?: break
                    val nextProperties = child(next.third, "tcPr")
                    val nextMerge = child(nextProperties, "vMerge")
                    if (nextMerge == null || oa(nextMerge, "val") == "restart" || next.second != layout.second) {
                        break
                    }
                    count++
                }
                result[rowIndex to cellIndex] = count
            }
        }
        return result
    }

    private fun appendPlain(element: Element, output: StringBuilder) {
        when (localName(element)) {
            "t", "deltext" -> output.append(element.textContent)
            "tab" -> output.append('\t')
            "br", "cr" -> output.append('\n')
            "p" -> {
                elementChildren(element).forEach { appendPlain(it, output) }
                output.append('\n')
            }
            "tc" -> {
                elementChildren(element).forEach { appendPlain(it, output) }
                output.append('\t')
            }
            "tr" -> {
                elementChildren(element).forEach { appendPlain(it, output) }
                output.append('\n')
            }
            "instrtext", "delinstrtext", "drawing", "pict", "object" -> Unit
            else -> elementChildren(element).forEach { appendPlain(it, output) }
        }
    }
}

private fun wordHighlight(name: String?): String? = when (name) {
    "yellow" -> "#ffff00"
    "green" -> "#00ff00"
    "cyan" -> "#00ffff"
    "magenta" -> "#ff00ff"
    "blue" -> "#0000ff"
    "red" -> "#ff0000"
    "darkBlue" -> "#000080"
    "darkCyan" -> "#008080"
    "darkGreen" -> "#008000"
    "darkMagenta" -> "#800080"
    "darkRed" -> "#800000"
    "darkYellow" -> "#808000"
    "darkGray" -> "#808080"
    "lightGray" -> "#c0c0c0"
    "black" -> "#000000"
    else -> null
}

// ------------------------------------------------------------- XLSX / XLSM

private class XlsxStyles(zip: ZipFile, private val theme: Map<String, String>) {
    private val cellStyles: List<String>

    init {
        val root = optionalOfficeDocument(zip, "xl/styles.xml")?.documentElement
        val fonts = children(child(root, "fonts"), "font").map(::fontCss)
        val fills = children(child(root, "fills"), "fill").map(::fillCss)
        val borders = children(child(root, "borders"), "border").map(::borderCss)
        cellStyles = children(child(root, "cellXfs"), "xf").map { format ->
            val css = LinkedHashMap<String, String>()
            oa(format, "fontId")?.toIntOrNull()?.let { fonts.getOrNull(it) }?.let(css::putAll)
            oa(format, "fillId")?.toIntOrNull()?.let { fills.getOrNull(it) }?.let(css::putAll)
            oa(format, "borderId")?.toIntOrNull()?.let { borders.getOrNull(it) }?.let(css::putAll)
            child(format, "alignment")?.let { alignment ->
                css["text-align"] = when (oa(alignment, "horizontal")) {
                    "center", "centerContinuous" -> "center"
                    "right" -> "right"
                    "justify", "distributed" -> "justify"
                    else -> "left"
                }
                css["vertical-align"] = when (oa(alignment, "vertical")) {
                    "center" -> "middle"
                    "bottom" -> "bottom"
                    else -> "top"
                }
                if (oa(alignment, "wrapText") in setOf("1", "true")) {
                    css["white-space"] = "pre-wrap"
                    css["overflow-wrap"] = "anywhere"
                }
                oa(alignment, "indent")?.toIntOrNull()?.takeIf { it > 0 }?.let {
                    css["padding-left"] = "${it * 12 + 4}px"
                }
                oa(alignment, "textRotation")?.toIntOrNull()?.takeIf { it != 0 }?.let {
                    if (it == 255) css["writing-mode"] = "vertical-rl"
                    else css["transform"] = "rotate(${-it}deg)"
                }
            }
            css
        }.map(::cssText)
    }

    fun style(index: Int): String = cellStyles.getOrNull(index).orEmpty()

    private fun fontCss(font: Element): Map<String, String> {
        val css = LinkedHashMap<String, String>()
        if (child(font, "b") != null && onOff(child(font, "b"))) css["font-weight"] = "700"
        if (child(font, "i") != null && onOff(child(font, "i"))) css["font-style"] = "italic"
        if (child(font, "u") != null) setDecoration(css, "underline", true)
        if (child(font, "strike") != null && onOff(child(font, "strike"))) {
            setDecoration(css, "line-through", true)
        }
        oa(child(font, "sz"), "val")?.toDoubleOrNull()?.takeIf { it > 0 }?.let {
            css["font-size"] = "${number(it)}pt"
        }
        xlsxColor(child(font, "color"))?.let { css["color"] = it }
        safeFont(oa(child(font, "name"), "val"))?.let { css["font-family"] = it }
        return css
    }

    private fun fillCss(fill: Element): Map<String, String> {
        val pattern = child(fill, "patternFill") ?: return emptyMap()
        val type = oa(pattern, "patternType")
        val color = when (type) {
            "solid" -> xlsxColor(child(pattern, "fgColor")) ?: xlsxColor(child(pattern, "bgColor"))
            "gray125", "gray0625" -> xlsxColor(child(pattern, "bgColor"))
            else -> null
        }
        return if (color == null) emptyMap() else mapOf("background" to color)
    }

    private fun borderCss(border: Element): Map<String, String> {
        val css = LinkedHashMap<String, String>()
        elementChildren(border).forEach { side ->
            val name = localName(side)
            if (name !in setOf("left", "right", "top", "bottom")) return@forEach
            val style = oa(side, "style") ?: return@forEach
            if (style == "none") return@forEach
            val width = when {
                style.contains("thick", true) -> 3
                style.contains("medium", true) -> 2
                else -> 1
            }
            val line = if (style.contains("dash", true)) "dashed" else "solid"
            css["border-$name"] = "${width}px $line ${xlsxColor(child(side, "color")) ?: "#a6a6a6"}"
        }
        return css
    }

    private fun xlsxColor(color: Element?): String? {
        if (color == null) return null
        validHexColor(oa(color, "rgb"))?.let { return it }
        oa(color, "theme")?.toIntOrNull()?.let { index ->
            val order = listOf(
                "lt1", "dk1", "lt2", "dk2", "accent1", "accent2", "accent3",
                "accent4", "accent5", "accent6", "hlink", "folhlink"
            )
            order.getOrNull(index)?.let { theme[it] }?.let { return it }
        }
        oa(color, "indexed")?.toIntOrNull()?.let { return indexedColor(it) }
        return null
    }
}

private fun indexedColor(index: Int): String? {
    val colors = listOf(
        "#000000", "#ffffff", "#ff0000", "#00ff00", "#0000ff", "#ffff00", "#ff00ff", "#00ffff",
        "#000000", "#ffffff", "#ff0000", "#00ff00", "#0000ff", "#ffff00", "#ff00ff", "#00ffff",
        "#800000", "#008000", "#000080", "#808000", "#800080", "#008080", "#c0c0c0", "#808080",
        "#9999ff", "#993366", "#ffffcc", "#ccffff", "#660066", "#ff8080", "#0066cc", "#ccccff",
        "#000080", "#ff00ff", "#ffff00", "#00ffff", "#800080", "#800000", "#008080", "#0000ff",
        "#00ccff", "#ccffff", "#ccffcc", "#ffff99", "#99ccff", "#ff99cc", "#cc99ff", "#ffcc99",
        "#3366ff", "#33cccc", "#99cc00", "#ffcc00", "#ff9900", "#ff6600", "#666699", "#969696",
        "#003366", "#339966", "#003300", "#333300", "#993300", "#993366", "#333399", "#333333"
    )
    return colors.getOrNull(index)
}

private data class XlsxCell(val value: String, val styleId: Int?)
private data class XlsxColumn(val width: Double, val hidden: Boolean, val styleId: Int)
private data class XlsxMerge(val row: Int, val column: Int, val rowEnd: Int, val columnEnd: Int)

private class XlsxRenderer(
    private val zip: ZipFile,
    @Suppress("UNUSED_PARAMETER") media: OfficeMediaStore
) {
    private val workbookPart = "xl/workbook.xml"
    private val relationships = relationships(zip, workbookPart)
    private val theme = readThemeColors(zip, "xl/theme/theme1.xml")
    private val styles = XlsxStyles(zip, theme)
    private val sharedStrings = readSharedStrings()
    private var truncatedSheets = 0

    fun render(): ParsedOffice {
        val workbook = officeDocument(zip, workbookPart)
        val sheets = children(child(workbook.documentElement, "sheets"), "sheet")
        if (sheets.isEmpty()) error("XLSX 未找到工作表")
        val html = StringBuilder()
        val plain = StringBuilder()
        var displayed = 0
        sheets.forEachIndexed { index, sheet ->
            val relation = relationshipId(sheet)?.let(relationships::get)
            val part = relation?.let { resolveOfficePart(workbookPart, it) }
            if (part == null || !part.startsWith("xl/worksheets/")) return@forEachIndexed
            val document = runCatching { officeDocument(zip, part) }.getOrNull() ?: return@forEachIndexed
            val name = oa(sheet, "name")?.takeIf { it.isNotBlank() } ?: "工作表 ${index + 1}"
            val hidden = oa(sheet, "state")?.let { it != "visible" } == true
            renderSheet(document, name, hidden, html, plain)
            displayed++
        }
        if (displayed == 0) error("XLSX 工作表关系无效")
        val info = ArrayList<Pair<String, String>>()
        info.add("类型" to "Excel 工作簿")
        info.add("工作表" to "$displayed 个")
        info.add("预览上限" to "$XLSX_MAX_ROWS 行 × $XLSX_MAX_COLUMNS 列")
        if (truncatedSheets > 0) info.add("截断" to "$truncatedSheets 个工作表")
        return ParsedOffice(
            body = html.toString(),
            text = plain.toString().trim().ifEmpty { "（工作簿无数据）" },
            info = info
        )
    }

    private fun readSharedStrings(): List<String> {
        val document = optionalOfficeDocument(zip, "xl/sharedStrings.xml") ?: return emptyList()
        return descendants(document.documentElement, "si").map { item ->
            richText(item).trimEnd('\n')
        }
    }

    private fun richText(element: Element): String {
        val result = StringBuilder()
        fun visit(node: Element) {
            when (localName(node)) {
                "t" -> result.append(node.textContent)
                "tab" -> result.append('\t')
                "br", "cr" -> result.append('\n')
                "p" -> {
                    elementChildren(node).forEach(::visit)
                    result.append('\n')
                    return
                }
                else -> elementChildren(node).forEach(::visit)
            }
        }
        visit(element)
        return result.toString()
    }

    private fun renderSheet(
        document: Document,
        name: String,
        hidden: Boolean,
        html: StringBuilder,
        plain: StringBuilder
    ) {
        val root = document.documentElement
        val cells = HashMap<Long, XlsxCell>()
        val rowHeights = HashMap<Int, Double>()
        val rowStyles = HashMap<Int, Int>()
        val hiddenRows = HashSet<Int>()
        var maxRow = 0
        var maxColumn = 0
        var previousRow = 0
        val rows = children(child(root, "sheetData"), "row")
        rows.forEach { row ->
            val rowNumber = oa(row, "r")?.toIntOrNull() ?: (previousRow + 1)
            previousRow = rowNumber
            if (rowNumber <= 0) return@forEach
            maxRow = maxOf(maxRow, rowNumber)
            if (rowNumber <= XLSX_MAX_ROWS) {
                oa(row, "ht")?.toDoubleOrNull()?.takeIf { it > 0 }?.let { rowHeights[rowNumber] = it }
                if (oa(row, "hidden") in setOf("1", "true")) hiddenRows.add(rowNumber)
                if (oa(row, "customFormat") in setOf("1", "true")) {
                    oa(row, "s")?.toIntOrNull()?.let { rowStyles[rowNumber] = it }
                }
            }
            var previousColumn = 0
            children(row, "c").forEach { cell ->
                val reference = oa(cell, "r")
                val column = reference?.let(::cellReference)?.second ?: (previousColumn + 1)
                previousColumn = column
                if (column <= 0) return@forEach
                maxColumn = maxOf(maxColumn, column)
                if (rowNumber <= XLSX_MAX_ROWS && column <= XLSX_MAX_COLUMNS) {
                    cells[cellKey(rowNumber, column)] = XlsxCell(
                        value = cellValue(cell),
                        styleId = oa(cell, "s")?.toIntOrNull()
                    )
                }
            }
        }
        val columns = readColumns(root)
        val visibleRows = minOf(maxRow, XLSX_MAX_ROWS)
        val visibleColumns = minOf(maxColumn, XLSX_MAX_COLUMNS)
        val truncated = maxRow > XLSX_MAX_ROWS || maxColumn > XLSX_MAX_COLUMNS
        if (truncated) truncatedSheets++
        val merges = readMerges(root, visibleRows, visibleColumns)
        val mergeStarts = merges.associateBy { it.row to it.column }
        val covered = HashSet<Pair<Int, Int>>()
        merges.forEach { merge ->
            for (row in merge.row..merge.rowEnd) {
                for (column in merge.column..merge.columnEnd) {
                    if (row != merge.row || column != merge.column) covered.add(row to column)
                }
            }
        }

        html.append("<section class=\"xlsx-sheet\"><h2>")
            .append(escapeXml(name))
        if (hidden) html.append(" <span class=\"muted\">（隐藏工作表）</span>")
        html.append("</h2>")
        if (truncated) {
            html.append("<div class=\"office-notice\">仅预览前 $XLSX_MAX_ROWS 行、前 $XLSX_MAX_COLUMNS 列；")
                .append("原始数据范围约为 $maxRow 行 × $maxColumn 列，超出部分已截断。</div>")
        }
        if (maxRow == 0 || maxColumn == 0) {
            html.append("<div class=\"office-notice\">此工作表没有可显示的单元格数据。</div></section>")
            plain.append("===== ").append(name).append(" =====\n（无数据）\n\n")
            return
        }
        html.append("<div class=\"xlsx-scroll\"><table class=\"xlsx-table\"><colgroup>")
            .append("<col class=\"xlsx-corner-col\">")
        for (column in 1..visibleColumns) {
            val definition = columns[column]
            val width = definition?.width ?: 88.0
            val visibility = if (definition?.hidden == true) "display:none;" else ""
            html.append("<col style=\"width:${number(width)}px;$visibility\">")
        }
        html.append("</colgroup><thead><tr><th class=\"xlsx-corner\"></th>")
        for (column in 1..visibleColumns) {
            val visibility = if (columns[column]?.hidden == true) " style=\"display:none\"" else ""
            html.append("<th class=\"xlsx-column-head\"$visibility>").append(columnName(column)).append("</th>")
        }
        html.append("</tr></thead><tbody>")
        for (row in 1..visibleRows) {
            val rowCss = StringBuilder()
            if (row in hiddenRows) rowCss.append("display:none;")
            rowHeights[row]?.let { rowCss.append("height:${number(it)}pt;") }
            html.append("<tr style=\"$rowCss\"><th class=\"xlsx-row-head\">$row</th>")
            for (column in 1..visibleColumns) {
                if (columns[column]?.hidden == true) continue
                if ((row to column) in covered) continue
                val cell = cells[cellKey(row, column)]
                val merge = mergeStarts[row to column]
                val styleId = cell?.styleId ?: rowStyles[row] ?: columns[column]?.styleId ?: 0
                html.append("<td")
                if (merge != null) {
                    val rowSpan = merge.rowEnd - merge.row + 1
                    val columnSpan = merge.columnEnd - merge.column + 1
                    if (rowSpan > 1) html.append(" rowspan=\"$rowSpan\"")
                    if (columnSpan > 1) html.append(" colspan=\"$columnSpan\"")
                }
                html.append(" style=\"").append(styles.style(styleId)).append("\">")
                    .append(escapeXml(cell?.value.orEmpty())).append("</td>")
            }
            html.append("</tr>")
        }
        html.append("</tbody></table></div></section>")

        plain.append("===== ").append(name).append(" =====\n")
        for (row in 1..visibleRows) {
            val values = Array(visibleColumns) { column -> cells[cellKey(row, column + 1)]?.value.orEmpty() }
            val last = values.indexOfLast { it.isNotEmpty() }
            if (last >= 0) plain.append(values.take(last + 1).joinToString("\t")).append('\n')
        }
        plain.append('\n')
    }

    private fun readColumns(root: Element): Map<Int, XlsxColumn> {
        val result = HashMap<Int, XlsxColumn>()
        children(root, "cols").forEach { container ->
            children(container, "col").forEach { column ->
                val first = oa(column, "min")?.toIntOrNull() ?: return@forEach
                val last = oa(column, "max")?.toIntOrNull() ?: first
                val width = oa(column, "width")?.toDoubleOrNull()?.let { (it * 7.0 + 6.0).coerceIn(12.0, 600.0) }
                    ?: 88.0
                val definition = XlsxColumn(
                    width = width,
                    hidden = oa(column, "hidden") in setOf("1", "true"),
                    styleId = oa(column, "style")?.toIntOrNull() ?: 0
                )
                for (index in first..minOf(last, XLSX_MAX_COLUMNS)) {
                    if (index > 0) result[index] = definition
                }
            }
        }
        return result
    }

    private fun readMerges(root: Element, maxRows: Int, maxColumns: Int): List<XlsxMerge> {
        val result = ArrayList<XlsxMerge>()
        children(root, "mergeCells").forEach { container ->
            children(container, "mergeCell").forEach { merge ->
                val reference = oa(merge, "ref") ?: return@forEach
                val startText = reference.substringBefore(':')
                val endText = reference.substringAfter(':', startText)
                val start = cellReference(startText) ?: return@forEach
                val end = cellReference(endText) ?: return@forEach
                if (start.first > maxRows || start.second > maxColumns) return@forEach
                result.add(
                    XlsxMerge(
                        row = start.first,
                        column = start.second,
                        rowEnd = minOf(end.first, maxRows),
                        columnEnd = minOf(end.second, maxColumns)
                    )
                )
            }
        }
        return result
    }

    private fun cellValue(cell: Element): String {
        val type = oa(cell, "t")
        val cached = descendant(cell, "v")?.textContent
        return when (type) {
            "s" -> cached?.toIntOrNull()?.let { sharedStrings.getOrNull(it) }.orEmpty()
            "inlineStr" -> child(cell, "is")?.let(::richText)?.trimEnd('\n').orEmpty()
            "b" -> cached?.let { if (it == "1" || it.equals("true", true)) "TRUE" else "FALSE" }.orEmpty()
            "str", "e", "d", "n", null -> cached.orEmpty()
            else -> cached ?: descendant(cell, "t")?.textContent.orEmpty()
        }
    }
}

private fun cellKey(row: Int, column: Int): Long = row.toLong() * 128L + column

private fun cellReference(reference: String): Pair<Int, Int>? {
    val match = Regex("^\\$?([A-Za-z]+)\\$?([0-9]+)$").matchEntire(reference.trim()) ?: return null
    val row = match.groupValues[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
    var column = 0
    match.groupValues[1].uppercase(Locale.ROOT).forEach { letter ->
        if (column > 10000) return null
        column = column * 26 + (letter - 'A' + 1)
    }
    return row to column
}

private fun columnName(column: Int): String {
    var value = column
    val result = StringBuilder()
    while (value > 0) {
        val remainder = (value - 1) % 26
        result.insert(0, ('A' + remainder))
        value = (value - 1) / 26
    }
    return result.toString()
}

// ------------------------------------------------------------- PPTX / PPTM

private class PptxRenderer(
    private val zip: ZipFile,
    private val media: OfficeMediaStore
) {
    private val presentationPart = "ppt/presentation.xml"
    private val theme = readThemeColors(zip, "ppt/theme/theme1.xml")

    fun render(): ParsedOffice {
        val presentation = officeDocument(zip, presentationPart)
        val size = child(presentation.documentElement, "sldSz")
        val width = emu(oa(size, "cx"))?.takeIf { it > 0 } ?: 1280.0
        val height = emu(oa(size, "cy"))?.takeIf { it > 0 } ?: 720.0
        val presentationRelationships = relationships(zip, presentationPart)
        val slideParts = children(descendant(presentation.documentElement, "sldIdLst"), "sldId")
            .mapNotNull { slideId ->
                relationshipId(slideId)?.let(presentationRelationships::get)?.let {
                    resolveOfficePart(presentationPart, it)
                }
            }
            .filter { it.startsWith("ppt/slides/") && it.endsWith(".xml") }
            .ifEmpty {
                zipNames(zip).filter { Regex("ppt/slides/slide[0-9]+\\.xml$").matches(it) }
                    .sortedBy { Regex("([0-9]+)\\.xml$").find(it)?.groupValues?.get(1)?.toIntOrNull() ?: 0 }
            }
        if (slideParts.isEmpty()) error("PPTX 未找到幻灯片")
        val html = StringBuilder()
        val plain = StringBuilder()
        slideParts.forEachIndexed { index, part ->
            val slide = officeDocument(zip, part)
            renderSlide(slide, part, index, width, height, html, plain)
        }
        return ParsedOffice(
            body = html.toString(),
            text = plain.toString().trim().ifEmpty { "（幻灯片无文字内容）" },
            info = listOf(
                "类型" to "PowerPoint 版式演示",
                "幻灯片" to "${slideParts.size} 页",
                "画布" to "${number(width)} × ${number(height)} px"
            )
        )
    }

    private fun renderSlide(
        document: Document,
        part: String,
        index: Int,
        width: Double,
        height: Double,
        html: StringBuilder,
        plain: StringBuilder
    ) {
        val root = document.documentElement
        val content = child(root, "cSld") ?: error("幻灯片缺少 cSld")
        val background = descendant(child(content, "bg"), "bgPr")?.let { fillCss(it) }
            ?.let { cssText(it) }.orEmpty()
        html.append("<section class=\"ppt-slide\"><div class=\"ppt-slide-title\">第 ${index + 1} 页</div>")
            .append("<div class=\"ppt-slide-fit\" data-width=\"${number(width)}\" data-height=\"${number(height)}\">")
            .append("<div class=\"ppt-canvas\" style=\"width:${number(width)}px;height:${number(height)}px;$background\">")
        child(content, "spTree")?.let { tree -> renderTree(tree, part, html, 0) }
        html.append("</div></div></section>")
        plain.append("===== 第 ${index + 1} 页 =====\n")
        descendants(content, "p").forEach { paragraph ->
            val text = paragraphText(paragraph)
            if (text.isNotBlank()) plain.append(text).append('\n')
        }
        plain.append('\n')
    }

    private fun renderTree(tree: Element, slidePart: String, html: StringBuilder, depth: Int) {
        if (depth > 12) return
        elementChildren(tree).forEach { element ->
            when (localName(element)) {
                "sp", "cxnsp" -> renderShape(element, html)
                "pic" -> renderPicture(element, slidePart, html)
                "grpsp" -> renderTree(element, slidePart, html, depth + 1)
            }
        }
    }

    private fun positionCss(element: Element): MutableMap<String, String> {
        val properties = child(element, "spPr") ?: child(element, "grpSpPr")
        val transform = child(properties, "xfrm")
        val offset = child(transform, "off")
        val extent = child(transform, "ext")
        val left = emu(oa(offset, "x")) ?: 0.0
        val top = emu(oa(offset, "y")) ?: 0.0
        val width = emu(oa(extent, "cx"))?.takeIf { it >= 0 } ?: 240.0
        val height = emu(oa(extent, "cy"))?.takeIf { it >= 0 } ?: 80.0
        val css = linkedMapOf(
            "left" to "${number(left)}px",
            "top" to "${number(top)}px",
            "width" to "${number(width)}px",
            "height" to "${number(height)}px"
        )
        oa(transform, "rot")?.toDoubleOrNull()?.takeIf { it.isFinite() && it != 0.0 }?.let {
            css["transform"] = "rotate(${number(it / 60000.0)}deg)"
        }
        return css
    }

    private fun renderShape(shape: Element, html: StringBuilder) {
        val properties = child(shape, "spPr")
        val css = positionCss(shape)
        css.putAll(fillCss(properties))
        lineCss(child(properties, "ln"))?.let(css::putAll)
        when (oa(child(properties, "prstGeom"), "prst")) {
            "roundRect", "round1Rect", "round2SameRect" -> css["border-radius"] = "12px"
            "ellipse" -> css["border-radius"] = "50%"
        }
        html.append("<div class=\"ppt-object ppt-shape\" style=\"${cssText(css)}\">")
        child(shape, "txBody")?.let { body -> renderTextBody(body, html) }
        html.append("</div>")
    }

    private fun renderPicture(picture: Element, slidePart: String, html: StringBuilder) {
        val relationships = relationships(zip, slidePart)
        val blip = descendant(child(picture, "blipFill"), "blip")
        val source = relatedImage(slidePart, relationships, oa(blip, "embed"), media) ?: return
        val css = positionCss(picture)
        val properties = descendant(child(picture, "nvPicPr"), "cNvPr")
        val alt = oa(properties, "descr") ?: oa(properties, "name") ?: "幻灯片图片"
        html.append("<div class=\"ppt-object ppt-picture\" style=\"${cssText(css)}\">")
            .append("<img src=\"$source\" alt=\"${escapeXml(alt)}\">")
            .append("</div>")
    }

    private fun fillCss(properties: Element?): Map<String, String> {
        if (properties == null) return emptyMap()
        child(properties, "noFill")?.let { return mapOf("background" to "transparent") }
        val solid = child(properties, "solidFill") ?: return emptyMap()
        return officeColor(solid, theme)?.let { mapOf("background" to it) }.orEmpty()
    }

    private fun lineCss(line: Element?): Map<String, String>? {
        if (line == null || child(line, "noFill") != null) return null
        val width = emu(oa(line, "w"))?.coerceAtLeast(0.5) ?: 1.0
        val color = officeColor(child(line, "solidFill"), theme) ?: "#808080"
        val dash = oa(child(line, "prstDash"), "val")
        val style = if (dash != null && dash != "solid") "dashed" else "solid"
        return mapOf("border" to "${number(width)}px $style $color", "box-sizing" to "border-box")
    }

    private fun renderTextBody(body: Element, html: StringBuilder) {
        val bodyProperties = child(body, "bodyPr")
        val left = emu(oa(bodyProperties, "lIns")) ?: 9.6
        val top = emu(oa(bodyProperties, "tIns")) ?: 4.8
        val right = emu(oa(bodyProperties, "rIns")) ?: 9.6
        val bottom = emu(oa(bodyProperties, "bIns")) ?: 4.8
        val justify = when (oa(bodyProperties, "anchor")) {
            "ctr" -> "center"
            "b" -> "flex-end"
            else -> "flex-start"
        }
        val wrap = if (oa(bodyProperties, "wrap") == "none") "white-space:nowrap;" else ""
        html.append("<div class=\"ppt-text\" style=\"padding:${number(top)}px ${number(right)}px ")
            .append("${number(bottom)}px ${number(left)}px;justify-content:$justify;$wrap\">")
        children(body, "p").forEach { paragraph -> renderParagraph(paragraph, html) }
        html.append("</div>")
    }

    private fun renderParagraph(paragraph: Element, html: StringBuilder) {
        val properties = child(paragraph, "pPr")
        val css = linkedMapOf("margin" to "0")
        css["text-align"] = when (oa(properties, "algn")) {
            "ctr" -> "center"
            "r" -> "right"
            "just", "dist" -> "justify"
            else -> "left"
        }
        emu(oa(properties, "marL"))?.let { css["margin-left"] = "${number(it)}px" }
        emu(oa(properties, "marR"))?.let { css["margin-right"] = "${number(it)}px" }
        emu(oa(properties, "indent"))?.let { css["text-indent"] = "${number(it)}px" }
        oa(properties, "lvl")?.toIntOrNull()?.coerceIn(0, 8)?.let {
            css["padding-left"] = "${it * 18}px"
        }
        spacingCss(child(child(properties, "lnSpc"), "spcPct"), true)?.let { css["line-height"] = it }
        spacingCss(child(child(properties, "lnSpc"), "spcPts"), false)?.let { css["line-height"] = it }
        spacingCss(child(child(properties, "spcBef"), "spcPts"), false)?.let { css["margin-top"] = it }
        spacingCss(child(child(properties, "spcAft"), "spcPts"), false)?.let { css["margin-bottom"] = it }
        html.append("<p class=\"ppt-paragraph\" style=\"${cssText(css)}\">")
        child(properties, "buChar")?.let { bullet ->
            html.append("<span class=\"ppt-bullet\">").append(escapeXml(oa(bullet, "char") ?: "•"))
                .append(" </span>")
        }
        elementChildren(paragraph).forEach { run ->
            when (localName(run)) {
                "r", "fld" -> {
                    val runCss = runCss(child(run, "rPr"))
                    elementChildren(run).forEach { content ->
                        if (localName(content) == "t") {
                            html.append("<span class=\"ppt-run\" style=\"$runCss\">")
                                .append(escapeXml(content.textContent)).append("</span>")
                        }
                    }
                }
                "br" -> html.append("<br>")
                "endpararpr", "ppr" -> Unit
            }
        }
        html.append("</p>")
    }

    private fun spacingCss(spacing: Element?, percentage: Boolean): String? {
        val value = oa(spacing, "val")?.toDoubleOrNull() ?: return null
        if (!value.isFinite()) return null
        return if (percentage) number(value / 100000.0) else "${number(value / 100.0)}pt"
    }

    private fun runCss(properties: Element?): String {
        val css = LinkedHashMap<String, String>()
        oa(properties, "sz")?.toDoubleOrNull()?.takeIf { it > 0 }?.let {
            css["font-size"] = "${number(it / 100.0)}pt"
        }
        if (oa(properties, "b") in setOf("1", "true", "on")) css["font-weight"] = "700"
        if (oa(properties, "i") in setOf("1", "true", "on")) css["font-style"] = "italic"
        if (oa(properties, "u")?.let { it != "none" } == true) setDecoration(css, "underline", true)
        if (oa(properties, "strike")?.let { it != "noStrike" } == true) {
            setDecoration(css, "line-through", true)
        }
        officeColor(child(properties, "solidFill"), theme)?.let { css["color"] = it }
        officeColor(child(properties, "highlight"), theme)?.let { css["background"] = it }
        safeFont(oa(child(properties, "latin"), "typeface"))?.let { css["font-family"] = it }
        oa(properties, "baseline")?.toDoubleOrNull()?.let { baseline ->
            when {
                baseline > 0 -> css["vertical-align"] = "super"
                baseline < 0 -> css["vertical-align"] = "sub"
            }
        }
        return cssText(css)
    }

    private fun paragraphText(paragraph: Element): String {
        val text = StringBuilder()
        walk(paragraph) { element ->
            when (localName(element)) {
                "t" -> text.append(element.textContent)
                "tab" -> text.append('\t')
                "br" -> text.append('\n')
            }
        }
        return text.toString()
    }
}

// ------------------------------------------------------------- 安全 HTML 外壳

private fun officeHtml(body: String): String = """<!doctype html>
<html>
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,minimum-scale=0.5,maximum-scale=4">
<meta http-equiv="Content-Security-Policy" content="default-src 'none';img-src file:;style-src 'unsafe-inline';script-src 'unsafe-inline';object-src 'none';base-uri 'none';form-action 'none';connect-src 'none'">
<style>
html,body{margin:0;padding:0;background:#e9edf2;color:#202124;font-family:sans-serif;}
body{font-size:14px;overflow:auto;}
*{box-sizing:border-box;}
.docx-page{position:relative;background:#fff;margin:16px auto;box-shadow:0 2px 10px rgba(0,0,0,.18);overflow-wrap:break-word;}
.docx-p{min-height:1em;overflow-wrap:break-word;}
.docx-tab{white-space:pre-wrap;tab-size:4;}
.docx-image{display:inline-block;vertical-align:bottom;}
.docx-table{table-layout:fixed;max-width:100%;}
.docx-table td{border:1px solid #a6a6a6;padding:5px;min-width:24px;overflow-wrap:anywhere;}
.office-notice{margin:8px 16px;padding:9px 12px;border-radius:6px;background:#fff4ce;color:#664d03;font-size:12px;line-height:1.5;}
.muted{color:#777;font-size:12px;font-weight:400;}
.xlsx-sheet{background:#fff;margin:14px 10px 22px;box-shadow:0 1px 5px rgba(0,0,0,.14);min-height:80px;}
.xlsx-sheet h2{font-size:16px;margin:0;padding:12px 14px;border-bottom:1px solid #ddd;}
.xlsx-scroll{max-width:100%;overflow:auto;padding:0 0 8px;}
.xlsx-table{border-collapse:collapse;table-layout:fixed;font-size:12px;}
.xlsx-table td{height:23px;padding:3px 5px;border:1px solid #d6d6d6;overflow:hidden;text-overflow:ellipsis;vertical-align:middle;}
.xlsx-table th{border:1px solid #c6c6c6;background:#f1f3f4;color:#4c4c4c;font-weight:500;text-align:center;}
.xlsx-corner-col{width:46px;}
.xlsx-corner{width:46px;min-width:46px;}
.xlsx-column-head{height:24px;min-width:48px;}
.xlsx-row-head{width:46px;min-width:46px;height:23px;}
.ppt-slide{padding:12px 12px 5px;overflow:hidden;}
.ppt-slide-title{font-size:12px;color:#59616c;margin:0 0 6px;}
.ppt-slide-fit{position:relative;margin:0 auto;overflow:hidden;}
.ppt-canvas{position:absolute;left:0;top:0;transform-origin:0 0;background:#fff;overflow:hidden;box-shadow:0 2px 12px rgba(0,0,0,.25);}
.ppt-object{position:absolute;overflow:hidden;}
.ppt-shape{overflow:hidden;}
.ppt-picture img{display:block;width:100%;height:100%;object-fit:fill;}
.ppt-text{width:100%;height:100%;display:flex;flex-direction:column;overflow:hidden;}
.ppt-paragraph{width:100%;min-height:1em;line-height:1.12;}
.ppt-run{white-space:pre-wrap;overflow-wrap:anywhere;}
.ppt-bullet{white-space:pre;}
@media(max-width:600px){.docx-page{margin-top:8px;margin-bottom:8px;}.xlsx-sheet{margin-left:4px;margin-right:4px;}}
</style>
</head>
<body>$body
<script>
(function(){
'use strict';
var currentZoom=100;
function fitSlides(){
var items=document.querySelectorAll('.ppt-slide-fit');
for(var i=0;i<items.length;i++){
var fit=items[i];
var canvas=fit.querySelector('.ppt-canvas');
var width=parseFloat(fit.getAttribute('data-width'));
var height=parseFloat(fit.getAttribute('data-height'));
if(!canvas||!(width>0)||!(height>0))continue;
var available=fit.parentElement.clientWidth-24;
if(available<40)available=40;
var scale=Math.min(1,available/width);
fit.style.width=(width*scale)+'px';
fit.style.height=(height*scale)+'px';
canvas.style.transform='scale('+scale+')';
}
}
window.OfficePreview={
setZoom:function(value){
var parsed=parseFloat(value);
if(!isFinite(parsed))parsed=100;
currentZoom=Math.max(50,Math.min(250,parsed));
document.body.style.zoom=currentZoom/100;
fitSlides();
},
fit:fitSlides
};
document.addEventListener('click',function(event){
var target=event.target;
while(target&&target.tagName!=='A')target=target.parentElement;
if(target)event.preventDefault();
});
window.addEventListener('resize',fitSlides);
window.addEventListener('load',function(){fitSlides();});
fitSlides();
})();
</script>
</body>
</html>"""

// ------------------------------------------------------------- WebView 与 Compose 工作区

private class OfficePreviewWebView(context: Context) : WebView(context) {
    private var rendered: OfficePreviewResult? = null
    private var mediaRoot: File? = null
    private var baseUrl: String? = null
    private var zoomPercent = 100
    private var destroyed = false

    init {
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            allowContentAccess = false
            // loadDataWithBaseURL 的 file 图片必须开启此项；两个 file URL 转发权限保持关闭。
            allowFileAccess = true
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            blockNetworkLoads = true
            blockNetworkImage = true
            loadsImagesAutomatically = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        setBackgroundColor(android.graphics.Color.rgb(233, 237, 242))
        isVerticalScrollBarEnabled = true
        isHorizontalScrollBarEnabled = true
        isScrollbarFadingEnabled = false
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean = true

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                if (isAllowedLocalRequest(request)) return null
                return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (!destroyed) applyZoom()
            }
        }
    }

    private fun isAllowedLocalRequest(request: WebResourceRequest?): Boolean {
        val url = request?.url ?: return false
        if (url.toString() == baseUrl) return true
        if (url.scheme != "file" || !isSupportedImage(url.lastPathSegment.orEmpty())) return false
        val root = mediaRoot ?: return false
        val path = url.path ?: return false
        return runCatching {
            val candidate = File(path).canonicalPath
            candidate.startsWith(root.canonicalPath + File.separator) && File(candidate).isFile
        }.getOrDefault(false)
    }

    fun render(result: OfficePreviewResult) {
        if (destroyed || rendered === result) return
        rendered = result
        mediaRoot = result.cacheDir.let { File(it, "media") }
        baseUrl = result.baseUrl
        loadDataWithBaseURL(result.baseUrl, result.html, "text/html", "UTF-8", null)
    }

    fun setZoomPercent(value: Int) {
        zoomPercent = value.coerceIn(50, 250)
        if (!destroyed) applyZoom()
    }

    private fun applyZoom() {
        evaluateJavascript("OfficePreview.setZoom($zoomPercent)", null)
    }

    fun shutdown() {
        if (destroyed) return
        destroyed = true
        stopLoading()
        clearHistory()
        webViewClient = WebViewClient()
        removeAllViews()
        destroy()
    }
}

@Composable
fun OfficeViewerScreen(session: ToolSession) {
    var path by remember { mutableStateOf(session.files.firstOrNull() ?: "") }
    var preview by remember { mutableStateOf<OfficePreviewResult?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var zoom by remember { mutableStateOf(100) }
    var showOpenDialog by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val webView = remember { OfficePreviewWebView(session.activity) }
    val latestPreview by rememberUpdatedState(preview)

    fun setZoom(value: Int) {
        zoom = value.coerceIn(50, 250)
        webView.setZoomPercent(zoom)
    }

    fun open() {
        if (busy) return
        if (path.isBlank()) {
            session.toast("请先选择 Office 文件")
            return
        }
        scope.launch {
            busy = true
            error = ""
            status = ""
            val result = runCatching {
                withContext(Dispatchers.IO) { OfficeToolkit.preview(session.activity, path) }
            }
            if (result.isSuccess) {
                val previous = preview
                preview = result.getOrThrow()
                status = "本地版式解析完成"
                if (previous != null) {
                    withContext(Dispatchers.IO) { previous.cacheDir.deleteRecursively() }
                }
            } else {
                val previous = preview
                preview = null
                error = "解析失败：${result.exceptionOrNull()?.message ?: "未知错误"}"
                if (previous != null) {
                    withContext(Dispatchers.IO) { previous.cacheDir.deleteRecursively() }
                }
            }
            busy = false
        }
    }

    LaunchedEffect(Unit) {
        if (path.isNotBlank()) open()
    }

    DisposableEffect(webView) {
        onDispose {
            webView.shutdown()
            latestPreview?.cacheDir?.deleteRecursively()
        }
    }

    ToolWorkspace(
        title = "Office 版式预览",
        onBack = { session.back() },
        actions = {
            WorkIconButton(Icons.Rounded.FolderOpen, "打开 Office 文件", { showOpenDialog = true }, enabled = !busy)
            WorkIconButton(Icons.Rounded.Refresh, "重新解析", { open() }, enabled = !busy && path.isNotBlank())
        },
        toolbar = {
            WorkChip("复制文本", {
                preview?.text?.let { text ->
                    clipboard.setText(AnnotatedString(text))
                    session.toast("已复制纯文本副本")
                }
            }, icon = Icons.Rounded.ContentCopy, enabled = preview != null && !busy)
            WorkChip(
                "缩小", { setZoom(zoom - 10) }, icon = Icons.Rounded.ZoomOut,
                enabled = preview != null && !busy && zoom > 50
            )
            WorkChip("$zoom%", { setZoom(100) }, enabled = preview != null && !busy)
            WorkChip(
                "放大", { setZoom(zoom + 10) }, icon = Icons.Rounded.ZoomIn,
                enabled = preview != null && !busy && zoom < 250
            )
            if (busy) WorkStatus("正在解析版式与媒体…", emphasis = true)
        },
        status = {
            WorkStatus(ToolIo.fileName(path).ifEmpty { "未选择文件" }, emphasis = true)
            preview?.info?.forEach { (key, value) -> WorkStatus("$key $value") }
            if (status.isNotEmpty()) WorkStatus(status)
            if (error.isNotEmpty()) WorkStatus(error, emphasis = true)
            WorkStatus("保留页面、表格、样式与图片的本地版式预览")
        }
    ) {
        when {
            busy -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                BusyRow("正在解析 Office 版式…")
            }
            error.isNotEmpty() -> Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text("无法预览此文档", style = MaterialTheme.typography.titleMedium)
                Text(
                    error,
                    modifier = Modifier.padding(vertical = 12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                WorkChip("重新打开", { showOpenDialog = true }, icon = Icons.Rounded.FolderOpen)
            }
            preview != null -> AndroidView(
                factory = { webView },
                modifier = Modifier.fillMaxSize(),
                update = { view -> preview?.let(view::render) }
            )
            else -> WorkEmpty(
                icon = Icons.Rounded.Description,
                title = "打开 Office 文档",
                hint = "支持 docx/docm、xlsx/xlsm、pptx/pptm\n保留页面、表格、样式与图片的本地版式预览",
                actionText = "选择文件",
                onAction = { showOpenDialog = true }
            )
        }
    }

    if (showOpenDialog) {
        AlertDialog(
            onDismissRequest = { showOpenDialog = false },
            title = { Text("打开 Office 文档") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PathInputRow("Office 文件", path, { path = it }, mode = PickerMode.FILE)
                    Text(
                        "所有解析与图片加载均在本地完成；加密文档及旧版 .doc/.xls/.ppt 需先转换为 OOXML 格式。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showOpenDialog = false
                    open()
                }) { Text("预览") }
            },
            dismissButton = { TextButton(onClick = { showOpenDialog = false }) { Text("取消") } }
        )
    }
}
