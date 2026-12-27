package com.freefile.tools.richeditor

import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.FormatBold
import androidx.compose.material.icons.rounded.FormatItalic
import androidx.compose.material.icons.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.FormatUnderlined
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Redo
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.StrikethroughS
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.freefile.R
import com.freefile.tools.kit.WorkTextEditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class EditorMode { VISUAL, SOURCE, PREVIEW }

private fun isHtmlFile(path: String): Boolean {
    val extension = path.substringAfterLast('.', "").lowercase()
    return extension == "html" || extension == "htm"
}

private class SourceEditHistory {
    private val values = mutableListOf<String>()
    private var totalLength = 0L
    private var index = -1

    val canUndo: Boolean get() = index > 0
    val canRedo: Boolean get() = index >= 0 && index < values.lastIndex

    fun reset(value: String) {
        values.clear()
        values += value
        totalLength = value.length.toLong()
        index = 0
    }

    fun record(value: String) {
        if (index >= 0 && values[index] == value) return
        while (values.lastIndex > index) {
            totalLength -= values.removeAt(values.lastIndex).length
        }
        values += value
        totalLength += value.length
        index = values.lastIndex
        while (values.size > 50 || (values.size > 2 && totalLength > 16L * 1024L * 1024L)) {
            totalLength -= values.removeAt(0).length
            index--
        }
    }

    fun undo(current: String): String? {
        record(current)
        if (!canUndo) return null
        index--
        return values[index]
    }

    fun redo(current: String): String? {
        record(current)
        if (!canRedo) return null
        index++
        return values[index]
    }
}

private fun literalMatchCount(text: String, query: String): Int {
    if (query.isEmpty()) return 0
    var count = 0
    var from = 0
    while (true) {
        val index = text.indexOf(query, from)
        if (index < 0) return count
        count++
        from = index + query.length
    }
}

private fun replaceAllLiteral(text: String, query: String, replacement: String): Pair<String, Int> {
    if (query.isEmpty()) return text to 0
    var from = 0
    var count = 0
    var result: StringBuilder? = null
    while (true) {
        val index = text.indexOf(query, from)
        if (index < 0) break
        val builder = result ?: StringBuilder(text.length).also { result = it }
        builder.append(text, from, index).append(replacement)
        count++
        from = index + query.length
    }
    val builder = result ?: return text to 0
    builder.append(text, from, text.length)
    return builder.toString() to count
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RichEditorScreen(
    filePath: String,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val isHtml = isHtmlFile(filePath)
    val title = filePath.substringAfterLast('/')

    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var switching by remember { mutableStateOf(false) }
    var readOnly by remember { mutableStateOf(false) }
    var tooLarge by remember { mutableStateOf(false) }
    var loadedBody by remember { mutableStateOf<String?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var mode by remember { mutableStateOf(EditorMode.VISUAL) }
    var visualDirty by remember { mutableStateOf(false) }
    var currentSourceHtml by remember { mutableStateOf("") }
    var savedSourceHtml by remember { mutableStateOf("") }
    var sourceField by remember { mutableStateOf(TextFieldValue()) }
    var webState by remember { mutableStateOf(WebEditorState()) }
    var moreMenuExpanded by remember { mutableStateOf(false) }
    var showLinkDialog by remember { mutableStateOf(false) }
    var showTableDialog by remember { mutableStateOf(false) }
    var showFind by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    var findMatchPosition by remember { mutableIntStateOf(0) }
    var findMatchCount by remember { mutableIntStateOf(0) }
    var findSearched by remember { mutableStateOf(false) }
    var insertingImage by remember { mutableStateOf(false) }
    var sourceHistoryTick by remember { mutableIntStateOf(0) }
    val sourceHistory = remember { SourceEditHistory() }

    val controller = remember {
        RichEditorWebController(
            context = context,
            onState = { state ->
                webState = state
                visualDirty = state.dirty
            },
            onFindResult = { current, count ->
                findMatchPosition = current
                findMatchCount = count
            },
            onReplaceResult = { count ->
                scope.launch {
                    snackbar.showSnackbar(
                        context.getString(R.string.rich_editor_w1_replaced_count, count)
                    )
                }
            },
            onTableResult = { success ->
                if (!success) {
                    scope.launch {
                        snackbar.showSnackbar(context.getString(R.string.rich_editor_w1_no_table))
                    }
                }
            }
        )
    }
    DisposableEffect(controller) {
        onDispose { controller.destroy() }
    }

    val visualEditable = !loading && !readOnly && !tooLarge && loadedBody != null &&
        mode == EditorMode.VISUAL
    val modified = if (isHtml) {
        visualDirty || currentSourceHtml != savedSourceHtml
    } else {
        visualDirty
    }

    LaunchedEffect(filePath) {
        loading = true
        loadError = null
        try {
            val document = withContext(Dispatchers.IO) { loadRichDocument(filePath) }
            if (document.tooLarge) {
                tooLarge = true
                readOnly = true
                loadedBody = null
                scope.launch {
                    snackbar.showSnackbar(context.getString(R.string.rich_editor_w1_file_too_large))
                }
            } else {
                currentSourceHtml = document.text
                savedSourceHtml = document.text
                sourceField = TextFieldValue(document.text)
                sourceHistory.reset(document.text)
                readOnly = document.readOnly
                loadedBody = if (isHtml) {
                    extractHtmlBody(document.text)
                } else {
                    plainTextToHtmlBody(document.text)
                }
                if (readOnly) {
                    scope.launch {
                        snackbar.showSnackbar(context.getString(R.string.rich_editor_read_only))
                    }
                }
            }
        } catch (e: Exception) {
            val message = context.getString(
                R.string.rich_editor_load_failed,
                e.message ?: ""
            )
            loadError = message
            scope.launch { snackbar.showSnackbar(message) }
        } finally {
            loading = false
        }
    }

    LaunchedEffect(loadedBody) {
        loadedBody?.let { controller.setContent(it, readOnly || mode != EditorMode.VISUAL) }
    }

    LaunchedEffect(mode, sourceField.text) {
        if (mode == EditorMode.SOURCE && !readOnly) {
            delay(500)
            sourceHistory.record(sourceField.text)
            sourceHistoryTick++
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            insertingImage = true
            try {
                val image = withContext(Dispatchers.IO) { readEmbeddedImage(context, uri) }
                if (mode != EditorMode.VISUAL || readOnly) {
                    snackbar.showSnackbar(context.getString(R.string.rich_editor_w1_visual_only))
                } else {
                    controller.insertImage(image.dataUri, image.displayName)
                    snackbar.showSnackbar(context.getString(R.string.rich_editor_w1_image_inserted))
                }
            } catch (e: Exception) {
                snackbar.showSnackbar(
                    context.getString(R.string.rich_editor_w1_image_failed, e.message ?: "")
                )
            } finally {
                insertingImage = false
            }
        }
    }

    fun contentSyncFailed() {
        switching = false
        saving = false
        scope.launch {
            snackbar.showSnackbar(context.getString(R.string.rich_editor_w1_content_sync_failed))
        }
    }

    fun switchMode(target: EditorMode) {
        if (!isHtml || target == mode || loading || tooLarge || switching || loadedBody == null) return
        switching = true
        showFind = false
        findSearched = false
        if (mode == EditorMode.SOURCE) {
            currentSourceHtml = sourceField.text
            controller.setContent(
                extractHtmlBody(currentSourceHtml),
                readOnly || target != EditorMode.VISUAL
            )
            mode = target
            switching = false
            return
        }
        controller.getContent { body ->
            if (body == null) {
                contentSyncFailed()
                return@getContent
            }
            currentSourceHtml = mergeHtmlBody(currentSourceHtml, body)
            visualDirty = false
            if (target == EditorMode.SOURCE) {
                sourceField = TextFieldValue(currentSourceHtml, TextRange(0))
                sourceHistory.reset(currentSourceHtml)
                sourceHistoryTick++
            }
            controller.setReadOnly(readOnly || target != EditorMode.VISUAL)
            mode = target
            switching = false
        }
    }

    fun persist(output: String) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    saveLocalFileAtomically(filePath, output.toByteArray(Charsets.UTF_8))
                }
                if (isHtml) {
                    currentSourceHtml = output
                    savedSourceHtml = output
                }
                visualDirty = false
                controller.markSaved()
                scope.launch {
                    snackbar.showSnackbar(context.getString(R.string.rich_editor_saved))
                }
            } catch (e: Exception) {
                scope.launch {
                    snackbar.showSnackbar(
                        context.getString(R.string.rich_editor_save_failed, e.message ?: "")
                    )
                }
            } finally {
                saving = false
            }
        }
    }

    fun save() {
        if (loading || saving || switching || readOnly || tooLarge || loadedBody == null) return
        saving = true
        when {
            mode == EditorMode.SOURCE -> persist(sourceField.text)
            mode == EditorMode.PREVIEW -> persist(currentSourceHtml)
            !isHtml -> controller.getPlainText { text ->
                if (text == null) contentSyncFailed() else persist(text)
            }
            else -> controller.getContent { body ->
                if (body == null) {
                    contentSyncFailed()
                } else {
                    persist(mergeHtmlBody(currentSourceHtml, body))
                }
            }
        }
    }

    fun selectSourceMatch(): Boolean {
        val text = sourceField.text
        if (findQuery.isEmpty()) return false
        findSearched = true
        val selectionEnd = sourceField.selection.end.coerceIn(0, text.length)
        var index = text.indexOf(findQuery, selectionEnd)
        if (index < 0 && selectionEnd > 0) index = text.indexOf(findQuery, 0)
        if (index < 0) {
            findMatchPosition = 0
            findMatchCount = 0
            return false
        }
        var position = 1
        var from = 0
        while (true) {
            val previous = text.indexOf(findQuery, from)
            if (previous < 0 || previous >= index) break
            position++
            from = previous + findQuery.length
        }
        findMatchPosition = position
        findMatchCount = literalMatchCount(text, findQuery)
        sourceField = sourceField.copy(
            selection = TextRange(index, index + findQuery.length)
        )
        return true
    }

    fun findNext() {
        findSearched = true
        if (mode == EditorMode.SOURCE) selectSourceMatch() else controller.findNext(findQuery)
    }

    fun replaceCurrent() {
        if (findQuery.isEmpty() || readOnly) return
        findSearched = true
        if (mode != EditorMode.SOURCE) {
            controller.replace(findQuery, replacement, false)
            return
        }
        val selectedStart = sourceField.selection.min
        val selectedEnd = sourceField.selection.max
        val selectedMatches = selectedStart >= 0 && selectedEnd <= sourceField.text.length &&
            sourceField.text.substring(selectedStart, selectedEnd) == findQuery
        if (!selectedMatches && !selectSourceMatch()) {
            scope.launch {
                snackbar.showSnackbar(context.getString(R.string.rich_editor_w1_replaced_count, 0))
            }
            return
        }
        val start = sourceField.selection.min
        val end = sourceField.selection.max
        val updated = buildString(sourceField.text.length - findQuery.length + replacement.length) {
            append(sourceField.text, 0, start)
            append(replacement)
            append(sourceField.text, end, sourceField.text.length)
        }
        sourceField = TextFieldValue(updated, TextRange((start + replacement.length).coerceAtMost(updated.length)))
        currentSourceHtml = updated
        visualDirty = false
        findMatchCount = literalMatchCount(updated, findQuery)
        selectSourceMatch()
        scope.launch {
            snackbar.showSnackbar(context.getString(R.string.rich_editor_w1_replaced_count, 1))
        }
    }

    fun replaceAll() {
        if (findQuery.isEmpty() || readOnly) return
        findSearched = true
        if (mode != EditorMode.SOURCE) {
            controller.replace(findQuery, replacement, true)
            return
        }
        val (updated, count) = replaceAllLiteral(sourceField.text, findQuery, replacement)
        sourceField = TextFieldValue(updated, TextRange(sourceField.selection.min.coerceIn(0, updated.length)))
        currentSourceHtml = updated
        visualDirty = false
        findMatchCount = literalMatchCount(updated, findQuery)
        findMatchPosition = 0
        scope.launch {
            snackbar.showSnackbar(context.getString(R.string.rich_editor_w1_replaced_count, count))
        }
    }

    val sourceCanUndo = sourceHistoryTick.let { sourceHistory.canUndo }
    val sourceCanRedo = sourceHistoryTick.let { sourceHistory.canRedo }
    val canUndo = if (mode == EditorMode.SOURCE) sourceCanUndo else webState.canUndo
    val canRedo = if (mode == EditorMode.SOURCE) sourceCanRedo else webState.canRedo
    val historyEditable = loadedBody != null && !loading && !readOnly && !tooLarge &&
        mode != EditorMode.PREVIEW

    fun undo() {
        if (!historyEditable) return
        if (mode == EditorMode.VISUAL) {
            controller.undo()
        } else {
            sourceHistory.undo(sourceField.text)?.let { value ->
                sourceField = TextFieldValue(value, TextRange(sourceField.selection.min.coerceIn(0, value.length)))
                currentSourceHtml = value
                visualDirty = false
                sourceHistoryTick++
            }
        }
    }

    fun redo() {
        if (!historyEditable) return
        if (mode == EditorMode.VISUAL) {
            controller.redo()
        } else {
            sourceHistory.redo(sourceField.text)?.let { value ->
                sourceField = TextFieldValue(value, TextRange(sourceField.selection.min.coerceIn(0, value.length)))
                currentSourceHtml = value
                visualDirty = false
                sourceHistoryTick++
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, maxLines = 1)
                        if (modified) {
                            Text(
                                " *",
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(start = 2.dp)
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Rounded.ArrowBack, contentDescription = stringResource(R.string.close))
                    }
                },
                actions = {
                    IconButton(onClick = { undo() }, enabled = historyEditable && canUndo) {
                        Icon(Icons.Rounded.Undo, contentDescription = stringResource(R.string.rich_editor_w1_undo))
                    }
                    IconButton(onClick = { redo() }, enabled = historyEditable && canRedo) {
                        Icon(Icons.Rounded.Redo, contentDescription = stringResource(R.string.rich_editor_w1_redo))
                    }
                    IconButton(
                        onClick = { save() },
                        enabled = !loading && !saving && !switching && !readOnly && !tooLarge && loadedBody != null
                    ) {
                        Icon(Icons.Rounded.Save, contentDescription = stringResource(R.string.rich_editor_save))
                    }
                    Box {
                        IconButton(onClick = { moreMenuExpanded = true }) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.more))
                        }
                        DropdownMenu(
                            expanded = moreMenuExpanded,
                            onDismissRequest = { moreMenuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.rich_editor_w1_find_replace)) },
                                enabled = loadedBody != null && !tooLarge && mode != EditorMode.PREVIEW,
                                onClick = {
                                    moreMenuExpanded = false
                                    showFind = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.rich_editor_w1_insert_image)) },
                                enabled = visualEditable && isHtml && !insertingImage,
                                onClick = {
                                    moreMenuExpanded = false
                                    imagePicker.launch(arrayOf("image/*"))
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.rich_editor_w1_insert_table)) },
                                enabled = visualEditable && isHtml,
                                onClick = {
                                    moreMenuExpanded = false
                                    showTableDialog = true
                                }
                            )
                            listOf(
                                "addRow" to R.string.rich_editor_w1_table_add_row,
                                "removeRow" to R.string.rich_editor_w1_table_remove_row,
                                "addColumn" to R.string.rich_editor_w1_table_add_column,
                                "removeColumn" to R.string.rich_editor_w1_table_remove_column,
                                "deleteTable" to R.string.rich_editor_w1_table_delete
                            ).forEach { (action, label) ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(label)) },
                                    enabled = visualEditable && isHtml,
                                    onClick = {
                                        moreMenuExpanded = false
                                        controller.editTable(action)
                                    }
                                )
                            }
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
        ) {
            if (isHtml && loadedBody != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    EditorMode.values().forEach { item ->
                        FilterChip(
                            selected = mode == item,
                            enabled = !switching && !loading,
                            onClick = { switchMode(item) },
                            label = {
                                Text(
                                    stringResource(
                                        when (item) {
                                            EditorMode.VISUAL -> R.string.rich_editor_w1_visual
                                            EditorMode.SOURCE -> R.string.rich_editor_w1_source
                                            EditorMode.PREVIEW -> R.string.rich_editor_w1_preview
                                        }
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
                                    textAlign = TextAlign.Center
                                )
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            if (mode == EditorMode.VISUAL && loadedBody != null) {
                FormatToolbar(
                    state = webState,
                    editable = visualEditable,
                    htmlEnabled = isHtml,
                    insertingImage = insertingImage,
                    onBold = { controller.execute("bold") },
                    onItalic = { controller.execute("italic") },
                    onUnderline = { controller.execute("underline") },
                    onStrikeThrough = { controller.execute("strikeThrough") },
                    onBulletList = { controller.execute("insertUnorderedList") },
                    onOrderedList = { controller.execute("insertOrderedList") },
                    onCode = { controller.toggleCode() },
                    onInsertLink = { showLinkDialog = true },
                    onInsertImage = { imagePicker.launch(arrayOf("image/*")) },
                    onInsertTable = { showTableDialog = true },
                    onFind = { showFind = true }
                )
            }

            if (showFind && mode != EditorMode.PREVIEW && loadedBody != null) {
                FindReplaceBar(
                    query = findQuery,
                    replacement = replacement,
                    matchPosition = findMatchPosition,
                    matchCount = findMatchCount,
                    searched = findSearched,
                    canReplace = !readOnly && !tooLarge,
                    onQueryChange = {
                        findQuery = it
                        findMatchPosition = 0
                        findMatchCount = 0
                        findSearched = false
                    },
                    onReplacementChange = { replacement = it },
                    onFindNext = { findNext() },
                    onReplace = { replaceCurrent() },
                    onReplaceAll = { replaceAll() },
                    onClose = { showFind = false }
                )
            }

            val statusText = if (mode == EditorMode.SOURCE) sourceField.text else null
            val lineCount = statusText?.let { if (it.isEmpty()) 1 else it.count { c -> c == '\n' } + 1 }
                ?: webState.lineCount
            val charCount = statusText?.length ?: webState.charCount
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    stringResource(R.string.rich_editor_line_count, lineCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    stringResource(R.string.rich_editor_char_count, charCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    stringResource(
                        if (isHtml) R.string.rich_editor_format_html else R.string.rich_editor_format_plain
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
                if (tooLarge) {
                    Text(
                        stringResource(R.string.rich_editor_w1_large_file_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                } else if (readOnly) {
                    Text(
                        stringResource(R.string.rich_editor_read_only),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                when {
                    loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    tooLarge -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            stringResource(R.string.rich_editor_w1_file_too_large),
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(24.dp)
                        )
                    }
                    loadError != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            loadError ?: "",
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(24.dp)
                        )
                    }
                    mode == EditorMode.SOURCE -> WorkTextEditor(
                        value = sourceField,
                        onValueChange = {
                            sourceField = it
                            currentSourceHtml = it.text
                            visualDirty = false
                        },
                        readOnly = readOnly,
                        label = stringResource(R.string.rich_editor_w1_source_hint),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(8.dp)
                    )
                    mode == EditorMode.PREVIEW -> HtmlPreview(
                        html = currentSourceHtml,
                        modifier = Modifier.fillMaxSize()
                    )
                    else -> Box(Modifier.fillMaxSize()) {
                        AndroidView(
                            factory = {
                                (controller.webView.parent as? ViewGroup)?.removeView(controller.webView)
                                controller.webView
                            },
                            update = { controller.setReadOnly(!visualEditable) },
                            modifier = Modifier.fillMaxSize()
                        )
                        RichWebViewScrollbar(
                            webView = controller.webView,
                            modifier = Modifier.align(Alignment.CenterEnd)
                                .fillMaxHeight().padding(vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }

    if (showLinkDialog) {
        var urlInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showLinkDialog = false },
            title = { Text(stringResource(R.string.rich_editor_insert_link)) },
            text = {
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text(stringResource(R.string.rich_editor_link_url)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        controller.execute("createLink", urlInput.trim())
                        showLinkDialog = false
                    },
                    enabled = urlInput.isNotBlank()
                ) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = {
                TextButton(onClick = { showLinkDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    if (showTableDialog) {
        var rowsInput by remember { mutableStateOf("3") }
        var columnsInput by remember { mutableStateOf("3") }
        var invalid by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showTableDialog = false },
            title = { Text(stringResource(R.string.rich_editor_w1_insert_table)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = rowsInput,
                        onValueChange = { rowsInput = it; invalid = false },
                        label = { Text(stringResource(R.string.rich_editor_w1_table_rows)) },
                        singleLine = true,
                        isError = invalid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = columnsInput,
                        onValueChange = { columnsInput = it; invalid = false },
                        label = { Text(stringResource(R.string.rich_editor_w1_table_columns)) },
                        singleLine = true,
                        isError = invalid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (invalid) {
                        Text(
                            stringResource(R.string.rich_editor_w1_table_invalid),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val rows = rowsInput.toIntOrNull()
                    val columns = columnsInput.toIntOrNull()
                    if (rows == null || columns == null || rows !in 1..20 || columns !in 1..20) {
                        invalid = true
                    } else {
                        controller.insertTable(rows, columns)
                        showTableDialog = false
                    }
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = {
                TextButton(onClick = { showTableDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun HtmlPreview(html: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val preview = remember { RichEditorPreviewWebView(context) }
    DisposableEffect(preview) {
        onDispose { preview.destroy() }
    }
    Box(modifier) {
        AndroidView(
            factory = { preview },
            update = { it.render(html) },
            modifier = Modifier.fillMaxSize()
        )
        RichWebViewScrollbar(
            webView = preview,
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp)
        )
    }
}

@Composable
private fun FindReplaceBar(
    query: String,
    replacement: String,
    matchPosition: Int,
    matchCount: Int,
    searched: Boolean,
    canReplace: Boolean,
    onQueryChange: (String) -> Unit,
    onReplacementChange: (String) -> Unit,
    onFindNext: () -> Unit,
    onReplace: () -> Unit,
    onReplaceAll: () -> Unit,
    onClose: () -> Unit
) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    label = { Text(stringResource(R.string.rich_editor_w1_find)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onClose) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.rich_editor_w1_close_find)
                    )
                }
            }
            OutlinedTextField(
                value = replacement,
                onValueChange = onReplacementChange,
                label = { Text(stringResource(R.string.rich_editor_w1_replace)) },
                singleLine = true,
                enabled = canReplace,
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                TextButton(onClick = onFindNext, enabled = query.isNotEmpty()) {
                    Text(stringResource(R.string.rich_editor_w1_find_next))
                }
                TextButton(onClick = onReplace, enabled = canReplace && query.isNotEmpty()) {
                    Text(stringResource(R.string.rich_editor_w1_replace_current))
                }
                TextButton(onClick = onReplaceAll, enabled = canReplace && query.isNotEmpty()) {
                    Text(stringResource(R.string.rich_editor_w1_replace_all))
                }
                if (searched) {
                    Text(
                        if (matchCount > 0) {
                            stringResource(R.string.rich_editor_w1_match_status, matchPosition, matchCount)
                        } else {
                            stringResource(R.string.rich_editor_w1_no_match)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun FormatToolbar(
    state: WebEditorState,
    editable: Boolean,
    htmlEnabled: Boolean,
    insertingImage: Boolean,
    onBold: () -> Unit,
    onItalic: () -> Unit,
    onUnderline: () -> Unit,
    onStrikeThrough: () -> Unit,
    onBulletList: () -> Unit,
    onOrderedList: () -> Unit,
    onCode: () -> Unit,
    onInsertLink: () -> Unit,
    onInsertImage: () -> Unit,
    onInsertTable: () -> Unit,
    onFind: () -> Unit
) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.Start
        ) {
            ToolbarIcon(
                Icons.Rounded.FormatBold,
                stringResource(R.string.rich_editor_w1_bold),
                state.bold,
                editable,
                onBold
            )
            ToolbarIcon(
                Icons.Rounded.FormatItalic,
                stringResource(R.string.rich_editor_w1_italic),
                state.italic,
                editable,
                onItalic
            )
            ToolbarIcon(
                Icons.Rounded.FormatUnderlined,
                stringResource(R.string.rich_editor_w1_underline),
                state.underline,
                editable,
                onUnderline
            )
            ToolbarIcon(
                Icons.Rounded.StrikethroughS,
                stringResource(R.string.rich_editor_w1_strikethrough),
                state.strikeThrough,
                editable,
                onStrikeThrough
            )
            ToolbarDivider()
            ToolbarIcon(
                Icons.Rounded.FormatListBulleted,
                stringResource(R.string.rich_editor_w1_bullet_list),
                enabled = editable,
                onClick = onBulletList
            )
            ToolbarIcon(
                Icons.Rounded.FormatListNumbered,
                stringResource(R.string.rich_editor_w1_ordered_list),
                enabled = editable,
                onClick = onOrderedList
            )
            ToolbarIcon(
                Icons.Rounded.Code,
                stringResource(R.string.rich_editor_w1_inline_code),
                enabled = editable,
                onClick = onCode
            )
            ToolbarIcon(
                Icons.Rounded.Link,
                stringResource(R.string.rich_editor_insert_link),
                enabled = editable,
                onClick = onInsertLink
            )
            ToolbarDivider()
            ToolbarIcon(
                Icons.Rounded.Image,
                stringResource(R.string.rich_editor_w1_insert_image),
                enabled = editable && htmlEnabled && !insertingImage,
                onClick = onInsertImage
            )
            ToolbarIcon(
                Icons.Rounded.TableChart,
                stringResource(R.string.rich_editor_w1_insert_table),
                enabled = editable && htmlEnabled,
                onClick = onInsertTable
            )
            ToolbarIcon(
                Icons.Rounded.Search,
                stringResource(R.string.rich_editor_w1_find_replace),
                enabled = true,
                onClick = onFind
            )
        }
    }
}

@Composable
private fun ToolbarIcon(
    icon: ImageVector,
    contentDescription: String,
    selected: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(
            icon,
            contentDescription = contentDescription,
            tint = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun ToolbarDivider() {
    Box(
        modifier = Modifier
            .width(1.dp)
            .size(24.dp)
            .padding(vertical = 4.dp)
            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f))
    )
}
