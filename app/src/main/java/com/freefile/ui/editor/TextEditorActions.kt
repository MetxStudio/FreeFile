package com.freefile.ui.editor

import io.github.rosemoe.sora.widget.CodeEditor

/** 大小写转换方式。 */
enum class CaseMode {
    UPPER,
    LOWER,
    TITLE,
    INVERT
}

/**
 * 常用文本编辑操作。
 *
 * 所有修改都通过 sora-editor 的 [io.github.rosemoe.sora.text.Content] 完成，
 * 因此天然进入撤销栈；批量替换使用 beginBatchEdit 合并为一次撤销。
 */
object TextEditorActions {

    private const val SEP = "\n"

    // ==================== 基础编辑 ====================

    fun cut(editor: CodeEditor) {
        runCatching { editor.cutText() }
    }

    fun copy(editor: CodeEditor) {
        runCatching { editor.copyText() }
    }

    fun paste(editor: CodeEditor) {
        runCatching { editor.pasteText() }
    }

    fun selectAll(editor: CodeEditor) {
        editor.selectAll()
    }

    fun deleteSelection(editor: CodeEditor) {
        runCatching { editor.deleteText() }
    }

    /** 在光标处插入文本；有选区时替换选区。 */
    fun insert(editor: CodeEditor, text: String) {
        editor.commitText(text)
    }

    // ==================== 行操作 ====================

    /** 复制当前行或选中的整行块，新块紧随其后并保持选中。 */
    fun duplicateLines(editor: CodeEditor) {
        val (start, end) = selectedLineRange(editor)
        val content = editor.text
        val block = lineBlock(content, start, end)
        content.beginBatchEdit()
        try {
            // Content 仅提供 insert(line, column, text)，在末行行尾插入等价于 insertAt 字符位置
            content.insert(end, content.getColumnCount(end), SEP + block)
        } finally {
            content.endBatchEdit()
        }
        val shift = end - start + 1
        editor.setSelectionRegion(
            start + shift, 0, end + shift, content.getColumnCount(end)
        )
    }

    fun deleteLines(editor: CodeEditor) {
        val (start, end) = selectedLineRange(editor)
        val content = editor.text
        if (content.lineCount <= 1) {
            content.replace(0, content.length, "")
            return
        }
        if (end < content.lineCount - 1) {
            val from = content.indexer.getCharIndex(start, 0)
            val to = content.indexer.getCharIndex(end + 1, 0)
            content.beginBatchEdit()
            try {
                content.delete(from, to)
            } finally {
                content.endBatchEdit()
            }
            editor.setSelection(start.coerceAtMost(content.lineCount - 1), 0)
        } else {
            val from = content.indexer.getCharIndex(start - 1, content.getColumnCount(start - 1))
            val to = content.indexer.getCharIndex(end, content.getColumnCount(end))
            content.beginBatchEdit()
            try {
                content.delete(from, to)
            } finally {
                content.endBatchEdit()
            }
            editor.setSelection((start - 1).coerceAtLeast(0), 0)
        }
    }

    fun moveLinesUp(editor: CodeEditor) {
        val (start, end) = selectedLineRange(editor)
        if (start == 0) return
        val content = editor.text
        val block = lineBlock(content, start, end)
        val previous = content.getLineString(start - 1)
        replaceBlock(editor, start - 1, end, block + SEP + previous)
        editor.setSelectionRegion(start - 1, 0, end - 1, content.getColumnCount(end - 1))
    }

    fun moveLinesDown(editor: CodeEditor) {
        val (start, end) = selectedLineRange(editor)
        val content = editor.text
        if (end >= content.lineCount - 1) return
        val block = lineBlock(content, start, end)
        val next = content.getLineString(end + 1)
        replaceBlock(editor, start, end + 1, next + SEP + block)
        editor.setSelectionRegion(start + 1, 0, end + 1, content.getColumnCount(end + 1))
    }

    /** [outdent] 为 true 时减少一级缩进。空行不会被加上缩进。 */
    fun indentLines(editor: CodeEditor, tabWidth: Int, useTabs: Boolean, outdent: Boolean) {
        val (start, end) = selectedLineRange(editor)
        val content = editor.text
        val unit = if (useTabs) "\t" else " ".repeat(tabWidth.coerceAtLeast(1))
        val lines = (start..end).map { content.getLineString(it) }
        val converted = lines.map { line ->
            if (outdent) outdentLine(line, tabWidth.coerceAtLeast(1)) else if (line.isEmpty()) line else unit + line
        }
        replaceBlock(editor, start, end, converted.joinToString(SEP))
        editor.setSelectionRegion(start, 0, end, content.getColumnCount(end))
    }

    private fun outdentLine(line: String, tabWidth: Int): String {
        if (line.startsWith("\t")) return line.substring(1)
        var remove = 0
        while (remove < tabWidth && remove < line.length && line[remove] == ' ') remove++
        return line.substring(remove)
    }

    /** 选中行内合并为一行（以单个空格分隔）。 */
    fun joinLines(editor: CodeEditor) {
        val cursor = editor.cursor
        val content = editor.text
        val start: Int
        val end: Int
        if (cursor.isSelected) {
            val range = selectedLineRange(editor)
            start = range.first
            end = range.second
        } else {
            start = cursor.leftLine
            end = (start + 1).coerceAtMost(content.lineCount - 1)
        }
        if (start == end) return
        val joined = (start..end).joinToString(" ") { content.getLineString(it).trim() }
            .replace(Regex("\\s+"), " ")
        replaceBlock(editor, start, end, joined)
        editor.setSelection(start, 0)
    }

    /** 切换行注释；[prefix] 由文件类型决定。 */
    fun toggleLineComment(editor: CodeEditor, prefix: String) {
        val (start, end) = selectedLineRange(editor)
        val content = editor.text
        val lines = (start..end).map { content.getLineString(it) }
        val nonBlank = lines.filter { it.isNotBlank() }
        if (nonBlank.isEmpty()) return
        val allCommented = nonBlank.all { it.trimStart().startsWith(prefix) }
        val result = lines.map { line ->
            if (line.isBlank()) {
                line
            } else {
                val indent = line.takeWhile { it == ' ' || it == '\t' }
                val body = line.substring(indent.length)
                if (allCommented) {
                    var stripped = body.removePrefix(prefix)
                    if (stripped.startsWith(" ")) stripped = stripped.substring(1)
                    indent + stripped
                } else {
                    indent + prefix + " " + body
                }
            }
        }
        replaceBlock(editor, start, end, result.joinToString(SEP))
        editor.setSelectionRegion(start, 0, end, content.getColumnCount(end))
    }

    /** 用开始/结束标记包裹选中行，例如 XML、HTML 的注释。 */
    fun toggleBlockComment(editor: CodeEditor, open: String, close: String) {
        val (start, end) = selectedLineRange(editor)
        val block = lineBlock(editor.text, start, end)
        val trimmed = block.trim()
        val text = if (trimmed.startsWith(open) && trimmed.endsWith(close)) {
            trimmed.removePrefix(open).removeSuffix(close).trim()
        } else {
            "$open $block $close"
        }
        replaceBlock(editor, start, end, text)
        editor.setSelection(start, 0)
    }

    // ==================== 文本转换 ====================

    /** 转换选区大小写；没有选区时返回 false。 */
    fun transformCase(editor: CodeEditor, mode: CaseMode): Boolean {
        val cursor = editor.cursor
        if (!cursor.isSelected) return false
        val content = editor.text
        val from = cursor.left
        val to = cursor.right
        val source = content.subSequence(from, to).toString()
        val converted = when (mode) {
            CaseMode.UPPER -> source.uppercase()
            CaseMode.LOWER -> source.lowercase()
            CaseMode.INVERT -> buildString(source.length) {
                source.forEach { append(if (it.isUpperCase()) it.lowercaseChar() else it.uppercaseChar()) }
            }
            CaseMode.TITLE -> Regex("([\\p{L}])([\\p{L}\\p{Mn}']*)").replace(source) { match ->
                match.groupValues[1].uppercase() + match.groupValues[2].lowercase()
            }
        }
        content.beginBatchEdit()
        try {
            content.replace(from, to, converted)
        } finally {
            content.endBatchEdit()
        }
        editor.setSelectionRegion(cursor.leftLine, cursor.leftColumn, cursor.rightLine, cursor.rightColumn)
        return true
    }

    fun sortLines(editor: CodeEditor, descending: Boolean) {
        val (start, end) = targetLineRange(editor)
        if (start >= end) return
        val content = editor.text
        val lines = (start..end).map { content.getLineString(it) }
        val sorted = if (descending) lines.sortedDescending() else lines.sorted()
        replaceBlock(editor, start, end, sorted.joinToString(SEP))
        editor.setSelection(start, 0)
    }

    /** 删除重复行，保留首次出现顺序。 */
    fun dedupeLines(editor: CodeEditor) {
        val (start, end) = targetLineRange(editor)
        if (start >= end) return
        val content = editor.text
        val lines = (start..end).map { content.getLineString(it) }
        val unique = lines.distinct()
        if (unique.size == lines.size) return
        replaceBlock(editor, start, end, unique.joinToString(SEP))
        editor.setSelection(start, 0)
    }

    fun removeEmptyLines(editor: CodeEditor) {
        val (start, end) = targetLineRange(editor)
        val content = editor.text
        val lines = (start..end).map { content.getLineString(it) }
        val kept = lines.filter { it.isNotBlank() }
        if (kept.size == lines.size) return
        replaceBlock(editor, start, end, kept.joinToString(SEP))
        editor.setSelection(start, 0)
    }

    fun trimTrailingWhitespace(editor: CodeEditor) {
        val (start, end) = targetLineRange(editor)
        val content = editor.text
        val lines = (start..end).map { content.getLineString(it) }
        val trimmed = lines.map { it.trimEnd() }
        if (trimmed == lines) return
        replaceBlock(editor, start, end, trimmed.joinToString(SEP))
        editor.setSelection(start, 0)
    }

    /** 缩进字符互转：tab 与空格。 */
    fun convertIndentation(editor: CodeEditor, tabWidth: Int, toTabs: Boolean) {
        val (start, end) = targetLineRange(editor)
        val content = editor.text
        val width = tabWidth.coerceAtLeast(1)
        val converted = (start..end).map { lineIndex ->
            val line = content.getLineString(lineIndex)
            val indentLength = line.indexOfFirst { it != ' ' && it != '\t' }
                .let { if (it < 0) line.length else it }
            val indent = line.substring(0, indentLength)
            val body = line.substring(indentLength)
            val column = indent.count { it == '\t' } * width + indent.count { it == ' ' }
            if (toTabs) {
                "\t".repeat(column / width) + " ".repeat(column % width) + body
            } else {
                " ".repeat(column) + body
            }
        }
        replaceBlock(editor, start, end, converted.joinToString(SEP))
        editor.setSelection(start, 0)
    }

    // ==================== 内部工具 ====================

    /** 选区覆盖的行范围；选区结束在行首时不包含该行。 */
    private fun selectedLineRange(editor: CodeEditor): Pair<Int, Int> {
        val cursor = editor.cursor
        var start = cursor.leftLine
        var end = cursor.rightLine
        if (cursor.isSelected && end > start && cursor.rightColumn == 0) end--
        val last = editor.text.lineCount - 1
        return start.coerceIn(0, last) to end.coerceIn(0, last)
    }

    /** 有选区时用选中行，否则用整个文档。 */
    private fun targetLineRange(editor: CodeEditor): Pair<Int, Int> {
        val cursor = editor.cursor
        if (!cursor.isSelected) return 0 to editor.text.lineCount - 1
        return selectedLineRange(editor)
    }

    private fun lineBlock(content: io.github.rosemoe.sora.text.Content, start: Int, end: Int): String {
        val builder = StringBuilder()
        for (line in start..end) {
            if (line > start) builder.append(SEP)
            builder.append(content.getLineString(line))
        }
        return builder.toString()
    }

    private fun replaceBlock(editor: CodeEditor, start: Int, end: Int, text: String) {
        val content = editor.text
        val from = content.indexer.getCharIndex(start, 0)
        val to = content.indexer.getCharIndex(end, content.getColumnCount(end))
        content.beginBatchEdit()
        try {
            content.replace(from, to, text)
        } finally {
            content.endBatchEdit()
        }
    }
}

/** 根据文件名推断行注释前缀；没有行注释语法时返回 null。 */
fun lineCommentPrefix(fileName: String): String? {
    val extension = fileName.substringAfterLast('.', "").lowercase()
    return when (extension) {
        "java", "kt", "kts", "js", "mjs", "cjs", "ts", "tsx", "jsx", "c", "h", "cpp", "cc",
        "hpp", "cs", "go", "rs", "swift", "scala", "dart", "php", "groovy", "gradle", "proto",
        "sol", "zig", "m", "mm", "jsonc" -> "//"
        "py", "sh", "bash", "zsh", "fish", "rb", "pl", "pm", "yaml", "yml", "toml", "ini",
        "conf", "cfg", "properties", "dockerfile", "makefile", "r", "jl", "nim" -> "#"
        "sql", "lua", "hs", "elm", "ada" -> "--"
        "lisp", "clj", "cljs", "scm", "el", "asm", "s" -> ";"
        "vb", "vbs", "bas" -> "'"
        "bat", "cmd" -> "::"
        else -> null
    }
}

/** XML/HTML/Markdown 使用块注释。 */
fun blockCommentTokens(fileName: String): Pair<String, String>? {
    val extension = fileName.substringAfterLast('.', "").lowercase()
    return when (extension) {
        "xml", "html", "htm", "xhtml", "svg", "vue", "md", "markdown" -> "<!--" to "-->"
        else -> null
    }
}
