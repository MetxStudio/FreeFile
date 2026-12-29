package com.freefile.ui.editor

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.freefile.R
import com.freefile.vfs.ArchiveEngine
import com.freefile.vfs.EngineSelector
import com.freefile.vfs.pathName
import com.freefile.vfs.remote.RemoteEngine
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.EventReceiver
import io.github.rosemoe.sora.event.SelectionChangeEvent
import io.github.rosemoe.sora.event.Unsubscribe
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.langs.textmate.TextMateColorScheme
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.widget.CodeEditor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** 可完整载入并编辑的大小上限；超过则只读打开。 */
private const val MAX_EDITABLE_BYTES = 8L * 1024 * 1024

/** 超过该大小进入大文件模式（关闭语法高亮、撤销与自动换行）。 */
private const val LARGE_FILE_BYTES = 512L * 1024

/** 一次文件加载的结果。 */
private class LoadedDoc(
    val source: DocumentSource,
    val name: String,
    val encoding: TextEncoding,
    val eol: Eol,
    val text: String,
    val language: Language?,
    val scope: String?,
    val readOnly: Boolean,
    val tooLarge: Boolean,
    val restoredDraft: Boolean
)

/** 键盘事件拦截：返回 true 表示已处理。 */
private class ShortcutEditor(
    context: Context,
    private val handler: (Int, KeyEvent) -> Boolean
) : CodeEditor(context) {
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (handler(keyCode, event)) return true
        return super.onKeyDown(keyCode, event)
    }
}

/**
 * 多标签编辑器会话。
 *
 * 每个标签拥有独立的 [CodeEditor]（独立撤销栈、光标与滚动位置），统一挂载在
 * 同一个 FrameLayout 中，通过可见性切换。会话负责：
 *  - 打开本地文件 / SAF URI / 分享文本
 *  - 编码与 EOL 探测、原子保存、SAF 写回、另存为
 *  - 定时草稿 + 自动保存 + 重启恢复（多标签会话与未保存草稿）
 *  - 编辑器设置、主题、语言切换与硬件键盘快捷键
 */
class EditorSession(
    private val context: Context,
    private val host: FrameLayout,
    private val onMessage: (String) -> Unit
) {

    private val appContext: Context = context.applicationContext
    private val prefs = EditorPrefs(appContext)
    private val drafts = DraftStore(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val tabs = mutableStateListOf<EditorTab>()
    var activeId by mutableStateOf<String?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var settings by mutableStateOf(prefs.loadSettings())
        private set

    var dark: Boolean = false
    var onShortcut: ((Int, KeyEvent) -> Boolean)? = null
    var onRequestSaveAs: ((String, (Uri?) -> Unit) -> Unit)? = null
    var onRequestOpenFile: (() -> Unit)? = null

    private var loadingCount = 0
    private var suppressChanges = 0
    private var autosaveJob: Job? = null

    val activeTab: EditorTab?
        get() = tabs.firstOrNull { it.id == activeId }

    val activeEditor: CodeEditor?
        get() = activeTab?.editor

    init {
        ClipboardHistory.start(appContext, settings.clipboardHistory)
        startAutosaveLoop()
    }

    // ==================== 打开 ====================

    fun handleRequest(request: EditorOpenRequest) {
        if (request.isEmpty) return
        scope.launch {
            request.paths.forEach { openLocal(it) }
            request.uriStrings.forEach { openUri(Uri.parse(it)) }
            request.text?.let {
                openUntitled(it, request.displayName ?: context.getString(R.string.text_editor_untitled))
            }
        }
    }

    /** 冷启动时恢复上次会话（含未保存草稿）。 */
    fun restoreSessionIfEmpty() {
        if (tabs.isNotEmpty()) return
        val json = prefs.loadSessionJson() ?: return
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return
        if (arr.length() == 0) return
        scope.launch {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                when (o.optString("type")) {
                    "local" -> o.optString("value").takeIf { it.isNotEmpty() }?.let { openLocal(it) }
                    "saf" -> o.optString("value").takeIf { it.isNotEmpty() }?.let { openUri(Uri.parse(it)) }
                    "untitled" -> {
                        val id = o.optString("value")
                        if (id.isNotEmpty()) {
                            val draft = drafts.load("untitled:$id")
                            if (draft != null) {
                                openUntitled(
                                    draft.text,
                                    o.optString("name", context.getString(R.string.text_editor_untitled)),
                                    id
                                )
                            }
                        }
                    }
                }
            }
            val wanted = prefs.loadSessionActiveIndex()
            tabs.getOrNull(wanted)?.let { activate(it) }
        }
    }

    private suspend fun openLocal(path: String) {
        val source = DocumentSource.Local(path)
        tabs.firstOrNull { it.source.key == source.key }?.let { activate(it); return }
        beginLoad()
        try {
            val doc = withContext(Dispatchers.IO) { loadLocal(path, useDraft = true) }
            createEditorTab(doc)
        } catch (e: Exception) {
            onMessage(context.getString(R.string.text_editor_open_failed, e.message ?: e.javaClass.simpleName))
        } finally {
            endLoad()
        }
    }

    private suspend fun openUri(uri: Uri) {
        val source = DocumentSource.Saf(uri.toString())
        tabs.firstOrNull { it.source.key == source.key }?.let { activate(it); return }
        beginLoad()
        try {
            val doc = withContext(Dispatchers.IO) { loadUri(uri, useDraft = true) }
            createEditorTab(doc)
        } catch (e: Exception) {
            onMessage(context.getString(R.string.text_editor_open_failed, e.message ?: e.javaClass.simpleName))
        } finally {
            endLoad()
        }
    }

    fun openUntitled(text: String, name: String, id: String = java.util.UUID.randomUUID().toString()) {
        val source = DocumentSource.Untitled(id)
        tabs.firstOrNull { it.source.key == source.key }?.let { activate(it); return }
        val tab = EditorTab(
            source = source,
            displayName = name,
            encoding = TextEncoding.UTF8,
            eol = Eol.detect(text),
            readOnly = false,
            tooLarge = false,
            text = text
        )
        buildEditor(tab)
        tab.modified = true
        tab.lastEditAt = System.currentTimeMillis()
        attachTab(tab)
    }

    private fun loadLocal(path: String, useDraft: Boolean): LoadedDoc {
        val engine = EngineSelector.select(path)
        val raw = engine.openInputStream(path).use { it.readBytes() }
        val encoding = TextCodec.detect(raw)
        val decoded = TextCodec.decode(raw, encoding)
        val eol = Eol.detect(decoded)
        val virtual = ArchiveEngine.isArchivePath(path) || RemoteEngine.isRemotePath(path) ||
            !path.startsWith("/")
        val tooLarge = raw.size > MAX_EDITABLE_BYTES
        val large = raw.size > LARGE_FILE_BYTES
        val writable = !virtual && !tooLarge && runCatching { File(path).canWrite() }.getOrDefault(true)
        val source = DocumentSource.Local(path)
        val mtime = runCatching { File(path).lastModified() }.getOrDefault(0L)
        val draft = if (useDraft && writable) drafts.load(source.key) else null
        val restored = draft != null && (mtime == 0L || draft.savedAt > mtime)
        val text = if (restored) draft!!.text else decoded
        val name = pathName(path)
        val textScope = if (!large) TextMateSupport.scopeNameFor(name) else null
        val language = textScope?.let {
            runCatching { TextMateSupport.languageFor(appContext, name, dark) }.getOrNull()
        }
        return LoadedDoc(
            source = source,
            name = name,
            encoding = encoding,
            eol = eol,
            text = text,
            language = language,
            scope = textScope,
            readOnly = !writable,
            tooLarge = tooLarge,
            restoredDraft = restored
        )
    }

    private fun loadUri(uri: Uri, useDraft: Boolean): LoadedDoc {
        val resolver = appContext.contentResolver
        val raw = resolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IOException("cannot open uri")
        val encoding = TextCodec.detect(raw)
        val decoded = TextCodec.decode(raw, encoding)
        val eol = Eol.detect(decoded)
        val tooLarge = raw.size > MAX_EDITABLE_BYTES
        val large = raw.size > LARGE_FILE_BYTES
        val name = queryDisplayName(uri) ?: uri.lastPathSegment ?: "text"
        val source = DocumentSource.Saf(uri.toString())
        val draft = if (useDraft && !tooLarge) drafts.load(source.key) else null
        val restored = draft != null
        val text = if (restored) draft!!.text else decoded
        val textScope = if (!large) TextMateSupport.scopeNameFor(name) else null
        val language = textScope?.let {
            runCatching { TextMateSupport.languageFor(appContext, name, dark) }.getOrNull()
        }
        return LoadedDoc(
            source = source,
            name = name,
            encoding = encoding,
            eol = eol,
            text = text,
            language = language,
            scope = textScope,
            readOnly = tooLarge,
            tooLarge = tooLarge,
            restoredDraft = restored
        )
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        appContext.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    }.getOrNull()

    private fun createEditorTab(doc: LoadedDoc) {
        val tab = EditorTab(
            source = doc.source,
            displayName = doc.name,
            encoding = doc.encoding,
            eol = doc.eol,
            readOnly = doc.readOnly,
            tooLarge = doc.tooLarge,
            text = doc.text
        )
        tab.currentScope = doc.scope
        buildEditor(tab)
        tab.language = doc.language
        tab.editor?.let { editor ->
            doc.language?.let { editor.setEditorLanguage(it) }
            applyLanguageTabSize(tab)
        }
        if (doc.restoredDraft) {
            tab.modified = true
            tab.lastEditAt = System.currentTimeMillis()
            onMessage(context.getString(R.string.text_editor_draft_restored, tab.displayName))
        }
        attachTab(tab)
    }

    private fun attachTab(tab: EditorTab) {
        tabs.add(tab)
        activate(tab)
        persistNow()
    }

    private fun buildEditor(tab: EditorTab) {
        val editor = ShortcutEditor(context) { code, event -> onShortcut?.invoke(code, event) ?: false }
        tab.editor = editor
        suppressChanges++
        editor.setText(tab.text)
        suppressChanges--
        editor.setTypefaceText(Typeface.MONOSPACE)
        // 使用 sora-editor 自绘的可拖动滚动条；不要调用 View 的 setScrollbarFadingEnabled，
        // 纯代码创建的视图没有系统 ScrollBarDrawable，会在绘制时抛 NullPointerException。
        editor.setScrollBarEnabled(true)
        editor.setLineSeparator(tab.eol.sora)
        editor.setColorSchemeSafe()
        editor.setEditable(!tab.readOnly)
        editor.setUndoEnabled(!tab.tooLarge)
        editor.text.setMaxUndoStackSize(settings.undoLimit)
        editor.getProps().apply {
            autoIndent = true
            symbolPairAutoCompletion = true
            formatPastedText = true
            enhancedHomeAndEnd = true
            deleteEmptyLineFast = true
            mouseContextMenu = true
            highlightMatchingDelimiters = true
            boldMatchingDelimiters = true
        }
        if (tab.tooLarge) {
            editor.setBasicDisplayMode(true)
            editor.setWordwrap(false)
        }
        tab.lineCount = editor.text.lineCount
        applySettings(tab)

        editor.subscribeEvent(
            ContentChangeEvent::class.java,
            object : EventReceiver<ContentChangeEvent> {
                override fun onReceive(event: ContentChangeEvent, unsubscribe: Unsubscribe) {
                    if (suppressChanges > 0) return
                    if (!tab.readOnly) {
                        tab.modified = true
                        tab.userEdited = true
                        tab.lastEditAt = System.currentTimeMillis()
                    }
                    tab.lineCount = editor.text.lineCount
                    tab.contentVersion++
                }
            }
        )
        editor.subscribeEvent(
            SelectionChangeEvent::class.java,
            object : EventReceiver<SelectionChangeEvent> {
                override fun onReceive(event: SelectionChangeEvent, unsubscribe: Unsubscribe) {
                    tab.cursorLine = event.left.line
                    tab.cursorColumn = event.left.column
                    tab.selectionChars =
                        if (event.isSelected) (event.right.index - event.left.index).coerceAtLeast(0) else 0
                }
            }
        )
        host.addView(editor, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        editor.visibility = View.GONE
    }

    private fun CodeEditor.setColorSchemeSafe() {
        runCatching { setColorScheme(TextMateColorScheme.create(ThemeRegistry.getInstance())) }
    }

    private fun applySettings(tab: EditorTab) {
        val editor = tab.editor ?: return
        val s = settings
        editor.setTextSize(s.fontSize.toFloat())
        editor.setEditable(!tab.readOnly)
        editor.setLineNumberEnabled(s.lineNumbers)
        editor.setWordwrap(s.wordWrap && !tab.tooLarge)
        editor.setHighlightCurrentLine(s.highlightCurrentLine)
        editor.setHighlightBracketPair(s.highlightBracketPair)
        editor.setLigatureEnabled(s.ligatures)
        editor.setTabWidth(s.tabWidth)
        editor.setLineSpacing(0f, 1.15f)
        editor.setUndoEnabled(!tab.tooLarge)
        editor.text.setMaxUndoStackSize(s.undoLimit)
        editor.setNonPrintablePaintingFlags(nonPrintableFlags())
        applyLanguageTabSize(tab)
    }

    private fun applyLanguageTabSize(tab: EditorTab) {
        (tab.language as? TextMateLanguage)?.let {
            it.setTabSize(settings.tabWidth)
            it.useTab(settings.useTabs)
        }
    }

    private fun nonPrintableFlags(): Int {
        var flags = 0
        if (settings.showWhitespace) {
            flags = flags or CodeEditor.FLAG_DRAW_WHITESPACE_LEADING or
                CodeEditor.FLAG_DRAW_WHITESPACE_INNER or
                CodeEditor.FLAG_DRAW_WHITESPACE_TRAILING or
                CodeEditor.FLAG_DRAW_WHITESPACE_FOR_EMPTY_LINE
        }
        if (settings.showLineBreak) {
            flags = flags or CodeEditor.FLAG_DRAW_LINE_SEPARATOR
        }
        return flags
    }

    fun updateSettings(newSettings: EditorSettings) {
        settings = newSettings
        prefs.saveSettings(newSettings)
        ClipboardHistory.setEnabled(newSettings.clipboardHistory)
        tabs.forEach { applySettings(it) }
    }

    fun setDarkTheme(value: Boolean) {
        if (dark == value) return
        dark = value
        TextMateSupport.applyTheme(dark)
        tabs.forEach { tab -> tab.editor?.setColorSchemeSafe() }
    }

    // ==================== 标签切换 / 关闭 ====================

    fun activate(tab: EditorTab) {
        activeId = tab.id
        tabs.forEach { t ->
            t.editor?.visibility = if (t.id == tab.id) View.VISIBLE else View.GONE
        }
        tab.editor?.requestFocus()
        tab.editor?.ensureSelectionVisible()
        persistNow()
    }

    fun closeTab(tab: EditorTab) {
        val index = tabs.indexOf(tab)
        if (index < 0) return
        tab.editor?.let {
            runCatching { it.release() }
            host.removeView(it)
        }
        runCatching { tab.language?.destroy() }
        tab.editor = null
        tab.language = null
        drafts.delete(tab.source.key)
        tabs.removeAt(index)
        if (activeId == tab.id) {
            val next = tabs.getOrNull(index.coerceAtMost(tabs.lastIndex))
            activeId = next?.id
            tabs.forEach { t ->
                t.editor?.visibility = if (t.id == activeId) View.VISIBLE else View.GONE
            }
            next?.editor?.requestFocus()
        }
        persistNow()
    }

    fun closeAll() {
        tabs.toList().forEach { closeTab(it) }
    }

    fun saveActive() {
        activeTab?.let { save(it) }
    }

    // ==================== 保存 ====================

    fun save(tab: EditorTab, silently: Boolean = false, then: ((Boolean) -> Unit)? = null) {
        if (tab.readOnly) {
            if (!silently) onMessage(context.getString(R.string.text_editor_read_only))
            then?.invoke(false)
            return
        }
        if (tab.source is DocumentSource.Untitled) {
            saveAs(tab, silently, then)
            return
        }
        val editor = tab.editor
        val raw = editor?.text?.toString() ?: tab.text
        val text = tab.eol.normalize(raw)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { writeBack(tab, text) }
            }
            result.onSuccess {
                tab.text = text
                tab.modified = false
                tab.lastEditAt = 0
                drafts.delete(tab.source.key)
                if (!silently) onMessage(context.getString(R.string.text_editor_saved))
                then?.invoke(true)
            }.onFailure { e ->
                if (!silently) {
                    onMessage(
                        context.getString(
                            R.string.text_editor_save_failed,
                            e.message ?: e.javaClass.simpleName
                        )
                    )
                }
                then?.invoke(false)
            }
        }
    }

    private suspend fun writeBack(tab: EditorTab, text: String) {
        val bytes = TextCodec.encode(text, tab.encoding)
        when (val source = tab.source) {
            is DocumentSource.Local -> {
                val allowed = source.path.startsWith("/") &&
                    !ArchiveEngine.isArchivePath(source.path) &&
                    !RemoteEngine.isRemotePath(source.path)
                if (!allowed) throw IOException("path is read-only")
                TextCodec.saveAtomically(EngineSelector.select(source.path), source.path, bytes)
            }
            is DocumentSource.Saf -> {
                val uri = Uri.parse(source.uri)
                val resolver = appContext.contentResolver
                val out = resolver.openOutputStream(uri, "wt")
                    ?: resolver.openOutputStream(uri)
                    ?: throw IOException("cannot open uri for writing")
                out.use {
                    it.write(bytes)
                    it.flush()
                }
            }
            is DocumentSource.Untitled -> throw IOException("untitled document needs save-as")
        }
    }

    fun saveAs(tab: EditorTab, silently: Boolean = false, then: ((Boolean) -> Unit)? = null) {
        val requester = onRequestSaveAs
        if (requester == null) {
            onMessage(context.getString(R.string.text_editor_save_failed, "no document picker"))
            then?.invoke(false)
            return
        }
        requester(tab.displayName) { uri ->
            if (uri == null) {
                then?.invoke(false)
                return@requester
            }
            val raw = tab.editor?.text?.toString() ?: tab.text
            val text = tab.eol.normalize(raw)
            val oldKey = tab.source.key
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = TextCodec.encode(text, tab.encoding)
                        val resolver = appContext.contentResolver
                        val out = resolver.openOutputStream(uri, "wt")
                            ?: resolver.openOutputStream(uri)
                            ?: throw IOException("cannot open uri for writing")
                        out.use {
                            it.write(bytes)
                            it.flush()
                        }
                    }
                }
                result.onSuccess {
                    tab.source = DocumentSource.Saf(uri.toString())
                    tab.displayName = queryDisplayName(uri) ?: tab.displayName
                    tab.text = text
                    tab.modified = false
                    tab.userEdited = false
                    tab.readOnly = false
                    drafts.delete(oldKey)
                    drafts.delete(tab.source.key)
                    if (!silently) onMessage(context.getString(R.string.text_editor_saved))
                    then?.invoke(true)
                }.onFailure { e ->
                    onMessage(
                        context.getString(
                            R.string.text_editor_save_failed,
                            e.message ?: e.javaClass.simpleName
                        )
                    )
                    then?.invoke(false)
                }
            }
        }
    }

    /** 放弃修改并重新从磁盘读取。 */
    fun reload(tab: EditorTab) {
        if (tab.source is DocumentSource.Untitled) return
        scope.launch {
            beginLoad()
            val doc = withContext(Dispatchers.IO) {
                runCatching {
                    when (val source = tab.source) {
                        is DocumentSource.Local -> loadLocal(source.path, useDraft = false)
                        is DocumentSource.Saf -> loadUri(Uri.parse(source.uri), useDraft = false)
                        is DocumentSource.Untitled -> null
                    }
                }.getOrNull()
            }
            endLoad()
            if (doc == null) {
                onMessage(context.getString(R.string.text_editor_open_failed, tab.displayName))
                return@launch
            }
            val editor = tab.editor ?: return@launch
            suppressChanges++
            editor.setText(doc.text)
            suppressChanges--
            tab.text = doc.text
            tab.encoding = doc.encoding
            tab.eol = doc.eol
            tab.readOnly = doc.readOnly
            tab.modified = false
            tab.userEdited = false
            editor.setLineSeparator(doc.eol.sora)
            tab.lineCount = editor.text.lineCount
            drafts.delete(tab.source.key)
            onMessage(context.getString(R.string.text_editor_reloaded))
        }
    }

    // ==================== 编码 / EOL / 语言 ====================

    fun setEncoding(tab: EditorTab, encoding: TextEncoding) {
        tab.encoding = encoding
        tab.modified = true
        tab.userEdited = true
        tab.lastEditAt = System.currentTimeMillis()
    }

    fun convertEol(tab: EditorTab, target: Eol) {
        if (tab.eol == target) return
        tab.eol = target
        val editor = tab.editor ?: return
        val converted = target.normalize(editor.text.toString())
        suppressChanges++
        editor.setText(converted)
        suppressChanges--
        editor.setLineSeparator(target.sora)
        tab.text = converted
        tab.modified = true
        tab.userEdited = true
        tab.lastEditAt = System.currentTimeMillis()
        tab.lineCount = editor.text.lineCount
    }

    fun setLanguage(tab: EditorTab, scopeName: String?) {
        if (scopeName == null) {
            applyLanguage(tab, null)
            tab.currentScope = null
            return
        }
        scope.launch {
            val lang = withContext(Dispatchers.IO) {
                runCatching { TextMateSupport.languageForScope(appContext, scopeName, dark) }.getOrNull()
            }
            applyLanguage(tab, lang)
            tab.currentScope = if (lang != null) scopeName else null
        }
    }

    private fun applyLanguage(tab: EditorTab, lang: Language?) {
        val old = tab.language
        tab.language = lang
        tab.editor?.setEditorLanguage(lang ?: EmptyLanguage())
        if (old !== lang) runCatching { old?.destroy() }
        applyLanguageTabSize(tab)
    }

    // ==================== 剪贴板插入 ====================

    fun insertText(text: String) {
        activeEditor?.commitText(text)
    }

    fun openFilePicker() {
        onRequestOpenFile?.invoke()
    }

    // ==================== 草稿 / 会话持久化 ====================

    private fun startAutosaveLoop() {
        autosaveJob = scope.launch {
            while (isActive) {
                delay(1000)
                val now = System.currentTimeMillis()
                tabs.toList().forEach { tab ->
                    if (!tab.modified) return@forEach
                    if (now - tab.lastDraftAt > 5000) {
                        tab.lastDraftAt = now
                        saveDraft(tab, now)
                    }
                    val autoSave = settings.autoSave && tab.userEdited && !tab.readOnly &&
                        tab.source !is DocumentSource.Untitled &&
                        now - tab.lastEditAt > settings.autoSaveDelayMs
                    if (autoSave) {
                        tab.lastEditAt = now
                        save(tab, silently = true)
                    }
                }
            }
        }
    }

    private fun saveDraft(tab: EditorTab, now: Long = System.currentTimeMillis()) {
        val text = tab.editor?.text?.toString() ?: tab.text
        val meta = metaOf(tab)
        scope.launch(Dispatchers.IO) {
            runCatching { drafts.save(tab.source.key, text, meta) }
        }
    }

    private fun metaOf(tab: EditorTab): DraftMeta {
        val (type, value) = when (val source = tab.source) {
            is DocumentSource.Local -> "local" to source.path
            is DocumentSource.Saf -> "saf" to source.uri
            is DocumentSource.Untitled -> "untitled" to source.id
        }
        return DraftMeta(tab.displayName, type, value, tab.encoding.displayName, tab.eol.name)
    }

    /** 立即持久化会话与草稿（onStop / 切换标签时调用）。 */
    fun persistNow() {
        val arr = JSONArray()
        tabs.forEach { tab ->
            val (type, value) = when (val source = tab.source) {
                is DocumentSource.Local -> "local" to source.path
                is DocumentSource.Saf -> "saf" to source.uri
                is DocumentSource.Untitled -> "untitled" to source.id
            }
            arr.put(
                JSONObject()
                    .put("type", type)
                    .put("value", value)
                    .put("name", tab.displayName)
                    .put("encoding", tab.encoding.displayName)
                    .put("eol", tab.eol.name)
            )
        }
        val activeIndex = tabs.indexOfFirst { it.id == activeId }
        prefs.saveSession(arr.toString(), activeIndex)
        tabs.filter { it.modified }.forEach { saveDraft(it) }
    }

    private fun beginLoad() {
        loadingCount++
        loading = true
    }

    private fun endLoad() {
        loadingCount = (loadingCount - 1).coerceAtLeast(0)
        loading = loadingCount > 0
    }

    fun dispose() {
        val snapshots = tabs.filter { it.modified }.map { tab ->
            Triple(tab.source.key, tab.editor?.text?.toString() ?: tab.text, metaOf(tab))
        }
        persistNow()
        if (snapshots.isNotEmpty()) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                snapshots.forEach { (key, text, meta) ->
                    runCatching { drafts.save(key, text, meta) }
                }
            }
        }
        tabs.forEach { tab ->
            tab.editor?.let {
                runCatching { it.release() }
                host.removeView(it)
            }
            runCatching { tab.language?.destroy() }
            tab.editor = null
            tab.language = null
        }
        tabs.clear()
        ClipboardHistory.stop()
        autosaveJob?.cancel()
        scope.cancel()
    }
}
