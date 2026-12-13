package com.freefile.ui.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.text.LineSeparator
import io.github.rosemoe.sora.widget.CodeEditor
import java.util.UUID

/** 行尾符。 */
enum class Eol(val label: String, val sequence: String) {
    LF("LF", "\n"),
    CRLF("CRLF", "\r\n"),
    CR("CR", "\r");

    /** sora-editor 需要同名枚举，用于控制新插入换行的默认符。 */
    val sora: LineSeparator
        get() = when (this) {
            LF -> LineSeparator.LF
            CRLF -> LineSeparator.CRLF
            CR -> LineSeparator.CR
        }

    /** 将文本统一转换为当前行尾符。 */
    fun normalize(text: String): String {
        if (sequence == "\n") return text.replace("\r\n", "\n").replace('\r', '\n')
        val unix = text.replace("\r\n", "\n").replace('\r', '\n')
        return unix.replace("\n", sequence)
    }

    companion object {
        /** 统计前 1MB 内的换行符，取占比最高者。 */
        fun detect(text: String): Eol {
            var crlf = 0
            var lf = 0
            var cr = 0
            val limit = minOf(text.length, 1024 * 1024)
            var i = 0
            while (i < limit) {
                when (text[i]) {
                    '\r' -> {
                        if (i + 1 < limit && text[i + 1] == '\n') {
                            crlf++
                            i++
                        } else {
                            cr++
                        }
                    }
                    '\n' -> lf++
                }
                i++
            }
            return when {
                crlf > 0 && crlf >= lf && crlf >= cr -> CRLF
                cr > 0 && cr > lf -> CR
                else -> LF
            }
        }

        fun fromName(name: String?): Eol =
            values().firstOrNull { it.name.equals(name, ignoreCase = true) } ?: LF
    }
}

/** 文档来源：本地路径 / SAF(或分享) URI / 未命名内存文档。 */
sealed class DocumentSource {
    /** 持久化/草稿使用的稳定键。 */
    abstract val key: String

    /** 本地文件路径（包含远程、压缩包等虚拟路径）。 */
    data class Local(val path: String) : DocumentSource() {
        override val key: String get() = "file:$path"
    }

    /** 通过 ContentResolver 读写的 URI。 */
    data class Saf(val uri: String) : DocumentSource() {
        override val key: String get() = "saf:$uri"
    }

    /** 无磁盘文件的临时文档（例如外部应用分享的纯文本）。 */
    data class Untitled(val id: String = UUID.randomUUID().toString()) : DocumentSource() {
        override val key: String get() = "untitled:$id"
    }
}

/** 编辑器偏好（独立于全局设置，保存在 SharedPreferences）。 */
data class EditorSettings(
    val lineNumbers: Boolean = true,
    val wordWrap: Boolean = true,
    val fontSize: Int = 14,
    val tabWidth: Int = 4,
    val useTabs: Boolean = false,
    val highlightCurrentLine: Boolean = true,
    val highlightBracketPair: Boolean = true,
    val showWhitespace: Boolean = false,
    val showLineBreak: Boolean = false,
    val ligatures: Boolean = false,
    val autoSave: Boolean = true,
    val autoSaveDelayMs: Long = 2500,
    val undoLimit: Int = 500,
    val clipboardHistory: Boolean = true
)

/**
 * 单个编辑器标签的运行时状态。
 *
 * 每个标签持有独立的 [CodeEditor]，因此撤销栈、光标、滚动位置在切换标签时不会丢失。
 * 可观察字段使用 Compose 快照状态，驱动标题栏/状态栏更新。
 */
class EditorTab(
    val id: String = UUID.randomUUID().toString(),
    var source: DocumentSource,
    var displayName: String,
    var encoding: TextEncoding,
    var eol: Eol,
    var readOnly: Boolean,
    val tooLarge: Boolean,
    var text: String
) {
    var modified by mutableStateOf(false)
    var lineCount by mutableStateOf(1)
    var cursorLine by mutableStateOf(0)
    var cursorColumn by mutableStateOf(0)
    var selectionChars by mutableStateOf(0)
    var contentVersion by mutableStateOf(0)
    var currentScope by mutableStateOf<String?>(null)

    /** 当前编辑器的初始文本之外不再保存副本，以下是运行时引用。 */
    var editor: CodeEditor? = null
    var language: Language? = null

    var lastEditAt: Long = 0L
    var lastDraftAt: Long = 0L

    /** 用户本次会话是否真正编辑过（草稿恢复不算，避免自动保存立刻覆盖磁盘）。 */
    var userEdited: Boolean = false

    val isMarkdown: Boolean
        get() = displayName.endsWith(".md", ignoreCase = true) ||
            displayName.endsWith(".markdown", ignoreCase = true)

    val title: String
        get() = displayName
}

/** 外部（Intent）传入的打开请求。 */
data class EditorOpenRequest(
    val paths: List<String> = emptyList(),
    val uriStrings: List<String> = emptyList(),
    val text: String? = null,
    val displayName: String? = null
) {
    val isEmpty: Boolean
        get() = paths.isEmpty() && uriStrings.isEmpty() && text == null
}
