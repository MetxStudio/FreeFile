package com.freefile.ui.files

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freefile.R
import com.freefile.ui.dialogs.MorePropertiesDialog
import com.freefile.util.Format
import com.freefile.vfs.VfsEntry

/**
 * 文件信息底部弹窗：完整展示文件名（可长按复制），并附带路径/大小/修改时间。
 * 由多选上下文栏的「属性」入口触发。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileInfoSheet(
    entry: VfsEntry,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val clipboard = LocalClipboardManager.current
    // 「更多属性」详细对话框（POSIX / DOS / 存储卷 / 媒体元数据）
    var showMore by remember { mutableStateOf(false) }

    if (showMore) {
        MorePropertiesDialog(
            entry = entry,
            onDismiss = { showMore = false }
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp)
        ) {
            Text(
                text = stringResource(R.string.properties),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(16.dp))

            InfoLabel(stringResource(R.string.prop_name))
            SelectionContainer {
                Text(
                    text = entry.name,
                    style = TextStyle(
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                )
            }
            Spacer(Modifier.height(12.dp))

            InfoLabel(stringResource(R.string.prop_path))
            SelectionContainer {
                Text(
                    text = entry.path,
                    style = TextStyle(
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )
            }
            Spacer(Modifier.height(12.dp))

            Row(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    InfoLabel(stringResource(R.string.prop_size))
                    Text(
                        text = if (entry.isDirectory) stringResource(R.string.folder_label)
                        else Format.size(entry.size),
                        style = TextStyle(fontSize = 14.sp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    InfoLabel(stringResource(R.string.prop_modified))
                    Text(
                        text = Format.time(entry.lastModified),
                        style = TextStyle(fontSize = 14.sp)
                    )
                }
            }
            Spacer(Modifier.height(8.dp))

            Row {
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(entry.name))
                }) {
                    Text(stringResource(R.string.copy))
                }
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(entry.path))
                }) {
                    Text(stringResource(R.string.copy_path))
                }
            }

            OutlinedButton(
                onClick = { showMore = true },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    Icons.Rounded.Info,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.prop_more))
            }
        }
    }
}

@Composable
private fun InfoLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}
