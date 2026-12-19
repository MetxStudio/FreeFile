package com.freefile.tools.viewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.BusyRow
import com.freefile.tools.kit.EmptyHint
import com.freefile.tools.kit.InfoGrid
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.ResultPanel
import com.freefile.tools.kit.SectionCard
import com.freefile.tools.kit.StatusBanner
import com.freefile.tools.kit.ToolHint
import com.freefile.tools.kit.ToolIo
import com.freefile.tools.kit.ToolPage
import com.freefile.tools.kit.ToolButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import java.io.File
import java.util.zip.ZipFile

// =====================================================================================
// F91 Office 预览：docx / xlsx / pptx 轻量解析（ZIP + XML → 文本）
// =====================================================================================

private object OfficeToolkit {

    data class Result(val text: String, val info: List<Pair<String, String>>)

    fun preview(context: android.content.Context, path: String): Result {
        val name = ToolIo.fileName(path)
        val extension = ToolIo.extensionOf(name)
        val cache = runBlockingCopy(context, path, extension)
        return ZipFile(cache).use { zip ->
            when (extension) {
                "docx", "docm" -> docx(zip)
                "xlsx", "xlsm" -> xlsx(zip)
                "pptx", "pptm" -> pptx(zip)
                else -> Result("请选择 docx / xlsx / pptx 文件（当前：$extension）", emptyList())
            }
        }
    }

    private fun runBlockingCopy(context: android.content.Context, path: String, extension: String): File {
        val dir = File(context.cacheDir, "viewer").apply { mkdirs() }
        val target = File(dir, "office_" + safeFileName(ToolIo.fileName(path)) + ".$extension")
        target.delete()
        ToolIo.openInput(path).use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        return target
    }

    private fun docx(zip: ZipFile): Result {
        val xml = zipText(zip, "word/document.xml") ?: error("缺少 word/document.xml，可能不是有效 docx")
        val document = parseDomReader(xml)
        val builder = StringBuilder()
        document.documentElement?.let { root ->
            elementChildren(root).forEach { walkDocx(it, builder) }
        }
        val text = builder.toString().trim().ifEmpty { "（文档无文字内容）" }
        return Result(text, listOf("类型" to "Word 文档", "字符数" to text.length.toString()))
    }

    private fun walkDocx(element: Element, builder: StringBuilder) {
        when (localName(element)) {
            "p" -> {
                elementChildren(element).forEach { walkDocx(it, builder) }
                builder.append('\n')
            }
            "t" -> builder.append(element.textContent)
            "tab" -> builder.append('\t')
            "br", "cr" -> builder.append('\n')
            "tc" -> {
                elementChildren(element).forEach { walkDocx(it, builder) }
                builder.append(" | ")
            }
            "tr" -> {
                elementChildren(element).forEach { walkDocx(it, builder) }
                builder.append('\n')
            }
            else -> elementChildren(element).forEach { walkDocx(it, builder) }
        }
    }

    private fun xlsx(zip: ZipFile): Result {
        val shared = ArrayList<String>()
        zipText(zip, "xl/sharedStrings.xml")?.let { xml ->
            val document = parseDomReader(xml)
            val all = document.getElementsByTagName("*")
            for (index in 0 until all.length) {
                val element = all.item(index) as? Element ?: continue
                if (localName(element) == "si") {
                    shared.add(collectText(element))
                }
            }
        }
        val sheetName = zipNames(zip).firstOrNull {
            it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml")
        } ?: error("缺少工作表，可能不是有效 xlsx")
        val sheetXml = zipText(zip, sheetName) ?: error("无法读取 $sheetName")
        val document = parseDomReader(sheetXml)
        val rows = ArrayList<String>()
        val all = document.getElementsByTagName("*")
        for (index in 0 until all.length) {
            val element = all.item(index) as? Element ?: continue
            if (localName(element) != "row") continue
            val cells = ArrayList<String>()
            elementChildren(element).forEach { cell ->
                if (localName(cell) != "c") return@forEach
                val type = attr(cell, "t")
                val value = findDescendantText(cell, "v") ?: findDescendantText(cell, "t")
                val display = when {
                    type == "s" -> value?.toIntOrNull()?.let { shared.getOrNull(it) } ?: ""
                    else -> value ?: ""
                }
                cells.add(display)
            }
            if (cells.isNotEmpty()) rows.add(cells.joinToString("\t"))
            if (rows.size >= 300) break
        }
        val text = rows.joinToString("\n").ifEmpty { "（工作表无数据）" }
        return Result(
            text,
            listOf(
                "类型" to "Excel 工作表",
                "工作表" to sheetName.substringAfterLast('/'),
                "显示行数" to rows.size.toString()
            )
        )
    }

    private fun pptx(zip: ZipFile): Result {
        val slides = zipNames(zip)
            .filter { Regex("ppt/slides/slide\\d+\\.xml$").containsMatchIn(it) }
            .sortedBy { Regex("(\\d+)\\.xml$").find(it)?.groupValues?.get(1)?.toIntOrNull() ?: 0 }
        if (slides.isEmpty()) error("未找到幻灯片，可能不是有效 pptx")
        val builder = StringBuilder()
        slides.forEachIndexed { index, slide ->
            builder.append("===== 第 ${index + 1} 页 =====\n")
            val xml = zipText(zip, slide).orEmpty()
            val document = runCatching { parseDomReader(xml) }.getOrNull()
            if (document != null) {
                val all = document.getElementsByTagName("*")
                for (i in 0 until all.length) {
                    val element = all.item(i) as? Element ?: continue
                    if (localName(element) == "t") {
                        builder.append(element.textContent).append(' ')
                    }
                }
            }
            builder.append('\n')
        }
        return Result(
            builder.toString().trim().ifEmpty { "（无文字内容）" },
            listOf("类型" to "PowerPoint 演示文稿", "幻灯片数" to slides.size.toString())
        )
    }

    private fun collectText(element: Element): String {
        val builder = StringBuilder()
        fun visit(node: Element) {
            if (localName(node) == "t") builder.append(node.textContent)
            elementChildren(node).forEach { visit(it) }
        }
        visit(element)
        return builder.toString()
    }

    private fun findDescendantText(element: Element, name: String): String? {
        val all = element.getElementsByTagName("*")
        for (index in 0 until all.length) {
            val child = all.item(index) as? Element ?: continue
            if (localName(child) == name) return child.textContent
        }
        return null
    }
}

@Composable
fun OfficeViewerScreen(session: ToolSession) {
    var path by remember { mutableStateOf(session.files.firstOrNull() ?: "") }
    var text by remember { mutableStateOf("") }
    var info by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var statusOk by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    fun open() {
        if (path.isBlank()) {
            session.toast("请先选择 Office 文件")
            return
        }
        scope.launch {
            busy = true
            status = ""
            val result = runCatching {
                withContext(Dispatchers.IO) { OfficeToolkit.preview(session.activity, path) }
            }
            busy = false
            statusOk = result.isSuccess
            if (result.isSuccess) {
                val value = result.getOrThrow()
                text = value.text
                info = value.info
                status = "解析完成"
            } else {
                text = ""
                info = emptyList()
                status = "解析失败：${result.exceptionOrNull()?.message}"
            }
        }
    }

    ToolPage(title = "Office 预览", onBack = { session.back() }) {
        ToolHint("轻量解析 docx / xlsx / pptx（ZIP + XML）并以文本方式呈现；不保留版式与图片，适合快速查看内容。")
        SectionCard(title = "文件") {
            PathInputRow("Office 文件", path, { path = it }, mode = PickerMode.FILE)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToolButton("预览", onClick = { open() }, enabled = !busy)
            }
            if (busy) BusyRow("解析中…")
        }
        if (status.isNotEmpty()) StatusBanner(status, statusOk)
        if (info.isNotEmpty()) {
            SectionCard(title = "文档信息") {
                InfoGrid(info)
            }
        }
        if (text.isNotEmpty()) {
            SectionCard(title = "内容") {
                ResultPanel(text, onCopy = {
                    clipboard.setText(AnnotatedString(text))
                    session.toast("已复制")
                }, maxHeight = 560)
            }
        }
        if (text.isEmpty() && !busy && status.isEmpty()) {
            EmptyHint("选择 .docx / .xlsx / .pptx 文件后点击预览")
        }
        Text(
            "提示：加密文档或旧版 .doc/.xls/.ppt 需先转换为新格式",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
