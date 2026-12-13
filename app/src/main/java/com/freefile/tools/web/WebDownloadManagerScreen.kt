package com.freefile.tools.web

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.freefile.R
import java.util.Locale

private val DownloadPrimary = Color(0xFF1A73E8)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebDownloadManagerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val tasks by WebDownloadCenter.tasks.collectAsState()
    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = DownloadPrimary,
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White,
                    actionIconContentColor = Color.White
                ),
                title = { Text(stringResource(R.string.web_downloads_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    if (tasks.any { it.status != WebDownloadStatus.RUNNING }) {
                        TextButton(onClick = WebDownloadCenter::clearFinished) {
                            Text(stringResource(R.string.web_download_clear_finished), color = Color.White)
                        }
                    }
                }
            )
        }
    ) { padding ->
        if (tasks.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(padding).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(stringResource(R.string.web_downloads_empty), color = Color.Gray)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(
                    tasks.sortedByDescending { it.createdAt },
                    key = { it.id }
                ) { task ->
                    DownloadTaskCard(
                        task = task,
                        onCancel = { WebDownloadCenter.cancel(task.id) },
                        onRetry = { WebDownloadCenter.retry(context, task.id) },
                        onRemove = { WebDownloadCenter.clear(task.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadTaskCard(
    task: WebDownloadTask,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    task.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (task.status != WebDownloadStatus.RUNNING) {
                    IconButton(onClick = onRemove) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.web_download_remove)
                        )
                    }
                }
            }
            Text(
                downloadStatusText(task),
                style = MaterialTheme.typography.labelMedium,
                color = when (task.status) {
                    WebDownloadStatus.FAILED -> MaterialTheme.colorScheme.error
                    WebDownloadStatus.SUCCESS -> Color(0xFF188038)
                    else -> Color.Gray
                }
            )
            Spacer(Modifier.height(6.dp))
            if (task.status == WebDownloadStatus.RUNNING) {
                val progress = task.progress
                if (progress == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = DownloadPrimary)
                } else {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth(),
                        color = DownloadPrimary
                    )
                }
                Spacer(Modifier.height(4.dp))
            }
            Text(
                if (task.total > 0L) "${formatBytes(task.bytes)} / ${formatBytes(task.total)}"
                else formatBytes(task.bytes),
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )
            if (task.path.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.web_download_location, task.path),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Gray
                )
            }
            if (task.error.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    task.error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (task.kind == WebDownloadKind.BLOB && task.status == WebDownloadStatus.FAILED) {
                Text(
                    stringResource(R.string.web_download_blob_retry_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Gray
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (task.status == WebDownloadStatus.RUNNING) {
                    TextButton(onClick = onCancel) {
                        Text(stringResource(R.string.web_download_cancel))
                    }
                } else if (task.kind == WebDownloadKind.NETWORK &&
                    (task.status == WebDownloadStatus.FAILED || task.status == WebDownloadStatus.CANCELLED)
                ) {
                    TextButton(onClick = onRetry) {
                        Text(stringResource(R.string.web_download_retry))
                    }
                }
            }
        }
    }
}

@Composable
private fun downloadStatusText(task: WebDownloadTask): String = when (task.status) {
    WebDownloadStatus.RUNNING -> task.progress?.let {
        stringResource(R.string.web_download_percent, (it * 100).toInt())
    } ?: stringResource(R.string.web_download_running)
    WebDownloadStatus.SUCCESS -> stringResource(R.string.web_download_done)
    WebDownloadStatus.FAILED -> stringResource(R.string.web_download_failed)
    WebDownloadStatus.CANCELLED -> stringResource(R.string.web_download_cancelled)
}

private fun formatBytes(value: Long): String {
    if (value < 1024L) return "$value B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var size = value.toDouble()
    var unit = -1
    do {
        size /= 1024.0
        unit++
    } while (size >= 1024.0 && unit < units.lastIndex)
    return String.format(Locale.getDefault(), "%.1f %s", size, units[unit])
}
