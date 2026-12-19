package com.freefile.tools.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.BusyRow
import com.freefile.tools.kit.EmptyHint
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.SectionCard
import com.freefile.tools.kit.ToolButton
import com.freefile.tools.kit.ToolHint
import com.freefile.tools.kit.ToolIo
import com.freefile.tools.kit.ToolPage
import com.freefile.tools.kit.ToolSmallButton
import com.freefile.tools.kit.ToolTextField
import kotlinx.coroutines.launch

// =====================================================================================
// F77 Markdown 预览：自研轻量渲染（标题/列表/代码块/引用/表格/分割线/行内样式）
// =====================================================================================

private sealed class MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock()
    data class Paragraph(val text: String) : MdBlock()
    data class Code(val language: String, val content: String) : MdBlock()
    data class Quote(val lines: List<String>) : MdBlock()
    data class Bullet(val items: List<String>, val ordered: Boolean) : MdBlock()
    data class Table(val header: List<String>, val rows: List<List<String>>) : MdBlock()
    object Divider : MdBlock()
}

private object MarkdownParser {

    fun parse(markdown: String): List<MdBlock> {
        val blocks = ArrayList<MdBlock>()
        val lines = markdown.replace("\r\n", "\n").split('\n')
        var index = 0
        val paragraph = StringBuilder()

        fun flushParagraph() {
            if (paragraph.isNotEmpty()) {
                blocks.add(MdBlock.Paragraph(paragraph.toString().trim()))
                paragraph.setLength(0)
            }
        }

        while (index < lines.size) {
            val line = lines[index]
            val trimmed = line.trim()
            when {
                trimmed.startsWith("```") -> {
                    flushParagraph()
                    val language = trimmed.removePrefix("```").trim()
                    val content = StringBuilder()
                    index++
                    while (index < lines.size && !lines[index].trim().startsWith("```")) {
                        content.append(lines[index]).append('\n')
                        index++
                    }
                    blocks.add(MdBlock.Code(language, content.toString().trimEnd()))
                }
                trimmed.isEmpty() -> flushParagraph()
                trimmed.startsWith("#") -> {
                    flushParagraph()
                    val level = trimmed.takeWhile { it == '#' }.length.coerceIn(1, 6)
                    blocks.add(MdBlock.Heading(level, trimmed.drop(level).trim()))
                }
                trimmed == "---" || trimmed == "***" || trimmed == "___" -> {
                    flushParagraph()
                    blocks.add(MdBlock.Divider)
                }
                trimmed.startsWith(">") -> {
                    flushParagraph()
                    val quote = ArrayList<String>()
                    while (index < lines.size && lines[index].trim().startsWith(">")) {
                        quote.add(lines[index].trim().removePrefix(">").trim())
                        index++
                    }
                    blocks.add(MdBlock.Quote(quote))
                    continue
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ") -> {
                    flushParagraph()
                    val items = ArrayList<String>()
                    while (index < lines.size) {
                        val item = lines[index].trim()
                        if (item.startsWith("- ") || item.startsWith("* ") || item.startsWith("+ ")) {
                            items.add(item.substring(2).trim())
                            index++
                        } else break
                    }
                    blocks.add(MdBlock.Bullet(items, false))
                    continue
                }
                Regex("^\\d+\\.\\s").containsMatchIn(trimmed) -> {
                    flushParagraph()
                    val items = ArrayList<String>()
                    while (index < lines.size) {
                        val item = lines[index].trim()
                        val match = Regex("^\\d+\\.\\s+(.*)$").find(item)
                        if (match != null) {
                            items.add(match.groupValues[1])
                            index++
                        } else break
                    }
                    blocks.add(MdBlock.Bullet(items, true))
                    continue
                }
                trimmed.contains('|') && index + 1 < lines.size &&
                    lines[index + 1].contains('-') && lines[index + 1].contains('|') -> {
                    flushParagraph()
                    val header = splitRow(trimmed)
                    index += 2
                    val rows = ArrayList<List<String>>()
                    while (index < lines.size && lines[index].contains('|')) {
                        rows.add(splitRow(lines[index].trim()))
                        index++
                    }
                    blocks.add(MdBlock.Table(header, rows))
                    continue
                }
                else -> {
                    if (paragraph.isNotEmpty()) paragraph.append(' ')
                    paragraph.append(trimmed)
                }
            }
            index++
        }
        flushParagraph()
        return blocks
    }

    private fun splitRow(line: String): List<String> =
        line.trim().trim('|').split('|').map { it.trim() }
}

@Composable
private fun buildInline(text: String): AnnotatedString {
    val primary = MaterialTheme.colorScheme.primary
    val codeBackground = MaterialTheme.colorScheme.surfaceVariant
    val builder = AnnotatedString.Builder()
    var index = 0
    while (index < text.length) {
        when {
            text.startsWith("**", index) || text.startsWith("__", index) -> {
                val marker = text.substring(index, index + 2)
                val end = text.indexOf(marker, index + 2)
                if (end > index) {
                    builder.pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    builder.append(text.substring(index + 2, end))
                    builder.pop()
                    index = end + 2
                } else {
                    builder.append(text[index])
                    index++
                }
            }
            text.startsWith("`", index) -> {
                val end = text.indexOf('`', index + 1)
                if (end > index) {
                    builder.pushStyle(
                        SpanStyle(fontFamily = FontFamily.Monospace, background = codeBackground)
                    )
                    builder.append(text.substring(index + 1, end))
                    builder.pop()
                    index = end + 1
                } else {
                    builder.append(text[index])
                    index++
                }
            }
            text.startsWith("[", index) -> {
                val close = text.indexOf("](", index)
                val end = if (close > 0) text.indexOf(')', close) else -1
                if (close > 0 && end > close) {
                    val label = text.substring(index + 1, close)
                    builder.pushStyle(
                        SpanStyle(color = primary, textDecoration = TextDecoration.Underline)
                    )
                    builder.append(label)
                    builder.pop()
                    index = end + 1
                } else {
                    builder.append(text[index])
                    index++
                }
            }
            text.startsWith("*", index) || text.startsWith("_", index) -> {
                val marker = text[index]
                val end = text.indexOf(marker, index + 1)
                if (end > index) {
                    builder.pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    builder.append(text.substring(index + 1, end))
                    builder.pop()
                    index = end + 1
                } else {
                    builder.append(text[index])
                    index++
                }
            }
            else -> {
                builder.append(text[index])
                index++
            }
        }
    }
    return builder.toAnnotatedString()
}

@Composable
private fun MarkdownBlockView(block: MdBlock) {
    when (block) {
        is MdBlock.Heading -> {
            val size = when (block.level) {
                1 -> 24.sp
                2 -> 20.sp
                3 -> 17.sp
                else -> 15.sp
            }
            Text(
                buildInline(block.text),
                fontSize = size,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = if (block.level <= 2) 8.dp else 4.dp)
            )
        }
        is MdBlock.Paragraph -> Text(buildInline(block.text), fontSize = 14.sp)
        is MdBlock.Code -> Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        ) {
            Column(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                if (block.language.isNotEmpty()) {
                    Text(
                        block.language,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 10.dp, top = 6.dp)
                    )
                }
                Text(
                    block.content,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }
        is MdBlock.Quote -> Row(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .background(MaterialTheme.colorScheme.primary)
            )
            Text(
                buildInline(block.lines.joinToString("\n")),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
        is MdBlock.Bullet -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            block.items.forEachIndexed { index, item ->
                Row {
                    Text(
                        if (block.ordered) "${index + 1}. " else "• ",
                        fontSize = 14.sp,
                        modifier = Modifier.width(22.dp)
                    )
                    Text(buildInline(item), fontSize = 14.sp)
                }
            }
        }
        is MdBlock.Table -> Column(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                block.header.forEach { cell ->
                    Text(
                        buildInline(cell),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.width(96.dp)
                    )
                }
            }
            HorizontalDivider()
            block.rows.forEach { row ->
                Row(modifier = Modifier.width(600.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { cell ->
                        Text(buildInline(cell), fontSize = 12.sp, modifier = Modifier.width(96.dp))
                    }
                }
            }
        }
        MdBlock.Divider -> HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
    }
}

@Composable
fun MarkdownViewerScreen(session: ToolSession) {
    var path by remember { mutableStateOf(session.files.firstOrNull() ?: "") }
    var content by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var showSource by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun load() {
        if (path.isBlank()) {
            session.toast("请先选择 Markdown 文件")
            return
        }
        scope.launch {
            busy = true
            error = ""
            val result = runCatching { ToolIo.readText(path).first }
            busy = false
            if (result.isSuccess) {
                content = result.getOrThrow()
            } else {
                error = "读取失败：${result.exceptionOrNull()?.message}"
            }
        }
    }

    val blocks = remember(content) { MarkdownParser.parse(content) }

    ToolPage(title = "Markdown 预览", onBack = { session.back() }) {
        ToolHint("本地 Markdown 渲染：标题、列表、代码块、引用、表格、分割线与行内样式，无需联网。")
        SectionCard(title = "文件") {
            PathInputRow("Markdown 文件", path, { path = it }, mode = PickerMode.FILE)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToolSmallButton("读取", onClick = { load() })
                ToolSmallButton(if (showSource) "预览" else "查看源码", onClick = { showSource = !showSource })
            }
            if (busy) BusyRow("读取中…")
            if (error.isNotEmpty()) {
                Text(error, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
            }
        }
        if (showSource) {
            SectionCard(title = "源码") {
                ToolTextField(content, { content = it }, "Markdown", singleLine = false, minLines = 10)
                ToolButton("应用修改", onClick = { showSource = false }, primary = false)
            }
        } else if (content.isNotBlank()) {
            SectionCard(title = "预览") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    blocks.forEach { block -> MarkdownBlockView(block) }
                    if (blocks.isEmpty()) {
                        Text("（空文档）", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        } else if (!busy) {
            EmptyHint("选择 .md 文件后点击读取（也可切换到源码模式直接输入）")
        }
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {}
    }
}
