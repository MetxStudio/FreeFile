package com.freefile.ui.files

import android.content.ClipData
import android.content.ClipDescription
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import com.freefile.R
import com.freefile.util.Format
import com.freefile.vfs.VfsEntry
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/** 缩略图分页大小：每页 [ThumbPageSize] 项，只加载当前页与前后各一页。 */
private const val ThumbPageSize = 24

/** 缩略图解码尺寸（px）：列表项小、网格项大，避免按原图解码。 */
private const val ThumbListSize = 96
private const val ThumbGridSize = 240

/** 紧凑列表规格：行高 52dp，缩略图 40dp，图标 24dp。 */
private val CompactRowHeight = 52.dp
private val CompactThumbSize = 40.dp
private val CompactIconSize = 24.dp

/** 浅色主题下的标题/副标题色；深色主题回退到主题色保证可读。 */
private val LightTitleColor = Color(0xFF333333)
private val LightSubtitleColor = Color(0xFF999999)

/** 该条目能否生成缩略图：图片/视频，且为可本地直接解码的路径。 */
private fun canThumbnail(entry: VfsEntry): Boolean =
    !entry.isDirectory &&
        !entry.path.startsWith("remote://") &&
        !entry.path.contains("#/") &&
        (FileTypes.categoryOf(entry) == FileTypes.IMAGE ||
            FileTypes.categoryOf(entry) == FileTypes.VIDEO)

/** 按扩展名/类型挑选图标（与 FileTypes.categoryOf 对应）。 */
fun entryIcon(entry: VfsEntry): ImageVector = when (FileTypes.categoryOf(entry)) {
    FileTypes.IMAGE -> Icons.Rounded.Image
    FileTypes.VIDEO -> Icons.Rounded.Movie
    FileTypes.AUDIO -> Icons.Rounded.LibraryMusic
    FileTypes.ARCHIVE -> Icons.Rounded.Archive
    FileTypes.DOC -> Icons.Rounded.Description
    FileTypes.CODE -> Icons.Rounded.Code
    FileTypes.APK -> Icons.Rounded.Android
    else -> if (entry.isDirectory) Icons.Rounded.Folder else Icons.Rounded.InsertDriveFile
}

@Composable
fun entryIconTint(entry: VfsEntry): Color = when (FileTypes.categoryOf(entry)) {
    FileTypes.IMAGE -> Color(0xFF8BC34A)
    FileTypes.VIDEO -> Color(0xFFFF7043)
    FileTypes.AUDIO -> Color(0xFFAB47BC)
    FileTypes.ARCHIVE -> Color(0xFF8D6E63)
    FileTypes.APK -> Color(0xFF3DDC84)
    FileTypes.CODE -> Color(0xFF42A5F5)
    else -> if (entry.isDirectory) MaterialTheme.colorScheme.primary
    else MaterialTheme.colorScheme.onSurfaceVariant
}

/**
 * 文件内容区：列表/网格/空态/加载态/错误态。
 * 需求 7：非根目录固定首项 ".."（上级目录），错误态/空态也显示。
 */
@Composable
fun FileListContent(
    state: FileViewModel.UiState,
    listState: LazyListState,
    gridState: LazyGridState,
    onOpen: (VfsEntry) -> Unit,
    onLongPress: (VfsEntry) -> Unit,
    onGoUp: () -> Unit,
    /** 仅由独立拖拽手柄调用；选中项被拖动时移动整个选择集。 */
    onDragEntries: (VfsEntry) -> List<VfsEntry> = { listOf(it) },
    /** 拖放到当前目录或某个子目录，目标路径作为第二个参数。 */
    onDropEntries: (List<VfsEntry>, String) -> Unit = { _, _ -> },
    /** 完成"返回上级后定位到原目录"的滚动后调用，用于清空一次性定位标记。 */
    onScrollConsumed: () -> Unit = {},
    /** 完成双窗格交换后的滚动位置恢复后调用，用于清空一次性恢复标记。 */
    onScrollRestoreConsumed: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val handleLongPress: (VfsEntry) -> Unit = remember(onLongPress) {
        { entry ->
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onLongPress(entry)
        }
    }
    // 点击后先让水波纹扩散 50ms，再进入下一目录 / 打开文件
    val scope = rememberCoroutineScope()
    val handleOpen: (VfsEntry) -> Unit = remember(onOpen, scope) {
        { entry ->
            scope.launch {
                delay(50)
                onOpen(entry)
            }
        }
    }

    // ".." 仅在非根目录且非搜索结果模式显示
    // remote:// 位置根无上级，不显示 ".."
    val isRemoteRoot = state.path.startsWith("remote://") &&
        !state.path.removePrefix("remote://").trimEnd('/').contains('/')
    val showParentItem = state.path.isNotBlank() &&
        state.path.trimEnd('/') != "" &&
        state.path != "/" &&
        !state.searchMode &&
        !isRemoteRoot

    val parentOffset = if (showParentItem) 1 else 0

    // 目录切换后复位滚动位置；若是"返回上级"，则滚动定位到刚离开的子目录。
    // 滚动状态提升在 ViewModel 中被复用，若沿用上个目录的 firstVisibleItemIndex，
    // 新目录条目更少时会被钳制到末尾，表现为"一进小目录就自动滚到底部"。
    // 放在此处而非 VM：此时列表已参与布局，scrollToItem 不会因尚未布局而阻塞加载流程。
    var scrollHandledPath by remember { mutableStateOf(state.path) }
    LaunchedEffect(
        state.loading, state.path, state.entries.isNotEmpty(),
        state.scrollToPath, state.scrollRestore
    ) {
        // 等本目录真正加载完成：加载期间 entries 仍是上一个目录的数据
        if (state.loading) return@LaunchedEffect
        // 双窗格交换后的位置恢复优先：此时新目录已加载，等一帧让列表按新条目完成布局，
        // 再按快照恢复，避免用旧布局的滚动位置被重新钳制而"跳回顶部"。
        val restore = state.scrollRestore
        if (restore != null) {
            scrollHandledPath = state.path
            withFrameNanos { }
            if (state.entries.isNotEmpty()) {
                // 条目数可能变化（如 ".." 是否存在），索引按当前列表钳制，偏移超出由列表自行收敛
                val maxIndex = state.entries.size + parentOffset - 1
                if (state.viewMode == ViewMode.LIST) {
                    listState.scrollToItem(
                        restore.listIndex.coerceIn(0, maxIndex),
                        restore.listOffset
                    )
                } else {
                    gridState.scrollToItem(
                        restore.gridIndex.coerceIn(0, maxIndex),
                        restore.gridOffset
                    )
                }
            }
            onScrollRestoreConsumed()
            return@LaunchedEffect
        }
        if (state.entries.isEmpty()) return@LaunchedEffect
        val target = state.scrollToPath
        // 同一路径只处理一次：定位标记被消费（变为 null）后不再重复滚动
        if (target == null && scrollHandledPath == state.path) return@LaunchedEffect
        scrollHandledPath = state.path
        val index = target
            ?.let { p -> state.entries.indexOfFirst { it.path.trimEnd('/') == p.trimEnd('/') } }
            ?.takeIf { it >= 0 }
            ?.plus(parentOffset)
            ?: 0
        if (state.viewMode == ViewMode.LIST) listState.scrollToItem(index) else gridState.scrollToItem(index)
        if (target != null) onScrollConsumed()
    }

    // 缩略图分页窗口：随滚动按页推进，只加载可见页与相邻页
    val thumbPages by remember(parentOffset, state.viewMode) {
        derivedStateOf {
            val firstIndex = if (state.viewMode == ViewMode.LIST) {
                listState.firstVisibleItemIndex
            } else {
                gridState.firstVisibleItemIndex
            }
            val firstEntry = (firstIndex - parentOffset).coerceAtLeast(0)
            val page = firstEntry / ThumbPageSize
            // 当前页 + 后续两页（上方已加载过的页无需重复预取）
            page * ThumbPageSize..(page * ThumbPageSize + ThumbPageSize * 3 - 1)
        }
    }

    // 分页预取只覆盖当前窗口。窗口切换或离开页面时取消未完成的预取；
    // 可见条目自身的 SubcomposeAsyncImage 也会在退出组合时取消其请求。
    val context = LocalContext.current
    LaunchedEffect(thumbPages, state.entries, state.showThumbnails, state.viewMode) {
        if (!state.showThumbnails || state.entries.isEmpty()) return@LaunchedEffect
        val sizePx = if (state.viewMode == ViewMode.LIST) ThumbListSize else ThumbGridSize
        val requests = ArrayList<coil.request.Disposable>()
        try {
            for (i in thumbPages.first..minOf(thumbPages.last, state.entries.lastIndex)) {
                val entry = state.entries[i]
                if (!canThumbnail(entry)) continue
                requests += context.imageLoader.enqueue(
                    ImageRequest.Builder(context)
                        .data(File(entry.path))
                        .size(sizePx)
                        .build()
                )
            }
            awaitCancellation()
        } finally {
            requests.forEach { it.dispose() }
        }
    }

    /** 条目是否在缩略图窗口内（窗口外的条目只显示图标，避免大目录全量解码）。 */
    fun thumbEnabled(index: Int): Boolean =
        state.showThumbnails && index in thumbPages && canThumbnail(state.entries[index])

    Box(
        modifier = modifier
            .fillMaxSize()
            .fileDropTarget(state.path, onDropEntries)
    ) {
        when {
            state.loading -> {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            }
            state.error != null -> {
                // 错误态仍显示 ".."（需求 7：无权限也能返回上级）
                Column(modifier = Modifier.fillMaxSize()) {
                    if (showParentItem) ParentRow(onGoUp)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            stringResource(R.string.cannot_access),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.size(8.dp))
                        Text(
                            state.error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
            state.entries.isEmpty() -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (showParentItem) ParentRow(onGoUp)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            when {
                                state.searchQuery.isNotBlank() -> stringResource(R.string.no_search_result)
                                state.filterMode != FilterMode.ALL ||
                                    state.typeFilters.isNotEmpty() -> stringResource(R.string.no_filter_result)
                                else -> stringResource(R.string.empty_dir)
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            state.viewMode == ViewMode.LIST -> {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    if (showParentItem) item(key = "..", contentType = { "parent" }) {
                        ParentRow(onGoUp)
                    }
                    itemsIndexed(
                        state.entries,
                        key = { _, e -> e.path },
                        contentType = { _, e -> FileTypes.categoryOf(e) }
                    ) { index, entry ->
                        FileRow(
                            entry = entry,
                            selected = state.selection.contains(entry.path),
                            showSizes = state.showSizes,
                            thumbnail = thumbEnabled(index),
                            onOpen = handleOpen,
                            onLongPress = handleLongPress,
                            onDragEntries = onDragEntries,
                            onDropEntries = onDropEntries
                        )
                    }
                }
            }
            else -> {
                // 大图标模式使用更大的 cell；普通网格用 96dp
                val cellMin = if (state.viewMode == ViewMode.LARGE_ICON) 144.dp else 96.dp
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = cellMin),
                    state = gridState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (showParentItem) item(key = "..", contentType = { "parent" }) {
                        ParentGridCell(onGoUp)
                    }
                    itemsIndexed(
                        state.entries,
                        key = { _, e -> e.path },
                        contentType = { _, e -> FileTypes.categoryOf(e) }
                    ) { index, entry ->
                        FileGridCell(
                            entry = entry,
                            selected = state.selection.contains(entry.path),
                            showSizes = state.showSizes,
                            thumbnail = thumbEnabled(index),
                            onOpen = handleOpen,
                            onLongPress = handleLongPress,
                            onDragEntries = onDragEntries,
                            onDropEntries = onDropEntries
                        )
                    }
                }
            }
        }

        // 右侧可拖动滚动条（列表 / 网格通用，随内容高度显示滑块）
        if (!state.loading && state.error == null && state.entries.isNotEmpty()) {
            PaneScrollBar(
                listState = listState,
                gridState = gridState,
                isList = state.viewMode == ViewMode.LIST,
                totalItems = state.entries.size + parentOffset,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .padding(vertical = 8.dp)
            )
        }

        // 搜索进度提示（页面下方）：普通浅搜索与深度搜索都实时显示已找到数量
        if (state.searchQuery.isNotBlank()) {
            SearchProgressBar(
                found = state.searchFound,
                searching = state.searching,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(8.dp)
            )
        }
    }
}

/** 搜索进行中的底部进度条。 */
@Composable
private fun SearchProgressBar(found: Int, searching: Boolean, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        tonalElevation = 4.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (searching) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp
                )
            } else {
                Icon(
                    Icons.Rounded.Search,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            }
            Spacer(Modifier.size(8.dp))
            Text(
                if (searching) stringResource(R.string.search_progress_found, found)
                else stringResource(R.string.search_found, found),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1
            )
        }
    }
}

/** ".." 上级条目（列表样式）。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ParentRow(onGoUp: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(CompactRowHeight)
            .combinedClickable(onClick = onGoUp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Rounded.ArrowUpward,
            contentDescription = stringResource(R.string.go_up),
            tint = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.size(CompactIconSize)
        )
        Spacer(Modifier.width(12.dp))
        Text(
            "..",
            style = TextStyle(fontSize = 14.sp),
            color = MaterialTheme.colorScheme.tertiary
        )
        Spacer(Modifier.weight(1f))
        Text(
            stringResource(R.string.go_up),
            style = TextStyle(fontSize = 11.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** ".." 上级条目（网格样式）。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ParentGridCell(onGoUp: () -> Unit) {
    Column(
        modifier = Modifier
            .padding(2.dp)
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(onClick = onGoUp)
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Rounded.ArrowUpward,
                contentDescription = stringResource(R.string.go_up),
                tint = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.size(44.dp)
            )
        }
        Text(
            "..",
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/**
 * 条目图标/缩略图。
 * [thumbnail] 为 true 时用 Coil 加载图片/视频首帧；加载中与失败均回退为类型图标。
 */
@Composable
private fun EntryThumbnail(
    entry: VfsEntry,
    thumbnail: Boolean,
    sizePx: Int,
    iconSize: Dp,
    modifier: Modifier = Modifier
) {
    val icon = remember(entry.path) { entryIcon(entry) }
    if (!thumbnail) {
        // APK：解析并显示应用自身图标；解析失败时回退为 Android 类型图标
        if (!entry.isDirectory && FileTypes.categoryOf(entry) == FileTypes.APK) {
            val appIcon = rememberApkAppIcon(entry)
            if (appIcon != null) {
                Box(modifier = modifier, contentAlignment = Alignment.Center) {
                    Image(
                        bitmap = appIcon,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .size(iconSize)
                            .clip(RoundedCornerShape(4.dp))
                    )
                }
                return
            }
        }
        // 文件夹：24dp 单色线框图标，无背景色块；文件：类型图标，均垂直居中
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Icon(
                imageVector = if (entry.isDirectory) Icons.Outlined.Folder else icon,
                contentDescription = null,
                tint = if (entry.isDirectory) MaterialTheme.colorScheme.primary
                else entryIconTint(entry),
                modifier = Modifier.size(iconSize)
            )
        }
        return
    }
    val tint = entryIconTint(entry)
    SubcomposeAsyncImage(
        model = ImageRequest.Builder(LocalContext.current)
            .data(File(entry.path))
            .size(sizePx)
            .crossfade(true)
            .build(),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier,
        loading = {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = tint.copy(alpha = 0.45f), modifier = Modifier.size(iconSize * 0.7f))
            }
        },
        error = {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = tint, modifier = Modifier.size(iconSize * 0.7f))
            }
        }
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(
    entry: VfsEntry,
    selected: Boolean,
    showSizes: Boolean,
    thumbnail: Boolean,
    onOpen: (VfsEntry) -> Unit,
    onLongPress: (VfsEntry) -> Unit,
    onDragEntries: (VfsEntry) -> List<VfsEntry>,
    onDropEntries: (List<VfsEntry>, String) -> Unit
) {
    val folderLabel = stringResource(R.string.folder_label)
    val subtitle = remember(entry.path, entry.size, entry.lastModified, showSizes, folderLabel) {
        // 需求 8：仅当设置开启"计算文件大小"时才显示大小；目录只显示类型
        when {
            entry.isDirectory -> folderLabel
            showSizes -> "${Format.size(entry.size)} · ${Format.time(entry.lastModified)}"
            else -> Format.time(entry.lastModified)
        }
    }
    // 深色主题下 #333333/#999999 不可读，回退到主题前景色
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val titleColor = when {
        entry.isHidden -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
        dark -> MaterialTheme.colorScheme.onSurface
        else -> LightTitleColor
    }
    val subtitleColor = if (dark) MaterialTheme.colorScheme.onSurfaceVariant else LightSubtitleColor

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(CompactRowHeight)
            .then(
                if (entry.isDirectory) Modifier.fileDropTarget(entry.path, onDropEntries)
                else Modifier
            )
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                else Color.Transparent
            )
            .combinedClickable(
                onClick = { onOpen(entry) },
                onLongClick = { onLongPress(entry) }
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        EntryThumbnail(
            entry = entry,
            thumbnail = thumbnail,
            sizePx = ThumbListSize,
            iconSize = CompactIconSize,
            modifier = Modifier
                .size(CompactThumbSize)
                .clip(RoundedCornerShape(3.dp))
        )
        Spacer(Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = entry.name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = titleColor
                )
            )
            Text(
                text = subtitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(fontSize = 11.sp, color = subtitleColor)
            )
        }
        Icon(
            imageVector = Icons.Rounded.DragIndicator,
            contentDescription = stringResource(R.string.drag_to_move),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(start = 4.dp)
                .size(20.dp)
                .fileDragSource(entry, onDragEntries)
        )
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(start = 8.dp)
                    .size(18.dp)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileGridCell(
    entry: VfsEntry,
    selected: Boolean,
    showSizes: Boolean,
    thumbnail: Boolean,
    onOpen: (VfsEntry) -> Unit,
    onLongPress: (VfsEntry) -> Unit,
    onDragEntries: (VfsEntry) -> List<VfsEntry>,
    onDropEntries: (List<VfsEntry>, String) -> Unit
) {
    val sizeText = remember(entry.path, entry.size, showSizes) {
        if (entry.isDirectory || !showSizes) "" else Format.size(entry.size)
    }

    Column(
        modifier = Modifier
            .padding(2.dp)
            .clip(RoundedCornerShape(12.dp))
            .then(
                if (entry.isDirectory) Modifier.fileDropTarget(entry.path, onDropEntries)
                else Modifier
            )
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                else Color.Transparent
            )
            .combinedClickable(
                onClick = { onOpen(entry) },
                onLongClick = { onLongPress(entry) }
            )
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            contentAlignment = Alignment.Center
        ) {
            EntryThumbnail(
                entry = entry,
                thumbnail = thumbnail,
                sizePx = ThumbGridSize,
                iconSize = CompactThumbSize,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(8.dp))
            )
            Icon(
                imageVector = Icons.Rounded.DragIndicator,
                contentDescription = stringResource(R.string.drag_to_move),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .size(24.dp)
                    .fileDragSource(entry, onDragEntries)
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(20.dp)
                )
            }
        }
        // 长文件名：去掉省略号，允许手指左右滑动查看完整名称
        Text(
            text = entry.name,
            maxLines = 1,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
        )
        if (sizeText.isNotEmpty()) {
            Text(
                text = sizeText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

/** 仅拖手柄监听拖拽，条目主体仍由原 combinedClickable 处理点击和多选。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.fileDragSource(
    entry: VfsEntry,
    entriesProvider: (VfsEntry) -> List<VfsEntry>
): Modifier {
    val currentProvider by rememberUpdatedState(entriesProvider)
    return dragAndDropSource {
        detectDragGestures(
            onDragStart = {
                val entries = currentProvider(entry)
                if (entries.isNotEmpty()) {
                    startTransfer(
                        DragAndDropTransferData(clipData = FileDragSession.create(entries))
                    )
                }
            },
            onDrag = { change, _ -> change.consume() }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.fileDropTarget(
    targetDir: String,
    onDropEntries: (List<VfsEntry>, String) -> Unit
): Modifier {
    val currentOnDrop by rememberUpdatedState(onDropEntries)
    val target = remember(targetDir) {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                val token = event.toAndroidDragEvent().clipData
                    ?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)?.text?.toString()
                    ?: return false
                val entries = FileDragSession.consume(token)
                if (entries.isEmpty()) return false
                currentOnDrop(entries, targetDir)
                return true
            }

            override fun onEnded(event: DragAndDropEvent) {
                FileDragSession.clear()
            }
        }
    }
    return dragAndDropTarget(
        shouldStartDragAndDrop = { event ->
            event.toAndroidDragEvent().clipDescription
                ?.hasMimeType(FileDragSession.MIME_TYPE) == true
        },
        target = target
    )
}

/** 应用内拖放会话；ClipData 只携带随机令牌，不向其他应用暴露文件路径。 */
private object FileDragSession {
    const val MIME_TYPE = "application/x.freefile.files"
    private var token: String? = null
    private var entries: List<VfsEntry> = emptyList()

    @Synchronized
    fun create(dragged: List<VfsEntry>): ClipData {
        val newToken = UUID.randomUUID().toString()
        token = newToken
        entries = dragged.toList()
        return ClipData(
            ClipDescription("FreeFile files", arrayOf(MIME_TYPE)),
            ClipData.Item(newToken)
        )
    }

    @Synchronized
    fun consume(candidate: String): List<VfsEntry> {
        if (candidate != token) return emptyList()
        val result = entries
        token = null
        entries = emptyList()
        return result
    }

    @Synchronized
    fun clear() {
        token = null
        entries = emptyList()
    }
}
