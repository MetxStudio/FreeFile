package com.freefile.ui.dialogs

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.freefile.R
import com.freefile.update.UpdateManager
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope

/**
 * 通用更新对话框：设置页手动检查与启动自动检查共用。
 *
 * 根据 [UpdateManager.CheckResult] 展示三种形态：
 *  - HasUpdate：版本详情 + 下载进度 + 下载/取消/安装按钮
 *  - AlreadyLatest：已是最新
 *  - Failed：检查失败原因
 */
@Composable
fun UpdateDialog(
    result: UpdateManager.CheckResult,
    onDismiss: () -> Unit,
    onNeedPermission: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val downloadState by UpdateManager.downloadState.collectAsState()

    when (result) {
        is UpdateManager.CheckResult.HasUpdate -> {
            val state = downloadState
            AlertDialog(
                onDismissRequest = {
                    UpdateManager.resetDownloadState()
                    onDismiss()
                },
                title = { Text(stringResource(R.string.settings_update_available)) },
                text = {
                    Column {
                        Text(
                            stringResource(
                                R.string.settings_update_version,
                                result.remote.versionName,
                                result.remote.versionCode
                            )
                        )
                        if (result.remote.releaseNotes.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                result.remote.releaseNotes,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        if (result.remote.fileSize > 0) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                stringResource(
                                    R.string.settings_update_size,
                                    UpdateManager.formatBytes(result.remote.fileSize)
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        when (state) {
                            is UpdateManager.DownloadState.Connecting -> {
                                Spacer(Modifier.height(12.dp))
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                Text(
                                    stringResource(R.string.settings_update_connecting),
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }
                            is UpdateManager.DownloadState.Downloading -> {
                                Spacer(Modifier.height(12.dp))
                                val progress = state.progress
                                val percent = if (progress.totalBytes > 0) {
                                    (progress.downloadedBytes * 100 / progress.totalBytes).toInt()
                                } else 0
                                LinearProgressIndicator(
                                    progress = {
                                        if (progress.totalBytes > 0)
                                            progress.downloadedBytes.toFloat() / progress.totalBytes
                                        else 0f
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text(
                                    "${percent}% · ${UpdateManager.formatBytes(progress.downloadedBytes)} / " +
                                        UpdateManager.formatBytes(progress.totalBytes) +
                                        " · ${UpdateManager.formatBytes(progress.speedBytesPerSecond)}/s",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }
                            is UpdateManager.DownloadState.Failed -> {
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    stringResource(R.string.settings_update_failed, state.message),
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            else -> {}
                        }
                    }
                },
                confirmButton = {
                    Row {
                        when (state) {
                            is UpdateManager.DownloadState.Idle -> {
                                Button(onClick = {
                                    scope.launch {
                                        UpdateManager.downloadApk(context, result.remote)
                                    }
                                }) {
                                    Icon(Icons.Rounded.Download, null)
                                    Text(
                                        stringResource(R.string.settings_update_download),
                                        modifier = Modifier.padding(start = 4.dp)
                                    )
                                }
                            }
                            is UpdateManager.DownloadState.Completed -> {
                                Button(onClick = {
                                    UpdateManager.installApk(
                                        context,
                                        state.file,
                                        onNeedPermission = {
                                            onNeedPermission(
                                                context.getString(
                                                    R.string.settings_update_unknown_source
                                                )
                                            )
                                        }
                                    )
                                }) {
                                    Text(stringResource(R.string.settings_update_install))
                                }
                            }
                            is UpdateManager.DownloadState.Downloading,
                            is UpdateManager.DownloadState.Connecting -> {
                                Button(onClick = { UpdateManager.cancelDownload() }) {
                                    Text(stringResource(R.string.cancel))
                                }
                            }
                            is UpdateManager.DownloadState.Failed -> {
                                Button(onClick = {
                                    scope.launch {
                                        UpdateManager.downloadApk(context, result.remote)
                                    }
                                }) {
                                    Text(stringResource(R.string.refresh))
                                }
                            }
                            is UpdateManager.DownloadState.Cancelled -> {
                                Button(onClick = {
                                    scope.launch {
                                        UpdateManager.downloadApk(context, result.remote)
                                    }
                                }) {
                                    Text(stringResource(R.string.settings_update_retry))
                                }
                            }
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = {
                        if (state is UpdateManager.DownloadState.Downloading ||
                            state is UpdateManager.DownloadState.Connecting
                        ) {
                            UpdateManager.cancelDownload()
                        } else {
                            UpdateManager.resetDownloadState()
                        }
                        onDismiss()
                    }) {
                        Text(stringResource(R.string.close))
                    }
                }
            )
        }
        is UpdateManager.CheckResult.AlreadyLatest -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.settings_update_latest_title)) },
                text = { Text(stringResource(R.string.settings_update_latest_msg)) },
                confirmButton = {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.ok))
                    }
                }
            )
        }
        is UpdateManager.CheckResult.Failed -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.settings_update_check_failed)) },
                text = { Text(result.message) },
                confirmButton = {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.ok))
                    }
                }
            )
        }
    }
}
