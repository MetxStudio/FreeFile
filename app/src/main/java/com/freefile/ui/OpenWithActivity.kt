package com.freefile.ui

import android.content.ActivityNotFoundException
import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DataObject
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.QrCode
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.freefile.R
import com.freefile.operations.FileChangeBus
import com.freefile.operations.TransferManager
import com.freefile.security.FileCrypto
import com.freefile.tools.host.ToolHostActivity
import com.freefile.tools.unzip.CompressionEngine
import com.freefile.tools.richeditor.RichEditorActivity
import com.freefile.tools.virtualbox.MainActivity as VirtualBoxMainActivity
import com.freefile.ui.dialogs.CompressDialog
import com.freefile.ui.dialogs.ConfirmExtractDialog
import com.freefile.ui.theme.FreeFileTheme
import com.freefile.util.FileOpener
import com.freefile.util.Format
import com.freefile.vfs.ArchiveEngine
import com.freefile.vfs.VfsEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.pm.PackageManager
import java.io.File

/**
 * 接收到的文件/文件夹条目（可能来自外部 Intent 的 content:// URI 或内部路径）。
 */
private data class ReceivedFile(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val size: Long,
    val typeLabel: String
)

/**
 * 打开方式 Activity：单击文件时弹出，集中承载「打开方式」与「内置功能打开」。
 *
 * 支持的 Intent 来源：
 *  - 内部：[EXTRA_FILE_PATH] / [EXTRA_FILE_PATHS]（String 路径列表）
 *  - 外部：ACTION_VIEW(data) / ACTION_SEND(EXTRA_STREAM) /
 *          ACTION_SEND_MULTIPLE(EXTRA_STREAM) / ClipData
 *
 * 结果回传（兼容旧版「解压此压缩包」回传主页）：
 *  - [EXTRA_EXTRACT_PATH] : String
 *  - [EXTRA_DELETED_PATHS] : ArrayList<String>
 */
class OpenWithActivity : AppCompatActivity() {

    private var receivedFiles: List<ReceivedFile> = emptyList()

    // 加解密进度状态（驱动 Compose 覆盖层）；只能在主线程更新
    private var cryptoState by mutableStateOf<CryptoState>(CryptoState.Idle)

    // 必须在 onCreate 中（STARTED 之前）注册，否则 RESUMED 后注册会抛 IllegalStateException
    private val mediaLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == RESULT_OK) {
            val deleted = res.data?.getStringArrayListExtra(
                com.freefile.ui.media.MediaViewerActivity.EXTRA_DELETED_PATHS
            )
            if (!deleted.isNullOrEmpty()) {
                setResult(RESULT_OK, Intent().putStringArrayListExtra(EXTRA_DELETED_PATHS, deleted))
            }
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 状态栏与蓝色导航栏保持一致，浅色图标保证对比度
        window.statusBarColor = 0xFF1565C0.toInt()

        // ① 解析所有传入的 URI / 路径
        val uris = collectIncomingUris(intent)
        val pathsFromExtras = intent.getStringArrayListExtra(EXTRA_FILE_PATHS)
            ?: listOfNotNull(intent.getStringExtra(EXTRA_FILE_PATH))

        lifecycleScope.launch {
            val resolved = resolveReceivedFiles(uris, pathsFromExtras)
            if (resolved.isEmpty()) {
                Toast.makeText(
                    this@OpenWithActivity,
                    getString(R.string.open_with_no_files),
                    Toast.LENGTH_SHORT
                ).show()
                finish()
                return@launch
            }
            receivedFiles = resolved
            render(resolved)
        }
    }

    /** 从 Intent 中收集所有可能的 URI。 */
    private fun collectIncomingUris(intent: Intent): List<Uri> {
        val result = mutableListOf<Uri>()
        // ACTION_SEND_MULTIPLE
        intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { result.addAll(it) }
        // ACTION_SEND / ACTION_VIEW 单 URI
        intent.data?.let { result.add(it) }
        // ClipData（API 16+，部分分享场景通过 clipData 传递）
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i).uri?.let { result.add(it) }
            }
        }
        // 去重并保留顺序
        return result.distinct()
    }

    /** 将 URI 与内部路径统一解析为本地可访问的 ReceivedFile 列表。 */
    private suspend fun resolveReceivedFiles(
        uris: List<Uri>,
        paths: List<String>
    ): List<ReceivedFile> = withContext(Dispatchers.IO) {
        val list = mutableListOf<ReceivedFile>()

        // 1) 内部传入的路径（file scheme 或绝对路径）
        for (p in paths) {
            val f = File(p)
            if (f.exists()) {
                list.add(f.toReceived())
            }
        }

        // 2) 外部 URI
        for (uri in uris) {
            // 取持久化权限（若发送方授予了 PERSISTABLE 权限）
            try {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                contentResolver.takePersistableUriPermission(uri, flags)
            } catch (_: SecurityException) {
                // 非持久化权限，忽略
            } catch (_: Exception) {
            }

            when (uri.scheme?.lowercase()) {
                "file" -> {
                    val f = File(uri.path ?: continue)
                    if (f.exists()) list.add(f.toReceived())
                }
                "content" -> {
                    val resolved = resolveContentUri(uri)
                    if (resolved != null) list.add(resolved)
                }
                else -> {
                    // 未知 scheme，尝试当作路径处理
                    val f = File(uri.toString())
                    if (f.exists()) list.add(f.toReceived())
                }
            }
        }
        list.distinctBy { it.path }
    }

    /** 把 content:// URI 解析为本地文件：优先取真实路径，失败则复制到缓存。 */
    private fun resolveContentUri(uri: Uri): ReceivedFile? {
        // 尝试直接从 path 获取（部分 file provider 的 path 段即为真实路径）
        val direct = uri.path?.let { File(it) }
        if (direct != null && direct.exists()) return direct.toReceived()

        val requestedName = queryDisplayName(uri) ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "file"
        val name = File(requestedName).name.ifBlank { "file" }
        // 复制到缓存目录，供压缩/解压/打开使用
        val cacheDir = File(cacheDir, "incoming").apply { mkdirs() }
        val target = File(cacheDir, name).let { candidate ->
            if (!candidate.exists()) candidate
            else File(cacheDir, buildString {
                append(candidate.nameWithoutExtension)
                append('_')
                append(System.currentTimeMillis())
                if (candidate.extension.isNotBlank()) append('.').append(candidate.extension)
            })
        }
        return try {
            contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { input.copyTo(it) }
            }
            target.toReceived()
        } catch (e: Exception) {
            null
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun File.toReceived(): ReceivedFile {
        val isDir = isDirectory
        val ext = extension.lowercase()
        val typeLabel = when {
            isDir -> getString(R.string.open_with_type_folder)
            ArchiveEngine.isArchiveFile(name) -> getString(R.string.open_with_type_archive)
            ext.isNotEmpty() -> ext.uppercase()
            else -> getString(R.string.open_with_type_file)
        }
        return ReceivedFile(
            path = absolutePath,
            name = name,
            isDirectory = isDir,
            size = if (isDir) 0L else length(),
            typeLabel = typeLabel
        )
    }

    private fun render(files: List<ReceivedFile>) {
        val first = files.first()
        val entry = VfsEntry(path = first.path, name = first.name, isDirectory = first.isDirectory,
            size = first.size)
        val isArchive = ArchiveEngine.isArchiveFile(entry.name) && !entry.isDirectory
        val anyArchive = files.any { !it.isDirectory && ArchiveEngine.isArchiveFile(it.name) }
        val isApk = entry.extension.equals("apk", ignoreCase = true) && !entry.isDirectory
        val isText = FileOpener.isTextFile(entry) ||
            entry.extension in setOf("xml", "properties", "ini", "conf", "smali", "yml", "yaml")
        val isMedia = com.freefile.ui.media.MediaItem.isMedia(entry.extension) && !entry.isDirectory
        val isPdf = entry.extension.equals("pdf", ignoreCase = true) && !entry.isDirectory
        val isHtml = (entry.extension.equals("html", ignoreCase = true) ||
            entry.extension.equals("htm", ignoreCase = true) ||
            entry.extension.equals("mhtml", ignoreCase = true) ||
            entry.extension.equals("xhtml", ignoreCase = true)) && !entry.isDirectory
        val isDocx = entry.extension.equals("docx", ignoreCase = true) && !entry.isDirectory
        // 内置文本编辑器：仅单个本地文本文件
        val isPlainText = !entry.isDirectory && files.size == 1 && isText
        // 点九编辑器：单个编辑，多选时保留列表用于批量转换/导出
        val isImageForNinePatch = files.isNotEmpty() && files.all {
            !it.isDirectory && (it.name.endsWith(".9.png", ignoreCase = true) ||
                it.name.endsWith(".png", ignoreCase = true))
        }
        val scope = lifecycleScope
        fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

        fun startMediaViewer(paths: List<String>, initialIndex: Int, shareAll: Boolean = false) {
            mediaLauncher.launch(
                Intent(this, com.freefile.ui.media.MediaViewerActivity::class.java)
                    .putStringArrayListExtra(
                        com.freefile.ui.media.MediaViewerActivity.EXTRA_FILE_PATHS,
                        ArrayList(paths)
                    )
                    .putExtra(
                        com.freefile.ui.media.MediaViewerActivity.EXTRA_INITIAL_INDEX,
                        initialIndex
                    )
                    .putExtra(
                        com.freefile.ui.media.MediaViewerActivity.EXTRA_SHARE_ALL,
                        shareAll
                    )
            )
        }

        /**
         * 同目录下的媒体文件（按名称排序），用于单文件打开时构建可切换的播放列表。
         * 远程路径（remote://）与压缩包内部路径（含 "#/") 无法直接列目录，返回空。
         */
        fun siblingMediaPaths(path: String): List<String> {
            if (path.startsWith("remote://") || path.contains("#/")) return emptyList()
            val dir = java.io.File(path).parentFile ?: return emptyList()
            return dir.listFiles()
                ?.filter {
                    // 只按扩展名过滤，不对每个文件做 isFile/stat，避免大目录卡顿
                    com.freefile.ui.media.MediaItem.isMedia(it.extension)
                }
                ?.sortedBy { it.name.lowercase() }
                ?.map { it.absolutePath }
                .orEmpty()
        }

        fun launchMediaViewer() {
            val selected = files.map { it.path }
            // 多选：直接用所选文件；初始页对齐用户点击的那一项
            if (selected.size > 1) {
                startMediaViewer(selected, selected.indexOf(first.path).coerceAtLeast(0), shareAll = true)
                return
            }
            // 单选：后台补全同目录媒体文件，否则只有 1 页、无法左右切换
            scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val paths = siblingMediaPaths(first.path).ifEmpty { listOf(first.path) }
                val index = paths.indexOf(first.path).coerceAtLeast(0)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    startMediaViewer(paths, index)
                }
            }
        }

        fun launchPdfViewer() {
            startActivity(
                Intent(this, com.freefile.tools.pdfviewer.PdfViewerActivity::class.java)
                    .putExtra(com.freefile.tools.pdfviewer.PdfViewerActivity.EXTRA_PDF_PATH, first.path)
            )
            finish()
        }

        fun launchWebViewer() {
            startActivity(
                Intent(this, com.freefile.tools.web.WebViewerActivity::class.java)
                    .putExtra(com.freefile.tools.web.WebViewerActivity.EXTRA_PATH, first.path)
            )
            finish()
        }

        fun launchDocxViewer() {
            startActivity(
                Intent(this, com.freefile.tools.web.WebViewerActivity::class.java)
                    .putExtra(com.freefile.tools.web.WebViewerActivity.EXTRA_DOCX_PATH, first.path)
            )
            finish()
        }

        // 内置文本编辑器（sora-editor）
        fun launchBuiltinTextEditor() {
            startActivity(
                Intent(this, com.freefile.ui.TextEditorActivity::class.java)
                    .putExtra(com.freefile.ui.TextEditorActivity.EXTRA_FILE_PATH, first.path)
            )
            finish()
        }

        // 点九编辑器
        fun launchDotNineEditor() {
            startActivity(
                Intent(this, com.freefile.tools.dotnine.DotNineEditorActivity::class.java)
                    .putExtra(
                        com.freefile.tools.dotnine.DotNineEditorActivity.EXTRA_FILE_PATH,
                        first.path
                    )
                    .putStringArrayListExtra(
                        com.freefile.tools.dotnine.DotNineEditorActivity.EXTRA_FILE_PATHS,
                        ArrayList(files.map { it.path })
                    )
            )
            finish()
        }

        // 非 APK 工具统一宿主：按 tool_id 打开对应工具页，并把当前文件带过去
        fun launchTool(toolId: String) {
            startActivity(
                Intent(this, ToolHostActivity::class.java)
                    .putExtra(ToolHostActivity.EXTRA_TOOL_ID, toolId)
                    .putStringArrayListExtra(
                        ToolHostActivity.EXTRA_FILE_PATHS,
                        ArrayList(files.map { it.path })
                    )
            )
            finish()
        }

        // 压缩：直接入队 TransferManager，完成后 finish 回主页看进度卡
        fun doCompress(destination: String, format: CompressionEngine.Format,
                       level: CompressionEngine.Level, splitMb: Long) {
            val entries = files.map { VfsEntry(path = it.path, name = it.name, isDirectory = it.isDirectory) }
            val options = CompressionEngine.Options(
                format = format, level = level, splitMb = splitMb
            )
            TransferManager.enqueueCompress(entries, destination, options) { ok, msg ->
                runOnUiThread {
                    if (ok) {
                        toast(getString(R.string.msg_compress_done))
                        FileChangeBus.notify(java.io.File(destination).parent ?: destination)
                    } else toast(msg)
                }
            }
            finish()
        }

        // 解压：对所有压缩包入队
        fun doExtract(targetDir: String) {
            val archives = files.filter { !it.isDirectory && ArchiveEngine.isArchiveFile(it.name) }
            archives.forEach { arc ->
                TransferManager.enqueueExtract(arc.path, targetDir) { ok, msg ->
                    runOnUiThread {
                        if (ok) {
                            toast(getString(R.string.msg_extract_done))
                            FileChangeBus.notify(targetDir)
                        } else toast(msg)
                    }
                }
            }
            finish()
        }

        // 加密单个文件：后台执行，进度通过 cryptoState 驱动 UI
        fun doEncrypt(password: String, deleteSource: Boolean) {
            val target = files.firstOrNull { !it.isDirectory } ?: run {
                toast(getString(R.string.crypto_no_file)); return
            }
            val input = File(target.path)
            val output = FileCrypto.encryptedOutputFor(input)
            if (output.exists()) {
                toast(getString(R.string.crypto_output_exists, output.name)); return
            }
            val pwd = password.toCharArray()
            cryptoState = CryptoState.Running(0, isEncrypt = true)
            scope.launch(Dispatchers.IO) {
                try {
                    var lastPercent = -1
                    FileCrypto.encrypt(input, output, pwd) { p ->
                        // 仅在百分比变化时切到主线程更新，避免大量回调淹没 UI
                        if (p != lastPercent) {
                            lastPercent = p
                            runOnUiThread { cryptoState = CryptoState.Running(p, true) }
                        }
                    }
                    if (deleteSource) {
                        val deleted = try { input.delete() } catch (_: Exception) { false }
                        if (!deleted) {
                            runOnUiThread { toast(getString(R.string.crypto_delete_source_failed)) }
                        }
                    }
                    runOnUiThread {
                        cryptoState = CryptoState.Idle
                        toast(getString(R.string.crypto_encrypt_done, output.name))
                        FileChangeBus.notify(output.parent ?: input.parent ?: "")
                        finish()
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        cryptoState = CryptoState.Idle
                        toast(e.message ?: getString(R.string.crypto_encrypt_failed))
                    }
                } finally {
                    java.util.Arrays.fill(pwd, ' ')
                }
            }
        }

        // 解密单个 .cry 文件：后台执行，输出到源文件所在目录
        fun doDecrypt(password: String) {
            val target = files.firstOrNull { FileCrypto.isEncryptedFile(it.name) } ?: run {
                toast(getString(R.string.crypto_no_cry_file)); return
            }
            val input = File(target.path)
            val outputDir = input.parentFile ?: File(files.first().path).parentFile ?: return
            val pwd = password.toCharArray()
            cryptoState = CryptoState.Running(0, isEncrypt = false)
            scope.launch(Dispatchers.IO) {
                try {
                    var lastPercent = -1
                    val out = FileCrypto.decrypt(input, outputDir, pwd) { p ->
                        if (p != lastPercent) {
                            lastPercent = p
                            runOnUiThread { cryptoState = CryptoState.Running(p, false) }
                        }
                    }
                    runOnUiThread {
                        cryptoState = CryptoState.Idle
                        toast(getString(R.string.crypto_decrypt_done, out.name))
                        FileChangeBus.notify(outputDir.absolutePath)
                        finish()
                    }
                } catch (e: FileCrypto.CryptoException) {
                    runOnUiThread {
                        cryptoState = CryptoState.Idle
                        toast(getString(R.string.crypto_wrong_password))
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        cryptoState = CryptoState.Idle
                        toast(e.message ?: getString(R.string.crypto_decrypt_failed))
                    }
                } finally {
                    java.util.Arrays.fill(pwd, ' ')
                }
            }
        }

        // 默认压缩目标路径
        fun defaultCompressDestination(): String {
            val firstPath = first.path
            val parent = firstPath.substringBeforeLast('/').ifEmpty { "/" }
            val baseName = if (first.isDirectory) first.name else first.name.substringBeforeLast('.')
            return "$parent/$baseName.zip"
        }

        // 默认解压目标路径
        fun defaultExtractDir(archivePath: String): String {
            val name = archivePath.substringAfterLast('/')
            val lower = name.lowercase()
            val base = when {
                lower.endsWith(".tar.gz") -> name.dropLast(7)
                lower.endsWith(".tar.bz2") -> name.dropLast(8)
                lower.endsWith(".tar.xz") -> name.dropLast(7)
                else -> name.substringBeforeLast('.')
            }.ifEmpty { name }
            val parent = archivePath.substringBeforeLast('/').ifEmpty { "/" }
            return if (parent == "/") "/$base" else "$parent/$base"
        }

        setContent {
            FreeFileTheme {
                OpenWithScreen(
                    files = files,
                    entry = entry,
                    isArchive = isArchive,
                    anyArchive = anyArchive,
                    isApk = isApk,
                    isMedia = isMedia,
                    isPdf = isPdf,
                    isHtml = isHtml,
                    isDocx = isDocx,
                    isPlainText = isPlainText,
                    isImageForNinePatch = isImageForNinePatch,
                    defaultCompressDestination = defaultCompressDestination(),
                    defaultExtractDir = defaultExtractDir(first.path),
                    onShare = {
                        scope.launch {
                            val entries = files.map {
                                VfsEntry(path = it.path, name = it.name, isDirectory = it.isDirectory)
                            }
                            FileOpener.shareFiles(this@OpenWithActivity, entries, ::toast)
                            finish()
                        }
                    },
                    onOpenWithMime = {
                        scope.launch {
                            files.forEach {
                                val e = VfsEntry(path = it.path, name = it.name, isDirectory = it.isDirectory)
                                FileOpener.openWithMime(this@OpenWithActivity, e, ::toast)
                            }
                            finish()
                        }
                    },
                    onTextEditor = {
                        if (!isText) toast(getString(R.string.msg_open_non_local))
                        val acodePackage = "com.foxdebug.acode"
                        val isAcodeInstalled = try {
                            packageManager.getPackageInfo(acodePackage, 0); true
                        } catch (e: PackageManager.NameNotFoundException) { false }
                        if (isAcodeInstalled) {
                            val file = File(entry.path)
                            val fileUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
                            val mimeType = when (file.extension.lowercase()) {
                                "txt" -> "text/plain"; "js" -> "application/javascript"
                                "html", "htm" -> "text/html"; "css" -> "text/css"
                                "json" -> "application/json"; "xml" -> "text/xml"
                                "py" -> "text/x-python"; "java" -> "text/x-java"
                                "kt", "kts" -> "text/x-kotlin"; "md" -> "text/markdown"
                                "log" -> "text/plain"; else -> "*/*"
                            }
                            val intent = Intent(Intent.ACTION_EDIT).apply {
                                setDataAndType(fileUri, mimeType)
                                setPackage(acodePackage)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                            }
                            try {
                                startActivity(intent)
                            } catch (e: ActivityNotFoundException) {
                                val fallback = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(fileUri, mimeType); setPackage(acodePackage)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                                }
                                try { startActivity(fallback) }
                                catch (e2: ActivityNotFoundException) {
                                    toast(getString(R.string.msg_acode_not_found))
                                    startActivity(Intent(this, ToolTrayActivity::class.java))
                                }
                            }
                        } else {
                            toast("Please install Acode")
                            startActivity(Intent(this, ToolTrayActivity::class.java))
                        }
                        finish()
                    },
                    onToolTray = {
                        startActivity(Intent(this, ToolTrayActivity::class.java)
                            .putStringArrayListExtra(ToolTrayActivity.EXTRA_PENDING_FILE_PATHS,
                                ArrayList(files.map { it.path })))
                        finish()
                    },
                    onTerminal = {
                        startActivity(Intent(this, TerminalActivity::class.java)
                            .putStringArrayListExtra(TerminalActivity.EXTRA_INITIAL_PATHS,
                                ArrayList(files.map { it.path })))
                        finish()
                    },
                    onExtract = { /* handled by dialog in composable */ },
                    onVirtualBox = {
                        startActivity(Intent(this, VirtualBoxMainActivity::class.java)
                            .putExtra(VirtualBoxMainActivity.EXTRA_APK_PATH, entry.path))
                        finish()
                    },
                    onMediaViewer = { launchMediaViewer() },
                    onPdfViewer = { launchPdfViewer() },
                    onWebViewer = { launchWebViewer() },
                    onDocxViewer = { launchDocxViewer() },
                    onBuiltinTextEditor = { launchBuiltinTextEditor() },
                    onDotNineEditor = { launchDotNineEditor() },
                    onOpenTool = { toolId -> launchTool(toolId) },
                    onCompressConfirmed = { dest, fmt, lvl, split -> doCompress(dest, fmt, lvl, split) },
                    onExtractConfirmed = { dir -> doExtract(dir) },
                    cryptoState = cryptoState,
                    onEncryptConfirmed = { pwd, del -> doEncrypt(pwd, del) },
                    onDecryptConfirmed = { pwd -> doDecrypt(pwd) }
                )
            }
        }
    }

    companion object {
        const val EXTRA_FILE_PATH = "file_path"
        const val EXTRA_FILE_PATHS = "file_paths"
        const val EXTRA_EXTRACT_PATH = "extract_path"
        const val EXTRA_DELETED_PATHS = "deleted_paths"
    }
}

private enum class PendingDialog { None, Compress, Extract, Encrypt, Decrypt }

private enum class OpenActionGroup(val label: String) {
    COMMON("常用操作"), VIEW("查看与编辑"), TRANSFORM("转换与处理"), SYSTEM("系统与扩展")
}

private data class OpenAction(
    val id: String,
    val group: OpenActionGroup,
    val icon: ImageVector,
    val title: String,
    val subtitle: String,
    val enabled: Boolean = true,
    val disabledReason: String? = null,
    val onClick: () -> Unit
)

/** 加解密任务的 UI 状态，驱动进度覆盖层。 */
private sealed class CryptoState {
    object Idle : CryptoState()
    data class Running(val percent: Int, val isEncrypt: Boolean) : CryptoState()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OpenWithScreen(
    files: List<ReceivedFile>, entry: VfsEntry, isArchive: Boolean, anyArchive: Boolean,
    isApk: Boolean, isMedia: Boolean, isPdf: Boolean, isHtml: Boolean, isDocx: Boolean,
    isPlainText: Boolean, isImageForNinePatch: Boolean, defaultCompressDestination: String,
    defaultExtractDir: String, onShare: () -> Unit, onOpenWithMime: () -> Unit,
    onTextEditor: () -> Unit, onToolTray: () -> Unit, onTerminal: () -> Unit,
    onExtract: () -> Unit, onVirtualBox: () -> Unit, onMediaViewer: () -> Unit,
    onPdfViewer: () -> Unit, onWebViewer: () -> Unit, onDocxViewer: () -> Unit,
    onBuiltinTextEditor: () -> Unit, onDotNineEditor: () -> Unit,
    onOpenTool: (toolId: String) -> Unit,
    onCompressConfirmed: (String, CompressionEngine.Format, CompressionEngine.Level, Long) -> Unit,
    onExtractConfirmed: (String) -> Unit, cryptoState: CryptoState,
    onEncryptConfirmed: (String, Boolean) -> Unit, onDecryptConfirmed: (String) -> Unit
) {
    var pending by remember { mutableStateOf(PendingDialog.None) }
    var query by remember { mutableStateOf("") }
    var selectedGroup by remember { mutableStateOf<OpenActionGroup?>(null) }
    val listState = rememberLazyListState()
    val singleFile = files.size == 1 && !entry.isDirectory
    val extension = entry.name.substringAfterLast('.', "").lowercase()
    val isMarkdown = singleFile && extension in setOf("md", "markdown")
    val isJson = singleFile && extension == "json"
    val isXml = singleFile && extension == "xml"
    val isSvg = singleFile && extension == "svg"
    val isFont = singleFile && extension in setOf("ttf", "otf", "ttc")
    val isOfd = singleFile && extension == "ofd"
    val isOffice = singleFile && extension in setOf("docx", "docm", "xlsx", "xlsm", "pptx", "pptm")
    val isDb = singleFile && extension in setOf("db", "sqlite", "sqlite3")
    val isElf = singleFile && (extension in setOf("so", "elf") || entry.name.contains(".so."))
    val isImage = singleFile && extension in setOf("png", "jpg", "jpeg", "webp", "bmp", "gif")
    val anyDir = files.any { it.isDirectory }
    val multiFiles = files.size >= 2 && files.none { it.isDirectory }
    val multiDirs = files.count { it.isDirectory } >= 2
    val context = LocalContext.current
    val defaultStore = remember { DefaultOpenStore(context) }
    var defaultActionId by remember(extension) { mutableStateOf(defaultStore.get(extension)) }
    val actions = buildList {
        add(OpenAction("share", OpenActionGroup.COMMON, Icons.Rounded.Share, "分享文件", "通过系统分享面板发送所选文件", onClick = onShare))
        add(OpenAction("mime", OpenActionGroup.COMMON, Icons.Rounded.Apps, "选择外部应用打开", "按 MIME 类型交给其他应用处理", onClick = onOpenWithMime))
        add(OpenAction("compress", OpenActionGroup.TRANSFORM, Icons.Rounded.Archive, "压缩", "ZIP、7Z、TAR、GZ、XZ 等格式", onClick = { pending = PendingDialog.Compress }))
        add(OpenAction("extract", OpenActionGroup.TRANSFORM, Icons.Rounded.Archive, "解压", "将压缩包释放到指定目录", anyArchive, "当前选择中没有压缩包", { pending = PendingDialog.Extract }))
        add(OpenAction("encrypt", OpenActionGroup.TRANSFORM, Icons.Rounded.Lock, "文件加密", "使用本地密码生成 .cry 文件", files.any { !it.isDirectory && !FileCrypto.isEncryptedFile(it.name) }, "仅支持未加密的文件", { pending = PendingDialog.Encrypt }))
        add(OpenAction("decrypt", OpenActionGroup.TRANSFORM, Icons.Rounded.LockOpen, "文件解密", "解密当前选择中的 .cry 文件", files.any { FileCrypto.isEncryptedFile(it.name) }, "当前选择中没有 .cry 文件", { pending = PendingDialog.Decrypt }))
        add(OpenAction("external_edit", OpenActionGroup.VIEW, Icons.Rounded.Edit, "用外部编辑器打开", "优先调用 Acode 等已安装的编辑器", singleFile, "一次只能编辑一个文件", onTextEditor))
        add(OpenAction("builtin_edit", OpenActionGroup.VIEW, Icons.Rounded.Description, "内置代码编辑器", "支持文本、XML、JSON、Smali 和 Markdown", isPlainText, "请选择一个文本文件", onBuiltinTextEditor))
        add(OpenAction("media", OpenActionGroup.VIEW, Icons.Rounded.PlayCircle, "媒体查看器", "图片、音频和视频，支持同目录浏览", isMedia, "请选择图片、音频或视频", onMediaViewer))
        add(OpenAction("pdf", OpenActionGroup.VIEW, Icons.Rounded.PictureAsPdf, "PDF 查看器", "预览、搜索和页面导航", isPdf, "请选择 PDF 文件", onPdfViewer))
        add(OpenAction("web", OpenActionGroup.VIEW, Icons.Rounded.Language, "网页预览", "本地 HTML 与网页预览", isHtml, "请选择 HTML 文件", onWebViewer))
        add(OpenAction("nine_patch", OpenActionGroup.VIEW, Icons.Rounded.Image, "点九图片编辑器", "编辑 .9.png 边界并批量导出", isImageForNinePatch, "请选择 PNG 或 .9.png", onDotNineEditor))
        add(OpenAction("tools", OpenActionGroup.SYSTEM, Icons.Rounded.Apps, "打开全部工具", "进入所有非 APK 工具", onClick = onToolTray))
        add(OpenAction("terminal", OpenActionGroup.SYSTEM, Icons.Rounded.Terminal, "终端", "在当前目录启动终端会话", onClick = onTerminal))
        fun tool(id: String, icon: ImageVector, title: String, subtitle: String, enabled: Boolean, reason: String) {
            add(OpenAction(id, OpenActionGroup.VIEW, icon, title, subtitle, enabled, reason) { onOpenTool(id) })
        }
        tool("pdf_tools", Icons.Rounded.PictureAsPdf, "PDF 工具箱", "合并、分割、加密和提取文本", isPdf, "请选择 PDF 文件")
        tool("markdown_viewer", Icons.Rounded.Description, "Markdown 预览", "阅读 Markdown、代码块和目录", isMarkdown, "请选择 Markdown 文件")
        tool("json_tool", Icons.Rounded.DataObject, "JSON 工具", "格式化、压缩和校验 JSON", isJson, "请选择 JSON 文件")
        tool("xml_format", Icons.Rounded.Code, "XML 格式化", "格式化、压缩和校验 XML", isXml, "请选择 XML 文件")
        tool("svg_convert", Icons.Rounded.Image, "SVG ↔ VectorDrawable", "矢量图互转与预览", isSvg, "请选择 SVG 文件")
        tool("font_preview", Icons.Rounded.TextFields, "字体预览", "预览 TTF、OTF 和 TTC", isFont, "请选择字体文件")
        tool("hex_editor", Icons.Rounded.Memory, "Hex 编辑器", "查看和修改二进制字节", singleFile, "请选择一个文件")
        tool("db_editor", Icons.Rounded.Storage, "数据库编辑器", "浏览 SQLite 表并执行查询", isDb, "请选择 SQLite 数据库")
        tool("ofd_viewer", Icons.Rounded.Description, "OFD 预览", "解析 OFD 版式文档", isOfd, "请选择 OFD 文件")
        tool("office_viewer", Icons.Rounded.Slideshow, "Office 预览", "预览 DOCX、XLSX 和 PPTX", isOffice, "请选择 Office 文件")
        tool("elf_inspector", Icons.Rounded.BugReport, "SO / ELF 结构查看", "解析 ELF 头、节表、符号与依赖", isElf, "请选择 .so 或 ELF 文件")
        tool("image_color_picker", Icons.Rounded.Palette, "图片取色", "点按图片读取 HEX、RGB 与 HSL", isImage, "请选择图片文件")
        tool("text_compare", Icons.Rounded.Code, "文本对比", "查看两个文本文件的行级差异", multiFiles, "请选择两个或更多文本文件")
        tool("hex_compare", Icons.Rounded.Memory, "Hex 对比", "流式比较两个文件的二进制差异", files.size == 2 && files.none { it.isDirectory }, "请选择两个文件")
        tool("folder_compare", Icons.Rounded.Folder, "文件夹对比", "比较两个目录的新增、删除和修改", multiDirs, "请选择两个文件夹")
        tool("encoding_tool", Icons.Rounded.TextFields, "文件夹编码转码", "GBK、GB18030 和 UTF-8 批量转换", anyDir, "请选择文件夹")
        tool("text_merge", Icons.Rounded.Description, "文本批量合并", "按顺序流式合并多个文本文件", multiFiles, "请选择多个文件")
        tool("compressor", Icons.Rounded.Archive, "多格式压缩", "独立压缩任务与分卷选项", files.isNotEmpty(), "请先选择文件")
        tool("string_tool", Icons.Rounded.Code, "字符串转换工具箱", "Base64、URL、Hex、哈希和时间戳", true, "")
        tool("qr_tool", Icons.Rounded.QrCode, "二维码 / 条码工具", "生成和识别常见二维码与条码", true, "")
        tool("storage_access", Icons.Rounded.Folder, "访问 Android/data", "诊断 Shizuku 或 Root 访问状态", true, "")
        tool("access_mode", Icons.Rounded.Lock, "访问模式", "切换 Local、Root 和 Shizuku", true, "")
        tool("doc_convert", Icons.Rounded.PictureAsPdf, "文档 / 图片转换", "图片转 PDF、PDF 转长图与拼接", files.isNotEmpty(), "请先选择文件")
        tool("image_toolbox", Icons.Rounded.Image, "图片工具箱", "批量压缩、转格式、图标密度与 EXIF", files.isNotEmpty(), "请先选择文件")
        fun toolSystem(id: String, icon: ImageVector, title: String, subtitle: String) {
            add(OpenAction(id, OpenActionGroup.SYSTEM, icon, title, subtitle, true, "") { onOpenTool(id) })
        }
        toolSystem("app_manager", Icons.Rounded.Apps, "应用管理", "查看、启动、禁用、卸载应用并提取 APK")
        toolSystem("process_manager", Icons.Rounded.Memory, "进程管理", "查看运行进程与内存占用，结束进程")
        toolSystem("apk_installer", Icons.Rounded.InstallMobile, "APK 安装", "系统安装器或 Shizuku/Root 静默安装")
        toolSystem("npman", Icons.Rounded.Language, "FreePing 网络请求", "HTTP 联调、响应查看与连通性测试")
        toolSystem("decibel_meter", Icons.Rounded.GraphicEq, "分贝计", "麦克风采集环境噪声并绘制曲线")
        toolSystem("ruler_level", Icons.Rounded.Straighten, "标尺 / 水平仪", "屏幕标尺与加速度计水平仪")
    }
    val defaultAction = actions.firstOrNull { it.id == defaultActionId }
    val recommended = actions.filter { it.enabled }.take(4)
    val filtered = actions.filter { action ->
        (query.isBlank() || action.title.contains(query, true) || action.subtitle.contains(query, true)) &&
            (selectedGroup == null || selectedGroup == action.group)
    }
    val navBlue = Color(0xFF1976D2)
    val activity = context as? Activity
    Scaffold(topBar = {
        TopAppBar(colors = TopAppBarDefaults.smallTopAppBarColors(containerColor = navBlue, titleContentColor = Color.White, navigationIconContentColor = Color.White),
            navigationIcon = { IconButton(onClick = { activity?.finish() }) { Icon(Icons.Rounded.ArrowBack, "返回") } },
            title = { Text("打开方式", color = Color.White) })
    }) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item(key = "file") { FileSummaryCard(files, isApk = isApk) }
                if (defaultAction != null) {
                    item(key = "default") {
                        DefaultHandlerCard(
                            action = defaultAction,
                            onRun = { defaultAction.onClick() },
                            onClear = {
                                defaultStore.remove(extension)
                                defaultActionId = null
                            }
                        )
                    }
                }
                if (recommended.isNotEmpty()) {
                    item(key = "quick") {
                        QuickActionRow(actions = recommended) { it.onClick() }
                    }
                }
                item(key = "query") {
                    SearchAndFilterBar(
                        query = query,
                        onQueryChange = { query = it },
                        selectedGroup = selectedGroup,
                        onGroupChange = { selectedGroup = it },
                        count = filtered.size,
                        isApk = isApk
                    )
                }
                OpenActionGroup.values().forEach { group ->
                    val groupActions = filtered.filter { it.group == group }
                    if (groupActions.isNotEmpty()) {
                        item(key = "header_${group.name}") {
                            ActionGroupHeader(group.label, groupActions.size)
                        }
                        items(groupActions, key = { it.id }) { action ->
                            OpenWithActionCard(action, isDefault = action.id == defaultActionId) {
                                defaultStore.set(extension, action.id)
                                defaultActionId = action.id
                            }
                        }
                    }
                }
                if (filtered.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            "没有匹配的操作，换个关键词试试",
                            modifier = Modifier.fillMaxWidth().padding(32.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (isApk) item(key = "apk") { ApkNotice() }
            }
            ListScrollbar(
                state = listState,
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 12.dp)
            )
        }
    }
    when (pending) {
        PendingDialog.Compress -> CompressDialog(files.size, defaultCompressDestination, { dest, fmt, lvl, split -> onCompressConfirmed(dest, fmt, lvl, split); pending = PendingDialog.None }, { pending = PendingDialog.None })
        PendingDialog.Extract -> ConfirmExtractDialog(if (files.count { !it.isDirectory && ArchiveEngine.isArchiveFile(it.name) } > 1) stringResource(R.string.dlg_extract_multiple, files.count { !it.isDirectory && ArchiveEngine.isArchiveFile(it.name) }) else files.first { !it.isDirectory && ArchiveEngine.isArchiveFile(it.name) }.name, defaultExtractDir, { dir -> onExtractConfirmed(dir); pending = PendingDialog.None }, { pending = PendingDialog.None })
        PendingDialog.Encrypt -> EncryptDialog({ pwd, del -> onEncryptConfirmed(pwd, del); pending = PendingDialog.None }, { pending = PendingDialog.None })
        PendingDialog.Decrypt -> DecryptDialog({ pwd -> onDecryptConfirmed(pwd); pending = PendingDialog.None }, { pending = PendingDialog.None })
        PendingDialog.None -> Unit
    }
    if (cryptoState is CryptoState.Running) CryptoProgressOverlay(cryptoState)
}

@Composable
private fun OpenWithActionCard(
    action: OpenAction,
    isDefault: Boolean = false,
    onSetDefault: () -> Unit = {}
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
        shape = RoundedCornerShape(14.dp),
        color = if (action.enabled) MaterialTheme.colorScheme.surface
        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .24f)
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = action.enabled, onClick = action.onClick)
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(38.dp).background(
                    (if (action.enabled) MaterialTheme.colorScheme.primary else muted).copy(alpha = .12f),
                    RoundedCornerShape(10.dp)
                ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    action.icon,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = if (action.enabled) MaterialTheme.colorScheme.primary else muted
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    action.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (action.enabled) MaterialTheme.colorScheme.onSurface else muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    action.disabledReason ?: action.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (isDefault) {
                Text("默认", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            } else if (action.enabled && action.group != OpenActionGroup.SYSTEM) {
                TextButton(onClick = onSetDefault) { Text("设为默认") }
            }
            if (action.enabled) {
                Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = muted)
            }
        }
    }
}

/** 顶部文件摘要：类型图标、名称、类型/大小与路径，多选时显示统计。 */
@Composable
private fun FileSummaryCard(files: List<ReceivedFile>, isApk: Boolean = false) {
    val first = files.first()
    val multi = files.size > 1
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = .42f)
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(46.dp).background(
                    MaterialTheme.colorScheme.primary.copy(alpha = .14f),
                    RoundedCornerShape(14.dp)
                ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    iconForFile(first, isApk),
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (multi) "${files.size} 个文件" else first.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    if (multi) files.take(3).joinToString("、") { it.name } + if (files.size > 3) " 等" else ""
                    else "${first.typeLabel} · ${if (first.isDirectory) "文件夹" else Format.size(first.size)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!multi) {
                    Text(
                        first.path,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

private fun iconForFile(f: ReceivedFile, isApk: Boolean = false): ImageVector {
    if (f.isDirectory) return Icons.Rounded.Folder
    val ext = f.name.substringAfterLast('.', "").lowercase()
    return when {
        isApk || ext == "apk" -> Icons.Rounded.Android
        ext in setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "svg", "9.png") -> Icons.Rounded.Image
        ext in setOf("mp4", "mkv", "avi", "mov", "webm", "3gp", "flv", "ts", "m3u8") -> Icons.Rounded.PlayCircle
        ext in setOf("mp3", "flac", "wav", "aac", "ogg", "m4a", "opus", "wma") -> Icons.Rounded.PlayCircle
        ext == "pdf" -> Icons.Rounded.PictureAsPdf
        ext in setOf("html", "htm", "xhtml", "mhtml", "mht") -> Icons.Rounded.Language
        ext in setOf("db", "sqlite", "sqlite3") -> Icons.Rounded.Storage
        ext in setOf("zip", "rar", "7z", "tar", "gz", "xz", "bz2", "zst", "lz4") -> Icons.Rounded.Archive
        ext in setOf("xml", "json", "java", "kt", "smali", "js", "css", "yml", "yaml", "sh") -> Icons.Rounded.Code
        else -> Icons.Rounded.Description
    }
}

/** 已记忆的默认打开方式提示卡。 */
@Composable
private fun DefaultHandlerCard(action: OpenAction, onRun: () -> Unit, onClear: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = .7f)
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.Star, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "默认打开方式",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Text(
                    action.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TextButton(onClick = onClear) { Text("取消") }
            TextButton(onClick = onRun) { Text("打开") }
        }
    }
}

/** 横向快捷操作区，突出最常用动作。 */
@Composable
private fun QuickActionRow(actions: List<OpenAction>, onClick: (OpenAction) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 2.dp)) {
        Text(
            "快捷操作",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            actions.forEach { action ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .5f),
                    modifier = Modifier.width(86.dp).clickable { onClick(action) }
                ) {
                    Column(
                        Modifier.padding(vertical = 12.dp, horizontal = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            Modifier.size(38.dp).background(
                                MaterialTheme.colorScheme.primary.copy(alpha = .12f),
                                CircleShape
                            ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                action.icon,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            action.title,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchAndFilterBar(
    query: String,
    onQueryChange: (String) -> Unit,
    selectedGroup: OpenActionGroup?,
    onGroupChange: (OpenActionGroup?) -> Unit,
    count: Int,
    isApk: Boolean
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            label = { Text("搜索操作") },
            placeholder = { Text("例如 PDF、压缩、Hex、应用") },
            trailingIcon = if (query.isNotEmpty()) {
                ({ TextButton(onClick = { onQueryChange("") }) { Text("清除") } })
            } else null
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val filters = listOf<Pair<OpenActionGroup?, String>>(null to "全部") +
                OpenActionGroup.values().map { it to it.label }
            filters.forEach { (group, label) ->
                val active = selectedGroup == group
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.clickable { onGroupChange(group) }
                ) {
                    Text(
                        label,
                        Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        color = if (active) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }
        Text(
            "$count 项操作" + if (isApk) " · APK 能力将在最后以独立模块接入" else "",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

@Composable
private fun ActionGroupHeader(label: String, count: Int) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(6.dp))
        Text("$count", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ApkNotice() {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = .6f)
    ) {
        Text(
            "APK 逆向能力（反编译、签名、对齐、资源处理等）将在非 APK 功能完成后以独立模块接入，当前可先用「虚拟安装」或「分享」处理。",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(12.dp)
        )
    }
}

@Composable
private fun OpenWithItem(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    enabled: Boolean = true
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick, enabled = enabled)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (enabled) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp)
        )
        Spacer(Modifier.width(16.dp))
        Text(
            title,
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 基于 LazyListState 的自绘滚动条（Android 无 foundation VerticalScrollbar）。 */
@Composable
private fun ListScrollbar(
    state: LazyListState,
    modifier: Modifier = Modifier
) {
    val layoutInfo = state.layoutInfo
    val drawScrollbar = layoutInfo.totalItemsCount > 0 &&
        layoutInfo.visibleItemsInfo.isNotEmpty() &&
        layoutInfo.totalItemsCount > layoutInfo.visibleItemsInfo.size

    if (!drawScrollbar) return

    val totalCount = layoutInfo.totalItemsCount
    val visibleCount = layoutInfo.visibleItemsInfo.size
    val firstVisible = state.firstVisibleItemIndex
    val scrollOffset = state.firstVisibleItemScrollOffset
    val firstItemSize = layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: 1

    androidx.compose.foundation.Canvas(
        modifier = modifier.width(4.dp)
    ) {
        val trackHeight = size.height
        val viewportFraction = visibleCount.toFloat() / totalCount.toFloat()
        val thumbHeight = (trackHeight * viewportFraction).coerceAtLeast(32.dp.toPx())
        // 当前滚动进度（含 item 内部偏移）
        val progress = (firstVisible + scrollOffset.toFloat() / firstItemSize.coerceAtLeast(1)) /
            totalCount.toFloat()
        val thumbY = (progress * trackHeight).coerceIn(0f, trackHeight - thumbHeight)

        // 轨道
        drawRoundRect(
            color = Color.Gray.copy(alpha = 0.18f),
            size = androidx.compose.ui.geometry.Size(size.width, trackHeight),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx(), 2.dp.toPx())
        )
        // 拇指
        drawRoundRect(
            color = Color.Gray.copy(alpha = 0.55f),
            topLeft = androidx.compose.ui.geometry.Offset(0f, thumbY),
            size = androidx.compose.ui.geometry.Size(size.width, thumbHeight),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx(), 2.dp.toPx())
        )
    }
}

/** 密码强度：弱/中/强 */
private enum class PwdStrength { WEAK, MEDIUM, STRONG }

private fun evaluateStrength(pwd: String): PwdStrength = when {
    pwd.length < 6 -> PwdStrength.WEAK
    pwd.length >= 10 && pwd.any { it.isUpperCase() } && pwd.any { it.isLowerCase() } &&
        pwd.any { it.isDigit() } && pwd.any { !it.isLetterOrDigit() } -> PwdStrength.STRONG
    else -> PwdStrength.MEDIUM
}

/** 加密对话框：密码 + 确认密码 + 强度提示 + 删除源文件复选框 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EncryptDialog(
    onConfirm: (password: String, deleteSource: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var deleteSource by remember { mutableStateOf(false) }
    val strength = evaluateStrength(password)
    val match = password.isNotEmpty() && password == confirm

    val strengthColor = when (strength) {
        PwdStrength.WEAK -> Color(0xFFE53935)
        PwdStrength.MEDIUM -> Color(0xFFFB8C00)
        PwdStrength.STRONG -> Color(0xFF43A047)
    }
    val strengthLabel = when (strength) {
        PwdStrength.WEAK -> stringResource(R.string.crypto_strength_weak)
        PwdStrength.MEDIUM -> stringResource(R.string.crypto_strength_medium)
        PwdStrength.STRONG -> stringResource(R.string.crypto_strength_strong)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.crypto_encrypt)) },
        text = {
            Column {
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.crypto_password)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                if (password.isNotEmpty()) {
                    Text(strengthLabel, color = strengthColor,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = 4.dp, top = 2.dp))
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = confirm,
                    onValueChange = { confirm = it },
                    label = { Text(stringResource(R.string.crypto_confirm_password)) },
                    singleLine = true,
                    isError = confirm.isNotEmpty() && !match,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                if (confirm.isNotEmpty() && !match) {
                    Text(stringResource(R.string.crypto_password_mismatch),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = 4.dp, top = 2.dp))
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = deleteSource, onCheckedChange = { deleteSource = it })
                    Text(stringResource(R.string.crypto_delete_source),
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(password, deleteSource) },
                enabled = match
            ) { Text(stringResource(R.string.crypto_encrypt_start)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

/** 解密对话框：仅密码输入 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DecryptDialog(
    onConfirm: (password: String) -> Unit,
    onDismiss: () -> Unit
) {
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.crypto_decrypt)) },
        text = {
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text(stringResource(R.string.crypto_password)) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(password) },
                enabled = password.isNotEmpty()
            ) { Text(stringResource(R.string.crypto_decrypt_start)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

/** 加解密进度全屏覆盖层：进度条 + 百分比 + 不可取消 */
@Composable
private fun CryptoProgressOverlay(state: CryptoState.Running) {
    val label = if (state.isEncrypt) stringResource(R.string.crypto_encrypting)
    else stringResource(R.string.crypto_decrypting)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.5f))
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            tonalElevation = 8.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                Text(label, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(16.dp))
                LinearProgressIndicator(
                    progress = { state.percent / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "${state.percent}%",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
