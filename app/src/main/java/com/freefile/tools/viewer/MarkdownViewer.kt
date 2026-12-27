package com.freefile.tools.viewer

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Article
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.List
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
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
import com.freefile.tools.kit.ToolWorkspace
import com.freefile.tools.kit.WorkChip
import com.freefile.tools.kit.WorkEmpty
import com.freefile.tools.kit.WorkIconButton
import com.freefile.tools.kit.WorkStatus
import com.freefile.tools.kit.WorkTextEditor
import com.freefile.tools.kit.WorkVerticalScrollbar
import com.freefile.util.FileOpener
import com.freefile.vfs.VfsEntry
import kotlinx.coroutines.launch
import java.io.File

// =====================================================================================
// F77 Markdown 预览：自研轻量渲染（标题/列表/代码块/引用/表格/图片/分割线/行内样式）
// 链接支持点击：http(s)/mailto 等走系统 Intent，相对路径按当前文档目录解析，
// 指向 .md 时直接在本页加载，其余本地文件交给系统打开方式。
// =====================================================================================

private sealed class MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock()
    data class Paragraph(val text: String) : MdBlock()
    data class Code(val language: String, val content: String) : MdBlock()
    data class Quote(val children: List<MdBlock>) : MdBlock()
    data class ListBlock(val items: List<MdListItem>, val ordered: Boolean) : MdBlock()
    data class Table(
        val header: List<String>,
        val aligns: List<TextAlign?>,
        val rows: List<List<String>>
    ) : MdBlock()
    data class Image(val alt: String, val url: String) : MdBlock()
    object Divider : MdBlock()
}

private data class MdListItem(
    val text: String,
    val indent: Int,
    val number: Int? = null,
    /** null = 普通列表项；true/false = 任务列表勾选状态 */
    val checked: Boolean? = null
)

private data class MdDocument(val blocks: List<MdBlock>, val refs: Map<String, String>)

private val atxHeadingRegex = Regex("^ {0,3}(#{1,6})(?:\\s+|$)(.*)$")
private val setextRegex = Regex("^ {0,3}(=+|-+)\\s*$")
private val bulletRegex = Regex("^(\\s*)[-*+]\\s+(.*)$")
private val orderedRegex = Regex("^(\\s*)(\\d{1,9})[.)]\\s+(.*)$")
private val taskRegex = Regex("^\\[([ xX])]\\s+(.*)$")
private val ruleRegex = Regex("^ {0,3}([-*_])(?:\\s*\\1){2,}\\s*$")
private val fenceRegex = Regex("^ {0,3}(`{3,}|~{3,})\\s*(.*)$")
private val refDefRegex = Regex("^ {0,3}\\[([^]]+)]:\\s*(\\S+)(?:\\s+.*)?$")
private val imageOnlyRegex = Regex("^!\\[([^]]*)]\\(([^)\\s]+)(?:\\s+[\"'].*[\"'])?\\)\\s*$")
private val schemeRegex = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

private class MarkdownParser(
    private val source: String,
    private val refs: MutableMap<String, String> = mutableMapOf()
) {

    fun parseDocument(): MdDocument {
        val blocks = parse()
        return MdDocument(blocks, refs)
    }

    fun parse(): List<MdBlock> {
        val lines = source.replace("\r\n", "\n").replace('\r', '\n').split('\n').toMutableList()
        // 预扫描引用式链接定义：[id]: https://... （从正文移除，供 [text][id] 使用）
        for (i in lines.indices) {
            val match = refDefRegex.matchEntire(lines[i]) ?: continue
            refs[match.groupValues[1].trim().lowercase()] =
                match.groupValues[2].trim().trim('<', '>')
            lines[i] = ""
        }
        return parseBlocks(lines)
    }

    private fun parseBlocks(lines: List<String>): List<MdBlock> {
        val blocks = ArrayList<MdBlock>()
        val paragraph = StringBuilder()
        var index = 0

        fun flushParagraph() {
            if (paragraph.isNotEmpty()) {
                blocks.add(MdBlock.Paragraph(paragraph.toString().trim()))
                paragraph.setLength(0)
            }
        }

        while (index < lines.size) {
            val line = lines[index]
            val trimmed = line.trim()
            val fence = fenceRegex.find(line)
            when {
                trimmed.isEmpty() -> {
                    flushParagraph()
                    index++
                }

                fence != null -> {
                    flushParagraph()
                    val marker = fence.groupValues[1]
                    val language = fence.groupValues[2].trim().substringBefore(' ')
                    val content = StringBuilder()
                    index++
                    while (index < lines.size && !lines[index].trim().startsWith(marker)) {
                        if (content.isNotEmpty()) content.append('\n')
                        content.append(lines[index])
                        index++
                    }
                    if (index < lines.size) index++ // 跳过闭合围栏
                    blocks.add(MdBlock.Code(language, content.toString()))
                }

                // 缩进代码块（4 空格或 Tab），仅在不处于段落中时生效
                (line.startsWith("    ") || line.startsWith("\t")) && paragraph.isEmpty() -> {
                    val content = StringBuilder()
                    while (index < lines.size) {
                        val current = lines[index]
                        when {
                            current.isBlank() -> content.append('\n')
                            current.startsWith("    ") -> {
                                content.append(current.removePrefix("    ")).append('\n')
                            }
                            current.startsWith("\t") -> {
                                content.append(current.removePrefix("\t")).append('\n')
                            }
                            else -> break
                        }
                        index++
                    }
                    blocks.add(MdBlock.Code("", content.toString().trimEnd()))
                }

                atxHeadingRegex.matches(line) -> {
                    flushParagraph()
                    val match = atxHeadingRegex.matchEntire(line)!!
                    val level = match.groupValues[1].length
                    blocks.add(MdBlock.Heading(level, match.groupValues[2].trim().trimEnd('#').trim()))
                    index++
                }

                // Setext 标题：文本行 + 下一行 === / ---
                paragraph.isEmpty() && trimmed.isNotEmpty() && index + 1 < lines.size &&
                    setextRegex.matches(lines[index + 1]) && !trimmed.contains('|') &&
                    !bulletRegex.matches(line) && !orderedRegex.matches(line) &&
                    !trimmed.startsWith(">") && fenceRegex.find(line) == null -> {
                    flushParagraph()
                    val level = if (lines[index + 1].trim().startsWith('=')) 1 else 2
                    blocks.add(MdBlock.Heading(level, trimmed))
                    index += 2
                }

                ruleRegex.matches(trimmed) -> {
                    flushParagraph()
                    blocks.add(MdBlock.Divider)
                    index++
                }

                trimmed.startsWith(">") -> {
                    flushParagraph()
                    val inner = ArrayList<String>()
                    while (index < lines.size && lines[index].trim().startsWith(">")) {
                        inner.add(lines[index].trim().removePrefix(">").removePrefix(" "))
                        index++
                    }
                    // 引用内部递归解析，支持引用里的列表/标题/代码块
                    blocks.add(MdBlock.Quote(MarkdownParser(inner.joinToString("\n"), refs).parse()))
                }

                bulletRegex.matches(line) || orderedRegex.matches(line) -> {
                    flushParagraph()
                    val ordered = orderedRegex.matches(line)
                    val items = ArrayList<MdListItem>()
                    while (index < lines.size) {
                        val current = lines[index]
                        val bullet = bulletRegex.matchEntire(current)
                        val orderedMatch = orderedRegex.matchEntire(current)
                        when {
                            bullet != null && !ordered -> {
                                var text = bullet.groupValues[2].trim()
                                var checked: Boolean? = null
                                val task = taskRegex.matchEntire(text)
                                if (task != null) {
                                    checked = task.groupValues[1].lowercase() == "x"
                                    text = task.groupValues[2]
                                }
                                items.add(
                                    MdListItem(
                                        text = text,
                                        indent = indentOf(bullet.groupValues[1]),
                                        checked = checked
                                    )
                                )
                                index++
                            }
                            orderedMatch != null && ordered -> {
                                items.add(
                                    MdListItem(
                                        text = orderedMatch.groupValues[3].trim(),
                                        indent = indentOf(orderedMatch.groupValues[1]),
                                        number = orderedMatch.groupValues[2].toIntOrNull()
                                    )
                                )
                                index++
                            }
                            // 列表项的缩进续行
                            current.isNotBlank() && items.isNotEmpty() &&
                                (current.startsWith("  ") || current.startsWith("\t")) -> {
                                val last = items.removeAt(items.lastIndex)
                                items.add(last.copy(text = last.text + "\n" + current.trim()))
                                index++
                            }
                            else -> break
                        }
                    }
                    blocks.add(MdBlock.ListBlock(items, ordered))
                }

                trimmed.contains('|') && index + 1 < lines.size && isTableSeparator(lines[index + 1]) -> {
                    flushParagraph()
                    val header = splitRow(trimmed)
                    val aligns = splitRow(lines[index + 1]).map { cell ->
                        when {
                            cell.startsWith(":") && cell.endsWith(":") -> TextAlign.Center
                            cell.endsWith(":") -> TextAlign.End
                            cell.startsWith(":") -> TextAlign.Start
                            else -> null
                        }
                    }
                    index += 2
                    val rows = ArrayList<List<String>>()
                    while (index < lines.size && lines[index].contains('|') && lines[index].isNotBlank()) {
                        rows.add(splitRow(lines[index].trim()))
                        index++
                    }
                    blocks.add(MdBlock.Table(header, aligns, rows))
                }

                imageOnlyRegex.matches(trimmed) -> {
                    flushParagraph()
                    val match = imageOnlyRegex.matchEntire(trimmed)!!
                    blocks.add(MdBlock.Image(match.groupValues[1], match.groupValues[2]))
                    index++
                }

                else -> {
                    if (paragraph.isNotEmpty()) paragraph.append('\n')
                    paragraph.append(trimmed)
                    index++
                }
            }
        }
        flushParagraph()
        return blocks
    }

    private fun indentOf(whitespace: String): Int {
        val expanded = whitespace.replace("\t", "    ")
        return (expanded.length / 2).coerceAtMost(6)
    }

    private fun isTableSeparator(line: String): Boolean {
        if (!line.contains('-')) return false
        val cells = splitRow(line)
        return cells.isNotEmpty() && cells.all { it.matches(Regex("^:?-+:?$")) }
    }

    private fun splitRow(line: String): List<String> =
        line.trim().trim('|')
            .split(Regex("(?<!\\\\)\\|"))
            .map { it.trim().replace("\\|", "|") }
}

// ------------------------------------------------------------- 行内样式

private data class LinkTarget(val label: String, val url: String, val end: Int)

/** 行内解析上限：超过后按纯文本输出，避免极端文本导致卡死或崩溃。 */
private const val INLINE_LIMIT = 20_000

/** 行内样式最大递归深度，防止嵌套标记触发栈溢出。 */
private const val MAX_INLINE_DEPTH = 6

/**
 * 递归行内渲染：支持嵌套样式（粗体里再斜体等）、转义、行内代码、删除线、
 * 图片/链接（含引用式）、自动链接与 <br>。链接统一打 "URL" 注解供点击查询。
 */
private class InlineRenderer(
    private val refs: Map<String, String>,
    private val codeBg: Color,
    private val linkColor: Color
) {
    private val linkStyle get() = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)

    fun render(text: String): AnnotatedString {
        return try {
            val builder = AnnotatedString.Builder()
            // 超长行直接按纯文本输出：避免极端文本带来的深层递归与大量 substring 拷贝
            if (text.length > INLINE_LIMIT) {
                builder.append(text)
            } else {
                append(builder, text, SpanStyle(), 0)
            }
            builder.toAnnotatedString()
        } catch (t: Throwable) {
            // 任何行内解析异常都降级为纯文本，保证查看器不因单行内容崩溃
            AnnotatedString(text)
        }
    }

    private fun append(
        builder: AnnotatedString.Builder,
        text: String,
        style: SpanStyle,
        depth: Int
    ) {
        if (depth > MAX_INLINE_DEPTH) {
            builder.withStyle(style) { append(text) }
            return
        }
        var i = 0
        val plain = StringBuilder()

        fun flush() {
            if (plain.isNotEmpty()) {
                val content = plain.toString()
                builder.withStyle(style) { append(content) }
                plain.clear()
            }
        }

        fun styled(content: String, extra: SpanStyle, url: String? = null) {
            flush()
            if (url != null) builder.pushStringAnnotation("URL", url)
            append(builder, content, style.merge(extra), depth + 1)
            if (url != null) builder.pop()
        }

        fun literal(char: Char) {
            plain.append(char)
            i++
        }

        while (i < text.length) {
            val before = i
            val c = text[i]
            when {
                c == '\\' && i + 1 < text.length && text[i + 1] in "\\`*_{}[]()#+-.!|~<>\"'" -> {
                    plain.append(text[i + 1])
                    i += 2
                }

                c == '`' -> {
                    var ticks = 0
                    while (i + ticks < text.length && text[i + ticks] == '`') ticks++
                    val marker = "`".repeat(ticks)
                    val end = text.indexOf(marker, i + ticks)
                    if (end > i + ticks) {
                        flush()
                        builder.withStyle(
                            style.merge(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg))
                        ) { append(text.substring(i + ticks, end).trim(' ')) }
                        i = end + ticks
                    } else literal(c)
                }

                text.startsWith("![", i) -> {
                    val link = parseLinkTarget(text, i + 1)
                    if (link != null) {
                        styled(link.label.ifEmpty { "图片" }, linkStyle, link.url)
                        i = link.end
                    } else literal(c)
                }

                c == '[' -> {
                    val link = parseLinkTarget(text, i)
                    if (link != null) {
                        styled(link.label, linkStyle, link.url)
                        i = link.end
                    } else literal(c)
                }

                text.startsWith("***", i) || text.startsWith("___", i) -> {
                    val marker = text.substring(i, i + 3)
                    val end = text.indexOf(marker, i + 3)
                    if (end > i + 3) {
                        styled(
                            text.substring(i + 3, end),
                            SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)
                        )
                        i = end + 3
                    } else literal(c)
                }

                text.startsWith("**", i) || text.startsWith("__", i) -> {
                    val marker = text.substring(i, i + 2)
                    val end = text.indexOf(marker, i + 2)
                    if (end > i + 2) {
                        styled(text.substring(i + 2, end), SpanStyle(fontWeight = FontWeight.Bold))
                        i = end + 2
                    } else literal(c)
                }

                text.startsWith("~~", i) -> {
                    val end = text.indexOf("~~", i + 2)
                    if (end > i + 2) {
                        styled(
                            text.substring(i + 2, end),
                            SpanStyle(textDecoration = TextDecoration.LineThrough)
                        )
                        i = end + 2
                    } else literal(c)
                }

                c == '*' || c == '_' -> {
                    // snake_case / 单词内部的下划线不当作斜体标记
                    val intraword = c == '_' && i > 0 && (text[i - 1].isLetterOrDigit())
                    val end = text.indexOf(c, i + 1)
                    if (!intraword && end > i + 1) {
                        styled(text.substring(i + 1, end), SpanStyle(fontStyle = FontStyle.Italic))
                        i = end + 1
                    } else literal(c)
                }

                c == '<' -> {
                    val end = text.indexOf('>', i + 1)
                    val inner = if (end > i) text.substring(i + 1, end) else ""
                    when {
                        inner.equals("br", true) || inner.equals("br/", true) || inner.equals("br /", true) -> {
                            plain.append('\n')
                            i = end + 1
                        }
                        inner.startsWith("http://") || inner.startsWith("https://") ||
                            inner.startsWith("mailto:") -> {
                            styled(inner, linkStyle, inner)
                            i = end + 1
                        }
                        else -> literal(c)
                    }
                }

                text.startsWith("http://", i) || text.startsWith("https://", i) -> {
                    var end = i
                    while (end < text.length && !text[end].isWhitespace() && text[end] != '<') end++
                    var clean = end
                    while (clean > i && text[clean - 1] in ".,;:!?)]}\"'") clean--
                    val url = text.substring(i, clean)
                    styled(url, linkStyle, url)
                    i = clean
                }

                else -> literal(c)
            }
            // 兜底：任何分支未推进索引时强制前进一个字符，杜绝死循环
            if (i == before) literal(text[i])
        }
        flush()
    }

    /** 解析 [label](url)、[label][ref]、[label][] 与引用式快捷 [label]。 */
    private fun parseLinkTarget(text: String, start: Int): LinkTarget? {
        var i = start + 1
        var depth = 1
        while (i < text.length) {
            when (text[i]) {
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) break
                }
            }
            i++
        }
        if (i >= text.length) return null
        val label = text.substring(start + 1, i)
        val after = i + 1
        return when {
            after < text.length && text[after] == '(' -> {
                val close = findClosingParen(text, after)
                if (close < 0) null
                else {
                    val inner = text.substring(after + 1, close).trim()
                    val url = inner.substringBefore(' ').trim().trim('<', '>')
                    if (url.isEmpty()) null else LinkTarget(label, url, close + 1)
                }
            }
            after < text.length && text[after] == '[' -> {
                val close = text.indexOf(']', after + 1)
                if (close < 0) null
                else {
                    val id = text.substring(after + 1, close).ifEmpty { label }
                    val url = refs[id.trim().lowercase()] ?: return null
                    LinkTarget(label, url, close + 1)
                }
            }
            else -> refs[label.trim().lowercase()]?.let { LinkTarget(label, it, after) }
        }
    }

    private fun findClosingParen(text: String, open: Int): Int {
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }
}

// ------------------------------------------------------------- 渲染

@Composable
private fun MdInlineText(
    text: String,
    refs: Map<String, String>,
    onLink: (String) -> Unit,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current
) {
    val codeBg = MaterialTheme.colorScheme.surfaceVariant
    val linkColor = MaterialTheme.colorScheme.primary
    val annotated = remember(text, refs, codeBg, linkColor) {
        InlineRenderer(refs, codeBg, linkColor).render(text)
    }
    ClickableText(
        text = annotated,
        modifier = modifier,
        style = style,
        onClick = { offset ->
            annotated.getStringAnnotations("URL", offset, offset)
                .firstOrNull()?.let { onLink(it.item) }
        }
    )
}

@Composable
private fun MarkdownBlockView(
    block: MdBlock,
    refs: Map<String, String>,
    onLink: (String) -> Unit,
    resolveUrl: (String) -> String
) {
    val body = MaterialTheme.typography.bodyMedium.copy(
        fontSize = 14.sp,
        color = MaterialTheme.colorScheme.onSurface
    )
    when (block) {
        is MdBlock.Heading -> {
            val size = when (block.level) {
                1 -> 24.sp
                2 -> 20.sp
                3 -> 17.sp
                else -> 15.sp
            }
            MdInlineText(
                text = block.text,
                refs = refs,
                onLink = onLink,
                style = body.copy(fontSize = size, fontWeight = FontWeight.Bold),
                modifier = Modifier.padding(top = if (block.level <= 2) 8.dp else 4.dp)
            )
        }

        is MdBlock.Paragraph -> MdInlineText(block.text, refs, onLink, style = body)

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
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        is MdBlock.Quote -> Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(start = 8.dp).weight(1f)
            ) {
                block.children.forEach { child ->
                    MarkdownBlockView(child, refs, onLink, resolveUrl)
                }
            }
        }

        is MdBlock.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            block.items.forEachIndexed { index, item ->
                Row(modifier = Modifier.padding(start = (item.indent * 14).dp)) {
                    Text(
                        when {
                            item.checked != null -> if (item.checked) "☑ " else "☐ "
                            block.ordered -> "${item.number ?: (index + 1)}. "
                            else -> "• "
                        },
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(min = 24.dp)
                    )
                    MdInlineText(
                        text = item.text,
                        refs = refs,
                        onLink = onLink,
                        style = body,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        is MdBlock.Table -> {
            val columnCount = maxOf(block.header.size, block.rows.maxOfOrNull { it.size } ?: 0)
            // 依据内容长度估算列宽，避免长单元格被固定宽度截断
            val widths = (0 until columnCount).map { column ->
                val longest = (listOf(block.header.getOrElse(column) { "" }) +
                    block.rows.map { it.getOrElse(column) { "" } })
                    .maxOfOrNull { it.length } ?: 4
                (longest * 8).dp.coerceIn(56.dp, 240.dp)
            }
            Column(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    block.header.forEachIndexed { column, cell ->
                        MdInlineText(
                            text = cell,
                            refs = refs,
                            onLink = onLink,
                            style = body.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                textAlign = block.aligns.getOrNull(column) ?: TextAlign.Start
                            ),
                            modifier = Modifier.width(widths.getOrElse(column) { 96.dp })
                        )
                    }
                }
                HorizontalDivider()
                block.rows.forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        (0 until columnCount).forEach { column ->
                            MdInlineText(
                                text = row.getOrElse(column) { "" },
                                refs = refs,
                                onLink = onLink,
                                style = body.copy(
                                    fontSize = 12.sp,
                                    textAlign = block.aligns.getOrNull(column) ?: TextAlign.Start
                                ),
                                modifier = Modifier.width(widths.getOrElse(column) { 96.dp })
                            )
                        }
                    }
                }
            }
        }

        is MdBlock.Image -> {
            val target = resolveUrl(block.url)
            Column(modifier = Modifier.fillMaxWidth().clickable { onLink(block.url) }) {
                AsyncImage(
                    model = if (target.startsWith("/")) File(target) else target,
                    contentDescription = block.alt,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)
                )
                if (block.alt.isNotBlank()) {
                    Text(
                        block.alt,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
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
    var showOpenDialog by remember { mutableStateOf(false) }
    var showOutline by remember { mutableStateOf(false) }
    var dirty by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val listState = rememberLazyListState()
    val document = remember(content) { MarkdownParser(content).parseDocument() }
    val headings = remember(document) {
        document.blocks.withIndex()
            .filter { it.value is MdBlock.Heading }
            .map { it.index to (it.value as MdBlock.Heading) }
    }
    val imageCount = document.blocks.count { it is MdBlock.Image }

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
                dirty = false
                showOpenDialog = false
                error = ""
                status = "已载入 ${ToolIo.fileName(path)}"
            } else {
                error = "读取失败：${result.exceptionOrNull()?.message}"
            }
        }
    }

    LaunchedEffect(Unit) {
        if (path.isNotBlank() && content.isEmpty()) load()
    }

    fun save() {
        if (path.isBlank()) {
            session.toast("请先选择目标文件")
            return
        }
        scope.launch {
            busy = true
            val result = runCatching {
                ToolIo.writeText(path, content)
                com.freefile.operations.FileChangeBus.notify(path.substringBeforeLast('/', "/"))
            }
            busy = false
            status = if (result.isSuccess) "已保存到 $path" else "保存失败"
            if (result.isSuccess) dirty = false
        }
    }

    /** 相对链接/图片按当前文档所在目录解析；带 scheme 的原样返回。 */
    fun resolveUrl(raw: String): String {
        val url = raw.trim()
        if (url.isEmpty() || url.startsWith("#") || schemeRegex.containsMatchIn(url)) return url
        if (url.startsWith("/")) return url
        val baseDir = path.substringBeforeLast('/', "")
        val segments = ArrayList<String>()
        (baseDir.split('/') + url.split('/')).forEach { segment ->
            when (segment) {
                "", "." -> Unit
                ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
                else -> segments.add(segment)
            }
        }
        return "/" + segments.joinToString("/")
    }

    fun openLink(raw: String) {
        if (raw.startsWith("#")) {
            // 页内锚点：按标题文本匹配定位
            val target = raw.removePrefix("#").trim()
            val headings = document.blocks.withIndex()
                .filter { it.value is MdBlock.Heading }
            val hit = headings.firstOrNull { (_, block) ->
                (block as MdBlock.Heading).text.contains(target, ignoreCase = true)
            }
            if (hit != null) scope.launch { listState.scrollToItem(hit.index) }
            return
        }
        val target = resolveUrl(raw)
        if (schemeRegex.containsMatchIn(target)) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target))
            runCatching { session.activity.startActivity(intent) }
                .onFailure { session.toast("无法打开链接：$target") }
            return
        }
        val extension = target.substringAfterLast('.').lowercase()
        if (extension == "md" || extension == "markdown") {
            path = target
            load()
        } else {
            scope.launch {
                FileOpener.openWithMime(
                    session.activity,
                    VfsEntry(target, target.substringAfterLast('/'), isDirectory = false)
                ) { message -> session.toast(message) }
            }
        }
    }

    ToolWorkspace(
        title = "Markdown 预览",
        onBack = { session.back() },
        actions = {
            WorkIconButton(Icons.Rounded.FolderOpen, "选择文件", { showOpenDialog = true })
            WorkIconButton(Icons.Rounded.Save, "保存", { save() }, enabled = dirty && !busy)
        },
        toolbar = {
            WorkChip(if (showSource) "预览" else "源码", { showSource = !showSource }, selected = showSource)
            WorkChip("目录", { showOutline = true }, icon = Icons.Rounded.List, enabled = headings.isNotEmpty())
            WorkChip("读取", { load() }, icon = Icons.Rounded.Refresh, enabled = !busy)
            WorkChip("复制源码", {
                clipboard.setText(AnnotatedString(content))
                session.toast("已复制 Markdown 源码")
            }, enabled = content.isNotEmpty())
            if (busy) WorkStatus("读取中…", emphasis = true)
        },
        status = {
            WorkStatus(ToolIo.fileName(path).ifEmpty { "未选择文件" })
            WorkStatus("${content.length} 字符")
            WorkStatus("${document.blocks.size} 块")
            WorkStatus("${headings.size} 标题")
            if (imageCount > 0) WorkStatus("$imageCount 图片")
            if (dirty) WorkStatus("● 已修改", emphasis = true)
            if (status.isNotEmpty()) WorkStatus(status)
            if (error.isNotEmpty()) WorkStatus(error, emphasis = true)
        }
    ) {
        when {
            showSource -> WorkTextEditor(
                value = content,
                onValueChange = {
                    content = it
                    dirty = true
                },
                modifier = Modifier.fillMaxSize().padding(10.dp),
                textStyle = LocalTextStyle.current.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp
                ),
                placeholder = "在此输入 Markdown 源码"
            )

            document.blocks.isNotEmpty() -> Box(Modifier.fillMaxSize()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 14.dp, top = 8.dp, end = 20.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(document.blocks) { _, block ->
                        MarkdownBlockView(
                            block = block,
                            refs = document.refs,
                            onLink = { url -> openLink(url) },
                            resolveUrl = { url -> resolveUrl(url) }
                        )
                    }
                }
                WorkVerticalScrollbar(
                    state = listState,
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp)
                )
            }

            busy -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { BusyRow("读取中…") }

            else -> WorkEmpty(
                icon = Icons.Rounded.Article,
                title = "打开 Markdown 文件",
                hint = "支持标题、列表、代码块、表格、图片与可点击链接",
                actionText = "选择文件",
                onAction = { showOpenDialog = true }
            )
        }
    }

    if (showOpenDialog) {
        AlertDialog(
            onDismissRequest = { showOpenDialog = false },
            title = { Text("打开 Markdown") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PathInputRow("Markdown 文件", path, { path = it }, mode = PickerMode.FILE)
                    Text(
                        "读取后可在「源码」模式下直接编辑，保存会写回原文件。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = { TextButton(onClick = { load() }) { Text("读取") } },
            dismissButton = { TextButton(onClick = { showOpenDialog = false }) { Text("取消") } }
        )
    }

    if (showOutline) {
        AlertDialog(
            onDismissRequest = { showOutline = false },
            title = { Text("目录（${headings.size}）") },
            text = {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                    itemsIndexed(headings) { _, entry ->
                        val (index, heading) = entry
                        Text(
                            text = heading.text.ifEmpty { "（无标题）" },
                            modifier = Modifier.fillMaxWidth()
                                .clickable {
                                    showOutline = false
                                    scope.launch { listState.scrollToItem(index) }
                                }
                                .padding(start = ((heading.level - 1) * 12).dp, top = 7.dp, bottom = 7.dp),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontWeight = if (heading.level <= 2) FontWeight.SemiBold else FontWeight.Normal
                            ),
                            color = if (heading.level == 1) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showOutline = false }) { Text("关闭") } }
        )
    }
}
