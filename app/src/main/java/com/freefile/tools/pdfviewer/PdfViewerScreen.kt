package com.freefile.tools.pdfviewer

import android.content.Intent
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.net.Uri
import android.view.View
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.freefile.R
import com.github.barteksc.pdfviewer.PDFView
import com.github.barteksc.pdfviewer.listener.OnErrorListener
import com.github.barteksc.pdfviewer.listener.OnLoadCompleteListener
import com.github.barteksc.pdfviewer.listener.OnPageChangeListener
import com.github.barteksc.pdfviewer.scroll.DefaultScrollHandle
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch

/**
 * PDF viewer screen. AndroidPdfViewer owns display; PdfBox is used only for outline/text IO.
 * The original documentKey remains the persistence identity for materialized remote/SAF files.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfViewerScreen(
    externalUri: Uri?,
    documentKey: String? = null,
    onBack: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val readingPrefs = remember {
        context.getSharedPreferences("pdf_reading", android.content.Context.MODE_PRIVATE)
    }
    fun savedPage(key: String?): Int = key?.let { readingPrefs.getInt("page_$it", 0) } ?: 0

    var pdfUri by remember { mutableStateOf<Uri?>(externalUri) }
    var activeDocumentKey by remember {
        mutableStateOf<String?>(documentKey ?: externalUri?.toString())
    }
    var currentPage by remember { mutableIntStateOf(savedPage(activeDocumentKey)) }
    var pageCount by remember { mutableIntStateOf(0) }
    var pdfViewRef by remember { mutableStateOf<PDFView?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showPageJump by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    var showOutline by remember { mutableStateOf(false) }
    var showBookmarks by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var showThumbnails by remember { mutableStateOf(false) }

    var nightMode by remember { mutableStateOf(readingPrefs.getBoolean("night_mode", false)) }
    var bookmarks by remember { mutableStateOf<Set<Int>>(emptySet()) }

    var outlineEntries by remember { mutableStateOf<List<PdfOutlineEntry>>(emptyList()) }
    var outlineLoaded by remember { mutableStateOf(false) }
    var outlineError by remember { mutableStateOf<String?>(null) }

    var searchQuery by remember { mutableStateOf("") }
    var searchMatches by remember { mutableStateOf<List<PdfTextMatch>>(emptyList()) }
    var selectedSearchIndex by remember { mutableIntStateOf(-1) }
    var isSearching by remember { mutableStateOf(false) }
    var hasSearched by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    fun persistPage(page: Int) {
        activeDocumentKey?.let { key ->
            readingPrefs.edit().putInt("page_$key", page).apply()
        }
    }

    fun jumpToPage(page: Int) {
        if (pageCount <= 0) return
        val safePage = page.coerceIn(0, pageCount - 1)
        pdfViewRef?.jumpTo(safePage, true)
        currentPage = safePage
        persistPage(safePage)
    }

    fun loadBookmarks(key: String?): Set<Int> {
        key ?: return emptySet()
        return readingPrefs.getStringSet("bookmarks_$key", emptySet())
            ?.mapNotNull { it.toIntOrNull() }
            ?.filter { it >= 0 }
            ?.toSet()
            .orEmpty()
    }

    fun saveBookmarks(pages: Set<Int>) {
        bookmarks = pages
        activeDocumentKey?.let { key ->
            readingPrefs.edit()
                .putStringSet("bookmarks_$key", pages.map(Int::toString).toSet())
                .apply()
        }
    }

    fun toggleCurrentBookmark() {
        if (pageCount <= 0) return
        val page = currentPage.coerceIn(0, pageCount - 1)
        val wasSaved = bookmarks.contains(page)
        saveBookmarks(if (wasSaved) bookmarks - page else bookmarks + page)
        toast(
            context.getString(
                if (wasSaved) R.string.pdf_w1_bookmark_removed else R.string.pdf_w1_bookmark_added,
                page + 1
            )
        )
    }

    fun selectSearchMatch(index: Int) {
        if (searchMatches.isEmpty()) return
        val safeIndex = (index % searchMatches.size + searchMatches.size) % searchMatches.size
        selectedSearchIndex = safeIndex
        jumpToPage(searchMatches[safeIndex].pageIndex)
    }

    fun startSearch() {
        val uri = pdfUri ?: return
        val query = searchQuery.trim()
        if (query.isEmpty() || isSearching) return
        searchJob?.cancel()
        searchJob = scope.launch {
            isSearching = true
            hasSearched = false
            searchError = null
            searchMatches = emptyList()
            selectedSearchIndex = -1
            try {
                val matches = PdfBoxDocumentTools.searchText(context, uri, query)
                searchMatches = matches
                hasSearched = true
                if (matches.isNotEmpty()) {
                    val nearest = matches.indexOfFirst { it.pageIndex >= currentPage }
                        .let { if (it >= 0) it else 0 }
                    selectSearchMatch(nearest)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                searchError = context.getString(
                    R.string.pdf_w1_search_failed,
                    t.message ?: t.javaClass.simpleName
                )
                hasSearched = true
            } finally {
                if (searchJob === currentCoroutineContext()[Job]) {
                    isSearching = false
                    searchJob = null
                }
            }
        }
    }

    // onNewIntent: keep the original key rather than the temporary materialized file URI.
    LaunchedEffect(externalUri, documentKey) {
        if (externalUri != null) {
            pdfUri = externalUri
            activeDocumentKey = documentKey ?: externalUri.toString()
            currentPage = savedPage(activeDocumentKey)
            pageCount = 0
            errorMessage = null
        }
    }

    LaunchedEffect(activeDocumentKey) {
        bookmarks = loadBookmarks(activeDocumentKey)
    }

    LaunchedEffect(pdfUri) {
        searchJob?.cancel()
        isSearching = false
        hasSearched = false
        searchError = null
        searchMatches = emptyList()
        selectedSearchIndex = -1
        showSearch = false
        showThumbnails = false
        showOutline = false
        showBookmarks = false
        outlineEntries = emptyList()
        outlineError = null
        outlineLoaded = false
        val uri = pdfUri
        if (uri != null) {
            try {
                outlineEntries = PdfBoxDocumentTools.readOutline(context, uri)
                outlineLoaded = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                outlineError = context.getString(
                    R.string.pdf_w1_outline_load_failed,
                    t.message ?: t.javaClass.simpleName
                )
                outlineLoaded = true
            }
        }
    }

    DisposableEffect(pdfUri) {
        onDispose { searchJob?.cancel() }
    }

    // Open the thumbnail descriptor only while the sidebar is visible.
    val thumbnailProvider by produceState<PdfThumbnailProvider?>(
        initialValue = null,
        pdfUri,
        showThumbnails
    ) {
        value = null
        val uri = pdfUri
        if (uri == null || !showThumbnails) return@produceState
        val provider = try {
            PdfThumbnailProvider.open(context, uri)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
        value = provider
        awaitDispose { provider?.close() }
    }

    val pickPdf = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let {
            ensureReadPermission(context, it)
            pdfUri = it
            activeDocumentKey = it.toString()
            currentPage = savedPage(activeDocumentKey)
            pageCount = 0
            errorMessage = null
        }
    }

    val fileName = remember(pdfUri) {
        pdfUri?.let { uri ->
            if (uri.scheme == "file") {
                File(uri.path ?: return@let null).name
            } else {
                try {
                    context.contentResolver.query(
                        uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                        null, null, null
                    )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                } catch (_: Exception) {
                    null
                } ?: uri.lastPathSegment?.substringAfterLast('/')
            }
        }
    }

    /** Share the current PDF, converting file:// through the existing FileProvider. */
    fun sharePdf() {
        val uri = pdfUri ?: return
        try {
            val shareUri = if (uri.scheme == "file") {
                val f = File(uri.path ?: return)
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
            } else uri
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, shareUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, fileName))
        } catch (e: Exception) {
            toast(context.getString(R.string.msg_no_app))
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF1976D2),
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White,
                    actionIconContentColor = Color.White
                ),
                title = {
                    Column {
                        Text(
                            text = fileName ?: stringResource(R.string.pdf_viewer_title),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (pageCount > 0) {
                            Text(
                                text = stringResource(R.string.pdf_page_of, currentPage + 1, pageCount),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.85f)
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    if (pdfUri != null) {
                        IconButton(onClick = {
                            showSearch = true
                            showThumbnails = false
                        }) {
                            Icon(
                                Icons.Rounded.Search,
                                contentDescription = stringResource(R.string.pdf_w1_search)
                            )
                        }
                        IconButton(
                            onClick = { toggleCurrentBookmark() },
                            enabled = pageCount > 0
                        ) {
                            Icon(
                                if (bookmarks.contains(currentPage)) Icons.Rounded.Bookmark
                                else Icons.Rounded.BookmarkBorder,
                                contentDescription = stringResource(
                                    if (bookmarks.contains(currentPage)) R.string.pdf_w1_remove_bookmark
                                    else R.string.pdf_w1_add_bookmark
                                )
                            )
                        }
                        Box {
                            IconButton(onClick = { showMore = true }) {
                                Icon(
                                    Icons.Rounded.MoreVert,
                                    contentDescription = stringResource(R.string.pdf_w1_more)
                                )
                            }
                            DropdownMenu(
                                expanded = showMore,
                                onDismissRequest = { showMore = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.pdf_w1_outline)) },
                                    onClick = {
                                        showMore = false
                                        showOutline = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.pdf_w1_bookmarks)) },
                                    onClick = {
                                        showMore = false
                                        showBookmarks = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.pdf_w1_thumbnails)) },
                                    enabled = pageCount > 0,
                                    onClick = {
                                        showMore = false
                                        showSearch = false
                                        showThumbnails = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                if (nightMode) R.string.pdf_w1_day_mode
                                                else R.string.pdf_w1_night_mode
                                            )
                                        )
                                    },
                                    onClick = {
                                        showMore = false
                                        nightMode = !nightMode
                                        readingPrefs.edit().putBoolean("night_mode", nightMode).apply()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.pdf_w1_print)) },
                                    onClick = {
                                        showMore = false
                                        val uri = pdfUri
                                        if (uri != null) {
                                            try {
                                                PdfSystemPrinter.print(
                                                    context,
                                                    uri,
                                                    fileName ?: "document.pdf"
                                                )
                                            } catch (t: Throwable) {
                                                toast(
                                                    context.getString(
                                                        R.string.pdf_w1_print_failed,
                                                        t.message ?: t.javaClass.simpleName
                                                    )
                                                )
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                    IconButton(onClick = { pickPdf.launch(arrayOf("application/pdf")) }) {
                        Icon(
                            Icons.Rounded.FolderOpen,
                            contentDescription = stringResource(R.string.pdf_open)
                        )
                    }
                }
            )
        },
        bottomBar = {
            if (pdfUri != null && errorMessage == null) {
                Surface(tonalElevation = 3.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BottomAction(
                            icon = Icons.Rounded.ZoomOut,
                            label = stringResource(R.string.pdf_zoom_out)
                        ) {
                            pdfViewRef?.let { v ->
                                val center = android.graphics.PointF(v.width / 2f, v.height / 2f)
                                v.zoomCenteredTo(v.zoom / 1.4f, center)
                            }
                        }
                        BottomAction(
                            icon = Icons.Rounded.ZoomIn,
                            label = stringResource(R.string.pdf_zoom_in)
                        ) {
                            pdfViewRef?.let { v ->
                                val center = android.graphics.PointF(v.width / 2f, v.height / 2f)
                                v.zoomCenteredTo(v.zoom * 1.4f, center)
                            }
                        }
                        BottomAction(
                            icon = Icons.Rounded.EditNote,
                            label = stringResource(R.string.pdf_jump_to_page)
                        ) {
                            showPageJump = true
                        }
                        BottomAction(
                            icon = Icons.Rounded.Share,
                            label = stringResource(R.string.media_share)
                        ) {
                            sharePdf()
                        }
                        BottomAction(
                            icon = Icons.Rounded.Info,
                            label = stringResource(R.string.media_details)
                        ) {
                            showDetails = true
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.Center
        ) {
            val uri = pdfUri
            if (uri == null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.pdf_no_file))
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = { pickPdf.launch(arrayOf("application/pdf")) }) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.pdf_open))
                    }
                }
            } else {
                key(uri.toString(), nightMode) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            PDFView(ctx, null).apply {
                                setBackgroundColor(android.graphics.Color.LTGRAY)
                                applyNightColorFilter(this, nightMode)
                                loadPdf(
                                    pdfView = this,
                                    uri = uri,
                                    startPage = currentPage,
                                    onPageChanged = { page, total ->
                                        if (total > 0) {
                                            currentPage = page.coerceIn(0, total - 1)
                                            pageCount = total
                                            persistPage(currentPage)
                                        }
                                    },
                                    onLoadComplete = { total, restoredPage ->
                                        pageCount = total
                                        if (total > 0) {
                                            currentPage = restoredPage
                                            persistPage(restoredPage)
                                        }
                                    },
                                    onError = { msg -> errorMessage = msg }
                                )
                                pdfViewRef = this
                            }
                        },
                        update = { pdfViewRef = it }
                    )
                    DisposableEffect(Unit) {
                        val ownedView = pdfViewRef
                        onDispose {
                            ownedView?.recycle()
                            if (pdfViewRef === ownedView) pdfViewRef = null
                        }
                    }
                }

                if (showThumbnails && pageCount > 0) {
                    PdfThumbnailSidebar(
                        provider = thumbnailProvider,
                        pageCount = pageCount,
                        currentPage = currentPage,
                        onPageSelected = { jumpToPage(it) },
                        onClose = { showThumbnails = false },
                        modifier = Modifier.align(Alignment.CenterStart)
                    )
                }

                if (showSearch) {
                    PdfSearchPanel(
                        query = searchQuery,
                        isSearching = isSearching,
                        hasSearched = hasSearched,
                        matches = searchMatches,
                        selectedIndex = selectedSearchIndex,
                        error = searchError,
                        onQueryChange = {
                            searchJob?.cancel()
                            searchQuery = it
                            searchMatches = emptyList()
                            selectedSearchIndex = -1
                            searchError = null
                            hasSearched = false
                        },
                        onSearch = { startSearch() },
                        onSelect = { selectSearchMatch(it) },
                        onPrevious = { selectSearchMatch(selectedSearchIndex - 1) },
                        onNext = { selectSearchMatch(selectedSearchIndex + 1) },
                        onClose = {
                            searchJob?.cancel()
                            showSearch = false
                        },
                        modifier = Modifier.align(Alignment.TopCenter)
                    )
                }

                errorMessage?.let { msg ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(16.dp)
                    ) {
                        Text(
                            text = msg,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }
        }
    }

    if (showPageJump) {
        PageJumpDialog(
            currentPage = currentPage,
            pageCount = pageCount,
            onJump = { page ->
                jumpToPage(page)
                showPageJump = false
            },
            onDismiss = { showPageJump = false }
        )
    }

    if (showOutline) {
        PdfOutlineDialog(
            entries = outlineEntries,
            error = outlineError,
            loaded = outlineLoaded,
            onSelect = {
                jumpToPage(it)
                showOutline = false
            },
            onDismiss = { showOutline = false }
        )
    }

    if (showBookmarks) {
        PdfBookmarksDialog(
            pages = bookmarks.filter { it in 0 until pageCount }.toSet(),
            onSelect = {
                jumpToPage(it)
                showBookmarks = false
            },
            onDelete = { saveBookmarks(bookmarks - it) },
            onDismiss = { showBookmarks = false }
        )
    }

    if (showDetails) {
        PdfDetailsDialog(
            uri = pdfUri,
            fileName = fileName,
            currentPage = currentPage,
            pageCount = pageCount,
            onDismiss = { showDetails = false }
        )
    }
}

/** Bottom action: icon above label. */
@Composable
private fun BottomAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(64.dp)
            .padding(vertical = 2.dp)
    ) {
        IconButton(onClick = onClick) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(24.dp))
        }
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PageJumpDialog(
    currentPage: Int,
    pageCount: Int,
    onJump: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    var input by remember { mutableStateOf((currentPage + 1).toString()) }
    val target = input.toIntOrNull()
    val valid = target != null && target in 1..pageCount

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pdf_jump_to_page)) },
        text = {
            Column {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.filter(Char::isDigit) },
                    label = { Text(stringResource(R.string.pdf_jump_hint, pageCount)) },
                    singleLine = true,
                    isError = input.isNotEmpty() && !valid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                if (input.isNotEmpty() && !valid) {
                    Text(
                        stringResource(R.string.pdf_jump_invalid),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = 4.dp, top = 2.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (valid) onJump(target!! - 1) },
                enabled = valid
            ) { Text(stringResource(R.string.pdf_jump_go)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

/** Existing details dialog: name/path/page count/size. */
@Composable
private fun PdfDetailsDialog(
    uri: Uri?,
    fileName: String?,
    currentPage: Int,
    pageCount: Int,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val details = remember(uri, fileName, pageCount, currentPage) {
        buildString {
            append(fileName ?: "-").append('\n')
            append(context.getString(R.string.media_detail_type)).append(" PDF").append('\n')
            if (pageCount > 0) {
                append(context.getString(R.string.pdf_detail_pages)).append(" $pageCount\n")
                append(context.getString(R.string.pdf_detail_current_page))
                    .append(" ${currentPage + 1}\n")
            }
            if (uri?.scheme == "file") {
                val f = File(uri.path ?: "")
                if (f.exists()) {
                    append(context.getString(R.string.media_detail_size)).append(' ')
                        .append(android.text.format.Formatter.formatShortFileSize(context, f.length()))
                        .append('\n')
                }
                append(context.getString(R.string.media_detail_path)).append(' ').append(f.absolutePath)
            } else {
                append(context.getString(R.string.media_detail_path)).append(' ').append(uri?.toString() ?: "-")
            }
        }.trimEnd('\n')
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.media_detail_title)) },
        text = { Text(details) },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok)) }
        }
    )
}

/** Invert the composed PDF viewport while retaining the original renderer and touch handling. */
private fun applyNightColorFilter(pdfView: PDFView, enabled: Boolean) {
    if (!enabled) {
        pdfView.setLayerType(View.LAYER_TYPE_NONE, null)
        return
    }
    val invert = ColorMatrixColorFilter(
        floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f
        )
    )
    pdfView.setLayerType(View.LAYER_TYPE_HARDWARE, Paint().apply { colorFilter = invert })
}

/** AndroidPdfViewer 2.0.2 loading configuration. */
private fun loadPdf(
    pdfView: PDFView,
    uri: Uri,
    startPage: Int,
    onPageChanged: (Int, Int) -> Unit,
    onLoadComplete: (Int, Int) -> Unit,
    onError: (String) -> Unit
) {
    try {
        pdfView.fromUri(uri)
            // Always let the library open on a valid page, then restore/clamp the saved page onLoad.
            .defaultPage(0)
            .enableSwipe(true)
            .swipeHorizontal(false)
            .enableDoubletap(true)
            .enableAnnotationRendering(true)
            .scrollHandle(DefaultScrollHandle(pdfView.context))
            .onPageChange(object : OnPageChangeListener {
                override fun onPageChanged(page: Int, pageCount: Int) {
                    onPageChanged(page, pageCount)
                }
            })
            .onLoad(object : OnLoadCompleteListener {
                override fun loadComplete(nbPages: Int) {
                    val safeStart = if (nbPages > 0) startPage.coerceIn(0, nbPages - 1) else 0
                    if (nbPages > 0 && startPage != 0) pdfView.jumpTo(safeStart, false)
                    onLoadComplete(nbPages, safeStart)
                }
            })
            .onError(object : OnErrorListener {
                override fun onError(t: Throwable?) {
                    onError(t?.message ?: t?.javaClass?.simpleName ?: "unknown")
                }
            })
            .load()
    } catch (e: Exception) {
        onError(e.message ?: e.javaClass.simpleName)
    }
}
