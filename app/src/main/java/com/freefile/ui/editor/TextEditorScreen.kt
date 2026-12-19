@file:OptIn(ExperimentalMaterial3Api::class)

package com.freefile.ui.editor

import android.net.Uri
import android.view.KeyEvent
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.freefile.R
import com.freefile.tools.ai.ui.MarkdownText
import io.github.rosemoe.sora.widget.EditorSearcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 文本编辑器界面。
 *
 * @param initialRequest 首次进入时由 Intent 解析出的打开请求（进程重建时传 null 以走会话恢复）
 * @param openRequests 运行期间（onNewIntent）追加的打开请求
 * @param onRequestSaveAs 请求系统“另存为”文档选择器，回调 Uri（取消为 null）
 * @param onRequestOpenFile 请求系统文档选择器打开文件
 */
@Composable
fun TextEditorScreen(
    initialRequest: EditorOpenRequest?,
    openRequests: Flow<EditorOpenRequest>?,
    onBack: () -> Unit,
    onRequestSaveAs: ((String, (Uri?) -> Unit) -> Unit)? = null,
    onRequestOpenFile: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()
    val host = remember { FrameLayout(context) }
    val session = remember(host) {
        EditorSession(context, host) { message ->
            uiScope.launch { snackbar.showSnackbar(message) }
        }
    }

    SideEffect {
        session.onRequestSaveAs = onRequestSaveAs
        session.onRequestOpenFile = onRequestOpenFile
    }

    LaunchedEffect(Unit) {
        if (initialRequest != null && !initialRequest.isEmpty) {
            session.handleRequest(initialRequest)
        } else {
            session.restoreSessionIfEmpty()
        }
        openRequests?.collect { session.handleRequest(it) }
    }

    DisposableEffect(Unit) {
        onDispose { session.dispose() }
    }

    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    LaunchedEffect(dark) { session.setDarkTheme(dark) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) session.persistNow()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val tabs = session.tabs
    val activeTab = session.activeTab
    val settings = session.settings
    val untitledName = stringResource(R.string.text_editor_untitled)

    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var replaceQuery by remember { mutableStateOf("") }
    var searchRegex by remember { mutableStateOf(false) }
    var searchCase by remember { mutableStateOf(false) }
    var searchWholeWord by remember { mutableStateOf(false) }
    var matchCount by remember { mutableStateOf(0) }
    var matchIndex by remember { mutableStateOf(-1) }

    var showGoToLine by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showStats by remember { mutableStateOf(false) }
    var showClipboard by remember { mutableStateOf(false) }
    var showExit by remember { mutableStateOf(false) }
    var showCloseAll by remember { mutableStateOf(false) }
    var showReloadConfirm by remember { mutableStateOf(false) }
    var tabToClose by remember { mutableStateOf<EditorTab?>(null) }
    var showEolDialog by remember { mutableStateOf(false) }
    var showEncodingDialog by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }
    var showPreview by remember { mutableStateOf(false) }
    var moreExpanded by remember { mutableStateOf(false) }
    var showEditTools by remember { mutableStateOf(false) }

    LaunchedEffect(activeTab?.id) {
        if (activeTab?.isMarkdown != true) showPreview = false
        showEolDialog = false
        showEncodingDialog = false
        showLanguageDialog = false
    }

    fun attemptExit() {
        if (tabs.any { it.modified }) showExit = true else onBack()
    }

    fun saveAllAndExit() {
        val dirty = tabs.filter { it.modified }
        if (dirty.isEmpty()) {
            onBack()
            return
        }
        var remaining = dirty.size
        var failed = false
        dirty.forEach { tab ->
            session.save(tab) { ok ->
                if (!ok) failed = true
                remaining--
                if (remaining == 0 && !failed) onBack()
            }
        }
    }

    fun saveAndClose(tab: EditorTab) {
        session.save(tab) { ok ->
            if (ok) {
                tabToClose = null
                session.closeTab(tab)
            }
        }
    }

    fun requestClose(tab: EditorTab) {
        if (tab.modified && !tab.readOnly) tabToClose = tab else session.closeTab(tab)
    }

    fun notify(message: String) {
        uiScope.launch { snackbar.showSnackbar(message) }
    }

    // 编辑工具：行操作与文本转换统一在这里分发，便于复用快捷键与工具栏
    fun runAction(action: EditorAction) {
        val editor = session.activeEditor ?: return
        val tab = activeTab ?: return
        val hasSelection = tab.selectionChars > 0
        when (action) {
            EditorAction.Cut -> TextEditorActions.cut(editor)
            EditorAction.Copy -> TextEditorActions.copy(editor)
            EditorAction.Paste -> TextEditorActions.paste(editor)
            EditorAction.SelectAll -> TextEditorActions.selectAll(editor)
            EditorAction.DeleteSelection -> TextEditorActions.deleteSelection(editor)
            EditorAction.DuplicateLine -> TextEditorActions.duplicateLines(editor)
            EditorAction.DeleteLine -> TextEditorActions.deleteLines(editor)
            EditorAction.MoveUp -> TextEditorActions.moveLinesUp(editor)
            EditorAction.MoveDown -> TextEditorActions.moveLinesDown(editor)
            EditorAction.Indent -> TextEditorActions.indentLines(
                editor, settings.tabWidth, settings.useTabs, outdent = false
            )
            EditorAction.Outdent -> TextEditorActions.indentLines(
                editor, settings.tabWidth, settings.useTabs, outdent = true
            )
            EditorAction.JoinLines -> TextEditorActions.joinLines(editor)
            EditorAction.ToggleComment -> {
                val prefix = lineCommentPrefix(tab.displayName)
                val block = blockCommentTokens(tab.displayName)
                when {
                    prefix != null -> TextEditorActions.toggleLineComment(editor, prefix)
                    block != null -> TextEditorActions.toggleBlockComment(editor, block.first, block.second)
                    else -> notify(context.getString(R.string.text_editor_no_comment_syntax))
                }
            }
            EditorAction.Upper, EditorAction.Lower, EditorAction.Title, EditorAction.Invert -> {
                if (!hasSelection) {
                    notify(context.getString(R.string.text_editor_need_selection))
                } else {
                    val mode = when (action) {
                        EditorAction.Upper -> CaseMode.UPPER
                        EditorAction.Lower -> CaseMode.LOWER
                        EditorAction.Title -> CaseMode.TITLE
                        else -> CaseMode.INVERT
                    }
                    TextEditorActions.transformCase(editor, mode)
                }
            }
            EditorAction.SortAsc -> TextEditorActions.sortLines(editor, descending = false)
            EditorAction.SortDesc -> TextEditorActions.sortLines(editor, descending = true)
            EditorAction.Dedupe -> TextEditorActions.dedupeLines(editor)
            EditorAction.RemoveEmpty -> TextEditorActions.removeEmptyLines(editor)
            EditorAction.TrimTrailing -> TextEditorActions.trimTrailingWhitespace(editor)
            EditorAction.TabsToSpaces -> TextEditorActions.convertIndentation(
                editor, settings.tabWidth, toTabs = false
            )
            EditorAction.SpacesToTabs -> TextEditorActions.convertIndentation(
                editor, settings.tabWidth, toTabs = true
            )
            EditorAction.InsertDateTime -> TextEditorActions.insert(
                editor,
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
            )
            EditorAction.InsertFileName -> TextEditorActions.insert(editor, tab.displayName)
            EditorAction.InsertFilePath -> TextEditorActions.insert(
                editor,
                (tab.source as? DocumentSource.Local)?.path
                    ?: (tab.source as? DocumentSource.Saf)?.uri
                    ?: tab.displayName
            )
        }
    }

    BackHandler { attemptExit() }

    // 搜索：交给 sora-editor 内置搜索器，获得全文匹配高亮与计数
    LaunchedEffect(
        showSearch, searchQuery, searchRegex, searchCase, searchWholeWord,
        activeTab?.id, activeTab?.contentVersion
    ) {
        val editor = activeTab?.editor
        if (editor == null || !showSearch || searchQuery.isEmpty()) {
            runCatching { editor?.searcher?.stopSearch() }
            matchCount = 0
            matchIndex = -1
            return@LaunchedEffect
        }
        delay(160)
        val type = when {
            searchRegex -> EditorSearcher.SearchOptions.TYPE_REGULAR_EXPRESSION
            searchWholeWord -> EditorSearcher.SearchOptions.TYPE_WHOLE_WORD
            else -> EditorSearcher.SearchOptions.TYPE_NORMAL
        }
        runCatching {
            editor.searcher.search(
                searchQuery,
                EditorSearcher.SearchOptions(type, !searchCase)
            )
        }
        while (isActive) {
            matchCount = runCatching { editor.searcher.matchedPositionCount }.getOrDefault(0)
            matchIndex = runCatching { editor.searcher.currentMatchedPositionIndex }.getOrDefault(-1)
            delay(250)
        }
    }

    DisposableEffect(activeTab?.id) {
        val editor = activeTab?.editor
        onDispose { runCatching { editor?.searcher?.stopSearch() } }
    }

    // 硬件键盘快捷键
    val shortcutHandler: (Int, KeyEvent) -> Boolean = { keyCode, event ->
        val ctrl = event.isCtrlPressed || event.isMetaPressed
        when {
            ctrl && keyCode == KeyEvent.KEYCODE_S -> {
                session.saveActive(); true
            }
            ctrl && keyCode == KeyEvent.KEYCODE_Z -> {
                if (event.isShiftPressed) session.activeEditor?.redo() else session.activeEditor?.undo()
                true
            }
            ctrl && keyCode == KeyEvent.KEYCODE_Y -> {
                session.activeEditor?.redo(); true
            }
            ctrl && keyCode == KeyEvent.KEYCODE_F -> {
                showSearch = true; true
            }
            ctrl && keyCode == KeyEvent.KEYCODE_H -> {
                showSearch = true; true
            }
            ctrl && keyCode == KeyEvent.KEYCODE_A -> {
                session.activeEditor?.selectAll(); true
            }
            ctrl && keyCode == KeyEvent.KEYCODE_G -> {
                showGoToLine = true; true
            }
            ctrl && keyCode == KeyEvent.KEYCODE_D -> {
                runAction(EditorAction.DuplicateLine); true
            }
            ctrl && keyCode == KeyEvent.KEYCODE_SLASH -> {
                runAction(EditorAction.ToggleComment); true
            }
            ctrl && keyCode == KeyEvent.KEYCODE_W -> {
                activeTab?.let { requestClose(it) }; true
            }
            ctrl && (keyCode == KeyEvent.KEYCODE_PLUS || keyCode == KeyEvent.KEYCODE_EQUALS) -> {
                session.updateSettings(session.settings.copy(fontSize = (session.settings.fontSize + 1).coerceAtMost(32)))
                true
            }
            ctrl && keyCode == KeyEvent.KEYCODE_MINUS -> {
                session.updateSettings(session.settings.copy(fontSize = (session.settings.fontSize - 1).coerceAtLeast(10)))
                true
            }
            keyCode == KeyEvent.KEYCODE_F3 -> {
                if (event.isShiftPressed) session.activeEditor?.searcher?.gotoPrevious()
                else session.activeEditor?.searcher?.gotoNext()
                true
            }
            else -> false
        }
    }
    SideEffect { session.onShortcut = shortcutHandler }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { attemptExit() }) {
                            Icon(Icons.Rounded.ArrowBack, contentDescription = stringResource(R.string.text_editor_back))
                        }
                    },
                    title = {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = activeTab?.title ?: stringResource(R.string.text_editor_title),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 200.dp)
                                )
                                if (activeTab?.modified == true) {
                                    Box(
                                        Modifier
                                            .padding(start = 4.dp)
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.error)
                                    )
                                }
                            }
                            if (activeTab != null) {
                                Text(
                                    text = buildString {
                                        append(activeTab.encoding.displayName)
                                        append(" · ")
                                        append(activeTab.eol.label)
                                        if (activeTab.readOnly) append(" · ").append(stringResource(R.string.text_editor_read_only_short))
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = { showSearch = !showSearch }) {
                            Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.text_editor_search))
                        }
                        IconButton(
                            onClick = { session.saveActive() },
                            enabled = activeTab != null && !activeTab.readOnly
                        ) {
                            Icon(Icons.Rounded.Save, contentDescription = stringResource(R.string.text_editor_save))
                        }
                        IconButton(onClick = { moreExpanded = true }) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.text_editor_more))
                        }
                        DropdownMenu(expanded = moreExpanded, onDismissRequest = { moreExpanded = false }) {
                            MenuItem(stringResource(R.string.text_editor_save)) {
                                moreExpanded = false; session.saveActive()
                            }
                            MenuItem(stringResource(R.string.text_editor_save_as)) {
                                moreExpanded = false; activeTab?.let { session.saveAs(it) }
                            }
                            if (activeTab?.isMarkdown == true) {
                                MenuItem(stringResource(R.string.text_editor_preview_markdown)) {
                                    moreExpanded = false; showPreview = !showPreview
                                }
                            }
                            HorizontalDivider()
                            MenuItem(stringResource(R.string.text_editor_undo), enabled = session.activeEditor?.canUndo() == true) {
                                moreExpanded = false; session.activeEditor?.undo()
                            }
                            MenuItem(stringResource(R.string.text_editor_redo), enabled = session.activeEditor?.canRedo() == true) {
                                moreExpanded = false; session.activeEditor?.redo()
                            }
                            MenuItem(stringResource(R.string.text_editor_find)) {
                                moreExpanded = false; showSearch = true
                            }
                            MenuItem(stringResource(R.string.text_editor_go_to_line)) {
                                moreExpanded = false; showGoToLine = true
                            }
                            HorizontalDivider()
                            MenuItem(stringResource(R.string.text_editor_edit_tools), enabled = activeTab != null) {
                                moreExpanded = false; showEditTools = true
                            }
                            MenuItem(stringResource(R.string.text_editor_select_all), enabled = activeTab != null) {
                                moreExpanded = false; runAction(EditorAction.SelectAll)
                            }
                            HorizontalDivider()
                            MenuItem(stringResource(R.string.text_editor_eol, activeTab?.eol?.label ?: "LF")) {
                                moreExpanded = false; showEolDialog = true
                            }
                            MenuItem(stringResource(R.string.text_editor_encoding, activeTab?.encoding?.displayName ?: "UTF-8")) {
                                moreExpanded = false; showEncodingDialog = true
                            }
                            MenuItem(stringResource(R.string.text_editor_language, activeTab?.currentScope ?: stringResource(R.string.text_editor_language_auto))) {
                                moreExpanded = false; showLanguageDialog = true
                            }
                            HorizontalDivider()
                            MenuItem(stringResource(R.string.text_editor_clipboard)) {
                                moreExpanded = false; showClipboard = true
                            }
                            MenuItem(stringResource(R.string.text_editor_statistics)) {
                                moreExpanded = false; showStats = true
                            }
                            MenuItem(stringResource(R.string.text_editor_settings)) {
                                moreExpanded = false; showSettings = true
                            }
                            HorizontalDivider()
                            MenuItem(stringResource(R.string.text_editor_reload)) {
                                moreExpanded = false; showReloadConfirm = true
                            }
                            MenuItem(stringResource(R.string.text_editor_new_document)) {
                                moreExpanded = false
                                session.openUntitled("", untitledName)
                            }
                            MenuItem(stringResource(R.string.text_editor_close_tab), enabled = activeTab != null) {
                                moreExpanded = false; activeTab?.let { requestClose(it) }
                            }
                            MenuItem(stringResource(R.string.text_editor_close_all), enabled = tabs.isNotEmpty()) {
                                moreExpanded = false; showCloseAll = true
                            }
                        }
                    }
                )
                if (tabs.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        items(tabs, key = { it.id }) { tab ->
                            EditorTabChip(
                                tab = tab,
                                active = tab.id == session.activeId,
                                onSelect = { session.activate(tab) },
                                onClose = { requestClose(tab) }
                            )
                        }
                        item {
                            IconButton(
                                onClick = { session.openFilePicker() },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Add,
                                    contentDescription = stringResource(R.string.text_editor_open_document),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
        ) {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                AndroidView(factory = { host }, modifier = Modifier.fillMaxSize())

                if (showPreview && activeTab?.isMarkdown == true) {
                    val version = activeTab.contentVersion
                    val previewText = remember(activeTab.id, version, showPreview) {
                        activeTab.editor?.text?.toString() ?: ""
                    }
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Column(
                            Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp)
                        ) {
                            MarkdownText(
                                markdown = previewText,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                if (session.loading) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
                }

                if (tabs.isEmpty() && !session.loading) {
                    EmptyEditorState(
                        onNew = {
                            session.openUntitled("", context.getString(R.string.text_editor_untitled))
                        },
                        onOpen = { session.openFilePicker() }
                    )
                }
            }

            if (showSearch && activeTab != null) {
                SearchPanel(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    replacement = replaceQuery,
                    onReplacementChange = { replaceQuery = it },
                    regex = searchRegex,
                    onRegexChange = { searchRegex = it },
                    caseSensitive = searchCase,
                    onCaseChange = { searchCase = it },
                    wholeWord = searchWholeWord,
                    onWholeWordChange = { searchWholeWord = it },
                    matchCount = matchCount,
                    matchIndex = matchIndex,
                    onNext = { runCatching { session.activeEditor?.searcher?.gotoNext() } },
                    onPrevious = { runCatching { session.activeEditor?.searcher?.gotoPrevious() } },
                    onReplace = {
                        runCatching {
                            val searcher = session.activeEditor?.searcher
                            if (searcher != null) {
                                if (!searcher.isMatchedPositionSelected) searcher.gotoNext()
                                searcher.replaceThis(replaceQuery)
                            }
                        }
                    },
                    onReplaceAll = {
                        runCatching {
                            session.activeEditor?.searcher?.replaceAll(replaceQuery) {}
                        }
                    },
                    onClose = {
                        showSearch = false
                        runCatching { session.activeEditor?.searcher?.stopSearch() }
                    }
                )
            }

            if (activeTab != null) {
                EditQuickBar(
                    editable = !activeTab.readOnly,
                    canUndo = session.activeEditor?.canUndo() == true,
                    canRedo = session.activeEditor?.canRedo() == true,
                    onUndo = { session.activeEditor?.undo() },
                    onRedo = { session.activeEditor?.redo() },
                    onCut = { runAction(EditorAction.Cut) },
                    onCopy = { runAction(EditorAction.Copy) },
                    onPaste = { runAction(EditorAction.Paste) },
                    onSelectAll = { runAction(EditorAction.SelectAll) },
                    onMore = { showEditTools = true }
                )
                EditorStatusBar(
                    tab = activeTab,
                    onEncodingClick = { showEncodingDialog = true },
                    onEolClick = { showEolDialog = true }
                )
            }
        }
    }

    // ==================== 对话框 ====================

    if (showGoToLine) {
        GoToLineDialog(
            maxLine = session.activeEditor?.text?.lineCount ?: 1,
            onDismiss = { showGoToLine = false },
            onJump = { line ->
                val target = (line - 1).coerceIn(0, ((session.activeEditor?.text?.lineCount ?: 1) - 1).coerceAtLeast(0))
                session.activeEditor?.jumpToLine(target)
                showGoToLine = false
            }
        )
    }

    if (showExit) {
        val dirty = tabs.count { it.modified }
        AlertDialog(
            onDismissRequest = { showExit = false },
            title = { Text(stringResource(R.string.text_editor_unsaved_title)) },
            text = { Text(stringResource(R.string.text_editor_unsaved_message, dirty)) },
            confirmButton = {
                TextButton(onClick = { showExit = false; saveAllAndExit() }) {
                    Text(stringResource(R.string.text_editor_save_all_exit))
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { showExit = false; onBack() }) {
                        Text(stringResource(R.string.text_editor_discard_exit))
                    }
                    TextButton(onClick = { showExit = false }) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            }
        )
    }

    tabToClose?.let { tab ->
        AlertDialog(
            onDismissRequest = { tabToClose = null },
            title = { Text(stringResource(R.string.text_editor_unsaved_title)) },
            text = { Text(stringResource(R.string.text_editor_close_confirm, tab.title)) },
            confirmButton = {
                TextButton(onClick = { saveAndClose(tab) }) {
                    Text(stringResource(R.string.text_editor_save_and_close))
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { tabToClose = null; session.closeTab(tab) }) {
                        Text(stringResource(R.string.text_editor_discard))
                    }
                    TextButton(onClick = { tabToClose = null }) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            }
        )
    }

    if (showCloseAll) {
        AlertDialog(
            onDismissRequest = { showCloseAll = false },
            title = { Text(stringResource(R.string.text_editor_close_all)) },
            text = { Text(stringResource(R.string.text_editor_close_all_confirm)) },
            confirmButton = {
                TextButton(onClick = { showCloseAll = false; session.closeAll() }) {
                    Text(stringResource(R.string.text_editor_discard))
                }
            },
            dismissButton = {
                TextButton(onClick = { showCloseAll = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }

    if (showReloadConfirm) {
        AlertDialog(
            onDismissRequest = { showReloadConfirm = false },
            title = { Text(stringResource(R.string.text_editor_reload)) },
            text = { Text(stringResource(R.string.text_editor_reload_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    showReloadConfirm = false
                    activeTab?.let { session.reload(it) }
                }) { Text(stringResource(android.R.string.ok)) }
            },
            dismissButton = {
                TextButton(onClick = { showReloadConfirm = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }

    if (showSettings) {
        EditorSettingsDialog(
            initial = settings,
            onDismiss = { showSettings = false },
            onApply = {
                session.updateSettings(it)
                showSettings = false
            }
        )
    }

    if (showStats) {
        StatisticsDialog(
            tab = activeTab,
            onDismiss = { showStats = false }
        )
    }

    if (showClipboard) {
        ClipboardSheet(
            onInsert = {
                session.insertText(it)
                showClipboard = false
            },
            onDismiss = { showClipboard = false }
        )
    }

    if (showEolDialog) {
        ChoiceDialog(
            title = stringResource(R.string.text_editor_choose_eol),
            options = Eol.values().map { it.name to it.label },
            selected = activeTab?.eol?.name,
            onSelect = { value ->
                activeTab?.let { session.convertEol(it, Eol.fromName(value)) }
                showEolDialog = false
            },
            onDismiss = { showEolDialog = false }
        )
    }

    if (showEncodingDialog) {
        val options = remember { encodingOptions() }
        ChoiceDialog(
            title = stringResource(R.string.text_editor_choose_encoding),
            options = options.map { it.displayName to it.displayName },
            selected = activeTab?.encoding?.displayName,
            onSelect = { value ->
                val encoding = options.firstOrNull { it.displayName == value }
                if (encoding != null) activeTab?.let { session.setEncoding(it, encoding) }
                showEncodingDialog = false
            },
            onDismiss = { showEncodingDialog = false }
        )
    }

    if (showLanguageDialog) {
        val options = listOf(
            "" to stringResource(R.string.text_editor_language_plain),
            "source.java" to "Java",
            "text.xml" to "XML",
            "source.json" to "JSON",
            "source.smali" to "Smali",
            "text.html.markdown" to "Markdown"
        )
        ChoiceDialog(
            title = stringResource(R.string.text_editor_choose_language),
            options = options,
            selected = activeTab?.currentScope ?: "",
            onSelect = { value ->
                activeTab?.let { session.setLanguage(it, value.ifEmpty { null }) }
                showLanguageDialog = false
            },
            onDismiss = { showLanguageDialog = false }
        )
    }

    if (showEditTools && activeTab != null) {
        EditToolsSheet(
            tab = activeTab,
            tabWidth = settings.tabWidth,
            hasSelection = activeTab.selectionChars > 0,
            onAction = { action ->
                runAction(action)
                if (action == EditorAction.InsertDateTime ||
                    action == EditorAction.InsertFileName ||
                    action == EditorAction.InsertFilePath
                ) {
                    showEditTools = false
                }
            },
            onDismiss = { showEditTools = false }
        )
    }
}

// ==================== 子组件 ====================

@Composable
private fun MenuItem(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text) },
        enabled = enabled,
        onClick = onClick
    )
}

@Composable
private fun EditorTabChip(
    tab: EditorTab,
    active: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit
) {
    Surface(
        color = if (active) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (active) MaterialTheme.colorScheme.onSecondaryContainer
        else MaterialTheme.colorScheme.onSurfaceVariant,
        shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 2.dp, bottomEnd = 2.dp),
        modifier = Modifier.height(36.dp)
    ) {
        Row(
            modifier = Modifier
                .clickable(onClick = onSelect)
                .padding(start = 10.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = tab.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.widthIn(max = 140.dp)
            )
            if (tab.modified) {
                Box(
                    Modifier
                        .padding(start = 4.dp)
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.error)
                )
            }
            IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.text_editor_close_tab),
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@Composable
private fun EmptyEditorState(onNew: () -> Unit, onOpen: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            Icons.Rounded.Description,
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.text_editor_empty_title),
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.text_editor_empty_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onOpen) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.text_editor_open_document))
            }
            OutlinedButton(onClick = onNew) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.text_editor_new_document))
            }
        }
    }
}

@Composable
private fun EditorStatusBar(
    tab: EditorTab,
    onEncodingClick: () -> Unit,
    onEolClick: () -> Unit
) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, tonalElevation = 2.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = buildString {
                    append(stringResource(R.string.text_editor_status_position, tab.cursorLine + 1, tab.cursorColumn + 1))
                    if (tab.selectionChars > 0) {
                        append("  ")
                        append(stringResource(R.string.text_editor_status_selected, tab.selectionChars))
                    }
                },
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = tab.encoding.displayName,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier
                        .clickable(onClick = onEncodingClick)
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                )
                Text("·", style = MaterialTheme.typography.labelSmall)
                Text(
                    text = tab.eol.label,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier
                        .clickable(onClick = onEolClick)
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                )
                Text(
                    text = stringResource(R.string.text_editor_status_lines, tab.lineCount),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(start = 6.dp)
                )
                if (tab.readOnly) {
                    Text(
                        text = stringResource(R.string.text_editor_read_only_short),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchPanel(
    query: String,
    onQueryChange: (String) -> Unit,
    replacement: String,
    onReplacementChange: (String) -> Unit,
    regex: Boolean,
    onRegexChange: (Boolean) -> Unit,
    caseSensitive: Boolean,
    onCaseChange: (Boolean) -> Unit,
    wholeWord: Boolean,
    onWholeWordChange: (Boolean) -> Unit,
    matchCount: Int,
    matchIndex: Int,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onReplace: () -> Unit,
    onReplaceAll: () -> Unit,
    onClose: () -> Unit
) {
    Surface(tonalElevation = 4.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.text_editor_find_hint)) },
                    leadingIcon = {
                        Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onNext() })
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = if (matchCount > 0) "${(matchIndex + 1).coerceAtLeast(1)}/$matchCount" else "0/0",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.widthIn(min = 42.dp)
                )
                IconButton(onClick = onPrevious, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Rounded.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.text_editor_previous_match),
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(onClick = onNext, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Rounded.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.text_editor_next_match),
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.text_editor_close_search),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = caseSensitive,
                    onClick = { onCaseChange(!caseSensitive) },
                    label = { Text(stringResource(R.string.text_editor_case_sensitive)) }
                )
                FilterChip(
                    selected = wholeWord,
                    onClick = { onWholeWordChange(!wholeWord) },
                    label = { Text(stringResource(R.string.text_editor_whole_word)) }
                )
                FilterChip(
                    selected = regex,
                    onClick = { onRegexChange(!regex) },
                    label = { Text(stringResource(R.string.text_editor_regex)) }
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = replacement,
                    onValueChange = onReplacementChange,
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.text_editor_replace_hint)) }
                )
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = onReplace) {
                    Text(stringResource(R.string.text_editor_replace_one))
                }
                TextButton(onClick = onReplaceAll) {
                    Text(stringResource(R.string.text_editor_replace_all))
                }
            }
        }
    }
}

@Composable
private fun GoToLineDialog(maxLine: Int, onDismiss: () -> Unit, onJump: (Int) -> Unit) {
    var value by remember { mutableStateOf("") }
    fun jump() {
        val line = value.trim().toIntOrNull() ?: return
        onJump(line.coerceIn(1, maxLine.coerceAtLeast(1)))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.text_editor_go_to_line)) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { input -> value = input.filter { it.isDigit() } },
                singleLine = true,
                label = { Text(stringResource(R.string.text_editor_line_hint, maxLine)) },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = { jump() })
            )
        },
        confirmButton = {
            TextButton(onClick = { jump() }) {
                Text(stringResource(R.string.text_editor_jump))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        }
    )
}

@Composable
private fun ChoiceDialog(
    title: String,
    options: List<Pair<String, String>>,
    selected: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                options.forEach { (value, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(value) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = value == selected, onClick = { onSelect(value) })
                        Text(label)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        }
    )
}

@Composable
private fun SettingSwitch(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun EditorSettingsDialog(
    initial: EditorSettings,
    onDismiss: () -> Unit,
    onApply: (EditorSettings) -> Unit
) {
    var draft by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.text_editor_settings)) },
        text = {
            Column(
                Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                SettingSwitch(stringResource(R.string.text_editor_settings_line_numbers), draft.lineNumbers) {
                    draft = draft.copy(lineNumbers = it)
                }
                SettingSwitch(stringResource(R.string.text_editor_settings_word_wrap), draft.wordWrap) {
                    draft = draft.copy(wordWrap = it)
                }
                SettingSwitch(stringResource(R.string.text_editor_settings_highlight_line), draft.highlightCurrentLine) {
                    draft = draft.copy(highlightCurrentLine = it)
                }
                SettingSwitch(stringResource(R.string.text_editor_settings_bracket), draft.highlightBracketPair) {
                    draft = draft.copy(highlightBracketPair = it)
                }
                SettingSwitch(stringResource(R.string.text_editor_settings_whitespace), draft.showWhitespace) {
                    draft = draft.copy(showWhitespace = it)
                }
                SettingSwitch(stringResource(R.string.text_editor_settings_line_break), draft.showLineBreak) {
                    draft = draft.copy(showLineBreak = it)
                }
                SettingSwitch(stringResource(R.string.text_editor_settings_ligatures), draft.ligatures) {
                    draft = draft.copy(ligatures = it)
                }
                SettingSwitch(stringResource(R.string.text_editor_settings_auto_save), draft.autoSave) {
                    draft = draft.copy(autoSave = it)
                }
                SettingSwitch(stringResource(R.string.text_editor_settings_clipboard), draft.clipboardHistory) {
                    draft = draft.copy(clipboardHistory = it)
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text(stringResource(R.string.text_editor_settings_font_size, draft.fontSize))
                Slider(
                    value = draft.fontSize.toFloat(),
                    onValueChange = { draft = draft.copy(fontSize = it.toInt().coerceIn(10, 32)) },
                    valueRange = 10f..32f,
                    steps = 21
                )
                Text(stringResource(R.string.text_editor_settings_tab_width, draft.tabWidth))
                Slider(
                    value = draft.tabWidth.toFloat(),
                    onValueChange = { draft = draft.copy(tabWidth = it.toInt().coerceIn(1, 8)) },
                    valueRange = 1f..8f,
                    steps = 6
                )
                SettingSwitch(stringResource(R.string.text_editor_settings_use_tabs), draft.useTabs) {
                    draft = draft.copy(useTabs = it)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onApply(draft) }) {
                Text(stringResource(android.R.string.ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        }
    )
}

private data class TextStats(
    val lines: Int,
    val chars: Int,
    val charsNoSpace: Int,
    val words: Int,
    val bytes: Int
)

private fun computeStats(text: String, encoding: TextEncoding): TextStats {
    var charsNoSpace = 0
    var words = 0
    var inWord = false
    for (ch in text) {
        if (!ch.isWhitespace()) charsNoSpace++
        val isWord = ch.isLetterOrDigit() || ch == '_'
        if (isWord && !inWord) {
            words++
            inWord = true
        } else if (!isWord) {
            inWord = false
        }
    }
    val bytes = runCatching { TextCodec.encode(text, encoding).size }
        .getOrDefault(text.toByteArray().size)
    val lines = if (text.isEmpty()) 1 else text.count { it == '\n' } + 1
    return TextStats(lines, text.length, charsNoSpace, words, bytes)
}

@Composable
private fun StatisticsDialog(tab: EditorTab?, onDismiss: () -> Unit) {
    var stats by remember { mutableStateOf<TextStats?>(null) }
    LaunchedEffect(tab?.id, tab?.contentVersion) {
        stats = null
        val text = tab?.editor?.text?.toString() ?: ""
        val encoding = tab?.encoding ?: TextEncoding.UTF8
        stats = withContext(Dispatchers.Default) { computeStats(text, encoding) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.text_editor_statistics)) },
        text = {
            val s = stats
            if (s == null) {
                Text(stringResource(R.string.text_editor_stats_computing))
            } else {
                Column {
                    StatRow(stringResource(R.string.text_editor_stats_lines), s.lines.toString())
                    StatRow(stringResource(R.string.text_editor_stats_chars), s.chars.toString())
                    StatRow(stringResource(R.string.text_editor_stats_chars_no_space), s.charsNoSpace.toString())
                    StatRow(stringResource(R.string.text_editor_stats_words), s.words.toString())
                    StatRow(stringResource(R.string.text_editor_stats_bytes), s.bytes.toString())
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.ok))
            }
        }
    )
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ClipboardSheet(onInsert: (String) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .padding(horizontal = 16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.text_editor_clipboard),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { ClipboardHistory.clearUnpinned() }) {
                    Text(stringResource(R.string.text_editor_clipboard_clear))
                }
            }
            if (ClipboardHistory.entries.isEmpty()) {
                Text(
                    stringResource(R.string.text_editor_clipboard_empty),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            } else {
                LazyColumn(Modifier.fillMaxWidth()) {
                    items(ClipboardHistory.entries, key = { it.id }) { entry ->
                        ListItem(
                            headlineContent = {
                                Text(
                                    entry.text,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            },
                            supportingContent = {
                                Text(
                                    if (entry.pinned) stringResource(R.string.text_editor_clipboard_pinned)
                                    else stringResource(R.string.text_editor_clipboard_tap)
                                )
                            },
                            leadingContent = {
                                Icon(
                                    Icons.Rounded.Description,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            trailingContent = {
                                Row {
                                    IconButton(onClick = { ClipboardHistory.togglePin(entry) }) {
                                        Icon(
                                            Icons.Rounded.PushPin,
                                            contentDescription = stringResource(
                                                if (entry.pinned) R.string.text_editor_clipboard_unpin
                                                else R.string.text_editor_clipboard_pin
                                            ),
                                            modifier = Modifier.size(18.dp),
                                            tint = if (entry.pinned) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(onClick = { ClipboardHistory.remove(entry) }) {
                                        Icon(
                                            Icons.Rounded.Delete,
                                            contentDescription = stringResource(R.string.text_editor_clipboard_delete),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.clickable { onInsert(entry.text) }
                        )
                    }
                }
            }
        }
    }
}

/** 常用编码列表（保存时按所选编码与 BOM 写回）。 */
private fun encodingOptions(): List<TextEncoding> = listOf(
    TextEncoding.UTF8,
    TextEncoding(
        "UTF-8 (BOM)",
        Charsets.UTF_8,
        byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    ),
    TextEncoding(
        "UTF-16 LE",
        Charset.forName("UTF-16LE"),
        byteArrayOf(0xFF.toByte(), 0xFE.toByte())
    ),
    TextEncoding(
        "UTF-16 BE",
        Charset.forName("UTF-16BE"),
        byteArrayOf(0xFE.toByte(), 0xFF.toByte())
    ),
    TextEncoding("GBK", Charset.forName("GBK"), ByteArray(0)),
    TextEncoding("Big5", Charset.forName("Big5"), ByteArray(0)),
    TextEncoding("ISO-8859-1", Charsets.ISO_8859_1, ByteArray(0))
)

/** 编辑工具中可执行的动作。 */
private enum class EditorAction {
    Cut,
    Copy,
    Paste,
    SelectAll,
    DeleteSelection,
    DuplicateLine,
    DeleteLine,
    MoveUp,
    MoveDown,
    Indent,
    Outdent,
    JoinLines,
    ToggleComment,
    Upper,
    Lower,
    Title,
    Invert,
    SortAsc,
    SortDesc,
    Dedupe,
    RemoveEmpty,
    TrimTrailing,
    TabsToSpaces,
    SpacesToTabs,
    InsertDateTime,
    InsertFileName,
    InsertFilePath
}

/** 编辑器底部的常用操作快捷栏，避免手机上没有硬件键盘时无法编辑。 */
@Composable
private fun EditQuickBar(
    editable: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onCut: () -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onSelectAll: () -> Unit,
    onMore: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        QuickAction(stringResource(R.string.text_editor_undo), canUndo, onUndo)
        QuickAction(stringResource(R.string.text_editor_redo), canRedo, onRedo)
        QuickAction(stringResource(R.string.text_editor_cut), editable, onCut)
        QuickAction(stringResource(R.string.text_editor_copy), true, onCopy)
        QuickAction(stringResource(R.string.text_editor_paste), editable, onPaste)
        QuickAction(stringResource(R.string.text_editor_select_all), true, onSelectAll)
        QuickAction(stringResource(R.string.text_editor_edit_tools), true, onMore)
    }
}

@Composable
private fun QuickAction(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
        modifier = Modifier.height(36.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

private data class ActionItem(
    val label: Int,
    val action: EditorAction,
    val enabled: Boolean
)

/** 完整编辑工具面板：基础编辑、行操作、文本转换与插入。 */
@Composable
private fun EditToolsSheet(
    tab: EditorTab,
    tabWidth: Int,
    hasSelection: Boolean,
    onAction: (EditorAction) -> Unit,
    onDismiss: () -> Unit
) {
    val editable = !tab.readOnly
    val commentable = lineCommentPrefix(tab.displayName) != null ||
        blockCommentTokens(tab.displayName) != null
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp)
        ) {
            Text(
                stringResource(R.string.text_editor_edit_tools),
                style = MaterialTheme.typography.titleMedium
            )
            ActionSection(
                title = stringResource(R.string.text_editor_edit),
                items = listOf(
                    ActionItem(R.string.text_editor_cut, EditorAction.Cut, editable),
                    ActionItem(R.string.text_editor_copy, EditorAction.Copy, true),
                    ActionItem(R.string.text_editor_paste, EditorAction.Paste, editable),
                    ActionItem(R.string.text_editor_select_all, EditorAction.SelectAll, true),
                    ActionItem(R.string.text_editor_delete_selection, EditorAction.DeleteSelection, editable)
                ),
                onAction = onAction
            )
            ActionSection(
                title = stringResource(R.string.text_editor_section_lines),
                items = listOf(
                    ActionItem(R.string.text_editor_duplicate_line, EditorAction.DuplicateLine, editable),
                    ActionItem(R.string.text_editor_delete_line, EditorAction.DeleteLine, editable),
                    ActionItem(R.string.text_editor_move_line_up, EditorAction.MoveUp, editable),
                    ActionItem(R.string.text_editor_move_line_down, EditorAction.MoveDown, editable),
                    ActionItem(R.string.text_editor_indent, EditorAction.Indent, editable),
                    ActionItem(R.string.text_editor_outdent, EditorAction.Outdent, editable),
                    ActionItem(R.string.text_editor_toggle_comment, EditorAction.ToggleComment, editable && commentable),
                    ActionItem(R.string.text_editor_join_lines, EditorAction.JoinLines, editable)
                ),
                onAction = onAction
            )
            ActionSection(
                title = stringResource(R.string.text_editor_section_transform),
                items = listOf(
                    ActionItem(R.string.text_editor_uppercase, EditorAction.Upper, editable && hasSelection),
                    ActionItem(R.string.text_editor_lowercase, EditorAction.Lower, editable && hasSelection),
                    ActionItem(R.string.text_editor_title_case, EditorAction.Title, editable && hasSelection),
                    ActionItem(R.string.text_editor_invert_case, EditorAction.Invert, editable && hasSelection),
                    ActionItem(R.string.text_editor_sort_asc, EditorAction.SortAsc, editable),
                    ActionItem(R.string.text_editor_sort_desc, EditorAction.SortDesc, editable),
                    ActionItem(R.string.text_editor_dedupe, EditorAction.Dedupe, editable),
                    ActionItem(R.string.text_editor_remove_empty, EditorAction.RemoveEmpty, editable),
                    ActionItem(R.string.text_editor_trim_trailing, EditorAction.TrimTrailing, editable),
                    ActionItem(R.string.text_editor_tabs_to_spaces, EditorAction.TabsToSpaces, editable),
                    ActionItem(R.string.text_editor_spaces_to_tabs, EditorAction.SpacesToTabs, editable)
                ),
                onAction = onAction
            )
            ActionSection(
                title = stringResource(R.string.text_editor_section_insert),
                items = listOf(
                    ActionItem(R.string.text_editor_insert_datetime, EditorAction.InsertDateTime, editable),
                    ActionItem(R.string.text_editor_insert_file_name, EditorAction.InsertFileName, editable),
                    ActionItem(R.string.text_editor_insert_file_path, EditorAction.InsertFilePath, editable)
                ),
                onAction = onAction
            )
            Text(
                text = stringResource(R.string.text_editor_settings_tab_width, tabWidth),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp)
            )
            if (tab.readOnly) {
                Text(
                    text = stringResource(R.string.text_editor_read_only),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ActionSection(
    title: String,
    items: List<ActionItem>,
    onAction: (EditorAction) -> Unit
) {
    Column(Modifier.padding(top = 14.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary
        )
        items.chunked(3).forEach { rowItems ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                rowItems.forEach { item ->
                    OutlinedButton(
                        onClick = { onAction(item.action) },
                        enabled = item.enabled,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = stringResource(item.label),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                repeat(3 - rowItems.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}
