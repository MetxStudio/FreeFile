package com.freefile.tools.compare

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.DataArray
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freefile.operations.FileChangeBus
import com.freefile.tools.ToolGroup
import com.freefile.tools.host.ToolDef
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.BusyRow
import com.freefile.tools.kit.OptionRow
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.SectionCard
import com.freefile.tools.kit.StatusBanner
import com.freefile.tools.kit.SwitchRow
import com.freefile.tools.kit.ToolButton
import com.freefile.tools.kit.ToolHint
import com.freefile.tools.kit.ToolIo
import com.freefile.tools.kit.ToolPage
import com.freefile.tools.kit.ToolSmallButton
import com.freefile.tools.kit.ToolSmallButton as SmallChip
import com.freefile.tools.kit.ToolWorkspace
import com.freefile.tools.kit.WorkChip
import com.freefile.tools.kit.WorkEmpty
import com.freefile.tools.kit.WorkStatus
import com.freefile.tools.kit.WorkVerticalScrollbar
import com.freefile.tools.unzip.CompressionEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// =====================================================================================
// F31 文本文件对比
// 工作区式布局：工具栏放对比/跳转/显示模式，主区域按「并排」或「统一」渲染差异，
// 底部状态栏展示统计；文件选择收进弹窗，避免多重卡片把差异区压到很小。
// =====================================================================================

private enum class LineKind { SAME, ADD, REMOVE, MODIFY }

private data class DiffLine(val kind: LineKind, val text: String, val lineNo: Int)

private data class SideRow(
    val leftNo: Int?,
    val left: String?,
    val rightNo: Int?,
    val right: String?,
    val kind: LineKind
)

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

/** 把统一差异序列按「修改块」配对成左右并排行，便于并排阅读。 */
private fun buildSideRows(diff: List<DiffLine>): List<SideRow> {
    val rows = ArrayList<SideRow>(diff.size)
    var index = 0
    while (index < diff.size) {
        val line = diff[index]
        if (line.kind == LineKind.SAME) {
            rows.add(SideRow(line.lineNo, line.text, line.lineNo, line.text, LineKind.SAME))
            index++
            continue
        }
        val removes = ArrayList<DiffLine>()
        val adds = ArrayList<DiffLine>()
        while (index < diff.size && diff[index].kind != LineKind.SAME) {
            if (diff[index].kind == LineKind.REMOVE) removes.add(diff[index]) else adds.add(diff[index])
            index++
        }
        val count = maxOf(removes.size, adds.size)
        for (k in 0 until count) {
            val left = removes.getOrNull(k)
            val right = adds.getOrNull(k)
            rows.add(
                SideRow(
                    leftNo = left?.lineNo,
                    left = left?.text,
                    rightNo = right?.lineNo,
                    right = right?.text,
                    kind = when {
                        left == null -> LineKind.ADD
                        right == null -> LineKind.REMOVE
                        else -> LineKind.MODIFY
                    }
                )
            )
        }
    }
    return rows
}

@Composable
fun TextCompareScreen(session: ToolSession) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var leftPath by remember { mutableStateOf(session.files.getOrNull(0) ?: "") }
    var rightPath by remember { mutableStateOf(session.files.getOrNull(1) ?: "") }
    var ignoreWhitespace by remember { mutableStateOf(false) }
    var onlyDiff by remember { mutableStateOf(true) }
    var splitMode by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var diff by remember { mutableStateOf<List<DiffLine>>(emptyList()) }
    var sideRows by remember { mutableStateOf<List<SideRow>>(emptyList()) }
    var compared by remember { mutableStateOf(false) }
    var leftLines by remember { mutableStateOf(0) }
    var rightLines by remember { mutableStateOf(0) }
    var added by remember { mutableStateOf(0) }
    var removed by remember { mutableStateOf(0) }
    var modified by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf("") }
    var showFiles by remember { mutableStateOf(false) }
    var cursorChange by remember { mutableStateOf(-1) }
    val listState: LazyListState = rememberLazyListState()

    val visibleUnified = remember(diff, onlyDiff) {
        if (onlyDiff) diff.filter { it.kind != LineKind.SAME } else diff
    }
    val visibleSide = remember(sideRows, onlyDiff) {
        if (onlyDiff) sideRows.filter { it.kind != LineKind.SAME } else sideRows
    }
    val changeIndices = remember(visibleUnified, visibleSide, splitMode) {
        if (splitMode) visibleSide.indices.filter { visibleSide[it].kind != LineKind.SAME }
        else visibleUnified.indices.filter { visibleUnified[it].kind != LineKind.SAME }
    }

    fun compare() {
        if (leftPath.isBlank() || rightPath.isBlank()) {
            session.toast("请先选择左右两个文件")
            return
        }
        scope.launch {
            busy = true
            error = ""
            val result = runCatching {
                val left = ToolIo.readText(leftPath).first.split('\n')
                val right = ToolIo.readText(rightPath).first.split('\n')
                val lines = lineDiff(left, right, ignoreWhitespace)
                Triple(lines, left.size, right.size)
            }
            busy = false
            if (result.isSuccess) {
                val (lines, leftCount, rightCount) = result.getOrThrow()
                diff = lines
                sideRows = buildSideRows(lines)
                leftLines = leftCount
                rightLines = rightCount
                added = lines.count { it.kind == LineKind.ADD }
                removed = lines.count { it.kind == LineKind.REMOVE }
                modified = sideRows.count { it.kind == LineKind.MODIFY }
                compared = true
                cursorChange = -1
                showFiles = false
                if (changeIndices.isNotEmpty()) scope.launch { listState.scrollToItem(0) }
            } else {
                error = "对比失败：${result.exceptionOrNull()?.message}"
            }
        }
    }

    fun gotoChange(step: Int) {
        if (changeIndices.isEmpty()) {
            session.toast("没有差异可跳转")
            return
        }
        val position = when {
            cursorChange < 0 && step > 0 -> 0
            cursorChange < 0 -> changeIndices.lastIndex
            else -> {
                val current = changeIndices.indexOf(cursorChange)
                ((if (current < 0) 0 else current) + step)
                    .let { if (it < 0) changeIndices.lastIndex else if (it >= changeIndices.size) 0 else it }
            }
        }
        cursorChange = changeIndices[position]
        scope.launch { listState.scrollToItem(cursorChange) }
    }

    ToolWorkspace(
        title = "文本对比",
        onBack = { session.back() },
        actions = {
            ToolSmallButton("文件", onClick = { showFiles = true })
            ToolSmallButton("重新对比", onClick = { compare() })
        },
        toolbar = {
            WorkChip("对比", { compare() }, icon = Icons.Rounded.PlayArrow, enabled = !busy)
            WorkChip("上一处", { gotoChange(-1) }, enabled = changeIndices.isNotEmpty())
            WorkChip("下一处", { gotoChange(1) }, enabled = changeIndices.isNotEmpty())
            WorkChip("并排", { splitMode = true }, selected = splitMode)
            WorkChip("统一", { splitMode = false }, selected = !splitMode)
            WorkChip("仅差异", { onlyDiff = !onlyDiff }, selected = onlyDiff)
            WorkChip("忽略空白", {
                ignoreWhitespace = !ignoreWhitespace
                if (compared) compare()
            }, selected = ignoreWhitespace)
            if (busy) WorkStatus("对比中…", emphasis = true)
        },
        status = {
            WorkStatus(if (compared) "已对比" else "未对比", emphasis = compared)
            WorkStatus("左 $leftLines 行", mono = true)
            WorkStatus("右 $rightLines 行", mono = true)
            WorkStatus("+$added", mono = true)
            WorkStatus("-$removed", mono = true)
            WorkStatus("~$modified", mono = true)
            WorkStatus("差异 ${changeIndices.size} 处")
            if (error.isNotEmpty()) WorkStatus(error, emphasis = true)
        }
    ) {
        if (!compared) {
            if (busy) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { BusyRow("读取并对比中…") }
            } else {
                WorkEmpty(
                    icon = Icons.Rounded.Compare,
                    title = "选择两个文本文件",
                    hint = "行级 LCS 对比，支持并排/统一视图与差异跳转",
                    actionText = "选择文件",
                    onAction = { showFiles = true }
                )
            }
        } else if (changeIndices.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                WorkStatus("两个文件内容一致", emphasis = true)
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                DiffHeader(
                    leftName = ToolIo.fileName(leftPath),
                    rightName = ToolIo.fileName(rightPath),
                    splitMode = splitMode
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    if (splitMode) {
                        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                            itemsIndexed(visibleSide) { index, row ->
                                SideDiffRow(
                                    row = row,
                                    focused = index == cursorChange,
                                    onClick = {
                                        val text = listOfNotNull(row.left, row.right).joinToString("\n")
                                        clipboard.setText(AnnotatedString(text))
                                        session.toast("已复制该行")
                                    }
                                )
                            }
                        }
                    } else {
                        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                            itemsIndexed(visibleUnified) { index, line ->
                                UnifiedDiffRow(
                                    line = line,
                                    focused = index == cursorChange,
                                    onClick = {
                                        clipboard.setText(AnnotatedString(line.text))
                                        session.toast("已复制该行")
                                    }
                                )
                            }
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

    if (showFiles) {
        AlertDialog(
            onDismissRequest = { showFiles = false },
            title = { Text("选择对比文件") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PathInputRow("左侧文件", leftPath, { leftPath = it }, mode = PickerMode.FILE)
                    PathInputRow("右侧文件", rightPath, { rightPath = it }, mode = PickerMode.FILE)
                    SwitchRow("忽略空白差异", ignoreWhitespace, { ignoreWhitespace = it })
                    SwitchRow("仅显示差异", onlyDiff, { onlyDiff = it })
                }
            },
            confirmButton = {
                TextButton(onClick = { compare() }) { Text("对比") }
            },
            dismissButton = { TextButton(onClick = { showFiles = false }) { Text("取消") } }
        )
    }
}

@Composable
private fun DiffHeader(leftName: String, rightName: String, splitMode: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            leftName,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (splitMode) {
            Text(
                rightName,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SideDiffRow(row: SideRow, focused: Boolean, onClick: () -> Unit) {
    val addBg = Color(0xFF2E7D32).copy(alpha = 0.12f)
    val removeBg = Color(0xFFC62828).copy(alpha = 0.12f)
    val focusBg = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
    val leftBg = when {
        focused && row.kind != LineKind.ADD -> focusBg
        row.kind == LineKind.REMOVE || row.kind == LineKind.MODIFY -> removeBg
        else -> Color.Transparent
    }
    val rightBg = when {
        focused -> focusBg
        row.kind == LineKind.ADD || row.kind == LineKind.MODIFY -> addBg
        else -> Color.Transparent
    }
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
            .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.Top
    ) {
        DiffCell(
            lineNo = row.leftNo,
            text = row.left,
            background = leftBg,
            textColor = if (row.kind == LineKind.REMOVE || row.kind == LineKind.MODIFY) {
                Color(0xFFB71C1C)
            } else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Box(
            modifier = Modifier.width(1.dp).fillMaxHeight()
                .background(MaterialTheme.colorScheme.outlineVariant)
        )
        DiffCell(
            lineNo = row.rightNo,
            text = row.right,
            background = rightBg,
            textColor = if (row.kind == LineKind.ADD || row.kind == LineKind.MODIFY) {
                Color(0xFF1B5E20)
            } else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun DiffCell(
    lineNo: Int?,
    text: String?,
    background: Color,
    textColor: Color,
    modifier: Modifier = Modifier
) {
    Row(modifier = modifier.background(background).padding(vertical = 2.dp, horizontal = 4.dp)) {
        Text(
            text = lineNo?.toString() ?: "",
            modifier = Modifier.width(30.dp),
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace, fontSize = 9.sp
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
        Text(
            text = text ?: "",
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = textColor
            ),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun UnifiedDiffRow(line: DiffLine, focused: Boolean, onClick: () -> Unit) {
    val color = when (line.kind) {
        LineKind.ADD -> Color(0xFF2E7D32)
        LineKind.REMOVE -> Color(0xFFC62828)
        else -> MaterialTheme.colorScheme.onSurface
    }
    val background = when {
        focused -> MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
        line.kind == LineKind.ADD -> Color(0xFF2E7D32).copy(alpha = 0.10f)
        line.kind == LineKind.REMOVE -> Color(0xFFC62828).copy(alpha = 0.10f)
        else -> Color.Transparent
    }
    val prefix = when (line.kind) {
        LineKind.ADD -> "+"
        LineKind.REMOVE -> "-"
        else -> " "
    }
    Row(
        modifier = Modifier.fillMaxWidth().background(background).clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            "$prefix${line.lineNo}",
            modifier = Modifier.width(44.dp),
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace, fontSize = 9.sp
            ),
            color = color,
            maxLines = 1
        )
        Text(
            line.text,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = color
            ),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

// =====================================================================================
// F82 十六进制对比
// =====================================================================================

private data class HexDiff(val offset: Long, val left: String, val right: String)

@Composable
fun HexCompareScreen(session: ToolSession) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var leftPath by remember { mutableStateOf(session.files.getOrNull(0) ?: "") }
    var rightPath by remember { mutableStateOf(session.files.getOrNull(1) ?: "") }
    var busy by remember { mutableStateOf(false) }
    var diffs by remember { mutableStateOf<List<HexDiff>>(emptyList()) }
    var compared by remember { mutableStateOf(false) }
    var leftSize by remember { mutableStateOf(0L) }
    var rightSize by remember { mutableStateOf(0L) }
    var error by remember { mutableStateOf("") }
    var showFiles by remember { mutableStateOf(false) }
    var cursor by remember { mutableStateOf(-1) }
    val listState = rememberLazyListState()

    fun compare() {
        if (leftPath.isBlank() || rightPath.isBlank()) {
            session.toast("请先选择两个文件")
            return
        }
        scope.launch {
            busy = true
            error = ""
            val left = ToolIo.stat(leftPath)?.size ?: 0L
            val right = ToolIo.stat(rightPath)?.size ?: 0L
            leftSize = left
            rightSize = right
            var collected: List<HexDiff> = emptyList()
            val message = withContext(Dispatchers.IO) {
                runCatching {
                    val blockSize = 64 * 1024
                    val out = ArrayList<HexDiff>()
                    ToolIo.openInput(leftPath).use { leftStream ->
                        ToolIo.openInput(rightPath).use { rightStream ->
                            val leftBuf = ByteArray(blockSize)
                            val rightBuf = ByteArray(blockSize)
                            var offset = 0L
                            while (out.size < 5000) {
                                val leftRead = readFully(leftStream, leftBuf)
                                val rightRead = readFully(rightStream, rightBuf)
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
                    collected = out
                    ""
                }.getOrElse { it.message ?: "对比失败" }
            }
            diffs = collected
            busy = false
            if (collected.isNotEmpty()) {
                compared = true
                showFiles = false
                cursor = -1
            } else {
                compared = message.isEmpty()
                if (message.isNotEmpty()) error = message
                else session.toast("两个文件字节完全一致")
            }
        }
    }

    fun goto(step: Int) {
        if (diffs.isEmpty()) return
        val next = (if (cursor < 0) 0 else cursor + step)
            .let { if (it < 0) diffs.lastIndex else if (it >= diffs.size) 0 else it }
        cursor = next
        scope.launch { listState.scrollToItem(next) }
    }

    ToolWorkspace(
        title = "Hex 对比",
        onBack = { session.back() },
        actions = {
            ToolSmallButton("文件", onClick = { showFiles = true })
            ToolSmallButton("重新对比", onClick = { compare() })
        },
        toolbar = {
            WorkChip("对比", { compare() }, icon = Icons.Rounded.PlayArrow, enabled = !busy)
            WorkChip("上一处", { goto(-1) }, enabled = diffs.isNotEmpty())
            WorkChip("下一处", { goto(1) }, enabled = diffs.isNotEmpty())
            WorkChip("复制全部偏移", {
                if (diffs.isEmpty()) return@WorkChip
                clipboard.setText(AnnotatedString(
                    diffs.joinToString("\n") { "0x" + it.offset.toString(16).uppercase() }
                ))
                session.toast("已复制 ${diffs.size} 个偏移")
            }, enabled = diffs.isNotEmpty())
            if (busy) WorkStatus("分块比对中…", emphasis = true)
        },
        status = {
            WorkStatus(if (compared) "已对比" else "未对比", emphasis = compared)
            WorkStatus("左 ${ToolIo.humanSize(leftSize)}", mono = true)
            WorkStatus("右 ${ToolIo.humanSize(rightSize)}", mono = true)
            WorkStatus("差异 ${diffs.size} 组")
            if (diffs.size >= 5000) WorkStatus("已达显示上限")
            if (error.isNotEmpty()) WorkStatus(error, emphasis = true)
        }
    ) {
        if (diffs.isEmpty()) {
            if (busy) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { BusyRow("分块比对中…") }
            } else {
                WorkEmpty(
                    icon = Icons.Rounded.DataArray,
                    title = if (compared) "两个文件字节一致" else "选择两个待比对文件",
                    hint = "64KB 分块流式比对，适合大文件与二进制",
                    actionText = "选择文件",
                    onAction = { showFiles = true }
                )
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                HexDiffHeader(ToolIo.fileName(leftPath), ToolIo.fileName(rightPath))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(diffs) { index, diff ->
                            HexDiffRow(
                                diff = diff,
                                focused = index == cursor,
                                onClick = {
                                    clipboard.setText(AnnotatedString("0x" + diff.offset.toString(16).uppercase()))
                                    session.toast("已复制偏移")
                                }
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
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

    if (showFiles) {
        AlertDialog(
            onDismissRequest = { showFiles = false },
            title = { Text("选择对比文件") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PathInputRow("左侧文件", leftPath, { leftPath = it }, mode = PickerMode.FILE)
                    PathInputRow("右侧文件", rightPath, { rightPath = it }, mode = PickerMode.FILE)
                }
            },
            confirmButton = { TextButton(onClick = { compare() }) { Text("对比") } },
            dismissButton = { TextButton(onClick = { showFiles = false }) { Text("取消") } }
        )
    }
}

@Composable
private fun HexDiffHeader(leftName: String, rightName: String) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(
            "偏移 / 左 $leftName / 右 $rightName",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun HexDiffRow(diff: HexDiff, focused: Boolean, onClick: () -> Unit) {
    val background = if (focused) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f) else Color.Transparent
    Column(
        modifier = Modifier.fillMaxWidth().background(background).clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        Text(
            "0x${diff.offset.toString(16).uppercase()}  (${diff.offset})",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold
            ),
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            "- ${diff.left}",
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace, fontSize = 11.sp
            ),
            color = Color(0xFFB71C1C),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            "+ ${diff.right}",
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace, fontSize = 11.sp
            ),
            color = Color(0xFF1B5E20),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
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
                SmallChip("添加文件", onClick = { showPicker = true })
                SmallChip("清空", onClick = { sources = emptyList() })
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
            SmallChip("输出目录", onClick = { output = "/sdcard/${ToolIo.baseName(output)}.${format.lowercase()}" })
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
