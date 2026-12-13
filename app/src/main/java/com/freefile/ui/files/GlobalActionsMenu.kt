package com.freefile.ui.files

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.CenterFocusWeak
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.NoteAdd
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Divider
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.freefile.R
import com.freefile.vfs.SortBy

/**
 * 顶栏「更多」菜单：承载原底栏的全局操作（不针对特定文件）。
 *
 * 事件全部直接调用 [FileViewModel] 现有方法或回调，不新增任何文件 I/O 逻辑。
 */
@Composable
fun GlobalActionsMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    ui: FileViewModel.UiState,
    vm: FileViewModel,
    canPaste: Boolean,
    showExtract: Boolean,
    onNewFile: () -> Unit,
    onNewFolder: () -> Unit,
    onCopyPath: () -> Unit,
    onPaste: () -> Unit,
    onSearch: () -> Unit,
    onFilter: () -> Unit,
    onJump: () -> Unit,
    onJumpToItem: () -> Unit,
    onExtract: () -> Unit
) {
    var showSortMenu by remember { mutableStateOf(false) }
    var showViewMenu by remember { mutableStateOf(false) }

    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        MenuEntry(Icons.Rounded.NoteAdd, stringResource(R.string.new_file)) {
            onDismiss(); onNewFile()
        }
        MenuEntry(Icons.Rounded.CreateNewFolder, stringResource(R.string.new_folder)) {
            onDismiss(); onNewFolder()
        }
        Divider()
        MenuEntry(
            icon = if (ui.isBookmarked) Icons.Rounded.Bookmark else Icons.Outlined.BookmarkBorder,
            label = stringResource(R.string.add_bookmark),
            tint = if (ui.isBookmarked) MaterialTheme.colorScheme.primary else null
        ) {
            onDismiss(); vm.toggleBookmark()
        }
        MenuEntry(Icons.Rounded.ContentCopy, stringResource(R.string.copy_path)) {
            onDismiss(); onCopyPath()
        }
        if (canPaste) {
            MenuEntry(
                icon = Icons.Rounded.ContentPaste,
                label = stringResource(R.string.paste),
                tint = MaterialTheme.colorScheme.primary
            ) {
                onDismiss(); onPaste()
            }
        }
        Divider()
        MenuEntry(Icons.Rounded.Search, stringResource(R.string.search)) {
            onDismiss(); onSearch()
        }
        MenuEntry(
            icon = Icons.Rounded.FilterList,
            label = stringResource(R.string.filter),
            tint = if (ui.typeFilters.isNotEmpty()) MaterialTheme.colorScheme.primary else null
        ) {
            onDismiss(); onFilter()
        }
        // 排序子菜单
        Box {
            MenuEntry(Icons.Rounded.Sort, stringResource(R.string.sort)) { showSortMenu = true }
            DropdownMenu(
                expanded = showSortMenu,
                onDismissRequest = { showSortMenu = false }
            ) {
                listOf(
                    SortBy.NAME to R.string.sort_by_name,
                    SortBy.SIZE to R.string.sort_by_size,
                    SortBy.TYPE to R.string.sort_by_type,
                    SortBy.MODIFIED to R.string.sort_by_time
                ).forEach { (key, labelRes) ->
                    val selected = ui.sortBy == key
                    DropdownMenuItem(
                        text = {
                            val arrow = when {
                                !selected -> ""
                                ui.sortAsc -> " ↑"
                                else -> " ↓"
                            }
                            Text(stringResource(labelRes) + arrow)
                        },
                        leadingIcon = {
                            if (selected) {
                                Icon(Icons.Rounded.Check, null, Modifier.size(18.dp))
                            }
                        },
                        onClick = {
                            showSortMenu = false
                            onDismiss()
                            vm.setSortBy(key)
                        }
                    )
                }
            }
        }
        // 视图模式子菜单
        Box {
            MenuEntry(Icons.Rounded.GridView, stringResource(R.string.view_mode)) { showViewMenu = true }
            DropdownMenu(
                expanded = showViewMenu,
                onDismissRequest = { showViewMenu = false }
            ) {
                listOf(
                    ViewMode.LIST to R.string.view_mode_list,
                    ViewMode.GRID to R.string.view_mode_grid,
                    ViewMode.LARGE_ICON to R.string.view_mode_large_icon
                ).forEach { (mode, labelRes) ->
                    DropdownMenuItem(
                        text = { Text(stringResource(labelRes)) },
                        leadingIcon = {
                            if (ui.viewMode == mode) {
                                Icon(Icons.Rounded.Check, null, Modifier.size(18.dp))
                            }
                        },
                        onClick = {
                            showViewMenu = false
                            onDismiss()
                            vm.setViewMode(mode)
                        }
                    )
                }
            }
        }
        MenuEntry(
            icon = if (ui.showHidden) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
            label = stringResource(
                if (ui.showHidden) R.string.hide_hidden_files else R.string.show_hidden_files
            )
        ) {
            onDismiss(); vm.setShowHidden(!ui.showHidden)
        }
        MenuEntry(Icons.Rounded.Refresh, stringResource(R.string.refresh)) {
            onDismiss(); vm.refresh()
        }
        MenuEntry(Icons.Rounded.CenterFocusWeak, stringResource(R.string.jump_to_path)) {
            onDismiss(); onJump()
        }
        MenuEntry(Icons.Rounded.FormatListNumbered, stringResource(R.string.jump_to_item)) {
            onDismiss(); onJumpToItem()
        }
        if (showExtract) {
            Divider()
            MenuEntry(Icons.Rounded.FolderZip, stringResource(R.string.extract)) {
                onDismiss(); onExtract()
            }
        }
    }
}

@Composable
private fun MenuEntry(
    icon: ImageVector,
    label: String,
    tint: androidx.compose.ui.graphics.Color? = null,
    onClick: () -> Unit
) {
    DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = tint ?: MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        onClick = onClick
    )
}
