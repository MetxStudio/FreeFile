package com.freefile.ui.files

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CompareArrows
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.freefile.R

/**
 * 多选上下文操作栏（仅在 `selection.isNotEmpty()` 时显示）。
 *
 * 未选中时整个组件不参与布局，因此不会占用任何垂直空间。
 */
@Composable
fun FileSelectionBar(
    count: Int,
    single: Boolean,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onDelete: () -> Unit,
    onRename: () -> Unit,
    onInfo: () -> Unit,
    onMore: () -> Unit,
    onSelectAll: () -> Unit,
    onInvert: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClear) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.clear_selection),
                    modifier = Modifier.size(20.dp)
                )
            }
            Text(
                text = stringResource(R.string.selected_count, count),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 6.dp)
            )
            SelectionAction(
                icon = Icons.Rounded.SelectAll,
                label = stringResource(R.string.select_all),
                onClick = onSelectAll
            )
            SelectionAction(
                icon = Icons.Rounded.CompareArrows,
                label = stringResource(R.string.invert_selection),
                onClick = onInvert
            )
            SelectionAction(
                icon = Icons.Rounded.ContentCopy,
                label = stringResource(R.string.copy),
                onClick = onCopy
            )
            SelectionAction(
                icon = Icons.Rounded.ContentCut,
                label = stringResource(R.string.cut),
                onClick = onCut
            )
            SelectionAction(
                icon = Icons.Rounded.Delete,
                label = stringResource(R.string.delete),
                onClick = onDelete
            )
            SelectionAction(
                icon = Icons.Rounded.DriveFileRenameOutline,
                label = stringResource(R.string.rename),
                onClick = onRename,
                enabled = single
            )
            SelectionAction(
                icon = Icons.Rounded.Info,
                label = stringResource(R.string.sel_props),
                onClick = onInfo,
                enabled = single
            )
            SelectionAction(
                icon = Icons.Rounded.MoreVert,
                label = stringResource(R.string.action),
                onClick = onMore,
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun SelectionAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    tint: androidx.compose.ui.graphics.Color = if (enabled) MaterialTheme.colorScheme.onSurface
    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(
            icon,
            contentDescription = label,
            modifier = Modifier.size(20.dp),
            tint = tint
        )
    }
}
