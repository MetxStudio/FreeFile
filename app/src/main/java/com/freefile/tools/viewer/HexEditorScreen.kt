package com.freefile.tools.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freefile.operations.FileChangeBus
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.BusyRow
import com.freefile.tools.kit.EmptyHint
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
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

// =====================================================================================
// F61 Hex 编辑器：分块读取 / 虚拟列表 / 查找 / 跳转 / 字节编辑
// =====================================================================================

private const val HEX_BYTES_PER_ROW = 16
private const val HEX_MAX_BYTES = 16 * 1024 * 1024

private fun byteToHex(value: Int): String {
    val text = (value and 0xFF).toString(16).uppercase()
    return if (text.length < 2) "0$text" else text
}

private fun parseOffset(text: String): Int? {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return null
    return when {
        trimmed.startsWith("0x", ignoreCase = true) -> trimmed.substring(2).toIntOrNull(16)
        else -> trimmed.toIntOrNull()
    }
}

private fun hexRowText(data: ByteArray, rowIndex: Int): String {
    val start = rowIndex * HEX_BYTES_PER_ROW
    if (start >= data.size) return ""
    val end = (start + HEX_BYTES_PER_ROW).coerceAtMost(data.size)
    val builder = StringBuilder()
    val offset = start.toString(16).uppercase().padStart(8, '0')
    builder.append(offset).append("  ")
    for (index in start until start + HEX_BYTES_PER_ROW) {
        if (index < end) {
            builder.append(byteToHex(data[index].toInt()))
        } else {
            builder.append("  ")
        }
        builder.append(' ')
        if ((index - start) % 8 == 7) builder.append(' ')
    }
    builder.append(' ')
    for (index in start until end) {
        val value = data[index].toInt() and 0xFF
        builder.append(if (value in 32..126) value.toChar() else '.')
    }
    return builder.toString()
}

@Composable
fun HexEditorScreen(session: ToolSession) {
    var path by remember { mutableStateOf(session.files.firstOrNull() ?: "") }
    var data by remember { mutableStateOf<ByteArray?>(null) }
    var dirty by remember { mutableStateOf(false) }
    var editable by remember { mutableStateOf(true) }
    var searchText by remember { mutableStateOf("") }
    var offsetText by remember { mutableStateOf("") }
    var valueText by remember { mutableStateOf("") }
    var jumpText by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var statusOk by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var highlightRow by remember { mutableStateOf(-1) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    fun open() {
        if (path.isBlank()) {
            session.toast("请先选择文件")
            return
        }
        scope.launch {
            busy = true
            val result = runCatching {
                val entry = ToolIo.stat(path)
                val size = entry?.size ?: 0L
                if (size > HEX_MAX_BYTES) {
                    ToolIo.readPrefix(path, HEX_MAX_BYTES) to false
                } else {
                    ToolIo.readBytes(path) to true
                }
            }
            busy = false
            if (result.isSuccess) {
                val (bytes, full) = result.getOrThrow()
                data = bytes
                editable = full
                dirty = false
                highlightRow = -1
                statusOk = true
                status = if (full) {
                    "已加载 ${ToolIo.humanSize(bytes.size.toLong())}"
                } else {
                    "文件过大，仅显示前 ${ToolIo.humanSize(HEX_MAX_BYTES.toLong())}（只读）"
                }
            } else {
                statusOk = false
                status = "读取失败：${result.exceptionOrNull()?.message}"
            }
        }
    }

    fun find() {
        val bytes = data ?: return
        val query = searchText.trim()
        if (query.isEmpty()) {
            session.toast("请输入查找内容")
            return
        }
        val pattern = query.split(' ', ',').filter { it.isNotBlank() }.mapNotNull {
            it.removePrefix("0x").removePrefix("0X").toIntOrNull(16)
        }
        val target: IntArray = if (pattern.size >= 2) {
            pattern.map { it and 0xFF }.toIntArray()
        } else {
            query.toByteArray(Charsets.UTF_8).map { it.toInt() and 0xFF }.toIntArray()
        }
        if (target.isEmpty()) return
        var found = -1
        for (index in 0..(bytes.size - target.size)) {
            var matched = true
            for (offset in target.indices) {
                if ((bytes[index + offset].toInt() and 0xFF) != target[offset]) {
                    matched = false
                    break
                }
            }
            if (matched) {
                found = index
                break
            }
        }
        if (found < 0) {
            statusOk = false
            status = "未找到匹配内容"
            return
        }
        highlightRow = found / HEX_BYTES_PER_ROW
        statusOk = true
        status = "找到匹配，偏移 0x${found.toString(16).uppercase()}"
        scope.launch { listState.scrollToItem(highlightRow) }
    }

    fun jump() {
        val bytes = data ?: return
        val offset = parseOffset(jumpText) ?: parseOffset(offsetText) ?: run {
            session.toast("请输入偏移量（支持 0x 前缀）")
            return
        }
        if (offset < 0 || offset >= bytes.size) {
            session.toast("偏移超出范围")
            return
        }
        highlightRow = offset / HEX_BYTES_PER_ROW
        scope.launch { listState.scrollToItem(highlightRow) }
    }

    fun writeByte() {
        val bytes = data ?: return
        if (!editable) {
            session.toast("当前为只读预览")
            return
        }
        val offset = parseOffset(offsetText) ?: run {
            session.toast("请输入有效偏移")
            return
        }
        if (offset < 0 || offset >= bytes.size) {
            session.toast("偏移超出范围")
            return
        }
        val raw = valueText.trim().removePrefix("0x").removePrefix("0X")
        val value = raw.toIntOrNull(16) ?: run {
            session.toast("请输入十六进制字节值（00-FF）")
            return
        }
        if (value !in 0..255) {
            session.toast("字节值需在 00-FF 之间")
            return
        }
        val copy = bytes.copyOf()
        copy[offset] = value.toByte()
        data = copy
        dirty = true
        statusOk = true
        status = "已修改偏移 0x${offset.toString(16).uppercase()} → ${byteToHex(value)}"
        highlightRow = offset / HEX_BYTES_PER_ROW
        scope.launch { listState.scrollToItem(highlightRow) }
    }

    fun save() {
        val bytes = data ?: return
        if (!editable) {
            session.toast("只读模式下无法保存")
            return
        }
        scope.launch {
            busy = true
            val ok = runCatching {
                withContext(Dispatchers.IO) { ToolIo.writeAtomic(path, bytes) }
                FileChangeBus.notify(path.substringBeforeLast('/', "/"))
            }.isSuccess
            busy = false
            dirty = !ok
            statusOk = ok
            status = if (ok) "已保存到 $path" else "保存失败"
        }
    }

    val bytes = data
    ToolPage(title = "Hex 编辑器", onBack = { session.back() }) {
        ToolHint("十六进制查看与编辑：支持偏移跳转、字节改写与 ASCII/Hex 混合查找；超过 16MB 仅只读预览。")
        SectionCard(title = "文件") {
            PathInputRow("文件", path, { path = it }, mode = PickerMode.FILE)
            ToolSmallButton("打开", onClick = { open() })
            if (busy) BusyRow("读取中…")
            if (bytes != null) {
                Text(
                    "${ToolIo.fileName(path)} · ${ToolIo.humanSize(bytes.size.toLong())}" +
                        if (dirty) " · 已修改" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (status.isNotEmpty()) StatusBanner(status, statusOk)
        if (bytes != null) {
            SectionCard(title = "查找 / 跳转") {
                ToolTextField(searchText, { searchText = it }, "查找（ASCII 或 50 4B 03）")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ToolSmallButton("查找", onClick = { find() })
                    ToolSmallButton("复制内容", onClick = {
                        clipboard.setText(AnnotatedString(hexRowText(bytes, highlightRow.coerceAtLeast(0))))
                        session.toast("已复制当前行")
                    })
                }
                ToolTextField(jumpText, { jumpText = it }, "跳转到偏移（如 0x100）")
                ToolSmallButton("跳转", onClick = { jump() })
            }
            SectionCard(title = "编辑字节") {
                ToolTextField(offsetText, { offsetText = it }, "偏移（十进制或 0x）")
                ToolTextField(valueText, { valueText = it }, "字节值（十六进制，如 FF）")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ToolSmallButton("写入", onClick = { writeByte() }, enabled = editable)
                    ToolSmallButton("保存", onClick = { save() }, enabled = editable && dirty)
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().height(360.dp)
            ) {
                val rowCount = (bytes.size + HEX_BYTES_PER_ROW - 1) / HEX_BYTES_PER_ROW
                items(rowCount) { row ->
                    Text(
                        text = hexRowText(bytes, row),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        ),
                        modifier = Modifier.fillMaxWidth()
                            .background(
                                if (row == highlightRow) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                } else {
                                    androidx.compose.ui.graphics.Color.Transparent
                                }
                            )
                    )
                }
            }
        } else if (!busy) {
            EmptyHint("选择文件后点击打开")
        }
        ToolButton("重新读取", onClick = { open() }, enabled = !busy, primary = false)
    }
}
