package com.freefile.tools.viewer

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.sp
import com.freefile.operations.FileChangeBus
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.BusyRow
import com.freefile.tools.kit.EmptyHint
import com.freefile.tools.kit.OptionRow
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.ResultPanel
import com.freefile.tools.kit.SectionCard
import com.freefile.tools.kit.StatusBanner
import com.freefile.tools.kit.ToolButton
import com.freefile.tools.kit.ToolHint
import com.freefile.tools.kit.ToolIo
import com.freefile.tools.kit.ToolPage
import com.freefile.tools.kit.ToolSmallButton
import com.freefile.tools.kit.ToolTextField
import com.freefile.tools.kit.ToolWorkspace
import com.freefile.tools.kit.WorkChip
import com.freefile.tools.kit.WorkIconButton
import com.freefile.tools.kit.WorkStatus
import com.freefile.tools.kit.WorkTextEditor
import com.freefile.tools.kit.WorkVerticalScrollbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader

// =====================================================================================
// F20 XML 格式化 / 压缩 / 校验
// =====================================================================================

private object XmlToolkit {

    private sealed class Token {
        data class Open(val text: String, val selfClosing: Boolean) : Token()
        data class Close(val text: String) : Token()
        data class Simple(val text: String) : Token()
        data class Text(val text: String) : Token()
    }

    private fun tokenize(xml: String): List<Token> {
        val tokens = ArrayList<Token>()
        var index = 0
        val length = xml.length
        while (index < length) {
            val lt = xml.indexOf('<', index)
            if (lt < 0) {
                val tail = xml.substring(index)
                if (tail.isNotBlank()) tokens.add(Token.Text(tail))
                break
            }
            if (lt > index) {
                val text = xml.substring(index, lt)
                if (text.isNotBlank()) tokens.add(Token.Text(text))
            }
            index = when {
                xml.startsWith("<!--", lt) -> {
                    val end = xml.indexOf("-->", lt).let { if (it < 0) length else it + 3 }
                    tokens.add(Token.Simple(xml.substring(lt, end)))
                    end
                }
                xml.startsWith("<![CDATA[", lt) -> {
                    val end = xml.indexOf("]]>", lt).let { if (it < 0) length else it + 3 }
                    tokens.add(Token.Simple(xml.substring(lt, end)))
                    end
                }
                xml.startsWith("<?", lt) -> {
                    val end = xml.indexOf("?>", lt).let { if (it < 0) length else it + 2 }
                    tokens.add(Token.Simple(xml.substring(lt, end).trim()))
                    end
                }
                xml.startsWith("<!", lt) -> {
                    val end = xml.indexOf('>', lt).let { if (it < 0) length else it + 1 }
                    tokens.add(Token.Simple(xml.substring(lt, end)))
                    end
                }
                xml.startsWith("</", lt) -> {
                    val end = xml.indexOf('>', lt).let { if (it < 0) length else it + 1 }
                    tokens.add(Token.Close(xml.substring(lt, end)))
                    end
                }
                else -> {
                    var cursor = lt + 1
                    var quote = 0.toChar()
                    while (cursor < length) {
                        val ch = xml[cursor]
                        if (quote != 0.toChar()) {
                            if (ch == quote) quote = 0.toChar()
                        } else if (ch == '"' || ch == '\'') {
                            quote = ch
                        } else if (ch == '>') {
                            break
                        }
                        cursor++
                    }
                    val end = (cursor + 1).coerceAtMost(length)
                    val tag = xml.substring(lt, end)
                    tokens.add(Token.Open(tag, tag.trimEnd().endsWith("/>") || tag.trimEnd().endsWith("/ >")))
                    end
                }
            }
        }
        return tokens
    }

    fun format(xml: String, unit: String = "    "): String {
        val tokens = tokenize(xml)
        val out = StringBuilder()
        var depth = 0
        fun line(text: String) {
            repeat(depth) { out.append(unit) }
            out.append(text).append('\n')
        }
        tokens.forEach { token ->
            when (token) {
                is Token.Open -> {
                    line(token.text.trim())
                    if (!token.selfClosing) depth++
                }
                is Token.Close -> {
                    depth = (depth - 1).coerceAtLeast(0)
                    line(token.text.trim())
                }
                is Token.Simple -> line(token.text.trim())
                is Token.Text -> line(token.text.trim())
            }
        }
        return out.toString().trimEnd()
    }

    fun compress(xml: String): String =
        xml.replace(Regex(">\\s+<"), "><").replace(Regex("\\s+"), " ").trim()

    fun validate(xml: String): String {
        if (xml.isBlank()) return "内容为空"
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = true
        val parser = factory.newPullParser()
        parser.setInput(StringReader(xml))
        var elementCount = 0
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) elementCount++
            event = parser.next()
        }
        return "XML 校验通过，共 $elementCount 个元素"
    }
}

// =====================================================================================
// 通用文本处理工作台：模式工具栏 + 输入编辑器 / 结果视图 + 状态栏
// 用于 XML 与 JSON 工具，避免「输入、结果、保存」多张卡片纵向堆叠。
// =====================================================================================

@Composable
private fun TextWorkbench(
    title: String,
    modes: List<String>,
    mode: String,
    onMode: (String) -> Unit,
    input: String,
    onInput: (String) -> Unit,
    output: String,
    status: String,
    statusOk: Boolean,
    busy: Boolean,
    fileName: String,
    onBack: () -> Unit,
    onReadClick: () -> Unit,
    onSaveClick: () -> Unit,
    onRun: () -> Unit,
    emptyHint: String
) {
    var showResult by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val resultScroll = rememberScrollState()
    LaunchedEffect(output) {
        if (output.isNotEmpty()) showResult = true
    }
    ToolWorkspace(
        title = title,
        onBack = onBack,
        actions = {
            WorkIconButton(Icons.Rounded.FolderOpen, "读取文件", onReadClick, enabled = !busy)
            WorkIconButton(Icons.Rounded.Save, "保存结果", onSaveClick, enabled = output.isNotEmpty() && !busy)
        },
        toolbar = {
            modes.forEach { item ->
                WorkChip(item, { onMode(item) }, selected = item == mode, enabled = !busy)
            }
            WorkChip("执行", onRun, icon = Icons.Rounded.PlayArrow, enabled = !busy)
            WorkChip(
                if (showResult) "输入" else "结果",
                { showResult = !showResult },
                selected = showResult,
                enabled = output.isNotEmpty()
            )
            WorkChip("复制", {
                clipboard.setText(AnnotatedString(if (showResult) output else input))
            }, icon = Icons.Rounded.ContentCopy, enabled = (if (showResult) output else input).isNotEmpty())
            if (busy) WorkStatus("处理中…", emphasis = true)
        },
        status = {
            WorkStatus(mode, emphasis = true)
            WorkStatus("输入 ${input.length} 字符")
            WorkStatus("结果 ${output.length} 字符")
            WorkStatus(fileName.ifEmpty { "未选择文件" })
            if (status.isNotEmpty()) WorkStatus(status, emphasis = !statusOk)
        }
    ) {
        when {
            showResult && output.isNotEmpty() -> Box(Modifier.fillMaxSize()) {
                SelectionContainer {
                    Text(
                        output,
                        modifier = Modifier.fillMaxSize()
                            .verticalScroll(resultScroll)
                            .horizontalScroll(rememberScrollState())
                            .padding(10.dp),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp
                        )
                    )
                }
                WorkVerticalScrollbar(
                    state = resultScroll,
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp)
                )
            }

            showResult -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                WorkStatus("暂无结果，先执行一次处理", emphasis = true)
            }

            else -> WorkTextEditor(
                value = input,
                onValueChange = onInput,
                modifier = Modifier.fillMaxSize().padding(8.dp),
                textStyle = LocalTextStyle.current.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp
                ),
                placeholder = emptyHint
            )
        }
    }
}

@Composable
fun XmlToolScreen(session: ToolSession) {
    var xml by remember { mutableStateOf("") }
    var sourcePath by remember { mutableStateOf(session.files.firstOrNull() ?: "") }
    var output by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf("格式化") }
    var savePath by remember { mutableStateOf("/sdcard/Download/formatted.xml") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var statusOk by remember { mutableStateOf(true) }
    var showOpen by remember { mutableStateOf(false) }
    var showSave by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun load() {
        if (sourcePath.isBlank()) {
            session.toast("请先选择 XML 文件")
            return
        }
        scope.launch {
            busy = true
            val result = runCatching { ToolIo.readText(sourcePath).first }
            busy = false
            if (result.isSuccess) {
                xml = result.getOrThrow()
                status = "已读取 ${xml.length} 字符"
                statusOk = true
            } else {
                status = "读取失败：${result.exceptionOrNull()?.message}"
                statusOk = false
            }
        }
    }

    fun run(mode: String) {
        if (xml.isBlank()) {
            session.toast("请输入或读取 XML 内容")
            return
        }
        scope.launch {
            busy = true
            val result = runCatching {
                withContext(Dispatchers.Default) {
                    when (mode) {
                        "格式化" -> XmlToolkit.format(xml)
                        "压缩" -> XmlToolkit.compress(xml)
                        else -> XmlToolkit.validate(xml)
                    }
                }
            }
            busy = false
            statusOk = result.isSuccess
            if (result.isSuccess) {
                if (mode != "校验") output = result.getOrThrow()
                status = if (mode == "校验") result.getOrThrow() else "已生成结果"
            } else {
                status = "解析失败：${result.exceptionOrNull()?.message}"
            }
        }
    }

    fun save() {
        if (output.isBlank()) return
        scope.launch {
            busy = true
            val ok = runCatching {
                ToolIo.writeText(savePath, output)
                FileChangeBus.notify(savePath.substringBeforeLast('/', "/"))
            }.isSuccess
            busy = false
            statusOk = ok
            status = if (ok) "已保存到 $savePath" else "保存失败"
        }
    }

    TextWorkbench(
        title = "XML 格式化",
        modes = listOf("格式化", "压缩", "校验"),
        mode = mode,
        onMode = { mode = it },
        input = xml,
        onInput = { xml = it },
        output = output,
        status = status,
        statusOk = statusOk,
        busy = busy,
        fileName = ToolIo.fileName(sourcePath),
        onBack = { session.back() },
        onReadClick = { showOpen = true },
        onSaveClick = { showSave = true },
        onRun = { run(mode) },
        emptyHint = "在此粘贴 XML，或点击右上角读取文件"
    )

    if (showOpen) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showOpen = false },
            title = { Text("读取 XML") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PathInputRow("XML 文件", sourcePath, { sourcePath = it }, mode = PickerMode.FILE)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showOpen = false
                    load()
                }) { Text("读取") }
            },
            dismissButton = {
                TextButton(onClick = { showOpen = false }) { Text("取消") }
            }
        )
    }

    if (showSave) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showSave = false },
            title = { Text("保存结果") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PathInputRow("保存到", savePath, { savePath = it }, mode = PickerMode.ANY)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showSave = false
                    save()
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showSave = false }) { Text("取消") }
            }
        )
    }
}

// =====================================================================================
// F40 JSON 工具：格式化 / 压缩 / 校验 / 树形 / 转义 / JSON↔XML
// =====================================================================================

private val JSON_MODES = listOf("格式化", "压缩", "校验", "树形视图", "字符串转义", "JSON → XML", "XML → JSON")

private object JsonToolkit {

    fun parseAny(text: String): Any {
        val trimmed = text.trim()
        return when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            trimmed.startsWith("{") -> JSONObject(trimmed)
            else -> throw IllegalArgumentException("JSON 需以 { 或 [ 开头")
        }
    }

    fun formatted(value: Any): String = when (value) {
        is JSONObject -> value.toString(2)
        is JSONArray -> value.toString(2)
        else -> value.toString()
    }

    fun compressed(value: Any): String = when (value) {
        is JSONObject -> value.toString()
        is JSONArray -> value.toString()
        else -> value.toString()
    }

    fun tree(value: Any?): String {
        val builder = StringBuilder()
        appendTree(value, null, 0, builder)
        return builder.toString().trimEnd()
    }

    private fun appendTree(node: Any?, name: String?, indent: Int, builder: StringBuilder) {
        val pad = "  ".repeat(indent)
        when (node) {
            is JSONObject -> {
                builder.append(pad).append(if (name != null) "$name: {${node.length()}}" else "{${node.length()}}").append('\n')
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    appendTree(node.opt(key), key, indent + 1, builder)
                }
            }
            is JSONArray -> {
                builder.append(pad).append(if (name != null) "$name: [${node.length()}]" else "[${node.length()}]").append('\n')
                for (index in 0 until node.length()) {
                    appendTree(node.opt(index), "[$index]", indent + 1, builder)
                }
            }
            is String -> builder.append(pad)
                .append(if (name != null) "$name = " else "")
                .append('"').append(node).append('"').append('\n')
            else -> builder.append(pad)
                .append(if (name != null) "$name = " else "")
                .append(node?.toString() ?: "null").append('\n')
        }
    }

    fun jsonToXml(value: Any, rootName: String): String {
        val builder = StringBuilder()
        builder.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        appendXml(value, sanitizeName(rootName), builder, 0)
        return builder.toString()
    }

    private fun sanitizeName(name: String): String =
        name.replace(Regex("[^A-Za-z0-9_.-]"), "_").ifEmpty { "root" }

    private fun appendXml(value: Any?, tag: String, builder: StringBuilder, depth: Int) {
        val pad = "  ".repeat(depth)
        when (value) {
            is JSONObject -> {
                builder.append(pad).append('<').append(tag).append(">\n")
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    appendXml(value.opt(key), sanitizeName(key), builder, depth + 1)
                }
                builder.append(pad).append("</").append(tag).append(">\n")
            }
            is JSONArray -> {
                for (index in 0 until value.length()) {
                    appendXml(value.opt(index), "item", builder, depth)
                }
            }
            else -> builder.append(pad).append('<').append(tag).append('>')
                .append(escapeXml(value?.toString() ?: ""))
                .append("</").append(tag).append(">\n")
        }
    }

    fun xmlToJson(xml: String): String {
        val document = parseDomReader(xml)
        val root = document.documentElement ?: error("XML 无根元素")
        return JSONObject().put(localName(root), elementToJson(root)).toString(2)
    }

    private fun elementToJson(element: Element): Any {
        val obj = JSONObject()
        val attributes = element.attributes
        for (index in 0 until attributes.length) {
            val node = attributes.item(index)
            obj.put("@" + localName(node), node.nodeValue)
        }
        val children = elementChildren(element)
        val text = directText(element)
        if (children.isEmpty()) {
            if (obj.length() == 0) return text
            if (text.isNotEmpty()) obj.put("#text", text)
            return obj
        }
        if (text.isNotEmpty()) obj.put("#text", text)
        val grouped = LinkedHashMap<String, MutableList<Element>>()
        children.forEach { child ->
            grouped.getOrPut(localName(child)) { mutableListOf() }.add(child)
        }
        grouped.forEach { (name, list) ->
            if (list.size == 1) {
                obj.put(name, elementToJson(list[0]))
            } else {
                obj.put(name, JSONArray().apply { list.forEach { put(elementToJson(it)) } })
            }
        }
        return obj
    }

    private fun directText(element: Element): String {
        val builder = StringBuilder()
        val nodes = element.childNodes
        for (index in 0 until nodes.length) {
            val node = nodes.item(index)
            if (node.nodeType == Node.TEXT_NODE || node.nodeType == Node.CDATA_SECTION_NODE) {
                builder.append(node.nodeValue)
            }
        }
        return builder.toString().trim()
    }
}

@Composable
fun JsonToolScreen(session: ToolSession) {
    var mode by remember { mutableStateOf(JSON_MODES.first()) }
    var input by remember { mutableStateOf("") }
    var sourcePath by remember { mutableStateOf(session.files.firstOrNull() ?: "") }
    var output by remember { mutableStateOf("") }
    var savePath by remember { mutableStateOf("/sdcard/Download/result.json") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var statusOk by remember { mutableStateOf(true) }
    var showOpen by remember { mutableStateOf(false) }
    var showSave by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun load() {
        if (sourcePath.isBlank()) {
            session.toast("请先选择 JSON 文件")
            return
        }
        scope.launch {
            busy = true
            val result = runCatching { ToolIo.readText(sourcePath).first }
            busy = false
            if (result.isSuccess) {
                input = result.getOrThrow()
                status = "已读取 ${input.length} 字符"
                statusOk = true
            } else {
                status = "读取失败：${result.exceptionOrNull()?.message}"
                statusOk = false
            }
        }
    }

    fun run() {
        if (input.isBlank()) {
            session.toast("请输入或读取 JSON 内容")
            return
        }
        scope.launch {
            busy = true
            status = ""
            val result = runCatching {
                withContext(Dispatchers.Default) {
                    when (mode) {
                        "格式化" -> JsonToolkit.formatted(JsonToolkit.parseAny(input))
                        "压缩" -> JsonToolkit.compressed(JsonToolkit.parseAny(input))
                        "校验" -> "JSON 校验通过：${JsonToolkit.tree(JsonToolkit.parseAny(input)).lineSequence().count()} 个节点"
                        "树形视图" -> JsonToolkit.tree(JsonToolkit.parseAny(input))
                        "字符串转义" -> JSONObject.quote(input)
                        "JSON → XML" -> JsonToolkit.jsonToXml(JsonToolkit.parseAny(input), "root")
                        else -> JsonToolkit.xmlToJson(input)
                    }
                }
            }
            busy = false
            statusOk = result.isSuccess
            if (result.isSuccess) {
                output = result.getOrThrow()
                if (mode != "校验") status = "处理完成"
            } else {
                status = "处理失败：${result.exceptionOrNull()?.message}"
            }
        }
    }

    fun save() {
        if (output.isBlank()) return
        scope.launch {
            busy = true
            val ok = runCatching {
                ToolIo.writeText(savePath, output)
                FileChangeBus.notify(savePath.substringBeforeLast('/', "/"))
            }.isSuccess
            busy = false
            statusOk = ok
            status = if (ok) "已保存到 $savePath" else "保存失败"
        }
    }

    TextWorkbench(
        title = "JSON 工具",
        modes = JSON_MODES,
        mode = mode,
        onMode = { mode = it },
        input = input,
        onInput = { input = it },
        output = output,
        status = status,
        statusOk = statusOk,
        busy = busy,
        fileName = ToolIo.fileName(sourcePath),
        onBack = { session.back() },
        onReadClick = { showOpen = true },
        onSaveClick = { showSave = true },
        onRun = { run() },
        emptyHint = "在此粘贴 JSON / XML，或点击右上角读取文件"
    )

    if (showOpen) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showOpen = false },
            title = { Text("读取文件") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PathInputRow("JSON / XML 文件", sourcePath, { sourcePath = it }, mode = PickerMode.FILE)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showOpen = false
                    load()
                }) { Text("读取") }
            },
            dismissButton = {
                TextButton(onClick = { showOpen = false }) { Text("取消") }
            }
        )
    }

    if (showSave) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showSave = false },
            title = { Text("保存结果") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PathInputRow("保存到", savePath, { savePath = it }, mode = PickerMode.ANY)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showSave = false
                    save()
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showSave = false }) { Text("取消") }
            }
        )
    }
}
