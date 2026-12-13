package com.freefile.ui.dialogs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Feedback
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.freefile.BuildConfig
import com.freefile.R
import com.freefile.operations.Conflict
import com.freefile.tools.unzip.CompressionEngine
import com.freefile.operations.ConflictAction
import com.freefile.operations.ConflictResolution
import com.freefile.operations.FileOperations
import com.freefile.operations.TransferProgress
import com.freefile.search.SizeOp
import com.freefile.ui.files.entryIcon
import com.freefile.ui.files.entryIconTint
import com.freefile.util.Format
import com.freefile.vfs.VfsEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun UserAgreementDialog(
    onAccept: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.user_agreement_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(stringResource(R.string.user_agreement_content))
            }
        },
        confirmButton = {
            TextButton(onClick = onAccept) {
                Text(stringResource(R.string.user_agreement_accept))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.user_agreement_later))
            }
        }
    )
}

// ==================== Gallery 功能弹窗 ====================

private data class GalleryEntry(
    val titleRes: Int,
    val descRes: Int,
    val icon: ImageVector,
    val asset: String
)

private const val FEEDBACK_ISSUE_URL = "https://github.com/MetxStudio/FreeFile/issues/new"

private val GALLERY_ENTRIES = listOf(
    GalleryEntry(
        R.string.gallery_user_agreement,
        R.string.gallery_user_agreement_sub,
        Icons.Rounded.Description,
        "user_agreement.html"
    ),
    GalleryEntry(
        R.string.gallery_privacy_policy,
        R.string.gallery_privacy_policy_sub,
        Icons.Rounded.Lock,
        "privacy_policy.html"
    ),
    GalleryEntry(
        R.string.gallery_help,
        R.string.gallery_help_sub,
        Icons.Rounded.MenuBook,
        "help.html"
    ),
    GalleryEntry(
        R.string.gallery_about,
        R.string.gallery_about_sub,
        Icons.Rounded.Info,
        "about.html"
    )
)

/**
 * Gallery 功能弹窗：集中展示用户协议、隐私政策、帮助与关于。
 * 首次启动时以 [firstRun] = true 展示，保留“同意并继续”的协议确认逻辑。
 */
@Composable
fun GalleryDialog(
    firstRun: Boolean,
    onAccept: () -> Unit,
    onDismiss: () -> Unit
) {
    var opened by remember { mutableStateOf<GalleryEntry?>(null) }
    var showFeedback by remember { mutableStateOf(false) }
    // 文档语言：默认跟随应用语言（English → docs-en，其余回退中文 → docs-ch），可在弹窗内切换
    val locale = LocalConfiguration.current.locales[0]
    var docLang by remember(locale) {
        mutableStateOf(if (locale.language == "en") "en" else "ch")
    }

    if (showFeedback) {
        GalleryFeedbackDialog(onBack = { showFeedback = false })
        return
    }

    val entry = opened
    if (entry != null) {
        GalleryDocDialog(entry = entry, lang = docLang, onBack = { opened = null })
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                Icons.Rounded.Collections,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = { Text(stringResource(R.string.gallery_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    stringResource(R.string.gallery_sub),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        stringResource(R.string.gallery_language),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FilterChip(
                        selected = docLang == "ch",
                        onClick = { docLang = "ch" },
                        label = { Text(stringResource(R.string.gallery_lang_zh)) }
                    )
                    FilterChip(
                        selected = docLang == "en",
                        onClick = { docLang = "en" },
                        label = { Text(stringResource(R.string.gallery_lang_en)) }
                    )
                }
                Spacer(Modifier.height(6.dp))
                GALLERY_ENTRIES.forEach { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { opened = item }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            item.icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                stringResource(item.titleRes),
                                style = MaterialTheme.typography.bodyLarge
                            )
                            Text(
                                stringResource(item.descRes),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showFeedback = true }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Rounded.Feedback,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.gallery_feedback),
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            stringResource(R.string.gallery_feedback_sub),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        },
        confirmButton = {
            if (firstRun) {
                TextButton(onClick = onAccept) {
                    Text(stringResource(R.string.user_agreement_accept))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    stringResource(
                        if (firstRun) R.string.user_agreement_later else R.string.close
                    )
                )
            }
        }
    )
}

/** 全屏展示 assets/docs-ch 或 assets/docs-en 下的 HTML 文档。 */
@Composable
private fun GalleryDocDialog(entry: GalleryEntry, lang: String, onBack: () -> Unit) {
    var failed by remember { mutableStateOf(false) }
    var pageTitle by remember(lang) { mutableStateOf<String?>(null) }
    val webRef = remember { mutableStateOf<WebView?>(null) }

    Dialog(
        onDismissRequest = onBack,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.primary)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.gallery_back),
                            tint = Color.White
                        )
                    }
                    Text(
                        pageTitle ?: stringResource(entry.titleRes),
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                Box(modifier = Modifier.fillMaxSize()) {
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                setBackgroundColor(android.graphics.Color.WHITE)
                                settings.apply {
                                    javaScriptEnabled = true
                                    domStorageEnabled = true
                                    allowFileAccess = true
                                    allowContentAccess = true
                                    useWideViewPort = true
                                    loadWithOverviewMode = true
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun onReceivedError(
                                        view: WebView,
                                        request: WebResourceRequest,
                                        error: WebResourceError
                                    ) {
                                        if (request.isForMainFrame) failed = true
                                    }
                                }
                                webChromeClient = object : WebChromeClient() {
                                    override fun onReceivedTitle(view: WebView, title: String?) {
                                        if (!title.isNullOrBlank()) pageTitle = title
                                    }
                                }
                                loadUrl("file:///android_asset/docs-$lang/${entry.asset}")
                                webRef.value = this
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                    if (failed) {
                        Text(
                            stringResource(R.string.gallery_load_failed),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(24.dp)
                        )
                    }
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { webRef.value?.destroy() }
    }
}

// ==================== Gallery 问题反馈 ====================

private enum class FeedbackType(val titleRes: Int, val issueLabel: String) {
    BUG(R.string.feedback_type_bug, "Bug"),
    FEATURE(R.string.feedback_type_feature, "Feature"),
    OTHER(R.string.feedback_type_other, "Other")
}

/** 问题反馈页：收集标题、描述与可选设备信息，跳转 GitHub Issues 提交。 */
@Composable
private fun GalleryFeedbackDialog(onBack: () -> Unit) {
    var type by remember { mutableStateOf(FeedbackType.BUG) }
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    var includeDevice by remember { mutableStateOf(true) }
    val context = LocalContext.current
    val deviceInfo = remember { buildDeviceInfo() }
    val canSubmit = title.isNotBlank() && description.isNotBlank()

    val typeHeading = stringResource(R.string.feedback_type)
    val descHeading = stringResource(R.string.feedback_desc_label)
    val contactHeading = stringResource(R.string.feedback_contact_label)
    val deviceHeading = stringResource(R.string.feedback_device_info)
    val footer = stringResource(R.string.feedback_issue_footer)

    Dialog(
        onDismissRequest = onBack,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.primary)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.gallery_back),
                            tint = Color.White
                        )
                    }
                    Text(
                        stringResource(R.string.feedback_title),
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        modifier = Modifier.weight(1f)
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 16.dp)
                ) {
                    Text(
                        stringResource(R.string.feedback_type),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FeedbackType.entries.forEach { item ->
                            FilterChip(
                                selected = type == item,
                                onClick = { type = item },
                                label = { Text(stringResource(item.titleRes)) }
                            )
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it.take(120) },
                        label = { Text(stringResource(R.string.feedback_title_label)) },
                        placeholder = { Text(stringResource(R.string.feedback_title_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it.take(4000) },
                        label = { Text(stringResource(R.string.feedback_desc_label)) },
                        placeholder = { Text(stringResource(R.string.feedback_desc_placeholder)) },
                        minLines = 5,
                        maxLines = 10,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = contact,
                        onValueChange = { contact = it.take(120) },
                        label = { Text(stringResource(R.string.feedback_contact_label)) },
                        placeholder = { Text(stringResource(R.string.feedback_contact_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { includeDevice = !includeDevice },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = includeDevice,
                            onCheckedChange = { includeDevice = it }
                        )
                        Text(
                            stringResource(R.string.feedback_include_device),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    if (includeDevice) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                deviceInfo,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    Text(
                        stringResource(R.string.feedback_privacy),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                Surface(tonalElevation = 3.dp) {
                    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                        if (!canSubmit) {
                            Text(
                                stringResource(R.string.feedback_required),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(8.dp))
                        }
                        Button(
                            onClick = {
                                val body = buildString {
                                    appendLine("### $typeHeading")
                                    appendLine(type.issueLabel)
                                    appendLine()
                                    appendLine("### $descHeading")
                                    appendLine(description.trim())
                                    if (contact.isNotBlank()) {
                                        appendLine()
                                        appendLine("### $contactHeading")
                                        appendLine(contact.trim())
                                    }
                                    if (includeDevice) {
                                        appendLine()
                                        appendLine("### $deviceHeading")
                                        appendLine(deviceInfo)
                                    }
                                    appendLine()
                                    appendLine("---")
                                    append(footer)
                                }
                                val submitted = openFeedbackIssue(
                                    context = context,
                                    title = "[${type.issueLabel}] ${title.trim()}",
                                    body = body
                                )
                                if (submitted) onBack()
                            },
                            enabled = canSubmit,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(stringResource(R.string.feedback_submit))
                        }
                    }
                }
            }
        }
    }
}

private fun buildDeviceInfo(): String {
    val manufacturer = Build.MANUFACTURER.replaceFirstChar {
        if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString()
    }
    return buildString {
        appendLine("- App: ${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_TYPE}, code ${BuildConfig.VERSION_CODE})")
        appendLine("- Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("- Device: $manufacturer ${Build.MODEL}")
        appendLine("- Locale: ${Locale.getDefault().toLanguageTag()}")
    }.trim()
}

private fun openFeedbackIssue(context: Context, title: String, body: String): Boolean {
    val uri = Uri.parse(FEEDBACK_ISSUE_URL).buildUpon()
        .appendQueryParameter("title", title)
        .appendQueryParameter("body", body)
        .build()
    val opened = runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
    }.isSuccess
    if (!opened) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("FreeFile feedback", "$title\n\n$body"))
        Toast.makeText(context, R.string.feedback_no_browser, Toast.LENGTH_LONG).show()
    }
    return opened
}

// ==================== 通用文本输入 ====================

/** 通用文本输入对话框：新建/重命名共用。 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun TextInputDialog(
    title: String,
    label: String,
    initial: String = "",
    confirmText: String? = null,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (text.isNotBlank()) onConfirm(text.trim()) },
                enabled = text.isNotBlank()
            ) { Text(confirmText ?: stringResource(R.string.ok)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

// ==================== 新建节点（文件/文件夹选择） ====================

/**
 * 新建对话框：选择类型（文件/文件夹）+ 输入名称。
 * 满足需求：将"新建文件夹"改为"新建"，点击后弹出输入框让用户选择新建文件或文件夹。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun NewNodeDialog(
    onConfirm: (isDir: Boolean, name: String) -> Unit,
    onDismiss: () -> Unit
) {
    var isDir by remember { mutableStateOf(true) }
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dlg_new_node_title)) },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = isDir,
                        onClick = { isDir = true },
                        label = { Text(stringResource(R.string.new_folder)) }
                    )
                    FilterChip(
                        selected = !isDir,
                        onClick = { isDir = false },
                        label = { Text(stringResource(R.string.new_file)) }
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = {
                        Text(
                            if (isDir) stringResource(R.string.dlg_new_folder_label)
                            else stringResource(R.string.dlg_new_file_label)
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (name.isNotBlank()) onConfirm(isDir, name.trim()) },
                enabled = name.isNotBlank()
            ) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

// ==================== 删除确认 ====================

/** 删除确认：默认移入回收站（可恢复），可选永久删除。 */
@Composable
fun ConfirmDeleteDialog(
    entries: List<VfsEntry>,
    onTrash: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (entries.size == 1) stringResource(R.string.dlg_delete_name, entries.first().name) else stringResource(R.string.dlg_delete_count, entries.size)) },
        text = {
            Text(
                if (entries.any { it.isDirectory })
                    stringResource(R.string.dlg_delete_desc_dir)
                else stringResource(R.string.dlg_delete_desc)
            )
        },
        confirmButton = {
            TextButton(onClick = onTrash) { Text(stringResource(R.string.dlg_delete_to_trash)) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDelete) { Text(stringResource(R.string.dlg_delete_permanent), color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        }
    )
}

// ==================== 文件属性 ====================

/** 单个属性条目（标签 + 值）。 */
data class PropItem(val label: String, val value: String) {
    fun toLine(): String = "$label: $value"
}

/** 属性对话框：基本信息 + 按需计算 MD5/SHA-256。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PropertiesDialog(
    entry: VfsEntry,
    entryCount: Pair<Int, Int>? = null, // 目录: (文件数, 子目录数)
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 使用 entry.path 作为 key，防止对话框重建时丢失哈希结果
    var md5 by remember(entry.path) { mutableStateOf<String?>(null) }
    var sha256 by remember(entry.path) { mutableStateOf<String?>(null) }
    var computing by remember(entry.path) { mutableStateOf(false) }
    // 目录大小异步计算结果
    var dirSize by remember(entry.path) { mutableStateOf<Long?>(null) }
    var dirItemCount by remember(entry.path) { mutableStateOf<Int?>(null) }
    var computingSize by remember(entry.path) { mutableStateOf(false) }
    // 更多属性对话框开关
    var showMore by remember { mutableStateOf(false) }

    // 目录大小异步计算（修复：文件夹大小一直显示"计算中"不更新的问题）
    LaunchedEffect(entry.path, entry.isDirectory) {
        if (entry.isDirectory) {
            computingSize = true
            dirSize = null
            dirItemCount = null
            scope.launch(Dispatchers.IO) {
                val size = try {
                    com.freefile.vfs.EngineSelector.select(entry.path).sizeOf(entry.path)
                } catch (e: Throwable) {
                    -1L
                }
                val count = try {
                    com.freefile.vfs.EngineSelector.select(entry.path).list(entry.path).size
                } catch (e: Throwable) {
                    -1
                }
                withContext(Dispatchers.Main) {
                    dirSize = size
                    dirItemCount = count
                    computingSize = false
                }
            }
        }
    }

    if (showMore) {
        MorePropertiesDialog(
            entry = entry,
            onDismiss = { showMore = false }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dlg_properties_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                PropertyRow(stringResource(R.string.prop_name), entry.name)
                PropertyRow(stringResource(R.string.prop_path), entry.path)
                PropertyRow(stringResource(R.string.prop_type), if (entry.isDirectory) stringResource(R.string.folder_label) else entry.extension.ifEmpty { stringResource(R.string.file_label) })
                if (entry.isDirectory) {
                    // 目录：显示计算中的总大小与直接子项数
                    val sizeText = when {
                        dirSize == null -> stringResource(R.string.prop_computing_size)
                        dirSize!! < 0 -> stringResource(R.string.prop_unavailable)
                        else -> Format.size(dirSize!!)
                    }
                    PropertyRow(stringResource(R.string.prop_size), sizeText)
                    val countText = when {
                        dirItemCount == null -> stringResource(R.string.computing)
                        dirItemCount!! < 0 -> stringResource(R.string.prop_unavailable)
                        else -> dirItemCount!!.toString()
                    }
                    PropertyRow(stringResource(R.string.prop_dir_item_count), countText)
                } else {
                    PropertyRow(stringResource(R.string.prop_size), Format.size(entry.size))
                }
                PropertyRow(stringResource(R.string.prop_modified), Format.time(entry.lastModified))
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { showMore = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.Info, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.prop_more))
                }
                if (!entry.isDirectory) {
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.hash_label), style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.width(12.dp))
                        if (computing) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                stringResource(R.string.computing),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            TextButton(onClick = {
                                computing = true
                                scope.launch(Dispatchers.IO) {
                                    val newMd5 = try {
                                        FileOperations.hash(entry.path, "MD5")
                                    } catch (e: Throwable) {
                                        context.getString(R.string.hash_failed)
                                    }
                                    val newSha = try {
                                        FileOperations.hash(entry.path, "SHA-256")
                                    } catch (e: Throwable) {
                                        context.getString(R.string.hash_failed)
                                    }
                                    withContext(Dispatchers.Main) {
                                        md5 = newMd5
                                        sha256 = newSha
                                        computing = false
                                    }
                                }
                            }) { Text(stringResource(R.string.compute_hash)) }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    md5?.let {
                        val ctx = LocalContext.current
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "MD5",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(70.dp)
                            )
                            Text(
                                it,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 2,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = {
                                val clipboard = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("MD5", it))
                                android.widget.Toast.makeText(ctx, R.string.hash_copied, android.widget.Toast.LENGTH_SHORT).show()
                            }) { Text(stringResource(R.string.copy)) }
                        }
                    }
                    sha256?.let {
                        val ctx = LocalContext.current
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "SHA-256",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(70.dp)
                            )
                            Text(
                                it,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 3,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = {
                                val clipboard = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("SHA-256", it))
                                android.widget.Toast.makeText(ctx, R.string.hash_copied, android.widget.Toast.LENGTH_SHORT).show()
                            }) { Text(stringResource(R.string.copy)) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } }
    )
}

@Composable
private fun PropertyRow(label: String, value: String) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

// ==================== 更多属性 ====================

/**
 * 收集文件/文件夹的详细属性（POSIX、DOS、存储卷、媒体元数据等）。
 * 所有耗时操作在后台线程执行，结果以分组返回。
 */
private data class MorePropsResult(
    val basic: List<PropItem>,
    val posix: List<PropItem>,
    val dos: List<PropItem>,
    val storage: List<PropItem>,
    val media: List<PropItem>,
    val apk: List<PropItem>
) {
    val all: List<PropItem> get() = basic + posix + dos + storage + media + apk
}

/** 更多属性对话框：详尽的文件系统 / POSIX / DOS / 存储卷 / 媒体元数据。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MorePropertiesDialog(
    entry: VfsEntry,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var result by remember(entry.path) { mutableStateOf<MorePropsResult?>(null) }
    var loading by remember(entry.path) { mutableStateOf(true) }

    LaunchedEffect(entry.path) {
        withContext(Dispatchers.IO) {
            val r = collectMoreProps(context, entry)
            withContext(Dispatchers.Main) {
                result = r
                loading = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.prop_more_title), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (result != null) {
                    TextButton(onClick = {
                        val text = result!!.all.joinToString("\n") { it.toLine() }
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("properties", text))
                        Toast.makeText(context, R.string.prop_copied_all, Toast.LENGTH_SHORT).show()
                    }) { Text(stringResource(R.string.prop_copy_all)) }
                }
            }
        },
        text = {
            if (loading || result == null) {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PropSection(title = stringResource(R.string.prop_basic), items = result!!.basic)
                    if (result!!.posix.isNotEmpty()) {
                        PropSection(title = stringResource(R.string.prop_posix), items = result!!.posix)
                    }
                    if (result!!.dos.isNotEmpty()) {
                        PropSection(title = stringResource(R.string.prop_dos), items = result!!.dos)
                    }
                    if (result!!.storage.isNotEmpty()) {
                        PropSection(title = stringResource(R.string.prop_storage), items = result!!.storage)
                    }
                    if (result!!.media.isNotEmpty()) {
                        PropSection(title = stringResource(R.string.prop_media_info), items = result!!.media)
                    }
                    if (result!!.apk.isNotEmpty()) {
                        PropSection(title = stringResource(R.string.prop_apk), items = result!!.apk)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } }
    )
}

@Composable
private fun PropSection(title: String, items: List<PropItem>) {
    if (items.isEmpty()) return
    Spacer(Modifier.height(8.dp))
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary
    )
    Spacer(Modifier.height(4.dp))
    items.forEach { item ->
        PropertyRow(item.label, item.value)
    }
}

/** 后台收集详细属性。 */
private suspend fun collectMoreProps(context: Context, entry: VfsEntry): MorePropsResult {
    val basic = mutableListOf<PropItem>()
    val posix = mutableListOf<PropItem>()
    val dos = mutableListOf<PropItem>()
    val storage = mutableListOf<PropItem>()
    val media = mutableListOf<PropItem>()
    val apk = mutableListOf<PropItem>()

    val yes = context.getString(R.string.prop_yes)
    val no = context.getString(R.string.prop_no)
    val unavailable = context.getString(R.string.prop_unavailable)
    // 远程 / 压缩包内条目没有可访问的本地路径，只展示 VFS 提供的真实信息
    val localPath = !entry.path.startsWith("remote://") && !entry.path.contains("#/")
    val file = java.io.File(entry.path)
    val stat = if (localPath) {
        try { android.system.Os.lstat(entry.path) } catch (e: Throwable) { null }
    } else null

    // ===== 基本信息 =====
    basic += PropItem(context.getString(R.string.prop_name), entry.name)
    basic += PropItem(context.getString(R.string.prop_path), entry.path)
    val mode = stat?.st_mode ?: 0
    val typeName = when (mode and 0xF000) {
        0x8000 -> context.getString(R.string.prop_file)
        0x4000 -> context.getString(R.string.prop_directory)
        0xA000 -> context.getString(R.string.prop_symlink_type)
        0x6000 -> context.getString(R.string.prop_block_device)
        0x2000 -> context.getString(R.string.prop_char_device)
        0x1000 -> context.getString(R.string.prop_fifo)
        0xC000 -> context.getString(R.string.prop_socket)
        else -> if (entry.isDirectory) context.getString(R.string.prop_directory)
        else context.getString(R.string.prop_file)
    }
    basic += PropItem(context.getString(R.string.prop_type), typeName)
    basic += PropItem(
        context.getString(R.string.prop_size),
        if (entry.isDirectory) {
            val size = try { com.freefile.vfs.EngineSelector.select(entry.path).sizeOf(entry.path) } catch (e: Throwable) { -1L }
            if (size < 0) unavailable else Format.size(size)
        } else Format.size(entry.size)
    )
    if (entry.isDirectory) {
        // 直接子项数量与是否为空（仅本地可列举时展示）
        val children = try { file.list() } catch (e: Throwable) { null }
        if (children != null) {
            basic += PropItem(context.getString(R.string.prop_dir_item_count), children.size.toString())
            basic += PropItem(context.getString(R.string.prop_dir_empty), if (children.isEmpty()) yes else no)
        }
    }
    if (!entry.isDirectory) {
        val mime = android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(entry.extension.lowercase())
        if (!mime.isNullOrEmpty()) {
            basic += PropItem(context.getString(R.string.prop_media_mimetype), mime)
        }
    }

    if (!localPath) {
        return MorePropsResult(basic, posix, dos, storage, media, apk)
    }

    basic += PropItem(context.getString(R.string.prop_exists), if (file.exists()) yes else no)
    basic += PropItem(context.getString(R.string.prop_can_read), if (file.canRead()) yes else no)
    basic += PropItem(context.getString(R.string.prop_can_write), if (file.canWrite()) yes else no)
    basic += PropItem(context.getString(R.string.prop_can_execute), if (file.canExecute()) yes else no)
    basic += PropItem(context.getString(R.string.prop_is_hidden), if (file.isHidden) yes else no)
    basic += PropItem(context.getString(R.string.prop_modified), Format.time(file.lastModified()))

    // NIO BasicFileAttributes（访问时间、创建时间、符号链接目标）
    try {
        val nioPath = file.toPath()
        val attrs = java.nio.file.Files.readAttributes(
            nioPath,
            java.nio.file.attribute.BasicFileAttributes::class.java,
            java.nio.file.LinkOption.NOFOLLOW_LINKS
        )
        val accessed = attrs.lastAccessTime().toMillis()
        if (accessed > 0) {
            basic += PropItem(context.getString(R.string.prop_accessed), Format.time(accessed))
        }
        val created = attrs.creationTime().toMillis()
        if (created > 0) {
            basic += PropItem(context.getString(R.string.prop_created), Format.time(created))
        }
        if (attrs.isSymbolicLink) {
            val target = try { java.nio.file.Files.readSymbolicLink(nioPath).toString() } catch (e: Throwable) { unavailable }
            basic += PropItem(context.getString(R.string.prop_symlink), target)
        }
    } catch (e: Throwable) { /* 忽略 */ }

    // inode / 设备 ID / 硬链接数（来自 lstat，真实值）
    if (stat != null) {
        basic += PropItem(context.getString(R.string.prop_inode), stat.st_ino.toString())
        basic += PropItem(context.getString(R.string.prop_device_id), stat.st_dev.toString())
        basic += PropItem(context.getString(R.string.prop_hard_links), stat.st_nlink.toString())
    }

    // ===== POSIX 权限 =====
    try {
        val nioPath = file.toPath()
        val posixAttrs = java.nio.file.Files.readAttributes(
            nioPath,
            java.nio.file.attribute.PosixFileAttributes::class.java,
            java.nio.file.LinkOption.NOFOLLOW_LINKS
        )
        val owner = try { posixAttrs.owner().name } catch (e: Throwable) { null }
        val group = try { posixAttrs.group().name } catch (e: Throwable) { null }
        if (owner != null) {
            posix += PropItem(
                context.getString(R.string.prop_owner),
                if (stat != null) "$owner (UID ${stat.st_uid})" else owner
            )
        }
        if (group != null) {
            posix += PropItem(
                context.getString(R.string.prop_group),
                if (stat != null) "$group (GID ${stat.st_gid})" else group
            )
        }
        val perms = posixAttrs.permissions()
        val octal = permsToOctal(perms)
        posix += PropItem(context.getString(R.string.prop_permissions), "$octal (${rwxString(perms)})")
    } catch (e: Throwable) {
        // 不支持 POSIX 属性（如 FAT/exFAT）时退回 lstat 的真实数值
        if (stat != null) {
            posix += PropItem(context.getString(R.string.prop_owner), "UID ${stat.st_uid}")
            posix += PropItem(context.getString(R.string.prop_group), "GID ${stat.st_gid}")
            val mode = stat.st_mode and 0xFFF
            posix += PropItem(context.getString(R.string.prop_permissions), "0${mode.toString(8)}")
        }
    }
    // st_mode 完整值（含文件类型位）
    if (stat != null) {
        posix += PropItem(
            context.getString(R.string.prop_st_mode),
            "0" + Integer.toOctalString(stat.st_mode) + " ($typeName)"
        )
    }
    // SELinux 上下文 / file capabilities：仅在当前应用确实可读时展示
    try {
        val label = android.system.Os.getxattr(entry.path, "security.selinux")
            ?.toString(Charsets.UTF_8)?.trimEnd('\u0000')
        if (!label.isNullOrBlank()) {
            posix += PropItem(context.getString(R.string.prop_selinux), label)
        }
    } catch (e: Throwable) { /* 无权限读取，直接省略 */ }
    try {
        val caps = android.system.Os.getxattr(entry.path, "security.capability")
        if (caps != null && caps.isNotEmpty()) {
            posix += PropItem(
                context.getString(R.string.prop_capabilities),
                caps.joinToString("") { String.format(Locale.US, "%02x", it) }
            )
        }
    } catch (e: Throwable) { /* 无权限读取，直接省略 */ }

    // ===== DOS 属性 =====
    try {
        val nioPath = file.toPath()
        val dosAttrs = java.nio.file.Files.readAttributes(
            nioPath,
            java.nio.file.attribute.DosFileAttributes::class.java,
            java.nio.file.LinkOption.NOFOLLOW_LINKS
        )
        dos += PropItem(context.getString(R.string.prop_is_hidden), if (dosAttrs.isHidden) yes else no)
        dos += PropItem(context.getString(R.string.prop_dos_readonly), if (dosAttrs.isReadOnly) yes else no)
        dos += PropItem(context.getString(R.string.prop_dos_archive), if (dosAttrs.isArchive) yes else no)
        dos += PropItem(context.getString(R.string.prop_dos_system), if (dosAttrs.isSystem) yes else no)
    } catch (e: Throwable) { /* 忽略，不支持 DOS 属性 */ }

    // ===== 存储卷 =====
    try {
        val storageManager = context.getSystemService(Context.STORAGE_SERVICE) as android.os.storage.StorageManager
        val uuid = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                storageManager.getUuidForPath(file).toString()
            } else unavailable
        } catch (e: Throwable) { unavailable }
        storage += PropItem(context.getString(R.string.prop_volume_uuid), uuid)
        // 卷状态与卷类型
        try {
            val volume = storageManager.getStorageVolume(file)
            if (volume != null) {
                storage += PropItem(context.getString(R.string.prop_volume_state), volume.state)
                val volumeType = when {
                    volume.isEmulated -> context.getString(R.string.prop_volume_emulated)
                    volume.isRemovable -> context.getString(R.string.prop_volume_removable)
                    else -> context.getString(R.string.prop_volume_internal)
                }
                storage += PropItem(context.getString(R.string.prop_volume_type), volumeType)
            }
        } catch (e: Throwable) { /* 忽略 */ }
        // 文件系统类型
        try {
            val store = java.nio.file.Files.getFileStore(file.toPath())
            storage += PropItem(context.getString(R.string.prop_fs_type), store.type())
        } catch (e: Throwable) { /* 忽略 */ }
        // 卷总容量 / 可用容量（StatFs 为真实系统统计）
        try {
            val statFs = android.os.StatFs(entry.path)
            storage += PropItem(context.getString(R.string.prop_volume_total), Format.size(statFs.totalBytes))
            storage += PropItem(context.getString(R.string.prop_volume_free), Format.size(statFs.availableBytes))
        } catch (e: Throwable) { /* 忽略 */ }
    } catch (e: Throwable) { /* 忽略 */ }

    // ===== 媒体元数据（仅对媒体文件）=====
    val ext = entry.extension.lowercase()
    val isMedia = ext in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "mp4", "mkv", "avi", "mov", "mp3", "flac", "wav", "ogg", "m4a", "aac")
    var hasResolution = false
    if (isMedia && !entry.isDirectory) {
        val retriever = android.media.MediaMetadataRetriever()
        try {
            retriever.setDataSource(entry.path)

            fun addMeta(key: Int, labelRes: Int) {
                retriever.extractMetadata(key)?.takeIf { it.isNotBlank() }?.let {
                    media += PropItem(context.getString(labelRes), it)
                }
            }

            addMeta(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE, R.string.prop_media_title)
            addMeta(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST, R.string.prop_media_artist)
            addMeta(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM, R.string.prop_media_album)
            addMeta(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST, R.string.prop_media_album_artist)
            addMeta(android.media.MediaMetadataRetriever.METADATA_KEY_COMPOSER, R.string.prop_media_composer)
            addMeta(android.media.MediaMetadataRetriever.METADATA_KEY_GENRE, R.string.prop_media_genre)
            addMeta(android.media.MediaMetadataRetriever.METADATA_KEY_YEAR, R.string.prop_media_year)
            addMeta(android.media.MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER, R.string.prop_media_track)

            val duration = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
            duration?.toLongOrNull()?.takeIf { it > 0 }?.let {
                media += PropItem(context.getString(R.string.prop_media_duration), formatDuration(it))
            }
            val width = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val height = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            if (width != null && height != null && width != "0" && height != "0") {
                media += PropItem(context.getString(R.string.prop_media_resolution), "${width}x${height}")
                hasResolution = true
            }
            retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_BITRATE)
                ?.toIntOrNull()?.takeIf { it > 0 }?.let {
                    media += PropItem(context.getString(R.string.prop_media_bitrate), "${it / 1000} kbps")
                }
            // 采样率 / 声道数：MediaMetadataRetriever 不提供声道数常量，
            // 统一从音频轨的 MediaFormat 读取真实值
            try {
                val extractor = android.media.MediaExtractor()
                try {
                    extractor.setDataSource(entry.path)
                    for (i in 0 until extractor.trackCount) {
                        val format = extractor.getTrackFormat(i)
                        val mime = format.getString(android.media.MediaFormat.KEY_MIME) ?: continue
                        if (!mime.startsWith("audio/")) continue
                        if (format.containsKey(android.media.MediaFormat.KEY_SAMPLE_RATE)) {
                            media += PropItem(
                                context.getString(R.string.prop_media_samplerate),
                                "${format.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE)} Hz"
                            )
                        }
                        if (format.containsKey(android.media.MediaFormat.KEY_CHANNEL_COUNT)) {
                            media += PropItem(
                                context.getString(R.string.prop_media_channels),
                                format.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT).toString()
                            )
                        }
                        break
                    }
                } finally {
                    try { extractor.release() } catch (e: Throwable) { /* 忽略 */ }
                }
            } catch (e: Throwable) { /* 忽略，无法解析音轨 */ }
        } catch (e: Throwable) { /* 忽略，非媒体或无法解析 */ }
        finally {
            try { retriever.release() } catch (e: Throwable) { /* 忽略 */ }
        }
    }

    // ===== 图片 EXIF（拍摄时间 / 方向 / GPS / 尺寸）=====
    val imageExts = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif", "heic", "heif", "tiff", "dng")
    if (!entry.isDirectory && ext in imageExts) {
        try {
            val exif = androidx.exifinterface.media.ExifInterface(entry.path)
            val dateTime = exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME_ORIGINAL)
                ?: exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME)
            dateTime?.takeIf { it.isNotBlank() }?.let {
                media += PropItem(context.getString(R.string.prop_exif_datetime), it)
            }
            val orientationText = when (exif.getAttributeInt(
                androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                androidx.exifinterface.media.ExifInterface.ORIENTATION_UNDEFINED
            )) {
                androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL ->
                    context.getString(R.string.prop_orientation_normal)
                androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90 ->
                    context.getString(R.string.prop_orientation_rotate_90)
                androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_180 ->
                    context.getString(R.string.prop_orientation_rotate_180)
                androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270 ->
                    context.getString(R.string.prop_orientation_rotate_270)
                androidx.exifinterface.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL ->
                    context.getString(R.string.prop_orientation_flip_h)
                androidx.exifinterface.media.ExifInterface.ORIENTATION_FLIP_VERTICAL ->
                    context.getString(R.string.prop_orientation_flip_v)
                androidx.exifinterface.media.ExifInterface.ORIENTATION_TRANSPOSE ->
                    context.getString(R.string.prop_orientation_transpose)
                androidx.exifinterface.media.ExifInterface.ORIENTATION_TRANSVERSE ->
                    context.getString(R.string.prop_orientation_transverse)
                else -> null
            }
            orientationText?.let { media += PropItem(context.getString(R.string.prop_exif_orientation), it) }
            val latLong = exif.latLong
            if (latLong != null && latLong.size >= 2) {
                media += PropItem(
                    context.getString(R.string.prop_exif_gps),
                    String.format(Locale.US, "%.6f, %.6f", latLong[0], latLong[1])
                )
            }
            if (!hasResolution) {
                val w = exif.getAttributeInt(androidx.exifinterface.media.ExifInterface.TAG_IMAGE_WIDTH, 0)
                val h = exif.getAttributeInt(androidx.exifinterface.media.ExifInterface.TAG_IMAGE_LENGTH, 0)
                if (w > 0 && h > 0) {
                    media += PropItem(context.getString(R.string.prop_media_resolution), "${w}x$h")
                    hasResolution = true
                }
            }
        } catch (e: Throwable) { /* 忽略，无 EXIF 或无法解析 */ }
    }

    // ===== APK 信息（直接解析 APK 文件本身）=====
    if (!entry.isDirectory && ext == "apk") {
        try {
            val pm = context.packageManager
            @Suppress("DEPRECATION")
            val flags = android.content.pm.PackageManager.GET_PERMISSIONS or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                    android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
                else android.content.pm.PackageManager.GET_SIGNATURES
            val info = pm.getPackageArchiveInfo(entry.path, flags)
            val appInfo = info?.applicationInfo
            if (info != null && appInfo != null) {
                apk += PropItem(context.getString(R.string.prop_apk_package), info.packageName)
                info.versionName?.takeIf { it.isNotBlank() }?.let {
                    apk += PropItem(context.getString(R.string.prop_apk_version_name), it)
                }
                @Suppress("DEPRECATION")
                val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    info.longVersionCode
                } else {
                    info.versionCode.toLong()
                }
                apk += PropItem(context.getString(R.string.prop_apk_version_code), versionCode.toString())
                apk += PropItem(context.getString(R.string.prop_apk_min_sdk), appInfo.minSdkVersion.toString())
                apk += PropItem(context.getString(R.string.prop_apk_target_sdk), appInfo.targetSdkVersion.toString())
                val permissions = info.requestedPermissions?.filter { it.isNotBlank() }
                if (!permissions.isNullOrEmpty()) {
                    apk += PropItem(context.getString(R.string.prop_apk_permissions), permissions.joinToString("\n"))
                }
                // 签名证书
                val certBytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
                } else {
                    @Suppress("DEPRECATION")
                    info.signatures?.firstOrNull()?.toByteArray()
                }
                if (certBytes != null) {
                    try {
                        val cert = java.security.cert.CertificateFactory.getInstance("X.509")
                            .generateCertificate(java.io.ByteArrayInputStream(certBytes))
                            as java.security.cert.X509Certificate
                        apk += PropItem(context.getString(R.string.prop_apk_signer), cert.subjectDN.name)
                        apk += PropItem(
                            context.getString(R.string.prop_apk_cert_validity),
                            "${Format.time(cert.notBefore.time)} ~ ${Format.time(cert.notAfter.time)}"
                        )
                    } catch (e: Throwable) { /* 忽略证书解析失败 */ }
                }
                // 支持的 ABI：读取 APK 内 lib/<abi>/ 目录
                try {
                    val abis = mutableSetOf<String>()
                    val abiPattern = Regex("^lib/([^/]+)/")
                    java.util.zip.ZipFile(entry.path).use { zip ->
                        val entries = zip.entries()
                        while (entries.hasMoreElements()) {
                            abiPattern.find(entries.nextElement().name)?.let { abis += it.groupValues[1] }
                        }
                    }
                    if (abis.isNotEmpty()) {
                        apk += PropItem(context.getString(R.string.prop_apk_abis), abis.sorted().joinToString(", "))
                    }
                } catch (e: Throwable) { /* 忽略 */ }
            }
        } catch (e: Throwable) { /* 忽略，无法解析为 APK */ }
    }

    return MorePropsResult(basic, posix, dos, storage, media, apk)
}

/** 权限集合转八进制字符串（如 "0755"）。 */
private fun permsToOctal(perms: Set<java.nio.file.attribute.PosixFilePermission>): String {
    var r = 0
    if (perms.contains(java.nio.file.attribute.PosixFilePermission.OWNER_READ)) r = r or 256
    if (perms.contains(java.nio.file.attribute.PosixFilePermission.OWNER_WRITE)) r = r or 128
    if (perms.contains(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE)) r = r or 64
    if (perms.contains(java.nio.file.attribute.PosixFilePermission.GROUP_READ)) r = r or 32
    if (perms.contains(java.nio.file.attribute.PosixFilePermission.GROUP_WRITE)) r = r or 16
    if (perms.contains(java.nio.file.attribute.PosixFilePermission.GROUP_EXECUTE)) r = r or 8
    if (perms.contains(java.nio.file.attribute.PosixFilePermission.OTHERS_READ)) r = r or 4
    if (perms.contains(java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE)) r = r or 2
    if (perms.contains(java.nio.file.attribute.PosixFilePermission.OTHERS_EXECUTE)) r = r or 1
    return "0" + r.toString(8).padStart(3, '0')
}

/** 权限集合转 rwx 字符串（如 "rwxr-xr--"）。 */
private fun rwxString(perms: Set<java.nio.file.attribute.PosixFilePermission>): String {
    fun bit(r: Boolean, w: Boolean, x: Boolean) =
        (if (r) "r" else "-") + (if (w) "w" else "-") + (if (x) "x" else "-")
    return bit(
        perms.contains(java.nio.file.attribute.PosixFilePermission.OWNER_READ),
        perms.contains(java.nio.file.attribute.PosixFilePermission.OWNER_WRITE),
        perms.contains(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE)
    ) + bit(
        perms.contains(java.nio.file.attribute.PosixFilePermission.GROUP_READ),
        perms.contains(java.nio.file.attribute.PosixFilePermission.GROUP_WRITE),
        perms.contains(java.nio.file.attribute.PosixFilePermission.GROUP_EXECUTE)
    ) + bit(
        perms.contains(java.nio.file.attribute.PosixFilePermission.OTHERS_READ),
        perms.contains(java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE),
        perms.contains(java.nio.file.attribute.PosixFilePermission.OTHERS_EXECUTE)
    )
}

/** 毫秒时长格式化为 mm:ss 或 h:mm:ss。 */
private fun formatDuration(ms: Long): String {
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) String.format(java.util.Locale.getDefault(), "%d:%02d:%02d", h, m, s)
    else String.format(java.util.Locale.getDefault(), "%d:%02d", m, s)
}

// ==================== 批量重命名 ====================

private enum class BatchMode { NUMBERED, REPLACE, AFFIX }

/** 批量重命名：序号 / 查找替换 / 前后缀，实时预览。 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun BatchRenameDialog(
    entries: List<VfsEntry>,
    onApply: (List<Pair<VfsEntry, String>>) -> Unit,
    onDismiss: () -> Unit
) {
    var mode by remember { mutableStateOf(BatchMode.NUMBERED) }
    var template by remember { mutableStateOf("file_") }
    var startIndex by remember { mutableStateOf("1") }
    var findText by remember { mutableStateOf("") }
    var replaceText by remember { mutableStateOf("") }
    var prefix by remember { mutableStateOf("") }
    var suffix by remember { mutableStateOf("") }

    val preview: List<Pair<VfsEntry, String>> = remember(mode, template, startIndex, findText, replaceText, prefix, suffix, entries) {
        entries.mapIndexed { index, e ->
            val dot = e.name.lastIndexOf('.')
            val base = if (dot > 0) e.name.substring(0, dot) else e.name
            val ext = if (dot > 0) e.name.substring(dot) else ""
            val newName = when (mode) {
                BatchMode.NUMBERED -> {
                    val n = (startIndex.toIntOrNull() ?: 1) + index
                    "$template${n.toString().padStart(3, '0')}$ext"
                }
                BatchMode.REPLACE ->
                    if (findText.isEmpty()) e.name
                    else e.name.replace(findText, replaceText)
                BatchMode.AFFIX -> "$prefix$base$suffix$ext"
            }
            e to newName
        }.filter { (e, n) -> n != e.name }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dlg_batch_rename_count, entries.size)) },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = mode == BatchMode.NUMBERED,
                        onClick = { mode = BatchMode.NUMBERED },
                        label = { Text(stringResource(R.string.br_numbering)) }
                    )
                    FilterChip(
                        selected = mode == BatchMode.REPLACE,
                        onClick = { mode = BatchMode.REPLACE },
                        label = { Text(stringResource(R.string.br_replace)) }
                    )
                    FilterChip(
                        selected = mode == BatchMode.AFFIX,
                        onClick = { mode = BatchMode.AFFIX },
                        label = { Text(stringResource(R.string.br_affix)) }
                    )
                }
                Spacer(Modifier.height(8.dp))
                when (mode) {
                    BatchMode.NUMBERED -> {
                        OutlinedTextField(
                            value = template, onValueChange = { template = it },
                            label = { Text(stringResource(R.string.br_template)) },
                            singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = startIndex, onValueChange = { startIndex = it.filter { c -> c.isDigit() } },
                            label = { Text(stringResource(R.string.br_start)) },
                            singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                    }
                    BatchMode.REPLACE -> {
                        OutlinedTextField(
                            value = findText, onValueChange = { findText = it },
                            label = { Text(stringResource(R.string.br_find)) },
                            singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = replaceText, onValueChange = { replaceText = it },
                            label = { Text(stringResource(R.string.br_to)) },
                            singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                    }
                    BatchMode.AFFIX -> {
                        OutlinedTextField(
                            value = prefix, onValueChange = { prefix = it },
                            label = { Text(stringResource(R.string.br_prefix)) },
                            singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = suffix, onValueChange = { suffix = it },
                            label = { Text(stringResource(R.string.br_suffix)) },
                            singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.br_preview, preview.size), style = MaterialTheme.typography.labelLarge)
                LazyColumn(modifier = Modifier.height(160.dp)) {
                    items(preview) { (e, n) ->
                        Text(
                            "${e.name} → $n",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onApply(preview) },
                enabled = preview.isNotEmpty()
            ) { Text(stringResource(R.string.dlg_batch_rename_apply)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

// ==================== 目录跳转 ====================

/** 目录跳转：直接输入路径打开。 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun JumpToPathDialog(
    initialPath: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember { mutableStateOf(initialPath) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dlg_jump_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.dlg_jump_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (text.isNotBlank()) onConfirm(text.trim()) },
                enabled = text.isNotBlank()
            ) { Text(stringResource(R.string.dlg_jump_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

// ==================== 搜索设置 Dialog ====================

/**
 * 搜索设置对话框（新规格）。
 *
 * 基础区域：标题"搜索"、文件名输入框（提示"文件名通配符表达式 (* 和 ?)"，默认 .db）。
 * 基础选项：复选框"搜索子目录"（默认勾选）、"高级搜索"（默认未勾选）。
 * 高级搜索区域（条件渲染，勾选"高级搜索"时展开）：
 *  - 按文件大小过滤（≥/≤/>/</= 操作符 + 数值+单位）
 *  - 按修改时间过滤（任意时间/指定时间段，日期选择器）
 *  - 文件中包含内容（文本输入框）
 *  - 区分大小写（复选框，默认未勾选）
 *  - 正则表达式（复选框，默认未勾选；勾选后输入框按正则解析）
 *
 * 条件之间为 AND 关系。点击"确定"触发搜索，"取消"关闭并清空条件。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchSettingsDialog(
    initialQuery: String,
    initialOptions: com.freefile.search.SearchOptions,
    indexEnabled: Boolean,
    indexState: com.freefile.search.IndexState,
    /** 当前列表是否已处于搜索结果状态（决定是否提供"在结果中搜索"）。 */
    inSearchMode: Boolean = false,
    onBuildIndex: () -> Unit,
    onConfirm: (query: String, opts: com.freefile.search.SearchOptions) -> Unit,
    onDismiss: () -> Unit
) {
    // 基础
    var query by remember { mutableStateOf(initialQuery) }
    var searchSubDirs by remember { mutableStateOf(initialOptions.searchDepth != 0) }
    var advanced by remember { mutableStateOf(initialOptions.advanced) }
    // 匹配规则（从高级区移到基础区，随时可用）
    var regex by remember { mutableStateOf(initialOptions.regex) }
    var exactName by remember { mutableStateOf(initialOptions.exactName) }
    var caseSensitive by remember { mutableStateOf(initialOptions.caseSensitive) }
    var useIndex by remember { mutableStateOf(initialOptions.useIndex) }
    var searchInResults by remember {
        mutableStateOf(inSearchMode && initialOptions.searchInResults)
    }
    // 高级
    var sizeOp by remember { mutableStateOf(initialOptions.sizeOp) }
    var sizeValue by remember { mutableStateOf(
        if (initialOptions.sizeBytes > 0) (initialOptions.sizeBytes / 1024).toString() else "512"
    ) }
    var sizeUnit by remember { mutableStateOf("KB") } // B/KB/MB/GB
    var timeFrom by remember { mutableStateOf(initialOptions.timeFrom) }
    var timeTo by remember { mutableStateOf(initialOptions.timeTo) }
    var contentPattern by remember { mutableStateOf(initialOptions.contentPattern) }
    var showTimeFromPicker by remember { mutableStateOf(false) }
    var showTimeToPicker by remember { mutableStateOf(false) }

    // 正则合法性校验：非法时禁用"确定"并给出提示，避免静默搜不到结果
    val nameRegexInvalid = regex && query.isNotBlank() &&
        runCatching { Regex(query) }.isFailure
    val contentRegexInvalid = regex && advanced && contentPattern.isNotBlank() &&
        runCatching { Regex(contentPattern) }.isFailure

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.search_settings_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                // ---- 基础区域：文件名匹配表达式输入框 ----
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.search_query_label)) },
                    placeholder = { Text(stringResource(R.string.search_query_placeholder)) },
                    singleLine = true,
                    isError = nameRegexInvalid,
                    supportingText = {
                        Text(
                            when {
                                nameRegexInvalid -> stringResource(R.string.search_regex_invalid)
                                regex -> stringResource(R.string.search_regex_hint)
                                else -> stringResource(R.string.search_plain_hint)
                            },
                            style = MaterialTheme.typography.labelSmall
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))

                // ---- 基础选项 ----
                if (inSearchMode) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = searchInResults,
                            onCheckedChange = { searchInResults = it }
                        )
                        Text(
                            stringResource(R.string.search_in_results),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = searchSubDirs,
                        onCheckedChange = { searchSubDirs = it }
                    )
                    Text(
                        stringResource(R.string.search_subdirs),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                // 匹配规则：区分大小写 / 完全匹配 / 正则表达式（不再藏在高级搜索里）
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = caseSensitive, onCheckedChange = { caseSensitive = it })
                    Text(
                        stringResource(R.string.search_case_sensitive),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.width(8.dp))
                    Checkbox(checked = exactName, onCheckedChange = { exactName = it })
                    Text(
                        stringResource(R.string.search_exact_match),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = regex, onCheckedChange = { regex = it })
                    Text(
                        stringResource(R.string.search_use_regex),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.width(8.dp))
                    Checkbox(checked = useIndex, onCheckedChange = { useIndex = it })
                    Text(
                        stringResource(R.string.search_use_index),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when {
                            indexState is com.freefile.search.IndexState.Building ->
                                stringResource(R.string.search_index_building)
                            indexState is com.freefile.search.IndexState.Ready ->
                                stringResource(R.string.search_index_ready_hint)
                            else -> stringResource(R.string.search_index_not_ready)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (indexEnabled && indexState !is com.freefile.search.IndexState.Building) {
                    TextButton(onClick = onBuildIndex) {
                        Text(stringResource(R.string.search_index_build))
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = advanced,
                        onCheckedChange = { advanced = it }
                    )
                    Text(
                        stringResource(R.string.search_advanced),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }

                // ---- 高级搜索区域（条件渲染） ----
                if (advanced) {
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))

                    // 大小过滤
                    Text(
                        stringResource(R.string.search_size_filter),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = sizeOp == SizeOp.NONE,
                            onClick = { sizeOp = SizeOp.NONE },
                            label = { Text(stringResource(R.string.search_size_any)) }
                        )
                        listOf(
                            SizeOp.GE to stringResource(R.string.search_size_ge),
                            SizeOp.LE to stringResource(R.string.search_size_le),
                            SizeOp.GT to stringResource(R.string.search_size_gt),
                            SizeOp.LT to stringResource(R.string.search_size_lt),
                            SizeOp.EQ to stringResource(R.string.search_size_eq)
                        ).forEach { (op, label) ->
                            FilterChip(
                                selected = sizeOp == op,
                                onClick = { sizeOp = op },
                                label = { Text(label) }
                            )
                        }
                    }
                    if (sizeOp != SizeOp.NONE) {
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedTextField(
                                value = sizeValue,
                                onValueChange = { sizeValue = it.filter { ch -> ch.isDigit() } },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                                textStyle = MaterialTheme.typography.bodySmall
                            )
                            listOf("B", "KB", "MB", "GB").forEach { u ->
                                FilterChip(
                                    selected = sizeUnit == u,
                                    onClick = { sizeUnit = u },
                                    label = { Text(u) }
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    // 修改时间过滤
                    Text(
                        stringResource(R.string.search_time_filter),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (timeFrom > 0) timeFrom = 0 else showTimeFromPicker = true
                            }
                        ) {
                            Text(
                                if (timeFrom > 0) Format.time(timeFrom)
                                else stringResource(R.string.search_time_any)
                            )
                        }
                        Text("—", style = MaterialTheme.typography.bodyMedium)
                        OutlinedButton(
                            onClick = {
                                if (timeTo > 0) timeTo = 0 else showTimeToPicker = true
                            }
                        ) {
                            Text(
                                if (timeTo > 0) Format.time(timeTo)
                                else stringResource(R.string.search_time_any)
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    // 文件内容
                    OutlinedTextField(
                        value = contentPattern,
                        onValueChange = { contentPattern = it },
                        label = { Text(stringResource(R.string.search_content_label)) },
                        singleLine = true,
                        isError = contentRegexInvalid,
                        supportingText = if (contentRegexInvalid) {
                            { Text(stringResource(R.string.search_regex_invalid)) }
                        } else null,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))
                    // 本次搜索的索引状态提示
                    Text(
                        when {
                            !useIndex ->
                                stringResource(R.string.search_live_hint)
                            contentPattern.isNotBlank() ->
                                stringResource(R.string.search_index_content_fallback)
                            indexState is com.freefile.search.IndexState.Ready ->
                                stringResource(R.string.search_index_hint)
                            indexState is com.freefile.search.IndexState.Building ->
                                stringResource(R.string.search_index_building)
                            else -> stringResource(R.string.search_live_hint)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    // 计算大小字节数
                    val szNum = sizeValue.toLongOrNull() ?: 0L
                    val szBytes = when (sizeUnit) {
                        "B" -> szNum
                        "KB" -> szNum * 1024
                        "MB" -> szNum * 1024 * 1024
                        "GB" -> szNum * 1024 * 1024 * 1024
                        else -> szNum
                    }
                    onConfirm(
                        query,
                        com.freefile.search.SearchOptions(
                            searchDepth = if (searchSubDirs) -1 else 0,
                            advanced = advanced,
                            regex = regex,
                            caseSensitive = caseSensitive,
                            exactName = exactName,
                            searchInResults = inSearchMode && searchInResults,
                            sizeOp = sizeOp,
                            sizeBytes = szBytes,
                            timeFrom = timeFrom,
                            timeTo = timeTo,
                            contentPattern = contentPattern,
                            useIndex = useIndex
                        )
                    )
                },
                enabled = query.isNotBlank() && !nameRegexInvalid && !contentRegexInvalid
            ) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )

    // 日期选择器：起始（使用 Android 原生 DatePickerDialog，无 Compose 版本依赖）
    if (showTimeFromPicker) {
        val context = LocalContext.current
        val cal = java.util.Calendar.getInstance().apply {
            if (timeFrom > 0) timeInMillis = timeFrom
        }
        LaunchedEffect(showTimeFromPicker) {
            android.app.DatePickerDialog(
                context,
                { _, year, month, day ->
                    val c = java.util.Calendar.getInstance().apply {
                        set(year, month, day, 0, 0, 0)
                        set(java.util.Calendar.MILLISECOND, 0)
                    }
                    timeFrom = c.timeInMillis
                    showTimeFromPicker = false
                },
                cal.get(java.util.Calendar.YEAR),
                cal.get(java.util.Calendar.MONTH),
                cal.get(java.util.Calendar.DAY_OF_MONTH)
            ).apply {
                setOnCancelListener { showTimeFromPicker = false }
                show()
            }
        }
    }
    // 日期选择器：结束
    if (showTimeToPicker) {
        val context = LocalContext.current
        val cal = java.util.Calendar.getInstance().apply {
            if (timeTo > 0) timeInMillis = timeTo
        }
        LaunchedEffect(showTimeToPicker) {
            android.app.DatePickerDialog(
                context,
                { _, year, month, day ->
                    val c = java.util.Calendar.getInstance().apply {
                        set(year, month, day, 23, 59, 59)
                        set(java.util.Calendar.MILLISECOND, 999)
                    }
                    timeTo = c.timeInMillis
                    showTimeToPicker = false
                },
                cal.get(java.util.Calendar.YEAR),
                cal.get(java.util.Calendar.MONTH),
                cal.get(java.util.Calendar.DAY_OF_MONTH)
            ).apply {
                setOnCancelListener { showTimeToPicker = false }
                show()
            }
        }
    }
}

/** 简易水平分隔线（避免引入额外 import）。 */
@Composable
private fun HorizontalDivider() {
    androidx.compose.material3.Divider(
        color = MaterialTheme.colorScheme.outlineVariant
    )
}

// ==================== 解压确认 ====================

/** 解压确认：展示并允许修改目标目录（默认压缩包同级同名文件夹）。 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ConfirmExtractDialog(
    archiveName: String,
    defaultTargetDir: String,
    onConfirm: (targetDir: String) -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember { mutableStateOf(defaultTargetDir) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dlg_extract_name, archiveName)) },
        text = {
            Column {
                Text(stringResource(R.string.dlg_extract_to), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(stringResource(R.string.dlg_extract_target_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (text.isNotBlank()) onConfirm(text.trim()) },
                enabled = text.isNotBlank()
            ) { Text(stringResource(R.string.dlg_extract_start)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

/** 创建压缩包：选择格式、压缩级别、分卷大小（仅 ZIP）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompressDialog(
    count: Int,
    defaultDestination: String,
    onConfirm: (
        destination: String,
        format: CompressionEngine.Format,
        level: CompressionEngine.Level,
        splitMb: Long
    ) -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember { mutableStateOf(defaultDestination) }
    var level by remember { mutableStateOf(CompressionEngine.Level.NORMAL) }
    var format by remember { mutableStateOf(CompressionEngine.Format.ZIP) }
    var splitMbText by remember { mutableStateOf("0") }
    var formatExpanded by remember { mutableStateOf(false) }
    var levelExpanded by remember { mutableStateOf(false) }

    val isZip = format == CompressionEngine.Format.ZIP

    // 切换格式时同步更新目标路径扩展名
    fun updateExtension(newFormat: CompressionEngine.Format) {
        val path = text
        val oldExtension = CompressionEngine.Format.entries
            .map { it.extension }
            .sortedByDescending { it.length }
            .firstOrNull { path.endsWith(".$it", ignoreCase = true) }
        val base = if (oldExtension != null) path.dropLast(oldExtension.length + 1) else path
        text = "$base.${newFormat.extension}"
    }

    val splitMb = splitMbText.toLongOrNull()?.coerceAtLeast(0L) ?: 0L

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dlg_compress_name, count)) },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(stringResource(R.string.dlg_compress_target_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))

                // 格式下拉
                Text(stringResource(R.string.dlg_compress_format_label), style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(4.dp))
                ExposedDropdownMenuBox(
                    expanded = formatExpanded,
                    onExpandedChange = { formatExpanded = it }
                ) {
                    OutlinedTextField(
                        value = format.name,
                        onValueChange = {},
                        readOnly = true,
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = formatExpanded) },
                        modifier = Modifier.menuAnchor().fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = formatExpanded,
                        onDismissRequest = { formatExpanded = false }
                    ) {
                        CompressionEngine.Format.entries.forEach { candidate ->
                            DropdownMenuItem(
                                text = { Text(candidate.name) },
                                onClick = {
                                    if (candidate != format) {
                                        format = candidate
                                        updateExtension(candidate)
                                    }
                                    formatExpanded = false
                                }
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))

                // 压缩级别下拉
                Text(stringResource(R.string.dlg_compress_level_label), style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(4.dp))
                ExposedDropdownMenuBox(
                    expanded = levelExpanded,
                    onExpandedChange = { levelExpanded = it }
                ) {
                    OutlinedTextField(
                        value = level.name,
                        onValueChange = {},
                        readOnly = true,
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = levelExpanded) },
                        modifier = Modifier.menuAnchor().fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = levelExpanded,
                        onDismissRequest = { levelExpanded = false }
                    ) {
                        CompressionEngine.Level.entries.forEach { candidate ->
                            DropdownMenuItem(
                                text = { Text(candidate.name) },
                                onClick = { level = candidate; levelExpanded = false }
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))

                // 分卷大小（仅 ZIP）
                OutlinedTextField(
                    value = splitMbText,
                    onValueChange = { if (it.all { c -> c.isDigit() }) splitMbText = it },
                    label = { Text(stringResource(R.string.dlg_compress_split_label)) },
                    singleLine = true,
                    enabled = isZip,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    stringResource(R.string.dlg_compress_split_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (text.isNotBlank()) {
                        onConfirm(
                            text.trim(),
                            format,
                            level,
                            splitMb
                        )
                    }
                },
                enabled = text.isNotBlank()
            ) { Text(stringResource(R.string.dlg_compress_start)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
fun ConfirmOverwriteDialog(
    path: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dlg_compress_overwrite_title)) },
        text = { Text(stringResource(R.string.dlg_compress_overwrite_message, path)) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.dlg_compress_overwrite_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

// ==================== 冲突处理 ====================

/** 冲突对话框：全局策略 + 逐条决策。 */
@Composable
fun ConflictDialog(
    kindLabel: String,
    conflicts: List<Conflict>,
    onResolve: (ConflictResolution) -> Unit,
    onDismiss: () -> Unit
) {
    val decisions = remember { androidx.compose.runtime.mutableStateMapOf<String, ConflictAction>() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.conflict_detected, conflicts.size)) },
        text = {
            Column {
                Text(stringResource(R.string.conflict_desc, kindLabel))
                Spacer(Modifier.height(8.dp))
                LazyColumn(modifier = Modifier.height(220.dp)) {
                    items(conflicts.take(10)) { c ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                entryIcon(c.source),
                                contentDescription = null,
                                tint = entryIconTint(c.source),
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                c.source.name,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall
                            )
                            listOf(
                                ConflictAction.OVERWRITE to stringResource(R.string.action_overwrite),
                                ConflictAction.SKIP to stringResource(R.string.action_skip),
                                ConflictAction.RENAME to stringResource(R.string.action_rename)
                            ).forEach { (action, label) ->
                                val selected = decisions[c.source.path] == action
                                Text(
                                    label,
                                    modifier = Modifier
                                        .clickable { decisions[c.source.path] = action }
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    if (conflicts.size > 10) {
                        item { Text(stringResource(R.string.conflict_more, conflicts.size), style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = { onResolve(ConflictResolution.OverwriteAll) }) { Text(stringResource(R.string.resolve_overwrite_all)) }
                TextButton(onClick = { onResolve(ConflictResolution.RenameAll) }) { Text(stringResource(R.string.resolve_rename_all)) }
                TextButton(onClick = {
                    onResolve(ConflictResolution.PerFile(decisions.toMap()))
                }) { Text(stringResource(R.string.resolve_selected)) }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onResolve(ConflictResolution.SkipAll) }) { Text(stringResource(R.string.resolve_skip_all)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        }
    )
}

// ==================== 任务进度 ====================

/** 底部任务进度卡片：显示当前任务进度，支持取消。 */
@Composable
fun TaskProgressCard(
    task: com.freefile.operations.TransferManager.Task,
    onCancel: (Long) -> Unit,
    onDismiss: (Long) -> Unit,
    onRetry: (Long) -> Unit = {}
) {
    val p = task.progress
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    task.title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                when (p.state) {
                    com.freefile.operations.TaskState.RUNNING -> IconButton(
                        onClick = { onCancel(p.taskId) },
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.cancel), modifier = Modifier.size(16.dp))
                    }
                    else -> IconButton(
                        onClick = { onDismiss(p.taskId) },
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.close), modifier = Modifier.size(16.dp))
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            when (p.state) {
                com.freefile.operations.TaskState.RUNNING -> {
                    if (p.totalBytes > 0) {
                        LinearProgressIndicator(
                            progress = p.percent / 100f,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "${p.filesDone}/${p.totalFiles} · ${Format.size(p.bytesDone)}/${Format.size(p.totalBytes)} · ${p.currentFile.substringAfterLast('/')}",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            "${p.filesDone}/${p.totalFiles} · ${p.currentFile.substringAfterLast('/')}",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
                com.freefile.operations.TaskState.DONE -> Text(
                    stringResource(R.string.status_done),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelMedium
                )
                com.freefile.operations.TaskState.CANCELLED -> Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.status_cancelled),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { onRetry(p.taskId) }) {
                        Text(stringResource(R.string.task_retry))
                    }
                }
                com.freefile.operations.TaskState.FAILED -> Column {
                    Text(
                        stringResource(R.string.status_failed, p.error ?: "-"),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 2
                    )
                    TextButton(onClick = { onRetry(p.taskId) }) {
                        Text(stringResource(R.string.task_retry))
                    }
                }
            }
        }
    }
}
