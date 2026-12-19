package com.freefile.tools.compare

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.DataArray
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.freefile.operations.FileChangeBus
import com.freefile.tools.ToolGroup
import com.freefile.tools.host.ToolDef
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.BusyRow
import com.freefile.tools.kit.EmptyHint
import com.freefile.tools.kit.OptionRow
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.ResultPanel
import com.freefile.tools.kit.SectionCard
import com.freefile.tools.kit.StatusBanner
import com.freefile.tools.kit.SwitchRow
import com.freefile.tools.kit.ToolButton
import com.freefile.tools.kit.ToolHint
import com.freefile.tools.kit.ToolIo
import com.freefile.tools.kit.ToolPage
import com.freefile.tools.kit.ToolSmallButton
import com.freefile.tools.unzip.CompressionEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// =====================================================================================
// F31 文本文件对比（行级 LCS diff）
// =====================================================================================

private enum class LineKind { SAME, ADD, REMOVE }

private data class DiffLine(val kind: LineKind, val text: String, val lineNo: Int)

private fun lineDiff(
    left: List<String>,
    right: List<String>,
    ignoreWhitespace: Boolean
): List<DiffLine> {
    fun key(s: String) = if (ignoreWhitespace) s.trim().replace(Regex("\\s+"), " ") else s
    val n = left.size
    val m = right.size
    // 超大文件退化为顺序逐行对比，避免 O(n*m) 内存爆炸
    if (n.toLong() * m > 4_000_000L) {
        val result = ArrayList<DiffLine>()
        val max = maxOf(n, m)
        for (i in 0 until max) {
            when {
                i >= n -> result.add(DiffLine(LineKind.ADD, right[i], i + 1))
                i >= m -> result.add(DiffLine(LineKind.REMOVE, left[i], i + 1))
                key(left[i]) == key(right[i]) -> result.add(DiffLine(LineKind.SAME, left[i], i + 1))
                else -> {
                    result.add(DiffLine(LineKind.REMOVE, left[i], i + 1))
                    result.add(DiffLine(LineKind.ADD, right[i], i + 1))
                }
            }
        }
        return result
    }
    val lcs = Array(n + 1) { IntArray(m + 1) }
    for (i in n - 1 downTo 0) {
        for (j in m - 1 downTo 0) {
            lcs[i][j] = if (key(left[i]) == key(right[j])) lcs[i + 1][j + 1] + 1
            else maxOf(lcs[i + 1][j], lcs[i][j + 1])
        }
    }
    val result = ArrayList<DiffLine>(n + m)
    var i = 0
    var j = 0
    while (i < n && j < m) {
        when {
            key(left[i]) == key(right[j]) -> {
                result.add(DiffLine(LineKind.SAME, left[i], i + 1)); i++; j++
            }
            lcs[i + 1][j] >= lcs[i][j + 1] -> {
                result.add(DiffLine(LineKind.REMOVE, left[i], i + 1)); i++
            }
            else -> {
                result.add(DiffLine(LineKind.ADD, right[j], j + 1)); j++
            }
        }
    }
    while (i < n) { result.add(DiffLine(LineKind.REMOVE, left[i], i + 1)); i++ }
    while (j < m) { result.add(DiffLine(LineKind.ADD, right[j], j + 1)); j++ }
    return result
}

@Composable
fun TextCompareScreen(session: ToolSession) {
    val scope = rememberCoroutineScope()
    var leftPath by remember { mutableStateOf(session.files.getOrNull(0) ?: "") }
    var rightPath by remember { mutableStateOf(session.files.getOrNull(1) ?: "") }
    var ignoreWhitespace by remember { mutableStateOf(false) }
    var ignoreSame by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var lines by remember { mutableStateOf<List<DiffLine>>(emptyList()) }
    var summary by remember { mutableStateOf("") }

    fun compare() {
        scope.launch {
            busy = true
            lines = emptyList()
            try {
                val left = ToolIo.readText(leftPath).first.split('\n')
                val right = ToolIo.readText(rightPath).first.split('\n')
                val diff = lineDiff(left, right, ignoreWhitespace)
                lines = diff
                summary = "左侧 ${left.size} 行 / 右侧 ${right.size} 行 · 新增 ${diff.count { it.kind == LineKind.ADD }} 行 · 删除 ${diff.count { it.kind == LineKind.REMOVE }} 行"
            } catch (e: Exception) {
                summary = "对比失败：${e.message}"
            }
            busy = false
        }
    }

    ToolPage(title = "文本文件对比", onBack = { session.back() }) {
        ToolHint("行级 LCS 差异对比；新增行标记 +，删除行标记 −。超大文件自动降级为逐行对比。")
        SectionCard(title = "文件") {
            PathInputRow("左侧文件", leftPath, { leftPath = it }, mode = PickerMode.FILE)
            PathInputRow("右侧文件", rightPath, { rightPath = it }, mode = PickerMode.FILE)
            SwitchRow("忽略空白差异", ignoreWhitespace, { ignoreWhitespace = it })
            SwitchRow("隐藏相同行", ignoreSame, { ignoreSame = it })
            ToolButton("开始对比", onClick = { compare() },
                enabled = !busy && leftPath.isNotBlank() && rightPath.isNotBlank())
            if (busy) BusyRow("对比中…")
            if (summary.isNotEmpty()) Text(summary, style = MaterialTheme.typography.bodySmall)
        }
        val visible = lines.filter { !ignoreSame || it.kind != LineKind.SAME }
        if (visible.isNotEmpty()) {
            SectionCard(title = "差异（${visible.size} 行）") {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                    items(visible.take(5000)) { line ->
                        val color = when (line.kind) {
                            LineKind.ADD -> Color(0xFF2E7D32)
                            LineKind.REMOVE -> Color(0xFFC62828)
                            LineKind.SAME -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        val prefix = when (line.kind) {
                            LineKind.ADD -> "+"
                            LineKind.REMOVE -> "−"
                            LineKind.SAME -> " "
                        }
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "$prefix${line.lineNo}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = color,
                                modifier = Modifier.padding(end = 6.dp)
                            )
                            Text(
                                line.text,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = color,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

// =====================================================================================
// F82 十六进制对比
// =====================================================================================

private data class HexDiff(val offset: Long, val left: String, val right: String)

@Composable
fun HexCompareScreen(session: ToolSession) {
    val scope = rememberCoroutineScope()
    var leftPath by remember { mutableStateOf(session.files.getOrNull(0) ?: "") }
    var rightPath by remember { mutableStateOf(session.files.getOrNull(1) ?: "") }
    var busy by remember { mutableStateOf(false) }
    var diffs by remember { mutableStateOf<List<HexDiff>>(emptyList()) }
    var summary by remember { mutableStateOf("") }

    fun compare() {
        scope.launch {
            busy = true
            diffs = emptyList()
            var collected: List<HexDiff> = emptyList()
            summary = withContext(Dispatchers.IO) {
                runCatching {
                    val blockSize = 64 * 1024
                    val out = ArrayList<HexDiff>()
                    ToolIo.openInput(leftPath).use { left ->
                        ToolIo.openInput(rightPath).use { right ->
                            val leftBuf = ByteArray(blockSize)
                            val rightBuf = ByteArray(blockSize)
                            var offset = 0L
                            while (out.size < 2000) {
                                val leftRead = readFully(left, leftBuf)
                                val rightRead = readFully(right, rightBuf)
                                if (leftRead <= 0 && rightRead <= 0) break
                                val size = maxOf(leftRead, rightRead)
                                var diffStart = -1
                                var diffEnd = -1
                                for (i in 0 until size) {
                                    val l = if (i < leftRead) leftBuf[i] else null
                                    val r = if (i < rightRead) rightBuf[i] else null
                                    if (l != r) {
                                        if (diffStart < 0) diffStart = i
                                        diffEnd = i
                                    }
                                }
                                if (diffStart >= 0) {
                                    out.add(
                                        HexDiff(
                                            offset + diffStart,
                                            hexPreview(leftBuf, leftRead, diffStart, diffEnd),
                                            hexPreview(rightBuf, rightRead, diffStart, diffEnd)
                                        )
                                    )
                                }
                                offset += size
                                if (leftRead <= 0 && rightRead <= 0) break
                            }
                        }
                    }
                    "共发现 ${out.size} 个差异区间${if (out.size >= 2000) "（已达上限）" else ""}".also {
                        collected = out
                    }
                }.getOrElse { "对比失败：${it.message}" }
            }
            diffs = collected
            busy = false
        }
    }

    ToolPage(title = "十六进制对比", onBack = { session.back() }) {
        ToolHint("按 64KB 分块流式比对两个文件的原始字节，输出差异偏移与片段，适合大文件/二进制。")
        SectionCard(title = "文件") {
            PathInputRow("左侧文件", leftPath, { leftPath = it }, mode = PickerMode.FILE)
            PathInputRow("右侧文件", rightPath, { rightPath = it }, mode = PickerMode.FILE)
            ToolButton("开始对比", onClick = { compare() },
                enabled = !busy && leftPath.isNotBlank() && rightPath.isNotBlank())
            if (busy) BusyRow("比对中…")
            if (summary.isNotEmpty()) Text(summary, style = MaterialTheme.typography.bodySmall)
        }
        if (diffs.isNotEmpty()) {
            SectionCard(title = "差异区间") {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp)) {
                    items(diffs) { diff ->
                        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                            Text(
                                "偏移 0x${diff.offset.toString(16).uppercase()} (${diff.offset})",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text("左 ${diff.left}", style = MaterialTheme.typography.bodySmall
                                .copy(fontFamily = FontFamily.Monospace), maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                            Text("右 ${diff.right}", style = MaterialTheme.typography.bodySmall
                                .copy(fontFamily = FontFamily.Monospace), maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

private fun readFully(input: java.io.InputStream, buffer: ByteArray): Int {
    var offset = 0
    while (offset < buffer.size) {
        val read = input.read(buffer, offset, buffer.size - offset)
        if (read < 0) break
        offset += read
    }
    return offset
}

private fun hexPreview(buffer: ByteArray, length: Int, start: Int, end: Int): String {
    if (start < 0) return ""
    val from = start.coerceAtLeast(0)
    val to = (end + 1).coerceAtMost(minOf(length, from + 16))
    if (from >= length) return "(EOF)"
    return (from until to).joinToString(" ") { "%02X".format(buffer[it]) }
}

// =====================================================================================
// F67 多格式压缩（独立入口）
// =====================================================================================

@Composable
fun CompressorScreen(session: ToolSession) {
    val scope = rememberCoroutineScope()
    var sources by remember { mutableStateOf(session.files.filter { !it.contains('#') }) }
    var format by remember { mutableStateOf("ZIP") }
    var level by remember { mutableStateOf("NORMAL") }
    var split by remember { mutableStateOf("0") }
    var output by remember { mutableStateOf(session.files.firstOrNull()?.let { ToolIo.siblingPath(it, "_archive") } ?: "/sdcard/archive.zip") }
    var log by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var showPicker by remember { mutableStateOf(false) }

    fun start() {
        val formatEnum = runCatching { CompressionEngine.Format.valueOf(format) }
            .getOrDefault(CompressionEngine.Format.ZIP)
        val target = if (output.endsWith(".${formatEnum.extension}")) output
        else "${output.substringBeforeLast('.', output)}.${formatEnum.extension}"
        scope.launch {
            busy = true
            log = ""
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    CompressionEngine.compress(
                        sources.map { File(it) },
                        File(target),
                        CompressionEngine.Options(
                            format = formatEnum,
                            level = runCatching { CompressionEngine.Level.valueOf(level) }
                                .getOrDefault(CompressionEngine.Level.NORMAL),
                            splitMb = split.toLongOrNull() ?: 0L
                        ),
                        onProgress = { progress ->
                            log = "(${progress.filesDone}/${progress.totalFiles}) ${progress.currentFile}"
                        }
                    )
                }
            }
            busy = false
            if (result.isSuccess) {
                log = "压缩完成：$target"
                FileChangeBus.notify(target.substringBeforeLast('/'))
                session.toast("压缩完成")
            } else {
                log = "压缩失败：${result.exceptionOrNull()?.message}"
            }
        }
    }

    ToolPage(title = "多格式压缩", onBack = { session.back() }) {
        ToolHint("支持 ZIP / 7Z / TAR / GZ / XZ / BZ2 / ZSTD / LZ4；分卷仅 ZIP 可用。")
        SectionCard(title = "源（${sources.size}）") {
            sources.take(50).forEach { path ->
                Text(ToolIo.fileName(path), style = MaterialTheme.typography.bodySmall, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToolSmallButton("添加文件", onClick = { showPicker = true })
                ToolSmallButton("清空", onClick = { sources = emptyList() })
            }
        }
        SectionCard(title = "参数") {
            OptionRow(
                "格式",
                CompressionEngine.Format.values().map { it.name },
                format
            ) { format = it }
            OptionRow("压缩级别", CompressionEngine.Level.values().map { it.name }, level) { level = it }
            OptionRow("ZIP 分卷(MB)", listOf("0", "16", "32", "64", "128"), split) { split = it }
            PathInputRow("输出文件", output, { output = it }, mode = PickerMode.ANY)
            ToolSmallButton("输出目录", onClick = { output = "/sdcard/${ToolIo.baseName(output)}.${format.lowercase()}" })
            ToolButton("开始压缩", onClick = { start() }, enabled = !busy && sources.isNotEmpty())
            if (busy) BusyRow("压缩中…")
            if (log.isNotEmpty()) StatusBanner(log, !log.startsWith("压缩失败"))
        }
    }

    if (showPicker) {
        com.freefile.tools.kit.ToolMultiFilePickerDialog(
            initialDir = sources.firstOrNull()?.substringBeforeLast('/') ?: "/",
            onDismiss = { showPicker = false },
            onPick = { picked ->
                sources = (sources + picked).distinct()
                showPicker = false
            }
        )
    }
}

// =====================================================================================
// 注册表
// =====================================================================================

val compareTools: List<ToolDef> = listOf(
    ToolDef(
        id = "text_compare",
        name = "文本文件对比",
        description = "行级差异对比与统计",
        group = ToolGroup.BUILT_IN,
        icon = Icons.Rounded.Compare
    ) { session -> TextCompareScreen(session) },
    ToolDef(
        id = "hex_compare",
        name = "十六进制对比",
        description = "二进制分块差异比对",
        group = ToolGroup.BUILT_IN,
        icon = Icons.Rounded.DataArray
    ) { session -> HexCompareScreen(session) },
    ToolDef(
        id = "compressor",
        name = "多格式压缩",
        description = "ZIP/7Z/TAR/GZ/XZ/ZSTD/LZ4",
        group = ToolGroup.BUILT_IN,
        icon = Icons.Rounded.FolderZip
    ) { session -> CompressorScreen(session) }
)
