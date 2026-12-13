package com.freefile.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.freefile.ui.editor.EditorOpenRequest
import com.freefile.ui.editor.TextEditorScreen
import com.freefile.ui.theme.FreeFileTheme
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/**
 * 文本编辑器 Activity：独立任务栈运行。
 *
 * 支持：
 *  - 内部打开：[EXTRA_FILE_PATH] / [EXTRA_FILE_PATHS]
 *  - 外部 VIEW / SEND / SEND_MULTIPLE（文本、json、xml 等），可写回原 URI
 *  - 系统文档选择器打开与“另存为”
 *  - singleTop 时通过 [EditorOpenBus] 在已有窗口内追加标签
 */
class TextEditorActivity : AppCompatActivity() {

    private lateinit var createDocument: ActivityResultLauncher<String>
    private lateinit var openDocument: ActivityResultLauncher<Array<String>>
    private var pendingSaveAs: ((Uri?) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        createDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            val callback = pendingSaveAs
            pendingSaveAs = null
            callback?.invoke(uri)
        }
        openDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                takePersistable(uri)
                EditorOpenBus.emit(EditorOpenRequest(uriStrings = listOf(uri.toString())))
            }
        }

        val initial = if (savedInstanceState == null) parseIntent(intent) else null
        initial?.let { takePersistable(it) }

        setContent {
            FreeFileTheme {
                TextEditorScreen(
                    initialRequest = initial,
                    openRequests = EditorOpenBus.requests,
                    onBack = { finish() },
                    onRequestSaveAs = { name, callback ->
                        pendingSaveAs = callback
                        runCatching { createDocument.launch(name) }
                            .onFailure {
                                pendingSaveAs = null
                                callback(null)
                            }
                    },
                    onRequestOpenFile = {
                        runCatching { openDocument.launch(OPEN_MIME_TYPES) }
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val request = parseIntent(intent) ?: return
        request.uriStrings.forEach { takePersistable(Uri.parse(it)) }
        EditorOpenBus.emit(request)
    }

    private fun takePersistable(request: EditorOpenRequest) {
        request.uriStrings.forEach { takePersistable(Uri.parse(it)) }
    }

    private fun takePersistable(uri: Uri) {
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
    }

    private fun parseIntent(intent: Intent?): EditorOpenRequest? {
        if (intent == null) return null
        val paths = mutableListOf<String>()
        val uris = mutableListOf<String>()
        var text: String? = null
        var name: String? = null

        intent.getStringArrayListExtra(EXTRA_FILE_PATHS)?.let(paths::addAll)
        intent.getStringExtra(EXTRA_FILE_PATH)?.let(paths::add)

        when (intent.action) {
            Intent.ACTION_VIEW -> intent.data?.let { sortUri(it, paths, uris) }
            Intent.ACTION_SEND -> {
                val stream = parcelableUri(intent, Intent.EXTRA_STREAM)
                if (stream != null) {
                    sortUri(stream, paths, uris)
                } else {
                    text = intent.getStringExtra(Intent.EXTRA_TEXT)
                    name = intent.getStringExtra(Intent.EXTRA_TITLE)
                        ?: intent.getStringExtra(Intent.EXTRA_SUBJECT)
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                parcelableUris(intent, Intent.EXTRA_STREAM).forEach { sortUri(it, paths, uris) }
            }
        }

        if (paths.isEmpty() && uris.isEmpty() && text == null) return null
        return EditorOpenRequest(paths, uris, text, name)
    }

    private fun parcelableUri(intent: Intent, key: String): Uri? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(key, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(key)
        }

    private fun parcelableUris(intent: Intent, key: String): List<Uri> =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableArrayListExtra(key, Uri::class.java) ?: emptyList()
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<Uri>(key) ?: emptyList()
        }

    private fun sortUri(uri: Uri, paths: MutableList<String>, uris: MutableList<String>) {
        when (uri.scheme?.lowercase()) {
            "file" -> uri.path?.let(paths::add)
            "content", "android.resource" -> uris.add(uri.toString())
            null -> paths.add(uri.toString())
            else -> uris.add(uri.toString())
        }
    }

    companion object {
        const val EXTRA_FILE_PATH = "file_path"
        const val EXTRA_FILE_PATHS = "file_paths"

        private val OPEN_MIME_TYPES = arrayOf(
            "text/*",
            "application/json",
            "application/xml",
            "application/javascript",
            "application/x-sh"
        )
    }
}

/** Activity 运行期间追加打开请求（onNewIntent / 文档选择器）。 */
object EditorOpenBus {
    private val mutable = MutableSharedFlow<EditorOpenRequest>(extraBufferCapacity = 8)
    val requests: SharedFlow<EditorOpenRequest> = mutable

    fun emit(request: EditorOpenRequest) {
        if (!request.isEmpty) mutable.tryEmit(request)
    }
}
