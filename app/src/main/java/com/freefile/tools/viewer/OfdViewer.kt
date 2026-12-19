package com.freefile.tools.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.BusyRow
import com.freefile.tools.kit.EmptyHint
import com.freefile.tools.kit.InfoGrid
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.SectionCard
import com.freefile.tools.kit.StatusBanner
import com.freefile.tools.kit.ToolButton
import com.freefile.tools.kit.ToolHint
import com.freefile.tools.kit.ToolIo
import com.freefile.tools.kit.ToolPage
import com.freefile.tools.kit.ToolSmallButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import java.util.zip.ZipFile

// =====================================================================================
// F90 OFD 预览：ZIP + XML 解析 → Canvas 渲染页面
// =====================================================================================

private data class OfdPageSource(
    val index: Int,
    val width: Float,
    val height: Float,
    val xml: String
)

private object OfdToolkit {

    fun load(context: android.content.Context, path: String): List<OfdPageSource> {
        val cache = runBlockingCopy(context, path)
        return ZipFile(cache).use { zip ->
            val names = zipNames(zip)
            val ofdXml = zipText(zip, "OFD.xml")
            val declaredRoot = ofdXml?.let { text ->
                val document = parseDomReader(text)
                val roots = document.getElementsByTagName("*")
                (0 until roots.length)
                    .mapNotNull { roots.item(it) as? Element }
                    .firstOrNull { localName(it) == "docroot" }
                    ?.textContent?.trim()
            }
            val docRoot = declaredRoot?.takeIf { it.isNotEmpty() }
                ?: names.firstOrNull { it.endsWith("Document.xml") && !it.contains("Res") }
                ?: error("未找到 Document.xml，可能不是有效 OFD 文件")
            val documentDir = docRoot.substringBeforeLast('/', "")
            val documentXml = zipText(zip, docRoot) ?: error("无法读取 $docRoot")
            val document = parseDomReader(documentXml)
            val pageElements = ArrayList<Element>()
            val all = document.getElementsByTagName("*")
            for (index in 0 until all.length) {
                val element = all.item(index) as? Element ?: continue
                if (localName(element) == "page") pageElements.add(element)
            }
            val pages = ArrayList<OfdPageSource>()
            pageElements.forEachIndexed { pageIndex, element ->
                val baseLoc = attr(element, "BaseLoc") ?: return@forEachIndexed
                val entryName = if (documentDir.isEmpty()) baseLoc else "$documentDir/$baseLoc"
                val content = zipText(zip, entryName) ?: return@forEachIndexed
                val pageDom = runCatching { parseDomReader(content) }.getOrNull()
                    ?: return@forEachIndexed
                val root = pageDom.documentElement
                var width = 0f
                var height = 0f
                val areaElements = pageDom.getElementsByTagName("*")
                for (index in 0 until areaElements.length) {
                    val area = areaElements.item(index) as? Element ?: continue
                    if (localName(area) == "physicalbox") {
                        val numbers = area.textContent.trim()
                            .split(Regex("[\\s,]+")).mapNotNull { it.toFloatOrNull() }
                        if (numbers.size >= 4) {
                            width = numbers[2] - numbers[0]
                            height = numbers[3] - numbers[1]
                        } else if (numbers.size >= 2) {
                            width = numbers[0]
                            height = numbers[1]
                        }
                        break
                    }
                }
                if (root == null) return@forEachIndexed
                if (width <= 0f || height <= 0f) {
                    width = 210f
                    height = 297f
                }
                pages.add(OfdPageSource(pageIndex, width, height, content))
            }
            if (pages.isEmpty()) error("未解析到任何页面")
            pages
        }
    }

    private fun runBlockingCopy(context: android.content.Context, path: String): java.io.File {
        val dir = java.io.File(context.cacheDir, "viewer").apply { mkdirs() }
        val target = java.io.File(dir, "ofd_" + safeFileName(ToolIo.fileName(path)) + ".ofd")
        target.delete()
        val input = ToolIo.openInput(path)
        input.use { source ->
            target.outputStream().use { output -> source.copyTo(output) }
        }
        return target
    }

    fun render(page: OfdPageSource, targetWidth: Int = 1080): Bitmap {
        val height = (targetWidth * page.height / page.width).toInt().coerceIn(200, 8000)
        val bitmap = Bitmap.createBitmap(targetWidth, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val scale = targetWidth / page.width
        canvas.scale(scale, scale)
        val document = runCatching { parseDomReader(page.xml) }.getOrNull() ?: return bitmap
        val all = document.getElementsByTagName("*")
        for (index in 0 until all.length) {
            val element = all.item(index) as? Element ?: continue
            when (localName(element)) {
                "pathobject" -> drawPathObject(canvas, element)
                "textobject" -> drawTextObject(canvas, element)
            }
        }
        return bitmap
    }

    private fun drawPathObject(canvas: Canvas, element: Element) {
        val data = findDescendantText(element, "abbreviateddata") ?: return
        val path = buildPath(data) ?: return
        val fillColor = parseColor(attr(element, "FillColor"))
        val strokeColor = parseColor(attr(element, "StrokeColor"))
        val lineWidth = floatAttr(element, "LineWidth", 0f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.save()
        applyCtm(canvas, attr(element, "CTM"))
        if (fillColor != null) {
            paint.style = Paint.Style.FILL
            paint.color = fillColor
            canvas.drawPath(path, paint)
        }
        if (strokeColor != null && lineWidth > 0f) {
            paint.style = Paint.Style.STROKE
            paint.color = strokeColor
            paint.strokeWidth = lineWidth
            canvas.drawPath(path, paint)
        }
        canvas.restore()
    }

    private fun drawTextObject(canvas: Canvas, element: Element) {
        val textCode = findDescendant(element, "textcode") ?: return
        val text = textCode.textContent.orEmpty()
        if (text.isEmpty()) return
        val size = floatAttr(element, "Size", 4f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = parseColor(attr(element, "FillColor")) ?: Color.BLACK
        paint.textSize = size
        val x = floatAttr(textCode, "X", 0f)
        val y = floatAttr(textCode, "Y", 0f)
        canvas.save()
        applyCtm(canvas, attr(element, "CTM"))
        canvas.drawText(text, x, y, paint)
        canvas.restore()
    }

    private fun applyCtm(canvas: Canvas, value: String?) {
        val numbers = value?.trim()?.split(Regex("[\\s,]+"))
            ?.mapNotNull { it.toFloatOrNull() } ?: return
        if (numbers.size == 6) {
            val matrix = Matrix()
            matrix.setValues(
                floatArrayOf(
                    numbers[0], numbers[2], numbers[4],
                    numbers[1], numbers[3], numbers[5],
                    0f, 0f, 1f
                )
            )
            canvas.concat(matrix)
        }
    }

    private fun findDescendant(element: Element, name: String): Element? {
        val all = element.getElementsByTagName("*")
        for (index in 0 until all.length) {
            val child = all.item(index) as? Element ?: continue
            if (localName(child) == name) return child
        }
        return null
    }

    private fun findDescendantText(element: Element, name: String): String? =
        findDescendant(element, name)?.textContent?.trim()?.takeIf { it.isNotEmpty() }

    private fun buildPath(data: String): Path? {
        val parts = data.trim().split(Regex("[\\s,]+")).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val path = Path()
        var index = 0
        fun next(): Float = parts.getOrNull(index++)?.toFloatOrNull() ?: 0f
        while (index < parts.size) {
            val token = parts[index]
            val command = token.firstOrNull()?.uppercaseChar() ?: break
            if (!command.isLetter()) {
                index++
                continue
            }
            index++
            when (command) {
                'M' -> path.moveTo(next(), next())
                'L' -> path.lineTo(next(), next())
                'C' -> path.cubicTo(next(), next(), next(), next(), next(), next())
                'Q' -> path.quadTo(next(), next(), next(), next())
                'B' -> path.close()
                'A' -> repeat(7) { next() }
                else -> {}
            }
        }
        return path
    }
}

@Composable
fun OfdViewerScreen(session: ToolSession) {
    var path by remember { mutableStateOf(session.files.firstOrNull() ?: "") }
    var pages by remember { mutableStateOf<List<OfdPageSource>>(emptyList()) }
    var pageIndex by remember { mutableStateOf(0) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var statusOk by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()

    fun renderPage(index: Int) {
        val page = pages.getOrNull(index) ?: return
        scope.launch {
            busy = true
            val result = runCatching {
                withContext(Dispatchers.Default) { OfdToolkit.render(page) }
            }
            busy = false
            statusOk = result.isSuccess
            if (result.isSuccess) {
                bitmap = result.getOrThrow()
                pageIndex = index
                status = "第 ${index + 1} / ${pages.size} 页"
            } else {
                status = "渲染失败：${result.exceptionOrNull()?.message}"
            }
        }
    }

    fun open() {
        if (path.isBlank()) {
            session.toast("请先选择 OFD 文件")
            return
        }
        scope.launch {
            busy = true
            status = ""
            bitmap = null
            val result = runCatching {
                withContext(Dispatchers.IO) { OfdToolkit.load(session.activity, path) }
            }
            busy = false
            statusOk = result.isSuccess
            if (result.isSuccess) {
                pages = result.getOrThrow()
                renderPage(0)
            } else {
                status = "解析失败：${result.exceptionOrNull()?.message}"
            }
        }
    }

    ToolPage(title = "OFD 预览", onBack = { session.back() }) {
        ToolHint("解析 OFD（国产版式文档）的 ZIP/XML 结构，用 Canvas 渲染路径与文字；渐变、图片与复杂字体可能简化显示。")
        SectionCard(title = "文件") {
            PathInputRow("OFD 文件", path, { path = it }, mode = PickerMode.FILE)
            ToolButton("打开并渲染", onClick = { open() }, enabled = !busy)
            if (busy) BusyRow("解析中…")
        }
        if (status.isNotEmpty()) StatusBanner(status, statusOk)
        if (pages.isNotEmpty()) {
            SectionCard(title = "页面") {
                InfoGrid(
                    listOf(
                        "总页数" to pages.size.toString(),
                        "当前页尺寸" to (pages.getOrNull(pageIndex)
                            ?.let { "${it.width.toInt()} × ${it.height.toInt()}" } ?: "-")
                    )
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ToolSmallButton("上一页", onClick = { renderPage(pageIndex - 1) }, enabled = pageIndex > 0 && !busy)
                    ToolSmallButton("下一页", onClick = { renderPage(pageIndex + 1) }, enabled = pageIndex + 1 < pages.size && !busy)
                }
            }
        }
        bitmap?.let { image ->
            SectionCard(title = "渲染结果") {
                Image(
                    bitmap = image.asImageBitmap(),
                    contentDescription = "OFD 页面",
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        if (bitmap == null && !busy && status.isEmpty()) {
            EmptyHint("选择 .ofd 文件后点击打开并渲染")
        }
        if (bitmap == null && status.isNotEmpty() && pages.isEmpty()) {
            Text(
                "提示：仅支持未被加密、结构完整的 OFD 文件",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
