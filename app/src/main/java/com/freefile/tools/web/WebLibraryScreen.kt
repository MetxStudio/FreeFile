package com.freefile.tools.web

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.freefile.R
import java.text.DateFormat
import java.util.Date

private val LibraryPrimary = Color(0xFF1A73E8)

enum class WebLibraryPage { BOOKMARKS, HISTORY }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebLibraryScreen(
    page: WebLibraryPage,
    store: WebLibraryStore,
    onBack: () -> Unit,
    onOpen: (String) -> Unit
) {
    val bookmarks by store.bookmarks.collectAsState()
    val history by store.history.collectAsState()
    var query by remember(page) { mutableStateOf("") }
    val filteredHistory = remember(history, query) {
        val needle = query.trim()
        if (needle.isBlank()) history else history.filter {
            it.title.contains(needle, ignoreCase = true) ||
                it.url.contains(needle, ignoreCase = true)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = LibraryPrimary,
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White,
                    actionIconContentColor = Color.White
                ),
                title = {
                    Text(
                        stringResource(
                            if (page == WebLibraryPage.BOOKMARKS) R.string.web_bookmarks
                            else R.string.web_history
                        )
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    if (page == WebLibraryPage.HISTORY && history.isNotEmpty()) {
                        TextButton(onClick = store::clearHistory) {
                            Text(stringResource(R.string.web_history_clear), color = Color.White)
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (page == WebLibraryPage.HISTORY) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.web_history_search)) },
                    modifier = Modifier.fillMaxWidth().padding(12.dp)
                )
            }
            val count = if (page == WebLibraryPage.BOOKMARKS) bookmarks.size else filteredHistory.size
            if (count == 0) {
                Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Spacer(Modifier.height(72.dp))
                    Icon(Icons.Rounded.Public, contentDescription = null, tint = Color.Gray)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(
                            when {
                                page == WebLibraryPage.HISTORY && query.isNotBlank() ->
                                    R.string.web_history_no_results
                                page == WebLibraryPage.HISTORY -> R.string.web_history_empty
                                else -> R.string.web_bookmarks_empty
                            }
                        ),
                        color = Color.Gray
                    )
                }
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    if (page == WebLibraryPage.BOOKMARKS) {
                        items(bookmarks, key = { it.id }) { bookmark ->
                            LibraryRow(
                                title = bookmark.title,
                                url = bookmark.url,
                                timestamp = bookmark.createdAt,
                                onClick = { onOpen(bookmark.url) },
                                onDelete = { store.removeBookmark(bookmark.id) }
                            )
                        }
                    } else {
                        items(filteredHistory, key = { it.url }) { entry ->
                            LibraryRow(
                                title = entry.title,
                                url = entry.url,
                                timestamp = entry.visitedAt,
                                onClick = { onOpen(entry.url) },
                                onDelete = null
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryRow(
    title: String,
    url: String,
    timestamp: Long,
    onClick: () -> Unit,
    onDelete: (() -> Unit)?
) {
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(
                start = 16.dp,
                end = if (onDelete == null) 16.dp else 4.dp,
                top = 12.dp,
                bottom = 12.dp
            )
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    title.ifBlank { url },
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    url,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Gray,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (timestamp > 0L) {
                    Text(
                        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                            .format(Date(timestamp)),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.Gray
                    )
                }
            }
            if (onDelete != null) {
                Spacer(Modifier.width(8.dp))
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Rounded.Delete,
                        contentDescription = stringResource(R.string.web_bookmark_delete)
                    )
                }
            }
        }
        HorizontalDivider()
    }
}
