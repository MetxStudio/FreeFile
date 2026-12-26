package com.freefile.tools.storage

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CompareArrows
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MergeType
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.freefile.operations.FileChangeBus
import com.freefile.tools.ToolGroup
import com.freefile.tools.host.ToolDef
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.BusyRow
import com.freefile.tools.kit.CheckRow
import com.freefile.tools.kit.EmptyHint
import com.freefile.tools.kit.Gap
import com.freefile.tools.kit.OptionRow
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.ResultPanel
import com.freefile.tools.kit.SectionCard
import com.freefile.tools.kit.StatusBanner
import com.freefile.tools.kit.SwitchRow
import com.freefile.tools.kit.ToolButton
import com.freefile.tools.kit.ToolHint
import com.freefile.tools.kit.ToolInfoRow
import com.freefile.tools.kit.ToolIo
import com.freefile.tools.kit.ToolPage
import com.freefile.tools.kit.ToolTextField
import com.freefile.tools.kit.ToolSmallButton
import com.freefile.tools.kit.ToolWorkspace
import com.freefile.tools.kit.WorkChip
import com.freefile.tools.kit.WorkEmpty
import com.freefile.tools.kit.WorkIconButton
import com.freefile.tools.kit.WorkStatus
import com.freefile.ui.editor.TextCodec
import com.freefile.vfs.EngineSelector
import com.freefile.vfs.VfsEntry
import com.freefile.vfs.joinPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.Charset
import java.security.MessageDigest

// =====================================================================================
// F08 文件夹编码转换（GBK ↔ UTF-8，内容 + 文件名）
// =====================================================================================

private val TEXT_EXTENSIONS = setOf(
    "txt", "md", "markdown", "log", "csv", "tsv", "json", "xml", "yml", "yaml", "ini",
    "conf", "properties", "html", "htm", "css", "js", "ts", "java", "kt", "kts", "py",
    "c", "h", "cpp", "hpp", "go", "rs", "php", "rb", "sh", "bat", "smali", "srt", "ass"
)

@Composable
fun EncodingToolScreen(session: ToolSession) {
    val scope = rememberCoroutineScope()
    val initialDir = session.files.firstOrNull()?.let { path ->
        if (path.contains('/')) path.substringBeforeLast('/').ifEmpty { "/" } else "/"
    } ?: "/"
    var dir by remember { mutableStateOf(initialDir) }
    var recursive by remember { mutableStateOf(true) }
    var onlyText by remember { mutableStateOf(true) }
    var transcodeContent by remember { mutableStateOf(true) }
    var fixFileName by remember { mutableStateOf(false) }
    var targetEncoding by remember { mutableStateOf("UTF-8") }
    var sourceEncoding by remember { mutableStateOf("自动检测") }
    var scanResult by remember { mutableStateOf<List<Pair<VfsEntry, String>>>(emptyList()) }
    var log by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf<Boolean?>(null) }

    fun append(line: String) {
        log = if (log.length > 12000) line else if (log.isEmpty()) line else "$log\n$line"
    }

    fun scan() {
        scope.launch {
            busy = true
            done = null
            log = ""
            val all = if (recursive) ToolIo.listFilesRecursive(dir) else ToolIo.list(dir).filter { !it.isDirectory }
            val files = all.filter { !onlyText || it.extension in TEXT_EXTENSIONS }
            val detected = ArrayList<Pair<VfsEntry, String>>(files.size)
            files.forEach { entry ->
                val prefix = runCatching { ToolIo.readPrefix(entry.path, 64 * 1024) }.getOrDefault(ByteArray(0))
                val charset = when {
                    prefix.isEmpty() -> "空文件"
                    sourceEncoding != "自动检测" -> sourceEncoding
                    else -> runCatching { TextCodec.detect(prefix).displayName }.getOrDefault("未知")
                }
                detected.add(entry to charset)
            }
            scanResult = detected
            busy = false
            if (detected.isEmpty()) done = false
        }
    }

    fun transform() {
        scope.launch {
            busy = true
            log = ""
            val target = runCatching { Charset.forName(targetEncoding) }.getOrNull()
            if (target == null) {
                append("目标编码不可用：$targetEncoding")
                busy = false
                return@launch
            }
            var ok = 0
            var renamed = 0
            var failed = 0
            val items = scanResult.ifEmpty { return@launch }
            items.forEach { (entry, _) ->
                try {
                    if (transcodeContent) {
                        val bytes = ToolIo.readBytes(entry.path)
                        val detected = if (sourceEncoding == "自动检测") TextCodec.detect(bytes)
                        else com.freefile.ui.editor.TextEncoding(
                            sourceEncoding,
                            Charset.forName(sourceEncoding),
                            ByteArray(0)
                        )
                        val text = TextCodec.decode(bytes, detected)
                        val encoded = text.toByteArray(target)
                        if (!encoded.contentEquals(bytes)) {
                            ToolIo.writeAtomic(entry.path, encoded)
                            append("转码 ${entry.name}：${detected.displayName} → $targetEncoding")
                        } else {
                            append("跳过 ${entry.name}：已是目标编码")
                        }
                        ok++
                    }
                    if (fixFileName) {
                        val fixed = repairName(entry.name)
                        if (fixed != entry.name && fixed.isNotBlank()) {
                            val newPath = joinPath(entry.path.substringBeforeLast('/'), fixed)
                            val engine = EngineSelector.select(entry.path)
                            val success = runCatching { engine.rename(entry.path, newPath) }.getOrDefault(false)
                            if (success) {
                                renamed++
                                append("重命名 ${entry.name} → $fixed")
                            }
                        }
                    }
                } catch (e: Exception) {
                    failed++
                    append("失败 ${entry.name}：${e.message}")
                }
            }
            if (transcodeContent) FileChangeBus.notify(dir)
            append("完成：转码 $ok 个，重命名 $renamed 个，失败 $failed 个")
            done = failed == 0
            busy = false
        }
    }

    ToolPage(title = "文件夹编码转换", onBack = { session.back() }) {
        ToolHint("批量把文件内容与文件名从 GBK/GB18030 等编码转为 UTF-8（或反向）。写回采用临时文件原子替换，失败不破坏原文件。")
        SectionCard(title = "范围") {
            PathInputRow(label = "文件夹", value = dir, onValueChange = { dir = it }, mode = PickerMode.DIRECTORY)
            SwitchRow("包含子目录", recursive, { recursive = it })
            SwitchRow("仅处理文本文件", onlyText, { onlyText = it }, "按扩展名过滤，避免误改二进制文件")
        }
        SectionCard(title = "转换选项") {
            CheckRow("转换文件内容", transcodeContent) { transcodeContent = it }
            CheckRow("修复乱码文件名（Latin-1 → GBK）", fixFileName) { fixFileName = it }
            OptionRow(
                "目标编码",
                listOf("UTF-8", "GBK", "GB18030", "Big5", "UTF-16LE"),
                targetEncoding
            ) { targetEncoding = it }
            OptionRow(
                "源编码",
                listOf("自动检测", "GBK", "GB18030", "UTF-8", "Big5"),
                sourceEncoding
            ) { sourceEncoding = it }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            ToolSmallButton("扫描文件", onClick = { scan() }, enabled = !busy, modifier = Modifier.weight(1f))
            ToolSmallButton("开始转换", onClick = { transform() }, enabled = !busy && scanResult.isNotEmpty(),
                modifier = Modifier.weight(1f))
        }
        if (busy) BusyRow("处理中…")
        done?.let { StatusBanner(if (it) "操作完成" else "存在失败项，请查看日志", it) }
        if (scanResult.isNotEmpty()) {
            SectionCard(title = "待处理文件（${scanResult.size}）") {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                    items(scanResult.take(500)) { (entry, charset) ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(entry.name, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(charset, style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        if (log.isNotEmpty()) {
            SectionCard(title = "日志") { ResultPanel(text = log, onCopy = { session.toast("已复制") }) }
        }
        if (scanResult.isEmpty() && !busy) EmptyHint("选择文件夹后点击「扫描文件」")
    }
}

/** 把按 Latin-1 误解码的 GBK 文件名还原。 */
private fun repairName(name: String): String {
    val bytes = name.toByteArray(Charsets.ISO_8859_1)
    val candidate = runCatching { String(bytes, Charset.forName("GBK")) }.getOrNull() ?: return name
    return if (candidate.any { it.code in 0x4E00..0x9FFF } && candidate.length <= name.length) candidate else name
}

// =====================================================================================
// F65 Shizuku 访问 Android/data
// =====================================================================================

@Composable
fun StorageAccessScreen(session: ToolSession) {
    val context = session.activity
    var refresh by remember { mutableStateOf(0) }
    val shizuku = remember(refresh) { runCatching { EngineSelector.shizukuAvailable() }.getOrDefault(false) }
    val root = remember(refresh) { runCatching { EngineSelector.rootAvailable() }.getOrDefault(false) }
    var target by remember { mutableStateOf("/sdcard/Android/data") }
    var entries by remember { mutableStateOf<List<VfsEntry>>(emptyList()) }
    androidx.compose.runtime.LaunchedEffect(refresh, target) {
        entries = runCatching { ToolIo.list(target) }.getOrDefault(emptyList())
    }

    ToolPage(title = "访问 Android/data", onBack = { session.back() }) {
        ToolHint("Android 11+ 普通应用无法直接读 Android/data。这里通过 Shizuku / Root 走系统 shell 访问，无需重新授权 SAF。")
        SectionCard(title = "权限状态") {
            ToolInfoRow("Root", if (root) "可用" else "不可用")
            ToolInfoRow("Shizuku", if (shizuku) "已就绪" else "未就绪 / 未安装")
            if (!root && !shizuku) {
                Text(
                    "当前无高权限通道，Android/data 只能看到目录名，无法读写文件。请启动 Shizuku（无线调试或 root 启动）后重试。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToolSmallButton("刷新状态", onClick = { refresh++ })
                ToolSmallButton("打开 Shizuku", onClick = {
                    val intent = context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                    if (intent != null) context.startActivity(intent)
                    else session.toast("未安装 Shizuku")
                })
                ToolSmallButton("存储设置", onClick = {
                    runCatching {
                        context.startActivity(
                            android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                                .setData(android.net.Uri.parse("package:${context.packageName}"))
                        )
                    }.onFailure { session.toast("无法打开设置") }
                })
            }
        }
        SectionCard(title = "常用受限目录") {
            listOf(
                "/sdcard/Android/data",
                "/sdcard/Android/obb",
                "/data/data",
                "/data/local/tmp"
            ).forEach { path ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(path, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    ToolSmallButton("进入", onClick = { target = path })
                }
            }
        }
        PathInputRow(label = "目标目录", value = target, onValueChange = { target = it }, mode = PickerMode.DIRECTORY)
        SectionCard(title = "目录内容（${entries.size}）") {
            if (entries.isEmpty()) {
                EmptyHint("无内容或无权访问")
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                    items(entries.take(300)) { entry ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text((if (entry.isDirectory) "📁 " else "📄 ") + entry.name,
                                style = MaterialTheme.typography.bodySmall, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(if (entry.isDirectory) "目录" else ToolIo.humanSize(entry.size),
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

// =====================================================================================
// F72 Root / Shizuku / 本地 访问模式
// =====================================================================================

@Composable
fun AccessModeScreen(session: ToolSession) {
    val context = session.activity
    var mode by remember { mutableStateOf(EngineSelector.mode.value) }
    var probeResult by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun probe() {
        scope.launch {
            busy = true
            probeResult = ""
            val rootOk = withContext(Dispatchers.IO) {
                runCatching {
                    val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "id"))
                    val ok = p.waitForCompat(3000)
                    if (!ok) { p.destroy(); "su 超时（可能等待授权）" } else p.inputStream.bufferedReader().readText().trim()
                }.getOrElse { "su 不可用：${it.message}" }
            }
            val shizukuOk = withContext(Dispatchers.IO) {
                runCatching { EngineSelector.shizukuAvailable() }.getOrDefault(false)
            }
            probeResult = "Root: $rootOk\nShizuku: ${if (shizukuOk) "已就绪" else "未就绪"}"
            busy = false
        }
    }

    ToolPage(title = "访问模式（Root / Shizuku）", onBack = { session.back() }) {
        ToolHint("选择文件系统的取权方式。自动模式：优先本地直读，受限路径再按 Root → Shizuku 顺序尝试。")
        SectionCard(title = "当前模式") {
            OptionRow(
                "模式",
                listOf("AUTO", "ROOT_FIRST", "SHIZUKU_FIRST", "LOCAL_ONLY"),
                mode.name
            ) { selected ->
                mode = runCatching { com.freefile.vfs.AccessMode.valueOf(selected) }
                    .getOrDefault(com.freefile.vfs.AccessMode.AUTO)
                EngineSelector.setMode(mode)
                EngineSelector.invalidateCache()
                session.toast("已切换为 ${mode.name}")
            }
        }
        SectionCard(title = "诊断") {
            ToolButton("检测 Root / Shizuku", onClick = { probe() }, enabled = !busy)
            if (busy) BusyRow("检测中…")
            if (probeResult.isNotEmpty()) ResultPanel(text = probeResult)
        }
        SectionCard(title = "获取权限指引") {
            Text("Root：在 Magisk / KernelSU 中授予本应用 su 权限。", style = MaterialTheme.typography.bodySmall)
            Text("Shizuku：安装 Shizuku 后通过「无线调试」或 root 启动服务，再回到本页刷新。",
                style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToolSmallButton("打开 Shizuku", onClick = {
                    val intent = context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                    if (intent != null) context.startActivity(intent) else session.toast("未安装 Shizuku")
                })
                ToolSmallButton("申请 Shizuku 权限", onClick = {
                    runCatching {
                        rikka.shizuku.Shizuku.requestPermission(0)
                    }.onFailure { session.toast("Shizuku 未运行：${it.message}") }
                })
            }
        }
    }
}

private fun Process.waitForCompat(timeoutMs: Long): Boolean {
    return try {
        val cls = Process::class.java
        val method = cls.getMethod("waitFor", Long::class.javaPrimitiveType, java.util.concurrent.TimeUnit::class.java)
        method.invoke(this, timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) as Boolean
    } catch (e: Exception) {
        waitFor() == 0
    }
}

// =====================================================================================
// F66 文件夹对比
// =====================================================================================

private enum class DiffState(val label: String) {
    SAME("相同"), ONLY_LEFT("仅左侧"), ONLY_RIGHT("仅右侧"),
    SIZE_DIFF("大小不同"), CONTENT_DIFF("内容不同")
}

private data class DiffItem(val relative: String, val state: DiffState, val leftSize: Long, val rightSize: Long)

@Composable
fun FolderCompareScreen(session: ToolSession) {
    val scope = rememberCoroutineScope()
    var left by remember { mutableStateOf(session.files.firstOrNull() ?: "") }
    var right by remember { mutableStateOf("") }
    var useHash by remember { mutableStateOf(false) }
    var ignoreSame by remember { mutableStateOf(true) }
    var items by remember { mutableStateOf<List<DiffItem>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var summary by remember { mutableStateOf("") }
    var showConfig by remember { mutableStateOf(false) }

    fun compare() {
        scope.launch {
            busy = true
            items = emptyList()
            summary = ""
            try {
                val leftFiles = ToolIo.listFilesRecursive(left)
                val rightFiles = ToolIo.listFilesRecursive(right)
                fun rel(root: String, path: String): String =
                    path.removePrefix(root.trimEnd('/') + "/")
                val leftMap = leftFiles.associateBy { rel(left, it.path) }
                val rightMap = rightFiles.associateBy { rel(right, it.path) }
                val keys = (leftMap.keys + rightMap.keys).toSortedSet()
                val result = ArrayList<DiffItem>()
                keys.forEach { key ->
                    val l = leftMap[key]
                    val r = rightMap[key]
                    when {
                        l == null && r != null -> result.add(DiffItem(key, DiffState.ONLY_RIGHT, 0, r.size))
                        l != null && r == null -> result.add(DiffItem(key, DiffState.ONLY_LEFT, l.size, 0))
                        l != null && r != null -> {
                            val state = when {
                                l.size != r.size -> DiffState.SIZE_DIFF
                                useHash && hashOf(l.path) != hashOf(r.path) -> DiffState.CONTENT_DIFF
                                else -> DiffState.SAME
                            }
                            result.add(DiffItem(key, state, l.size, r.size))
                        }
                    }
                }
                items = result
                summary = "共 ${result.size} 个条目：相同 ${result.count { it.state == DiffState.SAME }}，" +
                    "仅左 ${result.count { it.state == DiffState.ONLY_LEFT }}，" +
                    "仅右 ${result.count { it.state == DiffState.ONLY_RIGHT }}，" +
                    "大小不同 ${result.count { it.state == DiffState.SIZE_DIFF }}，" +
                    "内容不同 ${result.count { it.state == DiffState.CONTENT_DIFF }}"
            } catch (e: Exception) {
                summary = "对比失败：${e.message}"
            }
            busy = false
        }
    }

    val visible = items.filter { !ignoreSame || it.state != DiffState.SAME }
    val sameCount = items.count { it.state == DiffState.SAME }
    val leftOnly = items.count { it.state == DiffState.ONLY_LEFT }
    val rightOnly = items.count { it.state == DiffState.ONLY_RIGHT }
    val sizeDiff = items.count { it.state == DiffState.SIZE_DIFF }
    val contentDiff = items.count { it.state == DiffState.CONTENT_DIFF }

    ToolWorkspace(
        title = "文件夹对比",
        onBack = { session.back() },
        actions = {
            WorkIconButton(Icons.Rounded.Folder, "选择目录", { showConfig = true })
            WorkIconButton(
                Icons.Rounded.PlayArrow, "开始对比", { compare() },
                enabled = !busy && left.isNotBlank() && right.isNotBlank()
            )
        },
        toolbar = {
            WorkChip("开始对比", { compare() }, icon = Icons.Rounded.CompareArrows,
                enabled = !busy && left.isNotBlank() && right.isNotBlank())
            WorkChip("隐藏相同", { ignoreSame = !ignoreSame }, selected = ignoreSame)
            WorkChip("哈希校验", { useHash = !useHash }, selected = useHash)
            WorkChip("选择目录", { showConfig = true }, icon = Icons.Rounded.Folder)
            if (busy) WorkStatus("遍历目录中…", emphasis = true)
        },
        status = {
            WorkStatus("条目 ${items.size}", emphasis = items.isNotEmpty())
            WorkStatus("相同 $sameCount")
            WorkStatus("仅左 $leftOnly")
            WorkStatus("仅右 $rightOnly")
            WorkStatus("大小 $sizeDiff")
            WorkStatus("内容 $contentDiff")
            if (summary.startsWith("对比失败")) WorkStatus(summary, emphasis = true)
        }
    ) {
        if (items.isEmpty()) {
            if (busy) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    WorkStatus("正在遍历目录…", emphasis = true)
                }
            } else {
                WorkEmpty(
                    icon = Icons.Rounded.CompareArrows,
                    title = "选择两个目录开始对比",
                    hint = "按相对路径比对：仅一侧存在、大小不同、内容不同",
                    actionText = "选择目录",
                    onAction = { showConfig = true }
                )
            }
        } else if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                WorkStatus("两个目录内容一致", emphasis = true)
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        ToolIo.fileName(left),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        ToolIo.fileName(right),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    items(visible.take(3000)) { item ->
                        val color = when (item.state) {
                            DiffState.SAME -> MaterialTheme.colorScheme.onSurfaceVariant
                            DiffState.CONTENT_DIFF, DiffState.SIZE_DIFF -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.primary
                        }
                        Column(
                            modifier = Modifier.fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(
                                item.relative,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${item.state.label} · 左 ${ToolIo.humanSize(item.leftSize)} / 右 ${ToolIo.humanSize(item.rightSize)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = color
                            )
                        }
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                        )
                    }
                }
            }
        }
    }

    if (showConfig) {
        AlertDialog(
            onDismissRequest = { showConfig = false },
            title = { Text("对比目录") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PathInputRow("左侧目录", left, { left = it }, mode = PickerMode.DIRECTORY)
                    PathInputRow("右侧目录", right, { right = it }, mode = PickerMode.DIRECTORY)
                    SwitchRow("内容哈希比对", useHash, { useHash = it }, "对大小相同的文件做 MD5 校验，较慢")
                    SwitchRow("隐藏相同项", ignoreSame, { ignoreSame = it })
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showConfig = false
                    compare()
                }) { Text("对比") }
            },
            dismissButton = {
                TextButton(onClick = { showConfig = false }) { Text("取消") }
            }
        )
    }
}

private suspend fun hashOf(path: String): String = withContext(Dispatchers.IO) {
    val digest = MessageDigest.getInstance("MD5")
    runCatching {
        ToolIo.openInput(path).use { input ->
            val buf = ByteArray(128 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                digest.update(buf, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrDefault("")
}

// =====================================================================================
// F68 文本批量合并
// =====================================================================================

@Composable
fun TextMergeScreen(session: ToolSession) {
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf(session.files) }
    var output by remember {
        mutableStateOf(
            session.files.firstOrNull()?.let { ToolIo.siblingPath(it, "_merged") }
                ?: "/sdcard/merged.txt"
        )
    }
    var separator by remember { mutableStateOf("空行") }
    var addSourceName by remember { mutableStateOf(true) }
    var encoding by remember { mutableStateOf("UTF-8") }
    var log by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var showPicker by remember { mutableStateOf(false) }
    var showOutputPicker by remember { mutableStateOf(false) }

    fun merge() {
        scope.launch {
            busy = true
            log = ""
            try {
                val sep = when (separator) {
                    "换行" -> "\n"
                    "双换行" -> "\n\n"
                    "空行" -> "\n\n"
                    "分隔线" -> "\n\n---\n\n"
                    "无" -> ""
                    else -> "\n"
                }
                val charset = runCatching { Charset.forName(encoding) }.getOrDefault(Charsets.UTF_8)
                val engine = EngineSelector.select(output)
                engine.openOutputStream(output).use { out ->
                    files.forEachIndexed { index, path ->
                        val (text, detected) = ToolIo.readText(path)
                        if (index > 0 || addSourceName) out.write(sep.toByteArray(charset))
                        if (addSourceName) {
                            out.write("===== ${ToolIo.fileName(path)} (${detected.displayName}) =====\n".toByteArray(charset))
                        }
                        out.write(text.toByteArray(charset))
                    }
                    out.flush()
                }
                log = "合并完成：${files.size} 个文件 → $output（${encoding}）"
                FileChangeBus.notify(output.substringBeforeLast('/'))
                session.toast("合并完成")
            } catch (e: Exception) {
                log = "合并失败：${e.message}"
            }
            busy = false
        }
    }

    ToolWorkspace(
        title = "文本合并",
        onBack = { session.back() },
        actions = {
            WorkIconButton(Icons.Rounded.Folder, "添加文件", { showPicker = true }, enabled = !busy)
            WorkIconButton(
                Icons.Rounded.PlayArrow, "开始合并", { merge() },
                enabled = !busy && files.isNotEmpty() && output.isNotBlank()
            )
        },
        toolbar = {
            WorkChip("开始合并", { merge() }, icon = Icons.Rounded.MergeType,
                enabled = !busy && files.isNotEmpty() && output.isNotBlank())
            WorkChip("添加文件", { showPicker = true }, icon = Icons.Rounded.Folder)
            listOf("换行", "双换行", "分隔线", "无").forEach { item ->
                WorkChip(item, { separator = item }, selected = separator == item)
            }
            if (busy) WorkStatus("合并中…", emphasis = true)
        },
        status = {
            WorkStatus("源 ${files.size} 个", emphasis = files.isNotEmpty())
            WorkStatus("分隔 $separator")
            WorkStatus(encoding)
            WorkStatus(ToolIo.fileName(output).ifEmpty { "未设置输出" })
            if (log.isNotEmpty()) WorkStatus(log, emphasis = log.startsWith("合并失败"))
        }
    ) {
        Column(Modifier.fillMaxSize()) {
            if (files.isEmpty()) {
                WorkEmpty(
                    icon = Icons.Rounded.MergeType,
                    title = "添加待合并的文本文件",
                    hint = "按列表顺序流式追加，自动识别各文件编码",
                    actionText = "添加文件",
                    onAction = { showPicker = true }
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    itemsIndexed(files) { index, path ->
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "${index + 1}",
                                modifier = Modifier.width(26.dp),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                ToolIo.fileName(path),
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            WorkChip("↑", {
                                if (index > 0) {
                                    files = files.toMutableList().also { it.add(index - 1, it.removeAt(index)) }
                                }
                            }, enabled = index > 0)
                            Spacer(Modifier.width(4.dp))
                            WorkChip("↓", {
                                if (index < files.lastIndex) {
                                    files = files.toMutableList().also { it.add(index + 1, it.removeAt(index)) }
                                }
                            }, enabled = index < files.lastIndex)
                            Spacer(Modifier.width(4.dp))
                            WorkChip("移除", {
                                files = files.toMutableList().also { it.removeAt(index) }
                            })
                        }
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("UTF-8", "GBK", "UTF-16LE").forEach { item ->
                            WorkChip(item, { encoding = item }, selected = encoding == item)
                        }
                        WorkChip(
                            if (addSourceName) "带文件名标记" else "不带标记",
                            { addSourceName = !addSourceName },
                            selected = addSourceName
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ToolTextField(output, { output = it }, "输出文件", modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(6.dp))
                        WorkChip("浏览", { showOutputPicker = true })
                    }
                    ToolButton(
                        if (busy) "合并中…" else "开始合并",
                        onClick = { merge() },
                        enabled = !busy && output.isNotBlank()
                    )
                }
            }
        }
    }

    if (showPicker) {
        com.freefile.tools.kit.ToolMultiFilePickerDialog(
            initialDir = files.firstOrNull()?.substringBeforeLast('/') ?: "/",
            onDismiss = { showPicker = false },
            onPick = { picked ->
                files = (files + picked).distinct()
                showPicker = false
            }
        )
    }
    if (showOutputPicker) {
        com.freefile.tools.kit.ToolFilePickerDialog(
            initialDir = output.substringBeforeLast('/').ifEmpty { "/" },
            mode = com.freefile.tools.kit.PickerMode.DIRECTORY,
            onDismiss = { showOutputPicker = false },
            onPick = { dir ->
                output = joinPath(dir, ToolIo.fileName(output).ifBlank { "merged.txt" })
                showOutputPicker = false
            }
        )
    }
}

// =====================================================================================
// 注册表
// =====================================================================================

val storageTools: List<ToolDef> = listOf(
    ToolDef(
        id = "encoding_tool",
        name = "文件夹编码转换",
        description = "GBK/UTF-8 批量转码与乱码文件名修复",
        group = ToolGroup.BUILT_IN,
        icon = Icons.Rounded.Storage
    ) { session -> EncodingToolScreen(session) },
    ToolDef(
        id = "storage_access",
        name = "访问 Android/data",
        description = "通过 Shizuku/Root 读写受限目录",
        group = ToolGroup.DEVICE,
        icon = Icons.Rounded.Folder
    ) { session -> StorageAccessScreen(session) },
    ToolDef(
        id = "access_mode",
        name = "访问模式（Root/Shizuku）",
        description = "切换取权方式并诊断 su/Shizuku 状态",
        group = ToolGroup.DEVICE,
        icon = Icons.Rounded.Security
    ) { session -> AccessModeScreen(session) },
    ToolDef(
        id = "folder_compare",
        name = "文件夹对比",
        description = "双目录差异对比（可选哈希）",
        group = ToolGroup.BUILT_IN,
        icon = Icons.Rounded.CompareArrows
    ) { session -> FolderCompareScreen(session) },
    ToolDef(
        id = "text_merge",
        name = "文本批量合并",
        description = "多文本按序合并为一个文件",
        group = ToolGroup.BUILT_IN,
        icon = Icons.Rounded.MergeType
    ) { session -> TextMergeScreen(session) }
)
