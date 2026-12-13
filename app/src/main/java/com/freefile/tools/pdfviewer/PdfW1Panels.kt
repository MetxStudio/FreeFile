package com.freefile.tools.pdfviewer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.freefile.R

@Composable
internal fun PdfOutlineDialog(
    entries: List<PdfOutlineEntry>,
    error: String?,
    loaded: Boolean,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pdf_w1_outline)) },
        text = {
            when {
                !loaded -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.loading))
                }
                error != null -> Text(error, color = MaterialTheme.colorScheme.error)
                entries.isEmpty() -> Text(stringResource(R.string.pdf_w1_no_outline))
                else -> LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                    items(entries) { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(entry.pageIndex) }
                                .padding(
                                    start = (entry.depth.coerceAtMost(8) * 12).dp,
                                    top = 10.dp,
                                    bottom = 10.dp,
                                    end = 4.dp
                                ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = entry.title.ifBlank { stringResource(R.string.pdf_w1_untitled) },
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(
                                    R.string.pdf_w1_bookmark_page,
                                    entry.pageIndex + 1
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        }
    )
}

@Composable
internal fun PdfBookmarksDialog(
    pages: Set<Int>,
    onSelect: (Int) -> Unit,
    onDelete: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pdf_w1_bookmarks)) },
        text = {
            if (pages.isEmpty()) {
                Text(stringResource(R.string.pdf_w1_no_bookmarks))
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                    items(pages.sorted()) { page ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(page) }
                                .padding(start = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.pdf_w1_bookmark_page, page + 1),
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyLarge
                            )
                            IconButton(onClick = { onDelete(page) }) {
                                Icon(
                                    Icons.Rounded.Delete,
                                    contentDescription = stringResource(
                                        R.string.pdf_w1_delete_bookmark,
                                        page + 1
                                    )
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        }
    )
}

@Composable
internal fun PdfSearchPanel(
    query: String,
    isSearching: Boolean,
    hasSearched: Boolean,
    matches: List<PdfTextMatch>,
    selectedIndex: Int,
    error: String?,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onSelect: (Int) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(modifier = modifier.fillMaxWidth(), tonalElevation = 4.dp, shadowElevation = 8.dp) {
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier.weight(1f),
                    label = { Text(stringResource(R.string.pdf_w1_search_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSearch() })
                )
                IconButton(
                    onClick = onSearch,
                    enabled = query.isNotBlank() && !isSearching
                ) {
                    Icon(
                        Icons.Rounded.Search,
                        contentDescription = stringResource(R.string.pdf_w1_search)
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.pdf_w1_close_search)
                    )
                }
            }
            when {
                isSearching -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(vertical = 6.dp)
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.pdf_w1_searching),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                error != null -> Text(
                    error,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
                hasSearched && matches.isEmpty() -> Text(
                    stringResource(R.string.pdf_w1_search_no_matches),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 6.dp)
                )
                matches.isNotEmpty() -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.pdf_w1_search_matches, matches.size),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f)
                    )
                    if (selectedIndex in matches.indices) {
                        Text(
                            stringResource(
                                R.string.pdf_w1_search_match_position,
                                selectedIndex + 1,
                                matches.size
                            ),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    IconButton(onClick = onPrevious, enabled = matches.isNotEmpty()) {
                        Icon(
                            Icons.Rounded.KeyboardArrowUp,
                            contentDescription = stringResource(R.string.pdf_w1_search_previous)
                        )
                    }
                    IconButton(onClick = onNext, enabled = matches.isNotEmpty()) {
                        Icon(
                            Icons.Rounded.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.pdf_w1_search_next)
                        )
                    }
                }
            }
            if (matches.isNotEmpty()) {
                LazyColumn(modifier = Modifier.heightIn(max = 220.dp)) {
                    itemsIndexed(matches) { index, match ->
                        val selected = index == selectedIndex
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    if (selected) MaterialTheme.colorScheme.secondaryContainer
                                    else Color.Transparent
                                )
                                .clickable { onSelect(index) }
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                        ) {
                            Text(
                                stringResource(
                                    R.string.pdf_w1_search_page_matches,
                                    match.pageIndex + 1,
                                    match.matchCount
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                            )
                            if (match.snippet.isNotBlank()) {
                                Text(
                                    match.snippet,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PdfThumbnailSidebar(
    provider: PdfThumbnailProvider?,
    pageCount: Int,
    currentPage: Int,
    onPageSelected: (Int) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    LaunchedEffect(currentPage, pageCount) {
        if (pageCount > 0) listState.scrollToItem(currentPage.coerceIn(0, pageCount - 1))
    }
    Surface(
        modifier = modifier
            .width(156.dp)
            .fillMaxHeight(),
        tonalElevation = 3.dp,
        shadowElevation = 8.dp
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.pdf_w1_thumbnails),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall
                )
                IconButton(onClick = onClose) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.pdf_w1_close_thumbnails)
                    )
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(pageCount) { pageIndex ->
                    PdfThumbnailItem(
                        provider = provider,
                        pageIndex = pageIndex,
                        selected = pageIndex == currentPage,
                        onClick = { onPageSelected(pageIndex) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PdfThumbnailItem(
    provider: PdfThumbnailProvider?,
    pageIndex: Int,
    selected: Boolean,
    onClick: () -> Unit
) {
    val density = LocalDensity.current
    val targetWidth = with(density) { 128.dp.toPx().toInt().coerceAtLeast(1) }
    val targetHeight = with(density) { 170.dp.toPx().toInt().coerceAtLeast(1) }
    val bitmap by produceState<android.graphics.Bitmap?>(null, provider, pageIndex) {
        value = provider?.render(pageIndex, targetWidth, targetHeight)
    }
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(170.dp)
                    .background(Color.White),
                contentAlignment = Alignment.Center
            ) {
                val rendered = bitmap
                if (rendered != null) {
                    Image(
                        bitmap = rendered.asImageBitmap(),
                        contentDescription = stringResource(
                            R.string.pdf_w1_thumbnail_page,
                            pageIndex + 1
                        ),
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit
                    )
                } else {
                    Text(
                        text = (pageIndex + 1).toString(),
                        color = Color.DarkGray,
                        style = MaterialTheme.typography.titleLarge
                    )
                }
            }
            Text(
                stringResource(R.string.pdf_w1_bookmark_page, pageIndex + 1),
                modifier = Modifier.padding(vertical = 5.dp),
                style = MaterialTheme.typography.labelMedium
            )
        }
    }
}
