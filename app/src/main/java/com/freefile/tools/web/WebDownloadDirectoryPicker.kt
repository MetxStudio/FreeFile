package com.freefile.tools.web

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.freefile.R
import com.freefile.data.db.FreeFileDatabase
import com.freefile.vfs.EngineSelector
import com.freefile.vfs.VfsEntry
import com.freefile.vfs.remote.RemoteEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

private data class WebDirectoryRoot(val label: String, val path: String, val remote: Boolean)

/** 模块内轻量 VFS 目录选择器；列目录与网络位置读取均在 IO 线程。 */
@Composable
fun WebDownloadDirectoryPicker(
    initialPath: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit
) {
    val context = LocalContext.current
    var currentPath by remember {
        mutableStateOf(if (initialPath.startsWith("content://")) "" else initialPath)
    }
    var roots by remember { mutableStateOf<List<WebDirectoryRoot>>(emptyList()) }
    var directories by remember { mutableStateOf<List<VfsEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        roots = withContext(Dispatchers.IO) {
            val local = mutableListOf(
                WebDirectoryRoot(
                    context.getString(R.string.web_download_local_storage),
                    "/storage/emulated/0",
                    false
                )
            )
            context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)?.let {
                local += WebDirectoryRoot(
                    context.getString(R.string.web_download_app_directory),
                    it.absolutePath,
                    false
                )
            }
            val remote = try {
                FreeFileDatabase.get(context).networkLocationDao().observeAll().first().map {
                    WebDirectoryRoot(it.name, RemoteEngine.locationPath(it.id, ""), true)
                }
            } catch (_: Throwable) {
                emptyList()
            }
            local + remote
        }
        loading = false
    }

    LaunchedEffect(currentPath, reload) {
        if (currentPath.isBlank()) {
            directories = emptyList()
            error = ""
            loading = false
            return@LaunchedEffect
        }
        loading = true
        error = ""
        try {
            directories = withContext(Dispatchers.IO) {
                EngineSelector.select(currentPath).list(currentPath)
                    .filter { it.isDirectory }
                    .sortedBy { it.name.lowercase() }
            }
        } catch (t: Throwable) {
            directories = emptyList()
            error = t.message ?: t.javaClass.simpleName
        } finally {
            loading = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.web_download_choose_directory)) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    if (currentPath.isBlank()) stringResource(R.string.web_download_directory_root)
                    else currentPath,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Gray,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(8.dp))
                if (loading) {
                    Row(
                        Modifier.fillMaxWidth().height(360.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Spacer(Modifier.weight(1f))
                        CircularProgressIndicator(Modifier.size(32.dp))
                        Spacer(Modifier.weight(1f))
                    }
                } else {
                    LazyColumn(Modifier.fillMaxWidth().height(360.dp)) {
                        if (currentPath.isNotBlank()) {
                            item(key = "parent") {
                                Row(
                                    Modifier.fillMaxWidth().clickable {
                                        currentPath = downloadParentPath(currentPath) ?: ""
                                    }.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                                    Spacer(Modifier.width(12.dp))
                                    Text(stringResource(R.string.web_download_parent_directory))
                                }
                            }
                        }
                        if (error.isNotBlank()) {
                            item(key = "error") {
                                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                    Text(error, color = MaterialTheme.colorScheme.error)
                                    TextButton(onClick = { reload++ }) {
                                        Text(stringResource(R.string.web_download_retry))
                                    }
                                }
                            }
                        }
                        if (currentPath.isBlank()) {
                            items(roots, key = { it.path }) { root ->
                                DirectoryRow(
                                    label = root.label,
                                    remote = root.remote,
                                    onClick = { currentPath = root.path }
                                )
                            }
                        } else {
                            items(directories, key = { it.path }) { entry ->
                                DirectoryRow(
                                    label = entry.name,
                                    remote = entry.path.startsWith("remote://"),
                                    onClick = { currentPath = entry.path }
                                )
                            }
                        }
                        if (error.isBlank() &&
                            ((currentPath.isBlank() && roots.isEmpty()) ||
                                (currentPath.isNotBlank() && directories.isEmpty()))
                        ) {
                            item(key = "empty") {
                                Text(
                                    stringResource(R.string.web_download_no_subdirectories),
                                    color = Color.Gray,
                                    modifier = Modifier.padding(16.dp)
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSelect(currentPath) },
                enabled = currentPath.isNotBlank() && !loading
            ) { Text(stringResource(R.string.web_download_use_directory)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
private fun DirectoryRow(label: String, remote: Boolean, onClick: () -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(if (remote) Icons.Rounded.Cloud else Icons.Rounded.Folder, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        HorizontalDivider()
    }
}

private fun downloadParentPath(path: String): String? {
    if (path.startsWith("remote://")) {
        val rest = path.removePrefix("remote://").trimEnd('/')
        if (!rest.contains('/')) return null
        return "remote://" + rest.substringBeforeLast('/')
    }
    val trimmed = path.trimEnd('/')
    if (trimmed.isBlank() || trimmed == "/") return null
    val index = trimmed.lastIndexOf('/')
    return when {
        index < 0 -> null
        index == 0 -> "/"
        else -> trimmed.substring(0, index)
    }
}
