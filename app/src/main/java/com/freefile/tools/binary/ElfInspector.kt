package com.freefile.tools.binary

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.freefile.tools.ToolGroup
import com.freefile.tools.host.ToolDef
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
import com.freefile.tools.kit.WorkVerticalScrollbar
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// =====================================================================================
// I 组：SO / ELF 结构解析（纯 Kotlin，无外部依赖）
// 覆盖 ELF 头、程序头、节表、符号表（截断）与动态依赖库。
// =====================================================================================

private const val MAX_SYMBOL_ROWS = 800

private data class ElfHeaderField(val label: String, val value: String)

private data class ElfSegmentRow(
    val type: String,
    val offset: Long,
    val virtualAddress: Long,
    val fileSize: Long,
    val memorySize: Long,
    val flags: String
)

private data class ElfSectionRow(
    val index: Int,
    val name: String,
    val type: String,
    val address: Long,
    val offset: Long,
    val size: Long
)

private data class ElfSymbolRow(
    val name: String,
    val value: Long,
    val size: Long,
    val bind: String,
    val type: String,
    val section: String
)

private data class ElfReport(
    val header: List<ElfHeaderField>,
    val segments: List<ElfSegmentRow>,
    val sections: List<ElfSectionRow>,
    val symbols: List<ElfSymbolRow>,
    val needed: List<String>,
    val soname: String?,
    val truncatedSymbols: Boolean,
    val notes: List<String>
) {
    fun summary(): String = buildString {
        header.forEach { appendLine("${it.label}: ${it.value}") }
        if (soname != null) appendLine("SONAME: $soname")
        if (needed.isNotEmpty()) {
            appendLine("依赖库(${needed.size}):")
            needed.forEach { appendLine("  $it") }
        }
        appendLine("节数: ${sections.size}  程序头: ${segments.size}  符号: ${symbols.size}")
        notes.forEach { appendLine(it) }
    }
}

/** ELF 大端/小端读取器；所有读取都做越界检查，避免损坏文件导致崩溃。 */
private class ElfReader(private val data: ByteArray, private val littleEndian: Boolean) {

    fun u8(offset: Int): Int {
        require(offset in data.indices) { "偏移越界：0x${offset.toString(16)}" }
        return data[offset].toInt() and 0xFF
    }

    fun u16(offset: Int): Int = if (littleEndian) {
        u8(offset) or (u8(offset + 1) shl 8)
    } else {
        (u8(offset) shl 8) or u8(offset + 1)
    }

    fun u32(offset: Int): Long {
        var value = 0L
        for (i in 0 until 4) {
            val byte = u8(offset + i).toLong()
            value = if (littleEndian) value or (byte shl (8 * i)) else (value shl 8) or byte
        }
        return value
    }

    fun u64(offset: Int): Long {
        var value = 0L
        for (i in 0 until 8) {
            val byte = u8(offset + i).toLong()
            value = if (littleEndian) value or (byte shl (8 * i)) else (value shl 8) or byte
        }
        return value
    }
}

private fun hex(value: Long): String = "0x" + java.lang.Long.toHexString(value)

private fun ByteArray.cString(start: Int, limit: Int): String {
    if (start < 0 || start >= size || start >= limit) return ""
    var end = start
    val max = minOf(limit, size)
    while (end < max && this[end] != 0.toByte()) end++
    return String(this, start, end - start, Charsets.UTF_8)
}

private fun machineName(machine: Int): String = when (machine) {
    3 -> "x86"
    8 -> "MIPS"
    20 -> "PowerPC"
    40 -> "ARM"
    50 -> "IA-64"
    62 -> "x86_64"
    183 -> "AArch64"
    243 -> "RISC-V"
    else -> "未知($machine)"
}

private fun elfTypeName(type: Int): String = when (type) {
    1 -> "REL（可重定位）"
    2 -> "EXEC（可执行）"
    3 -> "DYN（共享库/PIE）"
    4 -> "CORE（核心转储）"
    else -> "未知($type)"
}

private fun segmentTypeName(type: Long): String = when (type) {
    0L -> "NULL"
    1L -> "LOAD"
    2L -> "DYNAMIC"
    3L -> "INTERP"
    4L -> "NOTE"
    6L -> "PHDR"
    7L -> "TLS"
    0x6474e550L -> "GNU_EH_FRAME"
    0x6474e551L -> "GNU_STACK"
    0x6474e552L -> "GNU_RELRO"
    else -> hex(type)
}

private fun sectionTypeName(type: Long): String = when (type) {
    0L -> "NULL"
    1L -> "PROGBITS"
    2L -> "SYMTAB"
    3L -> "STRTAB"
    4L -> "RELA"
    5L -> "HASH"
    6L -> "DYNAMIC"
    7L -> "NOTE"
    8L -> "NOBITS"
    9L -> "REL"
    10L -> "SHLIB"
    11L -> "DYNSYM"
    14L -> "INIT_ARRAY"
    15L -> "FINI_ARRAY"
    16L -> "PREINIT_ARRAY"
    17L -> "GROUP"
    18L -> "SYMTAB_SHNDX"
    else -> hex(type)
}

private fun segmentFlags(flags: Long): String = buildString {
    append(if (flags and 4L != 0L) "R" else "-")
    append(if (flags and 2L != 0L) "W" else "-")
    append(if (flags and 1L != 0L) "X" else "-")
}

private fun symbolBindName(info: Int): String = when (info ushr 4) {
    0 -> "LOCAL"
    1 -> "GLOBAL"
    2 -> "WEAK"
    10 -> "GNU_UNIQUE"
    else -> "BIND(${info ushr 4})"
}

private fun symbolTypeName(info: Int): String = when (info and 0xF) {
    0 -> "NOTYPE"
    1 -> "OBJECT"
    2 -> "FUNC"
    3 -> "SECTION"
    4 -> "FILE"
    5 -> "COMMON"
    6 -> "TLS"
    10 -> "IFUNC"
    else -> "TYPE(${info and 0xF})"
}

private fun parseElf(bytes: ByteArray): ElfReport {
    if (bytes.size < 52) error("文件过小，不是有效的 ELF")
    if (bytes[0] != 0x7F.toByte() || bytes[1] != 'E'.code.toByte() ||
        bytes[2] != 'L'.code.toByte() || bytes[3] != 'F'.code.toByte()
    ) {
        error("不是 ELF 文件（缺少 \u007fELF 标识）")
    }
    val elfClass = bytes[4].toInt() and 0xFF
    val encoding = bytes[5].toInt() and 0xFF
    if (elfClass != 1 && elfClass != 2) error("未知 ELF 类别：$elfClass")
    if (encoding != 1 && encoding != 2) error("未知字节序：$encoding")
    val is64 = elfClass == 2
    val reader = ElfReader(bytes, encoding == 1)
    val notes = ArrayList<String>()

    val type = reader.u16(16)
    val machine = reader.u16(18)
    val version = reader.u32(20)
    val entry = if (is64) reader.u64(24) else reader.u32(24)
    val programOffset = if (is64) reader.u64(32) else reader.u32(28)
    val sectionOffset = if (is64) reader.u64(40) else reader.u32(32)
    val headerSize = reader.u16(if (is64) 52 else 40)
    val programEntrySize = reader.u16(if (is64) 54 else 42)
    val programCount = reader.u16(if (is64) 56 else 44)
    val sectionEntrySize = reader.u16(if (is64) 58 else 46)
    val sectionCount = reader.u16(if (is64) 60 else 48)
    val sectionNameIndex = reader.u16(if (is64) 62 else 50)

    if (programCount == 0xFFFF || sectionCount == 0 || sectionNameIndex == 0xFFFF) {
        notes.add("扩展节数量字段未展开（超出 65535），部分列表可能不完整")
    }

    val header = listOf(
        ElfHeaderField("文件类别", if (is64) "ELF64" else "ELF32"),
        ElfHeaderField("字节序", if (encoding == 1) "小端" else "大端"),
        ElfHeaderField("类型", elfTypeName(type)),
        ElfHeaderField("架构", machineName(machine)),
        ElfHeaderField("版本", version.toString()),
        ElfHeaderField("入口地址", hex(entry)),
        ElfHeaderField("程序头偏移", hex(programOffset)),
        ElfHeaderField("节表偏移", hex(sectionOffset)),
        ElfHeaderField("头大小", "$headerSize B")
    )

    // ---------- 程序头 ----------
    val segments = ArrayList<ElfSegmentRow>()
    if (programOffset > 0 && programEntrySize > 0) {
        for (i in 0 until programCount) {
            val base = (programOffset + i.toLong() * programEntrySize).toInt()
            if (base < 0 || base + programEntrySize > bytes.size) {
                notes.add("程序头 #$i 超出文件范围，已停止")
                break
            }
            runCatching {
                if (is64) {
                    ElfSegmentRow(
                        type = segmentTypeName(reader.u32(base)),
                        flags = segmentFlags(reader.u32(base + 4)),
                        offset = reader.u64(base + 8),
                        virtualAddress = reader.u64(base + 16),
                        fileSize = reader.u64(base + 32),
                        memorySize = reader.u64(base + 40)
                    )
                } else {
                    ElfSegmentRow(
                        type = segmentTypeName(reader.u32(base)),
                        offset = reader.u32(base + 4),
                        virtualAddress = reader.u32(base + 8),
                        fileSize = reader.u32(base + 16),
                        memorySize = reader.u32(base + 20),
                        flags = segmentFlags(reader.u32(base + 24))
                    )
                }
            }.onSuccess { segments.add(it) }
                .onFailure { notes.add("程序头 #$i 解析失败：${it.message}") }
        }
    }

    // ---------- 节表 ----------
    data class RawSection(
        val index: Int,
        val nameOffset: Long,
        val type: Long,
        val address: Long,
        val offset: Long,
        val size: Long,
        val link: Long,
        val entrySize: Long
    )

    val rawSections = ArrayList<RawSection>()
    if (sectionOffset > 0 && sectionEntrySize > 0 && sectionCount > 0) {
        for (i in 0 until sectionCount) {
            val base = (sectionOffset + i.toLong() * sectionEntrySize).toInt()
            if (base < 0 || base + sectionEntrySize > bytes.size) {
                notes.add("节表 #$i 超出文件范围，已停止")
                break
            }
            runCatching {
                if (is64) {
                    RawSection(
                        index = i,
                        nameOffset = reader.u32(base),
                        type = reader.u32(base + 4),
                        address = reader.u64(base + 16),
                        offset = reader.u64(base + 24),
                        size = reader.u64(base + 32),
                        link = reader.u32(base + 40),
                        entrySize = reader.u64(base + 56)
                    )
                } else {
                    RawSection(
                        index = i,
                        nameOffset = reader.u32(base),
                        type = reader.u32(base + 4),
                        address = reader.u32(base + 12),
                        offset = reader.u32(base + 16),
                        size = reader.u32(base + 20),
                        link = reader.u32(base + 24),
                        entrySize = reader.u32(base + 36)
                    )
                }
            }.onSuccess { rawSections.add(it) }
                .onFailure { notes.add("节表 #$i 解析失败：${it.message}") }
        }
    }

    val nameTable = rawSections.getOrNull(sectionNameIndex)
    val nameStart = nameTable?.offset?.toInt() ?: 0
    val nameLimit = nameTable?.let { (it.offset + it.size).coerceAtMost(bytes.size.toLong()).toInt() } ?: 0

    val sections = rawSections.map { raw ->
        ElfSectionRow(
            index = raw.index,
            name = if (nameLimit > nameStart) {
                bytes.cString(nameStart + raw.nameOffset.toInt(), nameLimit)
            } else {
                ""
            },
            type = sectionTypeName(raw.type),
            address = raw.address,
            offset = raw.offset,
            size = raw.size
        )
    }

    // ---------- 符号表（SYMTAB / DYNSYM） ----------
    val symbols = ArrayList<ElfSymbolRow>()
    var truncated = false
    rawSections.filter { it.type == 2L || it.type == 11L }.forEach { table ->
        val stringTable = rawSections.getOrNull(table.link.toInt())
        val stringStart = stringTable?.offset?.toInt() ?: 0
        val stringLimit = stringTable
            ?.let { (it.offset + it.size).coerceAtMost(bytes.size.toLong()).toInt() }
            ?: 0
        val entrySize = table.entrySize.toInt().let { if (it > 0) it else if (is64) 24 else 16 }
        val count = (table.size / entrySize).toInt()
        for (i in 0 until count) {
            if (symbols.size >= MAX_SYMBOL_ROWS) {
                truncated = true
                return@forEach
            }
            val base = (table.offset + i.toLong() * entrySize).toInt()
            if (base < 0 || base + entrySize > bytes.size) break
            runCatching {
                val nameOffset = reader.u32(base).toInt()
                val info: Int
                val value: Long
                val size: Long
                val sectionIndex: Int
                if (is64) {
                    info = reader.u8(base + 4)
                    sectionIndex = reader.u16(base + 6)
                    value = reader.u64(base + 8)
                    size = reader.u64(base + 16)
                } else {
                    value = reader.u32(base + 4)
                    size = reader.u32(base + 8)
                    info = reader.u8(base + 12)
                    sectionIndex = reader.u16(base + 14)
                }
                val name = if (stringLimit > stringStart) {
                    bytes.cString(stringStart + nameOffset, stringLimit)
                } else {
                    ""
                }
                symbols.add(
                    ElfSymbolRow(
                        name = name,
                        value = value,
                        size = size,
                        bind = symbolBindName(info),
                        type = symbolTypeName(info),
                        section = when (sectionIndex) {
                            0 -> "UND"
                            0xFFF1 -> "ABS"
                            0xFFF2 -> "COMMON"
                            else -> sectionIndex.toString()
                        }
                    )
                )
            }
        }
    }

    // ---------- 动态段：DT_NEEDED / DT_SONAME ----------
    val needed = ArrayList<String>()
    var soname: String? = null
    rawSections.filter { it.type == 6L }.forEach { dynamic ->
        val stringTable = rawSections.getOrNull(dynamic.link.toInt())
        val stringStart = stringTable?.offset?.toInt() ?: 0
        val stringLimit = stringTable
            ?.let { (it.offset + it.size).coerceAtMost(bytes.size.toLong()).toInt() }
            ?: 0
        val entrySize = if (is64) 16 else 8
        val count = (dynamic.size / entrySize).toInt()
        for (i in 0 until count) {
            val base = (dynamic.offset + i.toLong() * entrySize).toInt()
            if (base < 0 || base + entrySize > bytes.size) break
            runCatching {
                val tag = if (is64) reader.u64(base) else reader.u32(base)
                val value = if (is64) reader.u64(base + 8) else reader.u32(base + 4)
                when (tag) {
                    0L -> Unit
                    1L -> if (stringLimit > stringStart) {
                        needed.add(bytes.cString(stringStart + value.toInt(), stringLimit))
                    }
                    14L -> if (stringLimit > stringStart) {
                        soname = bytes.cString(stringStart + value.toInt(), stringLimit)
                    }
                }
            }
        }
    }

    if (needed.isEmpty() && symbols.isEmpty()) {
        notes.add("未发现动态依赖或符号表，可能是裁剪过的库文件")
    }

    return ElfReport(
        header = header,
        segments = segments,
        sections = sections,
        symbols = symbols,
        needed = needed.filter { it.isNotBlank() }.distinct(),
        soname = soname,
        truncatedSymbols = truncated,
        notes = notes
    )
}

@Composable
private fun FieldRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            value,
            modifier = Modifier.weight(1.4f),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun GroupTitle(text: String) {
    Text(
        text,
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary
    )
}

@Composable
fun ElfInspectorScreen(session: ToolSession) {
    var path by remember { mutableStateOf(session.files.firstOrNull() ?: "") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var report by remember { mutableStateOf<ElfReport?>(null) }
    var symbolQuery by remember { mutableStateOf("") }
    var showOpenDialog by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    fun open() {
        if (busy) return
        if (path.isBlank()) {
            session.toast("请先选择 .so 或 ELF 文件")
            return
        }
        scope.launch {
            busy = true
            error = ""
            report = null
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    parseElf(ToolIo.readBytes(path, ToolIo.MAX_FULL_READ.toInt()))
                }
            }
            result.onSuccess { report = it }
                .onFailure { error = it.message ?: "解析失败" }
            busy = false
        }
    }

    LaunchedEffect(Unit) {
        if (path.isNotBlank()) open()
    }

    val filteredSymbols = remember(report, symbolQuery) {
        val all = report?.symbols.orEmpty()
        if (symbolQuery.isBlank()) all
        else all.filter { it.name.contains(symbolQuery, ignoreCase = true) }
    }

    ToolWorkspace(
        title = "SO / ELF 结构查看",
        onBack = { session.back() },
        actions = {
            WorkIconButton(Icons.Rounded.FolderOpen, "打开 ELF 文件", { showOpenDialog = true }, enabled = !busy)
            WorkIconButton(Icons.Rounded.Refresh, "重新解析", { open() }, enabled = !busy && path.isNotBlank())
        },
        toolbar = {
            WorkChip(
                "复制摘要",
                {
                    report?.let {
                        clipboard.setText(AnnotatedString(it.summary()))
                        session.toast("已复制 ELF 摘要")
                    }
                },
                icon = Icons.Rounded.ContentCopy,
                enabled = report != null && !busy
            )
            WorkChip(
                "依赖库 ${report?.needed?.size ?: 0}",
                {
                    report?.let {
                        clipboard.setText(AnnotatedString(it.needed.joinToString("\n")))
                        session.toast("已复制依赖库列表")
                    }
                },
                enabled = report != null && report!!.needed.isNotEmpty() && !busy
            )
            if (busy) WorkStatus("解析中…", emphasis = true)
        },
        status = {
            WorkStatus(ToolIo.fileName(path).ifEmpty { "未选择文件" }, emphasis = true)
            report?.let {
                WorkStatus("节 ${it.sections.size}  程序头 ${it.segments.size}  符号 ${it.symbols.size}")
                if (it.truncatedSymbols) WorkStatus("符号已截断为前 $MAX_SYMBOL_ROWS 条")
                it.soname?.let { name -> WorkStatus("SONAME $name") }
            }
            if (error.isNotEmpty()) WorkStatus(error, emphasis = true)
        }
    ) {
        when {
            busy -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                BusyRow("正在解析 ELF 结构…")
            }
            error.isNotEmpty() -> Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text("无法解析此文件", style = MaterialTheme.typography.titleMedium)
                Text(
                    error,
                    modifier = Modifier.padding(vertical = 12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                WorkChip("重新选择", { showOpenDialog = true }, icon = Icons.Rounded.FolderOpen)
            }
            report != null -> Box(Modifier.fillMaxSize()) {
                val current = report!!
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(end = 14.dp, start = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    item { GroupTitle("ELF 头") }
                    items(current.header) { field -> FieldRow(field.label, field.value) }

                    if (current.needed.isNotEmpty()) {
                        item { GroupTitle("动态依赖库（${current.needed.size}）") }
                        items(current.needed) { lib -> FieldRow("", lib) }
                    }

                    if (current.notes.isNotEmpty()) {
                        item { GroupTitle("解析提示") }
                        items(current.notes) { note ->
                            Text(
                                note,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }

                    if (current.segments.isNotEmpty()) {
                        item { GroupTitle("程序头（${current.segments.size}）") }
                        items(current.segments) { segment ->
                            FieldRow(
                                "${segment.type} ${segment.flags}",
                                "off ${hex(segment.offset)}  vaddr ${hex(segment.virtualAddress)}  " +
                                    "filesz ${segment.fileSize}  memsz ${segment.memorySize}"
                            )
                        }
                    }

                    if (current.sections.isNotEmpty()) {
                        item { GroupTitle("节表（${current.sections.size}）") }
                        items(current.sections) { section ->
                            FieldRow(
                                "[${section.index}] ${section.name.ifEmpty { "<未命名>" }}",
                                "${section.type}  addr ${hex(section.address)}  " +
                                    "off ${hex(section.offset)}  size ${section.size}"
                            )
                        }
                    }

                    item {
                        Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                            GroupTitle("符号表（${filteredSymbols.size}/${current.symbols.size}）")
                            OutlinedTextField(
                                value = symbolQuery,
                                onValueChange = { symbolQuery = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("过滤符号") },
                                placeholder = { Text("输入名称片段，例如 JNI_OnLoad") },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    items(filteredSymbols) { symbol ->
                        FieldRow(
                            symbol.name.ifEmpty { "<无名称>" },
                            "${symbol.bind} ${symbol.type}  ${hex(symbol.value)}  " +
                                "size ${symbol.size}  shndx ${symbol.section}"
                        )
                    }
                }
                WorkVerticalScrollbar(listState, Modifier.align(Alignment.CenterEnd))
            }
            else -> WorkEmpty(
                icon = Icons.Rounded.BugReport,
                title = "打开 SO 或 ELF 文件",
                hint = "解析 ELF 头、程序头、节表、符号表与动态依赖库\n全部在本地完成，不加载也不执行该库",
                actionText = "选择文件",
                onAction = { showOpenDialog = true }
            )
        }
    }

    if (showOpenDialog) {
        AlertDialog(
            onDismissRequest = { showOpenDialog = false },
            title = { Text("打开 SO / ELF 文件") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PathInputRow("文件", path, { path = it }, mode = PickerMode.FILE)
                    Text(
                        "仅做静态结构解析；不会加载、反编译或执行选中的库文件。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showOpenDialog = false
                    open()
                }) { Text("解析") }
            },
            dismissButton = { TextButton(onClick = { showOpenDialog = false }) { Text("取消") } }
        )
    }
}

val elfTools: List<ToolDef> = listOf(
    ToolDef(
        id = "elf_inspector",
        name = "SO / ELF 结构查看",
        description = "解析 ELF 头、节表、符号表与依赖库",
        group = ToolGroup.DEVICE,
        icon = Icons.Rounded.BugReport,
        acceptsFiles = { files -> files.size == 1 }
    ) { session -> ElfInspectorScreen(session) }
)
