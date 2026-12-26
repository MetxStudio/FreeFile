package com.freefile.tools.viewer

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.freefile.operations.FileChangeBus
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.BusyRow
import com.freefile.tools.kit.EmptyHint
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.StatusBanner
import com.freefile.tools.kit.ToolButton
import com.freefile.tools.kit.ToolIo
import com.freefile.tools.kit.ToolMultiFilePickerDialog
import com.freefile.tools.kit.ToolTextField
import com.freefile.tools.kit.ToolWorkspace
import com.freefile.tools.kit.WorkChip
import com.freefile.tools.kit.WorkIconButton
import com.freefile.tools.kit.WorkStatus
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// =====================================================================================
// F06 PDF 工具：合并 / 分割 / 提取页 / 删除页 / 加密 / 解密 / 提取文本
// =====================================================================================

private val PDF_MODES = listOf("合并", "按页分割", "提取页", "删除页", "加密", "解密", "提取文本")

/** PDFBox 操作封装：全部在 IO 线程，输入输出走 VFS 字节流，不依赖 SAF。 */
private object PdfToolkit {

    private fun init(context: Context) = PDFBoxResourceLoader.init(context.applicationContext)

    private fun load(bytes: ByteArray): PDDocument = PDDocument.load(ByteArrayInputStream(bytes))

    suspend fun merge(context: Context, sources: List<String>, output: String): String =
        withContext(Dispatchers.IO) {
            init(context)
            val merged = PDDocument()
            // 导入的页仍引用源文档的内容流（COSStream），因此所有源文档必须
            // 保持打开直到 merged.save() 完成，否则会报 "COSStream has been closed"。
            val documents = mutableListOf<PDDocument>()
            try {
                sources.forEach { source ->
                    val document = load(ToolIo.readBytes(source))
                    documents.add(document)
                    for (index in 0 until document.numberOfPages) {
                        merged.importPage(document.getPage(index))
                    }
                }
                val out = ByteArrayOutputStream()
                merged.save(out)
                ToolIo.writeAtomic(output, out.toByteArray())
                FileChangeBus.notify(output.substringBeforeLast('/', "/"))
                "合并完成：${sources.size} 个文件 → ${merged.numberOfPages} 页"
            } finally {
                documents.forEach { runCatching { it.close() } }
                merged.close()
            }
        }

    suspend fun split(context: Context, source: String, outputDir: String): String =
        withContext(Dispatchers.IO) {
            init(context)
            val base = ToolIo.baseName(source).ifEmpty { "split" }
            val bytes = ToolIo.readBytes(source)
            var produced = 0
            load(bytes).use { document ->
                val total = document.numberOfPages
                for (index in 0 until total) {
                    val part = PDDocument()
                    try {
                        part.importPage(document.getPage(index))
                        val buffer = ByteArrayOutputStream()
                        part.save(buffer)
                        val name = String.format("%s_p%03d.pdf", base, index + 1)
                        val target = ToolIo.uniquePath(outputDir, name)
                        ToolIo.writeAtomic(target, buffer.toByteArray())
                        produced++
                    } finally {
                        part.close()
                    }
                }
            }
            FileChangeBus.notify(outputDir)
            "分割完成：共 $produced 页，输出目录 $outputDir"
        }

    suspend fun extract(context: Context, source: String, range: String, output: String): String =
        withContext(Dispatchers.IO) {
            init(context)
            val bytes = ToolIo.readBytes(source)
            load(bytes).use { document ->
                val pages = parsePageRange(range, document.numberOfPages)
                if (pages.isEmpty()) error("页码无效，文档共 ${document.numberOfPages} 页")
                val result = PDDocument()
                try {
                    pages.forEach { index -> result.importPage(document.getPage(index)) }
                    val buffer = ByteArrayOutputStream()
                    result.save(buffer)
                    ToolIo.writeAtomic(output, buffer.toByteArray())
                    FileChangeBus.notify(output.substringBeforeLast('/', "/"))
                    "已提取 ${pages.size} 页 → $output"
                } finally {
                    result.close()
                }
            }
        }

    suspend fun deletePages(context: Context, source: String, range: String, output: String): String =
        withContext(Dispatchers.IO) {
            init(context)
            val bytes = ToolIo.readBytes(source)
            load(bytes).use { document ->
                val total = document.numberOfPages
                val removed = parsePageRange(range, total).toSet()
                if (removed.isEmpty()) error("页码无效，文档共 $total 页")
                if (removed.size >= total) error("不能删除全部页面")
                val result = PDDocument()
                try {
                    for (index in 0 until total) {
                        if (!removed.contains(index)) result.importPage(document.getPage(index))
                    }
                    val buffer = ByteArrayOutputStream()
                    result.save(buffer)
                    ToolIo.writeAtomic(output, buffer.toByteArray())
                    FileChangeBus.notify(output.substringBeforeLast('/', "/"))
                    "已删除 ${removed.size} 页，剩余 ${result.numberOfPages} 页 → $output"
                } finally {
                    result.close()
                }
            }
        }

    suspend fun encrypt(
        context: Context,
        source: String,
        userPassword: String,
        ownerPassword: String,
        output: String
    ): String = withContext(Dispatchers.IO) {
        init(context)
        if (userPassword.isEmpty() && ownerPassword.isEmpty()) error("请至少填写一个密码")
        val bytes = ToolIo.readBytes(source)
        load(bytes).use { document ->
            val permission = AccessPermission()
            val policy = StandardProtectionPolicy(
                ownerPassword.ifEmpty { userPassword },
                userPassword,
                permission
            )
            policy.encryptionKeyLength = 128
            document.protect(policy)
            val buffer = ByteArrayOutputStream()
            document.save(buffer)
            ToolIo.writeAtomic(output, buffer.toByteArray())
        }
        FileChangeBus.notify(output.substringBeforeLast('/', "/"))
        "加密完成（AES-128）→ $output"
    }

    suspend fun decrypt(
        context: Context,
        source: String,
        password: String,
        output: String
    ): String = withContext(Dispatchers.IO) {
        init(context)
        val bytes = ToolIo.readBytes(source)
        PDDocument.load(ByteArrayInputStream(bytes), password).use { document ->
            document.isAllSecurityToBeRemoved = true
            val buffer = ByteArrayOutputStream()
            document.save(buffer)
            ToolIo.writeAtomic(output, buffer.toByteArray())
        }
        FileChangeBus.notify(output.substringBeforeLast('/', "/"))
        "解密完成 → $output"
    }

    suspend fun extractText(context: Context, source: String, output: String): String =
        withContext(Dispatchers.IO) {
            init(context)
            // 文本结果必须落成 .txt：即使界面传入的是 output.pdf 也自动改写扩展名
            val target = withExtension(output, ".txt")
            val bytes = ToolIo.readBytes(source)
            load(bytes).use { document ->
                val text = PDFTextStripper().getText(document)
                ToolIo.writeText(target, text)
                FileChangeBus.notify(target.substringBeforeLast('/', "/"))
                "已提取文本 ${text.length} 字 → $target"
            }
        }
}

/** 同目录同文件名替换扩展名（用于按操作类型切换 PDF / TXT 输出）。 */
private fun withExtension(path: String, extension: String): String {
    val dir = path.substringBeforeLast('/', "")
    val base = ToolIo.baseName(path).ifEmpty { "output" }
    return ToolIo.outputIn(dir.ifEmpty { "/" }, base + extension)
}

@Composable
fun PdfToolsScreen(session: ToolSession) {
    var mode by remember { mutableStateOf(PDF_MODES.first()) }
    var files by remember { mutableStateOf(session.files) }
    var output by remember { mutableStateOf("/sdcard/Download/output.pdf") }
    var outputDir by remember { mutableStateOf("/sdcard/Download") }
    var range by remember { mutableStateOf("1-3") }
    var userPassword by remember { mutableStateOf("") }
    var ownerPassword by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var statusOk by remember { mutableStateOf(true) }
    var showPicker by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun run() {
        val sources = files.filter { it.isNotBlank() }
        if (sources.isEmpty()) {
            session.toast("请先选择 PDF 文件")
            return
        }
        scope.launch {
            busy = true
            status = ""
            val result = runCatching {
                when (mode) {
                    "合并" -> PdfToolkit.merge(session.activity, sources, output)
                    "按页分割" -> PdfToolkit.split(session.activity, sources.first(), outputDir)
                    "提取页" -> PdfToolkit.extract(session.activity, sources.first(), range, output)
                    "删除页" -> PdfToolkit.deletePages(session.activity, sources.first(), range, output)
                    "加密" -> PdfToolkit.encrypt(
                        session.activity, sources.first(), userPassword, ownerPassword, output
                    )
                    "解密" -> PdfToolkit.decrypt(session.activity, sources.first(), userPassword, output)
                    else -> PdfToolkit.extractText(session.activity, sources.first(), output)
                }
            }
            busy = false
            statusOk = result.isSuccess
            status = result.getOrElse { "操作失败：${it.message}" }
        }
    }

    ToolWorkspace(
        title = "PDF 工具",
        onBack = { session.back() },
        actions = {
            WorkIconButton(Icons.Rounded.Add, "添加文件", { showPicker = true }, enabled = !busy)
            WorkIconButton(Icons.Rounded.PlayArrow, "开始处理", { run() }, enabled = !busy && files.isNotEmpty())
        },
        toolbar = {
            PDF_MODES.forEach { item ->
                WorkChip(item, {
                    mode = item
                    output = withExtension(output, if (item == "提取文本") ".txt" else ".pdf")
                }, selected = item == mode, enabled = !busy)
            }
            if (busy) WorkStatus("处理中…", emphasis = true)
        },
        status = {
            WorkStatus(mode, emphasis = true)
            WorkStatus("源 ${files.size} 个")
            WorkStatus(if (mode == "按页分割") outputDir else ToolIo.fileName(output))
            if (status.isNotEmpty()) WorkStatus(status, emphasis = !statusOk)
        }
    ) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                "基于 PDFBox 的本地处理：合并、按页分割、提取/删除页、AES 加密与解密、提取文本。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (files.isEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        Text(
                            "尚未选择 PDF 文件",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall
                        )
                        WorkChip("选择文件", { showPicker = true }, icon = Icons.Rounded.Add)
                    }
                }
            } else {
                Text("源文件（${files.size}）", style = MaterialTheme.typography.labelMedium)
                files.take(12).forEach { path ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        Text(
                            ToolIo.fileName(path),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                        WorkChip("移除", { files = files - path }, enabled = !busy)
                    }
                }
                if (files.size > 12) {
                    Text(
                        "另有 ${files.size - 12} 个文件未显示",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (mode != "合并" && files.size > 1) {
                    Text(
                        "当前操作只处理第一个文件",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
            if (mode in listOf("提取页", "删除页")) {
                ToolTextField(range, { range = it }, "页码（如 1-3,5）")
            }
            if (mode in listOf("加密", "解密")) {
                ToolTextField(userPassword, { userPassword = it }, "用户密码（打开密码）")
                if (mode == "加密") {
                    ToolTextField(ownerPassword, { ownerPassword = it }, "所有者密码（权限密码，可留空）")
                }
            }
            if (mode == "按页分割") {
                PathInputRow("输出目录", outputDir, { outputDir = it }, mode = PickerMode.DIRECTORY)
            } else {
                PathInputRow("输出文件", output, { output = it }, mode = PickerMode.ANY)
            }
            ToolButton(
                if (busy) "处理中…" else "开始处理",
                onClick = { run() },
                enabled = !busy && files.isNotEmpty()
            )
            if (busy) BusyRow("正在处理 PDF…")
            if (status.isNotEmpty()) StatusBanner(status, statusOk)
            if (status.isEmpty() && !busy) EmptyHint("选择 PDF 与操作后点击开始处理")
        }
    }

    if (showPicker) {
        ToolMultiFilePickerDialog(
            initialDir = files.firstOrNull()?.substringBeforeLast('/') ?: "/sdcard",
            onDismiss = { showPicker = false },
            onPick = { picked ->
                files = (files + picked).distinct()
                showPicker = false
            }
        )
    }
}
