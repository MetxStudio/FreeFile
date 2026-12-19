package com.freefile.tools.kit

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Upgrade
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.freefile.vfs.VfsEntry

/** 选择器模式：文件 / 目录 / 两者皆可。 */
enum class PickerMode { FILE, DIRECTORY, ANY }

/**
 * VFS 文件选择器弹窗：经 EngineSelector 浏览任意引擎（本地/Root/Shizuku/网络/压缩包内），
 * 不依赖 SAF，因此可访问 Android/data 等受限目录。
 */
@Composable
fun ToolFilePickerDialog(
    initialDir: String,
    mode: PickerMode,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
    title: String = "选择路径"
) {
    var currentDir by remember { mutableStateOf(initialDir.ifBlank { "/" }) }
    var entries by remember { mutableStateOf<List<VfsEntry>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }

    LaunchedEffect(currentDir) {
        loading = true
        error = null
        entries = runCatching { ToolIo.list(currentDir) }
            .onFailure { error = it.message ?: "无法读取目录" }
            .getOrDefault(emptyList())
        loading = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.Upgrade,
                        contentDescription = "上级目录",
                        modifier = Modifier.size(20.dp).clickable {
                            val parent = currentDir.trimEnd('/').substringBeforeLast('/', "")
                            currentDir = if (parent.isEmpty()) "/" else parent
                        }
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        currentDir,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(6.dp))
                if (loading) {
                    Text("读取中…", style = MaterialTheme.typography.bodySmall)
                } else if (error != null) {
                    Text(error ?: "", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                }
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                    items(entries, key = { it.path }) { entry ->
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .clickable {
                                    if (entry.isDirectory) {
                                        currentDir = entry.path
                                    } else if (mode != PickerMode.DIRECTORY) {
                                        onPick(entry.path)
                                    }
                                }
                                .padding(vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                if (entry.isDirectory) Icons.Rounded.Folder
                                else Icons.Rounded.InsertDriveFile,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                entry.name,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                if (entries.isEmpty() && !loading && error == null) {
                    Text("（空目录）", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            if (mode != PickerMode.FILE) {
                TextButton(onClick = { onPick(currentDir) }) { Text("选择此目录") }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
    )
}

/**
 * 多文件选择器：在单文件选择基础上支持累加，用于批量合并/对比等场景。
 */
@Composable
fun ToolMultiFilePickerDialog(
    initialDir: String,
    onDismiss: () -> Unit,
    onPick: (List<String>) -> Unit
) {
    var selected by remember { mutableStateOf(listOf<String>()) }
    var currentDir by remember { mutableStateOf(initialDir.ifBlank { "/" }) }
    var entries by remember { mutableStateOf<List<VfsEntry>>(emptyList()) }

    LaunchedEffect(currentDir) {
        entries = runCatching { ToolIo.list(currentDir) }.getOrDefault(emptyList())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择文件（已选 ${selected.size}）") },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.Upgrade,
                        contentDescription = "上级目录",
                        modifier = Modifier.size(20.dp).clickable {
                            val parent = currentDir.trimEnd('/').substringBeforeLast('/', "")
                            currentDir = if (parent.isEmpty()) "/" else parent
                        }
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(currentDir, style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    items(entries, key = { it.path }) { entry ->
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .clickable {
                                    if (entry.isDirectory) currentDir = entry.path
                                    else {
                                        selected = if (selected.contains(entry.path)) {
                                            selected - entry.path
                                        } else {
                                            selected + entry.path
                                        }
                                    }
                                }
                                .padding(vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                if (entry.isDirectory) Icons.Rounded.Folder
                                else Icons.Rounded.InsertDriveFile,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = if (selected.contains(entry.path)) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                entry.name,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = if (selected.contains(entry.path)) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onPick(selected) }, enabled = selected.isNotEmpty()) {
                Text("确定")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
