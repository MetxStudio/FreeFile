package com.freefile.tools.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Redo
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freefile.operations.FileChangeBus
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.ToolIo
import com.freefile.tools.kit.ToolTextField
import com.freefile.tools.kit.WorkChip
import com.freefile.tools.kit.WorkEmpty
import com.freefile.tools.kit.WorkIconButton
import com.freefile.tools.kit.WorkStatus
import com.freefile.tools.kit.WorkVerticalScrollbar
import com.freefile.tools.kit.ToolWorkspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// =====================================================================================
// F61 Hex 编辑器
// 编辑器式布局：标题栏 + 工具栏 + 十六进制工作区 + 状态栏。
// 能力：分块读取、字节定位/选择、字节改写、插入/删除、撤销/重做、
//       文本/Hex 查找（全部命中 + 上一个/下一个）、偏移跳转、复制、另存为。
// =====================================================================================

/** 每行字节数：8 字节可在手机竖屏完整显示「偏移 + Hex + ASCII」三列。 */
private const val HEX_COLUMNS = 8

/** 可编辑上限，超过后仅只读预览前缀，避免一次性占用过多内存。 */
private const val HEX_EDIT_LIMIT = 32 * 1024 * 1024

private const val HEX_MAX_MATCHES = 5000

/** 小文件点击字节后弹出 Hex 专用键盘；大文件保留精确偏移编辑，避免频繁弹窗。 */
private const val HEX_QUICK_EDIT_LIMIT = 256 * 1024

private fun toHexByte(value: Int): String {
    val text = (value and 0xFF).toString(16).uppercase()
    return if (text.length < 2) "0$text" else text
}

private fun offsetLabel(offset: Int): String =
    offset.toLong().toString(16).uppercase().padStart(8, '0')

private fun parseOffsetOrNull(text: String): Int? {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return null
    return runCatching {
        when {
            trimmed.startsWith("0x", true) -> trimmed.substring(2).toLong(16)
            else -> trimmed.toLong()
        }
    }.getOrNull()?.takeIf { it in 0..Int.MAX_VALUE }?.toInt()
}

/** 允许 "50 4B 03" / "504B03" / "0x50 0x4B" 三种写法。 */
private fun parseHexBytes(text: String): ByteArray? {
    val cleaned = text.trim().replace("0x", "", ignoreCase = true)
        .replace(" ", "").replace(",", "").replace("\n", "")
    if (cleaned.isEmpty() || cleaned.length % 2 != 0) return null
    if (!cleaned.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
    return ByteArray(cleaned.length / 2) { index ->
        cleaned.substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }
}

private fun printable(value: Int): Char =
    if (value in 32..126) value.toChar() else '.'

private sealed class ByteEdit {
    data class SetByte(val offset: Int, val old: Int, val new: Int) : ByteEdit()
    data class Insert(val offset: Int, val bytes: ByteArray) : ByteEdit()
    data class Delete(val offset: Int, val bytes: ByteArray) : ByteEdit()
}

private fun insertBytes(buffer: ByteArray, offset: Int, bytes: ByteArray): ByteArray {
    val out = ByteArray(buffer.size + bytes.size)
    System.arraycopy(buffer, 0, out, 0, offset)
    System.arraycopy(bytes, 0, out, offset, bytes.size)
    System.arraycopy(buffer, offset, out, offset + bytes.size, buffer.size - offset)
    return out
}

private fun removeBytes(buffer: ByteArray, offset: Int, count: Int): ByteArray {
    val out = ByteArray(buffer.size - count)
    System.arraycopy(buffer, 0, out, 0, offset)
    System.arraycopy(buffer, offset + count, out, offset, buffer.size - offset - count)
    return out
}

@Composable
fun HexEditorScreen(session: ToolSession) {
    var path by remember { mutableStateOf(session.files.firstOrNull() ?: "") }
    var buffer by remember { mutableStateOf<ByteArray?>(null) }
    var revision by remember { mutableStateOf(0) }
    var dirty by remember { mutableStateOf(false) }
    var truncated by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var statusOk by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }

    var cursor by remember { mutableStateOf<Int?>(null) }
    var anchor by remember { mutableStateOf<Int?>(null) }

    var searchOpen by remember { mutableStateOf(false) }
    var searchText by remember { mutableStateOf("") }
    var searchHex by remember { mutableStateOf(false) }
    var searchIgnoreCase by remember { mutableStateOf(true) }
    var matches by remember { mutableStateOf<List<Int>>(emptyList()) }
    var matchIndex by remember { mutableStateOf(-1) }
    var matchLength by remember { mutableStateOf(1) }

    var jumpText by remember { mutableStateOf("") }

    var showOpenDialog by remember { mutableStateOf(false) }
    var showEditDialog by remember { mutableStateOf(false) }
    var showInsertDialog by remember { mutableStateOf(false) }
    var showSaveAsDialog by remember { mutableStateOf(false) }

    var editOffset by remember { mutableStateOf("") }
    var editValue by remember { mutableStateOf("") }
    var insertOffset by remember { mutableStateOf("") }
    var insertValue by remember { mutableStateOf("") }
    var saveAsPath by remember { mutableStateOf("") }

    val undoStack = remember { mutableStateListOf<ByteEdit>() }
    val redoStack = remember { mutableStateListOf<ByteEdit>() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var pendingNibble by remember { mutableStateOf<Int?>(null) }
    val focusRequester = remember { FocusRequester() }

    val data = buffer
    val readable = !truncated

    fun selectedRange(): IntRange? {
        val start = anchor ?: cursor ?: return null
        val end = cursor ?: return null
        return minOf(start, end)..maxOf(start, end)
    }

    fun scrollTo(offset: Int) {
        val row = offset / HEX_COLUMNS
        scope.launch { listState.scrollToItem(row) }
    }

    fun describeOffset(offset: Int?) {
        cursor = offset
    }

    fun open() {
        if (path.isBlank()) {
            session.toast("请先选择文件")
            return
        }
        scope.launch {
            busy = true
            val result = runCatching {
                val size = ToolIo.stat(path)?.size ?: 0L
                if (size > HEX_EDIT_LIMIT) {
                    ToolIo.readPrefix(path, HEX_EDIT_LIMIT) to true
                } else {
                    ToolIo.readBytes(path) to false
                }
            }
            busy = false
            if (result.isSuccess) {
                val (bytes, trimmed) = result.getOrThrow()
                buffer = bytes
                truncated = trimmed
                dirty = false
                revision++
                undoStack.clear()
                redoStack.clear()
                cursor = null
                anchor = null
                matches = emptyList()
                matchIndex = -1
                statusOk = true
                status = if (trimmed) {
                    "文件过大，仅载入前 ${ToolIo.humanSize(bytes.size.toLong())}（只读）"
                } else {
                    "已载入 ${ToolIo.humanSize(bytes.size.toLong())}"
                }
            } else {
                statusOk = false
                status = "打开失败：${result.exceptionOrNull()?.message}"
            }
        }
    }

    LaunchedEffect(Unit) {
        if (path.isNotBlank() && buffer == null) open()
    }

    LaunchedEffect(data != null) {
        if (data != null) runCatching { focusRequester.requestFocus() }
    }

    fun applyEdit(edit: ByteEdit): Boolean {
        val current = buffer ?: return false
        when (edit) {
            is ByteEdit.SetByte -> current[edit.offset] = edit.new.toByte()
            is ByteEdit.Insert -> buffer = insertBytes(current, edit.offset, edit.bytes)
            is ByteEdit.Delete -> buffer = removeBytes(current, edit.offset, edit.bytes.size)
        }
        undoStack.add(edit)
        redoStack.clear()
        revision++
        dirty = true
        return true
    }

    fun undo() {
        val edit = undoStack.removeLastOrNull() ?: return
        val current = buffer ?: return
        when (edit) {
            is ByteEdit.SetByte -> current[edit.offset] = edit.old.toByte()
            is ByteEdit.Insert -> buffer = removeBytes(current, edit.offset, edit.bytes.size)
            is ByteEdit.Delete -> buffer = insertBytes(current, edit.offset, edit.bytes)
        }
        redoStack.add(edit)
        revision++
        statusOk = true
        status = "已撤销上一步操作"
    }

    fun redo() {
        val edit = redoStack.removeLastOrNull() ?: return
        val current = buffer ?: return
        when (edit) {
            is ByteEdit.SetByte -> current[edit.offset] = edit.new.toByte()
            is ByteEdit.Insert -> buffer = insertBytes(current, edit.offset, edit.bytes)
            is ByteEdit.Delete -> buffer = removeBytes(current, edit.offset, edit.bytes.size)
        }
        undoStack.add(edit)
        revision++
        statusOk = true
        status = "已重做"
    }

    fun save(target: String = path) {
        val current = buffer ?: return
        if (truncated) {
            session.toast("只读预览无法保存，请用「另存为」保存副本")
            return
        }
        scope.launch {
            busy = true
            val result = runCatching {
                withContext(Dispatchers.IO) { ToolIo.writeAtomic(target, current) }
                FileChangeBus.notify(target.substringBeforeLast('/', "/"))
            }
            busy = false
            statusOk = result.isSuccess
            status = if (result.isSuccess) {
                if (target != path) "已另存为 $target" else "已保存到 $path"
            } else {
                "保存失败：${result.exceptionOrNull()?.message}"
            }
            if (result.isSuccess) {
                dirty = false
            }
        }
    }

    fun findMatches() {
        val current = buffer ?: return
        val query = searchText.trim()
        if (query.isEmpty()) {
            session.toast("请输入查找内容")
            return
        }
        val target: ByteArray = if (searchHex) {
            parseHexBytes(query) ?: run {
                session.toast("Hex 模式请输入偶数位十六进制，如 50 4B 03")
                return
            }
        } else {
            query.toByteArray(Charsets.UTF_8)
        }
        if (target.isEmpty()) return
        val found = ArrayList<Int>()
        val last = current.size - target.size
        var index = 0
        while (index <= last && found.size < HEX_MAX_MATCHES) {
            var matched = true
            for (i in target.indices) {
                val source = current[index + i].toInt() and 0xFF
                val expect = target[i].toInt() and 0xFF
                val equal = if (!searchHex && searchIgnoreCase) {
                    source.lowerAscii() == expect.lowerAscii()
                } else {
                    source == expect
                }
                if (!equal) {
                    matched = false
                    break
                }
            }
            if (matched) {
                found.add(index)
                index += target.size
            } else {
                index++
            }
        }
        matches = found
        matchLength = target.size
        if (found.isEmpty()) {
            matchIndex = -1
            statusOk = false
            status = "未找到匹配内容"
        } else {
            matchIndex = 0
            cursor = found.first()
            anchor = found.first()
            statusOk = true
            status = "找到 ${found.size} 处匹配"
            scrollTo(found.first())
        }
    }

    fun gotoMatch(step: Int) {
        if (matches.isEmpty()) {
            session.toast("请先执行查找")
            return
        }
        val next = (matchIndex + step).let { if (it < 0) matches.lastIndex else if (it >= matches.size) 0 else it }
        matchIndex = next
        cursor = matches[next]
        anchor = matches[next]
        scrollTo(matches[next])
        statusOk = true
        status = "第 ${next + 1}/${matches.size} 处匹配 · 偏移 ${offsetLabel(matches[next])}"
    }

    fun jump() {
        val current = buffer ?: return
        val offset = parseOffsetOrNull(jumpText) ?: run {
            session.toast("请输入偏移量（支持 0x 前缀）")
            return
        }
        if (offset !in 0 until current.size) {
            session.toast("偏移超出范围：0 ~ ${current.size - 1}")
            return
        }
        cursor = offset
        anchor = offset
        scrollTo(offset)
        statusOk = true
        status = "已跳转到 ${offsetLabel(offset)}"
    }

    fun applySetByte() {
        val current = buffer ?: return
        val offset = parseOffsetOrNull(editOffset) ?: run {
            session.toast("请输入有效偏移")
            return
        }
        if (offset !in current.indices) {
            session.toast("偏移超出范围")
            return
        }
        val bytes = parseHexBytes(editValue) ?: run {
            session.toast("请输入 1 字节十六进制，如 0F")
            return
        }
        if (bytes.size != 1) {
            session.toast("改写模式一次只能写入 1 字节")
            return
        }
        applyEdit(ByteEdit.SetByte(offset, current[offset].toInt() and 0xFF, bytes[0].toInt() and 0xFF))
        cursor = offset
        anchor = offset
        showEditDialog = false
        scrollTo(offset)
        statusOk = true
        status = "已改写 ${offsetLabel(offset)} → ${toHexByte(bytes[0].toInt())}"
    }

    fun applyInsert() {
        val current = buffer ?: return
        val offset = parseOffsetOrNull(insertOffset) ?: run {
            session.toast("请输入插入偏移")
            return
        }
        if (offset !in 0..current.size) {
            session.toast("偏移超出范围：0 ~ ${current.size}")
            return
        }
        val bytes = parseHexBytes(insertValue) ?: run {
            session.toast("请输入十六进制字节，如 00 FF 1A")
            return
        }
        if (bytes.isEmpty()) return
        if (current.size + bytes.size > HEX_EDIT_LIMIT) {
            session.toast("插入后将超过 32MB 编辑上限")
            return
        }
        applyEdit(ByteEdit.Insert(offset, bytes))
        showInsertDialog = false
        cursor = offset
        anchor = offset
        scrollTo(offset)
        statusOk = true
        status = "已在 ${offsetLabel(offset)} 插入 ${bytes.size} 字节"
    }

    fun deleteSelection() {
        val current = buffer ?: return
        val range = selectedRange()
        if (range == null) {
            session.toast("请先点击选择字节（长按可扩展选区）")
            return
        }
        val count = range.last - range.first + 1
        if (count > current.size) return
        val removed = current.copyOfRange(range.first, range.last + 1)
        applyEdit(ByteEdit.Delete(range.first, removed))
        cursor = range.first.coerceAtMost((buffer?.size ?: 1) - 1).coerceAtLeast(0)
        anchor = cursor
        scrollTo(cursor ?: 0)
        statusOk = true
        status = "已删除 $count 字节"
    }

    fun copySelection(asHex: Boolean) {
        val current = buffer ?: return
        val range = selectedRange() ?: run {
            session.toast("请先选择字节")
            return
        }
        val end = range.last.coerceAtMost(current.size - 1)
        if (end < range.first) return
        val text = if (asHex) {
            (range.first..end).joinToString(" ") { toHexByte(current[it].toInt()) }
        } else {
            (range.first..end).map { printable(current[it].toInt() and 0xFF) }.joinToString("")
        }
        clipboard.setText(AnnotatedString(text))
        session.toast(if (asHex) "已复制 ${end - range.first + 1} 字节 Hex" else "已复制 ASCII 文本")
    }

    fun selectAll() {
        val current = buffer ?: return
        if (current.isEmpty()) return
        anchor = 0
        cursor = current.size - 1
        statusOk = true
        status = "已全选 ${current.size} 字节"
    }

    /** 硬件键盘：hex 字符直接改写光标字节，方向键/退格移动光标。 */
    fun moveTo(offset: Int) {
        val current = buffer ?: return
        if (current.isEmpty()) return
        val next = offset.coerceIn(0, current.size - 1)
        cursor = next
        anchor = next
        pendingNibble = null
        scrollTo(next)
    }

    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        val current = buffer ?: return false
        if (current.isEmpty()) return false
        val at = cursor ?: 0
        val char = event.utf16CodePoint.toChar().uppercaseChar()
        val digit = when (char) {
            in '0'..'9' -> char - '0'
            in 'A'..'F' -> char - 'A' + 10
            else -> -1
        }
        if (digit >= 0) {
            if (!readable) {
                session.toast("只读模式下无法编辑")
                return true
            }
            if (at !in current.indices) return false
            val pending = pendingNibble
            if (pending == null) {
                pendingNibble = digit
                statusOk = true
                status = "键盘输入：高半字节 ${digit.toString(16).uppercase()}，再输入低半字节"
            } else {
                val value = (pending shl 4) or digit
                pendingNibble = null
                applyEdit(ByteEdit.SetByte(at, current[at].toInt() and 0xFF, value))
                val next = (at + 1).coerceAtMost(current.size - 1)
                cursor = next
                anchor = next
                scrollTo(next)
                statusOk = true
                status = "已写入 ${offsetLabel(at)} → ${toHexByte(value)}"
            }
            return true
        }
        when (event.key) {
            Key.DirectionLeft -> { moveTo(at - 1); return true }
            Key.DirectionRight -> { moveTo(at + 1); return true }
            Key.DirectionUp -> { moveTo(at - HEX_COLUMNS); return true }
            Key.DirectionDown -> { moveTo(at + HEX_COLUMNS); return true }
            Key.Backspace -> { moveTo(at - 1); return true }
            Key.Escape -> {
                if (pendingNibble != null) {
                    pendingNibble = null
                    return true
                }
            }
        }
        return false
    }

    fun openEditDialog() {
        val current = buffer ?: return
        val offset = cursor ?: 0
        if (offset !in current.indices) {
            session.toast("请先选择要修改的字节")
            return
        }
        editOffset = offset.toString()
        editValue = if (current.size <= HEX_QUICK_EDIT_LIMIT) {
            ""
        } else {
            toHexByte(current[offset].toInt())
        }
        showEditDialog = true
    }

    fun openInsertDialog() {
        val current = buffer ?: return
        insertOffset = (cursor ?: current.size).coerceIn(0, current.size).toString()
        insertValue = ""
        showInsertDialog = true
    }

    val selection = selectedRange()
    val matchRange = if (matchIndex in matches.indices && matches.isNotEmpty()) {
        val start = matches[matchIndex]
        start until (start + matchLength).coerceAtMost((data?.size ?: 0))
    } else null

    ToolWorkspace(
        title = "Hex 编辑器",
        onBack = { session.back() },
        actions = {
            WorkIconButton(Icons.Rounded.FolderOpen, "打开文件", { showOpenDialog = true })
            WorkIconButton(Icons.Rounded.Undo, "撤销", { undo() }, enabled = undoStack.isNotEmpty())
            WorkIconButton(Icons.Rounded.Redo, "重做", { redo() }, enabled = redoStack.isNotEmpty())
            WorkIconButton(
                Icons.Rounded.Save,
                "保存",
                { save() },
                enabled = data != null && !truncated && dirty && !busy
            )
        },
        toolbar = {
            WorkChip("查找", { searchOpen = !searchOpen }, icon = Icons.Rounded.Search, selected = searchOpen)
            WorkChip("上一个", { gotoMatch(-1) }, enabled = matches.isNotEmpty())
            WorkChip("下一个", { gotoMatch(1) }, enabled = matches.isNotEmpty())
            WorkChip("编辑字节", { openEditDialog() }, icon = Icons.Rounded.Edit, enabled = data != null && readable)
            WorkChip("插入", { openInsertDialog() }, icon = Icons.Rounded.Add, enabled = data != null && readable)
            WorkChip("删除", { deleteSelection() }, icon = Icons.Rounded.Delete, enabled = data != null && readable)
            WorkChip("复制 Hex", { copySelection(true) }, icon = Icons.Rounded.ContentCopy, enabled = data != null)
            WorkChip("复制文本", { copySelection(false) }, enabled = data != null)
            WorkChip("全选", { selectAll() }, enabled = data != null)
            WorkChip("另存为", { saveAsPath = ToolIo.siblingPath(path, "_copy"); showSaveAsDialog = true }, enabled = data != null)
        },
        status = {
            WorkStatus(if (truncated) "只读" else "读写", emphasis = truncated)
            WorkStatus("偏移 ${offsetLabel(cursor ?: 0)}", mono = true)
            WorkStatus("行 ${(cursor ?: 0) / HEX_COLUMNS + 1}/${((data?.size ?: 0) + HEX_COLUMNS - 1) / HEX_COLUMNS}")
            WorkStatus(if (selection != null) "选中 ${selection.last - selection.first + 1} B" else "未选择")
            val nibble = pendingNibble
            if (nibble != null) {
                WorkStatus("键盘 ${nibble.toString(16).uppercase()}…", emphasis = true)
            }
            WorkStatus("大小 ${ToolIo.humanSize((data?.size ?: 0).toLong())}")
            WorkStatus(if (dirty) "● 已修改" else "已保存", emphasis = dirty)
            if (matches.isNotEmpty()) WorkStatus("匹配 ${matchIndex + 1}/${matches.size}")
            if (busy) WorkStatus("处理中…")
        }
    ) {
        if (data == null) {
            if (busy) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    WorkStatus("正在载入…", emphasis = true)
                }
            } else {
                WorkEmpty(
                    icon = Icons.Rounded.Memory,
                    title = "打开一个文件开始编辑",
                    hint = "支持字节改写、插入、删除、撤销、查找与跳转",
                    actionText = "选择文件",
                    onAction = { showOpenDialog = true }
                )
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize()
                    .focusRequester(focusRequester)
                    .onPreviewKeyEvent { handleKeyEvent(it) }
                    .focusable()
            ) {
                if (searchOpen) {
                    SearchPanel(
                        text = searchText,
                        onTextChange = { searchText = it },
                        hexMode = searchHex,
                        onHexModeChange = { searchHex = it },
                        ignoreCase = searchIgnoreCase,
                        onIgnoreCaseChange = { searchIgnoreCase = it },
                        jumpText = jumpText,
                        onJumpTextChange = { jumpText = it },
                        onSearch = { findMatches() },
                        onPrev = { gotoMatch(-1) },
                        onNext = { gotoMatch(1) },
                        onJump = { jump() },
                        matchInfo = if (matches.isEmpty()) "" else "${matchIndex + 1}/${matches.size}"
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                if (status.isNotEmpty()) {
                    StatusLine(status, statusOk)
                }
                HexHeader()
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                val rowCount = (data.size + HEX_COLUMNS - 1) / HEX_COLUMNS
                Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(end = 8.dp)
                    ) {
                        items(rowCount) { row ->
                        HexRow(
                            buffer = data,
                            revision = revision,
                            rowIndex = row,
                            selection = selection,
                            cursor = cursor,
                            matchRange = matchRange,
                            onTap = { offset ->
                                describeOffset(offset)
                                anchor = offset
                                pendingNibble = null
                                runCatching { focusRequester.requestFocus() }
                                if (readable && data.size <= HEX_QUICK_EDIT_LIMIT) {
                                    openEditDialog()
                                }
                            },
                            onLongPress = { offset ->
                                pendingNibble = null
                                runCatching { focusRequester.requestFocus() }
                                if (cursor == null) {
                                    cursor = offset
                                    anchor = offset
                                } else {
                                    cursor = offset
                                }
                            }
                            )
                        }
                    }
                    WorkVerticalScrollbar(
                        state = listState,
                        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp)
                    )
                }
            }
        }
    }

    if (showOpenDialog) {
        AlertDialog(
            onDismissRequest = { showOpenDialog = false },
            title = { Text("打开文件") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PathInputRow("文件路径", path, { path = it }, mode = PickerMode.FILE)
                    Text(
                        "超过 32MB 的文件将以只读方式载入前 32MB 内容。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showOpenDialog = false
                    open()
                }) { Text("打开") }
            },
            dismissButton = { TextButton(onClick = { showOpenDialog = false }) { Text("取消") } }
        )
    }

    if (showEditDialog) {
        val quickEdit = (buffer?.size ?: Int.MAX_VALUE) <= HEX_QUICK_EDIT_LIMIT
        AlertDialog(
            onDismissRequest = { showEditDialog = false },
            title = { Text(if (quickEdit) "快捷改写 · ${offsetLabel(cursor ?: 0)}" else "改写字节") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!quickEdit) {
                        ToolTextField(editOffset, { editOffset = it }, "偏移（十进制或 0x）")
                    }
                    ToolTextField(
                        value = editValue,
                        onValueChange = {
                            editValue = if (quickEdit) {
                                it.filter { char -> char.isDigit() || char.uppercaseChar() in 'A'..'F' }
                                    .uppercase().take(2)
                            } else it
                        },
                        label = "字节值（00 ~ FF）",
                        placeholder = if (quickEdit) "使用下方 Hex 键盘输入" else null
                    )
                    if (quickEdit) {
                        HexInputKeyboard(
                            onKey = { key -> if (editValue.length < 2) editValue += key },
                            onBackspace = { editValue = editValue.dropLast(1) },
                            onClear = { editValue = "" }
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { applySetByte() },
                    enabled = !quickEdit || editValue.length == 2
                ) { Text("写入") }
            },
            dismissButton = { TextButton(onClick = { showEditDialog = false }) { Text("取消") } }
        )
    }

    if (showInsertDialog) {
        AlertDialog(
            onDismissRequest = { showInsertDialog = false },
            title = { Text("插入字节") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ToolTextField(insertOffset, { insertOffset = it }, "插入位置偏移")
                    ToolTextField(insertValue, { insertValue = it }, "字节内容（如 00 FF 1A）")
                }
            },
            confirmButton = { TextButton(onClick = { applyInsert() }) { Text("插入") } },
            dismissButton = { TextButton(onClick = { showInsertDialog = false }) { Text("取消") } }
        )
    }

    if (showSaveAsDialog) {
        AlertDialog(
            onDismissRequest = { showSaveAsDialog = false },
            title = { Text("另存为") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PathInputRow("目标路径", saveAsPath, { saveAsPath = it }, mode = PickerMode.ANY)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (saveAsPath.isBlank()) {
                        session.toast("请输入目标路径")
                    } else {
                        showSaveAsDialog = false
                        save(saveAsPath)
                    }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showSaveAsDialog = false }) { Text("取消") } }
        )
    }
}

private fun Int.lowerAscii(): Int = if (this in 65..90) this + 32 else this

/** 工具栏下方的查找 / 跳转面板：常用操作集中在一行内，不额外占用内容高度。 */
@Composable
private fun SearchPanel(
    text: String,
    onTextChange: (String) -> Unit,
    hexMode: Boolean,
    onHexModeChange: (Boolean) -> Unit,
    ignoreCase: Boolean,
    onIgnoreCaseChange: (Boolean) -> Unit,
    jumpText: String,
    onJumpTextChange: (String) -> Unit,
    onSearch: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onJump: () -> Unit,
    matchInfo: String
) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.weight(1f)) {
                    ToolTextField(
                        text,
                        onTextChange,
                        if (hexMode) "查找 Hex（50 4B 03）" else "查找文本"
                    )
                }
                Spacer(Modifier.width(6.dp))
                WorkChip("Hex", { onHexModeChange(!hexMode) }, selected = hexMode)
                if (!hexMode) {
                    Spacer(Modifier.width(4.dp))
                    WorkChip("Aa", { onIgnoreCaseChange(!ignoreCase) }, selected = ignoreCase)
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                WorkChip("查找", onSearch)
                WorkChip("上一个", onPrev)
                WorkChip("下一个", onNext)
                if (matchInfo.isNotEmpty()) {
                    Text(
                        matchInfo,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.weight(1f)) {
                    ToolTextField(jumpText, onJumpTextChange, "跳转偏移（如 0x100 或 4096）")
                }
                Spacer(Modifier.width(6.dp))
                WorkChip("跳转", onJump)
            }
        }
    }
}

/** 小文件快捷编辑键盘：只允许两位 Hex，确认前不会改变文件。 */
@Composable
private fun HexInputKeyboard(onKey: (String) -> Unit, onBackspace: () -> Unit, onClear: () -> Unit) {
    val keys = listOf("0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "A", "B", "C", "D", "E", "F")
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        keys.chunked(4).forEach { rowKeys ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                rowKeys.forEach { key ->
                    TextButton(onClick = { onKey(key) }, modifier = Modifier.weight(1f)) {
                        Text(key, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = onClear, modifier = Modifier.weight(1f)) { Text("清空") }
            TextButton(onClick = onBackspace, modifier = Modifier.weight(1f)) { Text("退格") }
        }
    }
}

/** 列标题：偏移 / 00–07 / ASCII。 */
@Composable
private fun HexHeader() {
    Row(
        modifier = Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "OFFSET",
            modifier = Modifier.width(58.dp),
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace, fontSize = 9.sp
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        for (index in 0 until HEX_COLUMNS) {
            Text(
                toHexByte(index),
                modifier = Modifier.width(22.dp),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace, fontSize = 9.sp
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (index == 3) Spacer(Modifier.width(6.dp))
        }
        Spacer(Modifier.width(5.dp))
        Text(
            "ASCII",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace, fontSize = 9.sp
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun HexRow(
    buffer: ByteArray,
    revision: Int,
    rowIndex: Int,
    selection: IntRange?,
    cursor: Int?,
    matchRange: IntRange?,
    onTap: (Int) -> Unit,
    onLongPress: (Int) -> Unit
) {
    val start = rowIndex * HEX_COLUMNS
    val end = (start + HEX_COLUMNS).coerceAtMost(buffer.size)
    if (start >= buffer.size) return

    val selectedColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    val matchColor = Color(0xFFFFB300).copy(alpha = 0.32f)
    val cursorColor = MaterialTheme.colorScheme.primary
    val asciiStyle = MaterialTheme.typography.bodySmall.copy(
        fontFamily = FontFamily.Monospace,
        fontSize = 10.sp,
        color = MaterialTheme.colorScheme.onSurface
    )

    val ascii = remember(revision, rowIndex, start, end, selection, cursor, matchRange, selectedColor, matchColor) {
        buildAnnotatedString {
            for (index in start until end) {
                val inCursor = cursor == index
                val inMatch = matchRange?.contains(index) == true
                val inSelection = selection?.contains(index) == true
                val background = when {
                    inCursor -> selectedColor.copy(alpha = 0.5f)
                    inMatch -> matchColor
                    inSelection -> selectedColor
                    else -> Color.Transparent
                }
                if (background != Color.Transparent) {
                    withStyle(SpanStyle(background = background)) {
                        append(printable(buffer[index].toInt() and 0xFF))
                    }
                } else {
                    append(printable(buffer[index].toInt() and 0xFF))
                }
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth()
            .background(
                if (rowIndex % 2 == 0) Color.Transparent
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.12f)
            )
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            offsetLabel(start),
            modifier = Modifier.width(58.dp),
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace, fontSize = 10.sp
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        for (column in 0 until HEX_COLUMNS) {
            val index = start + column
            if (index < end) {
                val isCursor = cursor == index
                val inMatch = matchRange?.contains(index) == true
                val inSelection = selection?.contains(index) == true
                val background = when {
                    isCursor -> cursorColor
                    inMatch -> matchColor
                    inSelection -> selectedColor
                    else -> Color.Transparent
                }
                val textColor = if (isCursor) Color.White else MaterialTheme.colorScheme.onSurface
                Box(
                    modifier = Modifier
                        .width(22.dp)
                        .height(21.dp)
                        .background(background, RoundedCornerShape(3.dp))
                        .pointerInput(index, revision) {
                            detectTapGestures(
                                onTap = { onTap(index) },
                                onLongPress = { onLongPress(index) }
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        toHexByte(buffer[index].toInt()),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = textColor,
                            fontWeight = if (isCursor) FontWeight.Bold else FontWeight.Normal
                        )
                    )
                }
            } else {
                Spacer(Modifier.width(22.dp).height(21.dp))
            }
            if (column == 3) Spacer(Modifier.width(6.dp))
        }
        Spacer(Modifier.width(5.dp))
        Text(ascii, style = asciiStyle)
    }
}

/** 顶部即时状态提示条（成功/失败）。 */
@Composable
private fun StatusLine(text: String, success: Boolean) {
    val color = if (success) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error
    Surface(color = color.copy(alpha = 0.10f)) {
        Text(
            text,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp),
            style = MaterialTheme.typography.labelSmall,
            color = color
        )
    }
}
