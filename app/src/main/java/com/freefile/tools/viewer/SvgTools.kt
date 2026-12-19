package com.freefile.tools.viewer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import com.freefile.operations.FileChangeBus
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.BusyRow
import com.freefile.tools.kit.EmptyHint
import com.freefile.tools.kit.OptionRow
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.ResultPanel
import com.freefile.tools.kit.SectionCard
import com.freefile.tools.kit.StatusBanner
import com.freefile.tools.kit.ToolButton
import com.freefile.tools.kit.ToolHint
import com.freefile.tools.kit.ToolIo
import com.freefile.tools.kit.ToolPage
import com.freefile.tools.kit.ToolSmallButton
import com.freefile.tools.kit.ToolTextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.w3c.dom.Element

// =====================================================================================
// F39 SVG ↔ VectorDrawable
// =====================================================================================

private data class DrawShape(
    val pathData: String,
    val fill: Int?,
    val stroke: Int?,
    val strokeWidth: Float
)

private data class ParsedVector(
    val width: Float,
    val height: Float,
    val shapes: List<DrawShape>
)

private object SvgToolkit {

    private fun dimension(text: String?): Float? {
        if (text.isNullOrBlank()) return null
        val cleaned = text.trim().removeSuffix("px").removeSuffix("dp").removeSuffix("pt")
        return cleaned.toFloatOrNull()
    }

    private fun styleValue(element: Element, name: String): String? {
        val style = attr(element, "style") ?: return null
        return style.split(';').mapNotNull { part ->
            val key = part.substringBefore(':', "").trim()
            if (key == name) part.substringAfter(':', "").trim() else null
        }.firstOrNull()
    }

    private fun svgValue(element: Element, name: String): String? =
        styleValue(element, name) ?: attr(element, name)

    private fun shapePath(element: Element): String? {
        val name = localName(element)
        fun f(attribute: String, fallback: Float = 0f) = floatAttr(element, attribute, fallback)
        return when (name) {
            "path" -> attr(element, "d")?.trim()?.takeIf { it.isNotEmpty() }
            "rect" -> {
                val x = f("x"); val y = f("y"); val w = f("width"); val h = f("height")
                if (w <= 0f || h <= 0f) return null
                val rx = f("rx", f("ry", 0f)).coerceIn(0f, minOf(w, h) / 2f)
                if (rx <= 0f) {
                    "M$x,$y h$w v$h h${-w} z"
                } else {
                    "M${x + rx},$y h${w - 2 * rx} a$rx,$rx 0 0 1 $rx,$rx v${h - 2 * rx} a$rx,$rx 0 0 1 ${-rx},$rx " +
                        "h${-(w - 2 * rx)} a$rx,$rx 0 0 1 ${-rx},${-rx} v${-(h - 2 * rx)} a$rx,$rx 0 0 1 $rx,${-rx} z"
                }
            }
            "circle" -> {
                val cx = f("cx"); val cy = f("cy"); val r = f("r")
                if (r <= 0f) null
                else "M${cx - r},$cy a$r,$r 0 1 0 ${2 * r},0 a$r,$r 0 1 0 ${-2 * r},0 z"
            }
            "ellipse" -> {
                val cx = f("cx"); val cy = f("cy"); val rx = f("rx"); val ry = f("ry")
                if (rx <= 0f || ry <= 0f) null
                else "M${cx - rx},$cy a$rx,$ry 0 1 0 ${2 * rx},0 a$rx,$ry 0 1 0 ${-2 * rx},0 z"
            }
            "line" -> "M${f("x1")},${f("y1")} L${f("x2")},${f("y2")}"
            "polyline", "polygon" -> {
                val points = (attr(element, "points") ?: return null)
                    .trim().split(Regex("[\\s,]+")).mapNotNull { it.toFloatOrNull() }
                if (points.size < 4) return null
                buildString {
                    append("M").append(points[0]).append(',').append(points[1])
                    var index = 2
                    while (index + 1 < points.size) {
                        append(" L").append(points[index]).append(',').append(points[index + 1])
                        index += 2
                    }
                    if (name == "polygon") append(" z")
                }
            }
            else -> null
        }
    }

    fun parseSvg(svg: String): ParsedVector {
        val document = parseDomReader(svg)
        val root = document.documentElement ?: error("SVG 无根元素")
        val viewBox = attr(root, "viewBox")?.trim()?.split(Regex("[\\s,]+"))
            ?.mapNotNull { it.toFloatOrNull() }
        var width = dimension(attr(root, "width")) ?: 0f
        var height = dimension(attr(root, "height")) ?: 0f
        if (viewBox != null && viewBox.size == 4) {
            if (width <= 0f) width = viewBox[2]
            if (height <= 0f) height = viewBox[3]
        }
        if (width <= 0f) width = 24f
        if (height <= 0f) height = 24f
        val shapes = ArrayList<DrawShape>()

        fun visit(element: Element) {
            val pathData = shapePath(element)
            if (pathData != null) {
                val fill = parseColor(svgValue(element, "fill")) ?: 0xFF000000.toInt()
                val fillValue = svgValue(element, "fill")?.trim()
                val stroke = parseColor(svgValue(element, "stroke"))
                val strokeWidth = dimension(svgValue(element, "stroke-width")) ?: 0f
                shapes.add(
                    DrawShape(
                        pathData = pathData,
                        fill = if (fillValue == "none") null else fill,
                        stroke = stroke,
                        strokeWidth = strokeWidth
                    )
                )
            }
            elementChildren(element).forEach { child -> visit(child) }
        }
        elementChildren(root).forEach { visit(it) }
        return ParsedVector(width, height, shapes)
    }

    fun parseVectorDrawable(xml: String): ParsedVector {
        val document = parseDomReader(xml)
        val root = document.documentElement ?: error("Vector 无根元素")
        val width = dimension(attr(root, "viewportWidth")) ?: 24f
        val height = dimension(attr(root, "viewportHeight")) ?: 24f
        val shapes = ArrayList<DrawShape>()
        walk(root) { element ->
            if (localName(element) == "path") {
                val pathData = attr(element, "pathData")?.trim()
                if (!pathData.isNullOrEmpty()) {
                    shapes.add(
                        DrawShape(
                            pathData = pathData,
                            fill = parseColor(attr(element, "fillColor")),
                            stroke = parseColor(attr(element, "strokeColor")),
                            strokeWidth = floatAttr(element, "strokeWidth")
                        )
                    )
                }
            }
        }
        return ParsedVector(width, height, shapes)
    }

    fun toVectorDrawable(vector: ParsedVector): String {
        val width = vector.width.toInt().coerceAtLeast(1)
        val height = vector.height.toInt().coerceAtLeast(1)
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<vector xmlns:android=\"http://schemas.android.com/apk/res/android\"\n")
            append("    android:width=\"${width}dp\"\n")
            append("    android:height=\"${height}dp\"\n")
            append("    android:viewportWidth=\"${vector.width}\"\n")
            append("    android:viewportHeight=\"${vector.height}\">\n")
            vector.shapes.forEach { shape ->
                append("    <path\n")
                append("        android:pathData=\"${escapeXml(shape.pathData)}\"\n")
                shape.fill?.let { append("        android:fillColor=\"#${argbHex(it)}\"\n") }
                shape.stroke?.let {
                    append("        android:strokeColor=\"#${argbHex(it)}\"\n")
                    append("        android:strokeWidth=\"${shape.strokeWidth}\"\n")
                }
                append("        android:fillType=\"nonZero\" />\n")
            }
            append("</vector>\n")
        }
    }

    fun toSvg(vector: ParsedVector): String = buildString {
        append("<svg xmlns=\"http://www.w3.org/2000/svg\" ")
        append("width=\"${vector.width}\" height=\"${vector.height}\" ")
        append("viewBox=\"0 0 ${vector.width} ${vector.height}\">\n")
        vector.shapes.forEach { shape ->
            append("  <path d=\"${escapeXml(shape.pathData)}\"")
            shape.fill?.let { append(" fill=\"#${rgbHex(it)}\"") } ?: append(" fill=\"none\"")
            shape.stroke?.let {
                append(" stroke=\"#${rgbHex(it)}\" stroke-width=\"${shape.strokeWidth}\"")
            }
            append(" />\n")
        }
        append("</svg>\n")
    }

    private fun argbHex(color: Int): String = Integer.toHexString(color).uppercase().padStart(8, '0')
    private fun rgbHex(color: Int): String =
        Integer.toHexString(color and 0xFFFFFF).uppercase().padStart(6, '0')
}

@Composable
private fun VectorPreview(vector: ParsedVector, modifier: Modifier = Modifier) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(vector.width / vector.height)
    ) {
        val scaleX = size.width / vector.width
        val scaleY = size.height / vector.height
        scale(scaleX, scaleY, pivot = Offset.Zero) {
            vector.shapes.forEach { shape ->
                val path = runCatching {
                    PathParser().parsePathString(shape.pathData).toPath()
                }.getOrNull() ?: return@forEach
                shape.fill?.let { color ->
                    drawPath(path, Color(color), style = Fill)
                }
                shape.stroke?.let { color ->
                    drawPath(
                        path,
                        Color(color),
                        style = Stroke(width = shape.strokeWidth.coerceAtLeast(0.5f))
                    )
                }
            }
        }
    }
}

private val SVG_MODES = listOf("SVG → VectorDrawable", "VectorDrawable → SVG")

@Composable
fun SvgConvertScreen(session: ToolSession) {
    var mode by remember { mutableStateOf(SVG_MODES.first()) }
    var path by remember { mutableStateOf(session.files.firstOrNull() ?: "") }
    var input by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<ParsedVector?>(null) }
    var savePath by remember { mutableStateOf("/sdcard/Download/ic_converted.xml") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var statusOk by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()

    fun load() {
        if (path.isBlank()) {
            session.toast("请先选择文件")
            return
        }
        scope.launch {
            busy = true
            val result = runCatching { ToolIo.readText(path).first }
            busy = false
            if (result.isSuccess) {
                input = result.getOrThrow()
                statusOk = true
                status = "已读取 ${ToolIo.fileName(path)}"
            } else {
                statusOk = false
                status = "读取失败：${result.exceptionOrNull()?.message}"
            }
        }
    }

    fun convert() {
        if (input.isBlank()) {
            session.toast("请输入或读取内容")
            return
        }
        scope.launch {
            busy = true
            val result = runCatching {
                withContext(Dispatchers.Default) {
                    val parsed = if (mode.startsWith("SVG")) {
                        SvgToolkit.parseSvg(input)
                    } else {
                        SvgToolkit.parseVectorDrawable(input)
                    }
                    val text = if (mode.startsWith("SVG")) {
                        SvgToolkit.toVectorDrawable(parsed)
                    } else {
                        SvgToolkit.toSvg(parsed)
                    }
                    parsed to text
                }
            }
            busy = false
            statusOk = result.isSuccess
            if (result.isSuccess) {
                val (parsed, text) = result.getOrThrow()
                preview = parsed
                output = text
                status = "转换完成：${parsed.shapes.size} 个图形"
            } else {
                status = "转换失败：${result.exceptionOrNull()?.message}"
            }
        }
    }

    fun save() {
        if (output.isBlank()) return
        scope.launch {
            busy = true
            val ok = runCatching {
                ToolIo.writeText(savePath, output)
                FileChangeBus.notify(savePath.substringBeforeLast('/', "/"))
            }.isSuccess
            busy = false
            statusOk = ok
            status = if (ok) "已保存到 $savePath" else "保存失败"
        }
    }

    ToolPage(title = "SVG ↔ VectorDrawable", onBack = { session.back() }) {
        ToolHint("在 SVG 与 Android VectorDrawable 之间互转，支持 path/rect/circle/ellipse/line/polygon，忽略渐变与滤镜。")
        SectionCard(title = "转换方向") {
            OptionRow("方向", SVG_MODES, mode) { mode = it }
        }
        SectionCard(title = "文件") {
            PathInputRow("源文件", path, { path = it }, mode = PickerMode.FILE)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToolSmallButton("读取", onClick = { load() })
                ToolSmallButton("转换", onClick = { convert() }, enabled = !busy)
            }
            ToolTextField(input, { input = it }, "源内容", singleLine = false, minLines = 8)
            if (busy) BusyRow("转换中…")
        }
        if (status.isNotEmpty()) StatusBanner(status, statusOk)
        preview?.let { vector ->
            SectionCard(title = "预览（${vector.shapes.size} 个图形）") {
                VectorPreview(vector)
            }
        }
        if (output.isNotEmpty()) {
            SectionCard(title = "结果") {
                ResultPanel(output)
            }
            SectionCard(title = "保存") {
                PathInputRow("保存到", savePath, { savePath = it }, mode = PickerMode.ANY)
                ToolButton("保存文件", onClick = { save() }, enabled = !busy, primary = false)
            }
        }
        if (output.isEmpty() && status.isEmpty() && !busy) EmptyHint("选择方向、读取文件后点击转换")
    }
}
