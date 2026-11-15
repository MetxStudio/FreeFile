package com.freefile.ui.files

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Description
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import com.freefile.R
import com.freefile.util.Format
import com.freefile.vfs.VfsEntry
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** 缩略图分页大小：每页 [ThumbPageSize] 项，只加载当前页与前后各一页。 */
private const val ThumbPageSize = 24

/** 缩略图解码尺寸（px）：列表项小、网格项大，避免按原图解码。 */
private const val ThumbListSize = 96
private const val ThumbGridSize = 240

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
    /** 完成"返回上级后定位到原目录"的滚动后调用，用于清空一次性定位标记。 */
    onScrollConsumed: () -> Unit = {},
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
    LaunchedEffect(state.loading, state.path, state.entries.isNotEmpty(), state.scrollToPath) {
        // 等本目录真正加载完成：加载期间 entries 仍是上一个目录的数据
        if (state.loading || state.entries.isEmpty()) return@LaunchedEffect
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

    // 分页预取：窗口内条目解码为缩略图放入 Coil 缓存，滚动翻页时增量加载
    val context = LocalContext.current
    LaunchedEffect(thumbPages, state.entries, state.showThumbnails, state.viewMode) {
        if (!state.showThumbnails) return@LaunchedEffect
        val lastIndex = state.entries.lastIndex
        if (lastIndex < 0) return@LaunchedEffect
        val sizePx = if (state.viewMode == ViewMode.LIST) ThumbListSize else ThumbGridSize
        for (i in thumbPages.first..minOf(thumbPages.last, lastIndex)) {
            val entry = state.entries[i]
            if (!canThumbnail(entry)) continue
            context.imageLoader.enqueue(
                ImageRequest.Builder(context)
                    .data(File(entry.path))
                    .size(sizePx)
                    .build()
            )
        }
    }

    /** 条目是否在缩略图窗口内（窗口外的条目只显示图标，避免大目录全量解码）。 */
    fun thumbEnabled(index: Int): Boolean =
        state.showThumbnails && index in thumbPages && canThumbnail(state.entries[index])

    Box(modifier = modifier.fillMaxSize()) {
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
                            onLongPress = handleLongPress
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
                            onLongPress = handleLongPress
                        )
                    }
                }
            }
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

/**
 * 窗格底部滚动进度条：可拖动，也可输入序号跳转到第 n 项。
 *
 * 状态绑定到传入的 [LazyListState] / [LazyGridState]，即所属窗格自己的列表。
 */
@Composable
fun PaneProgressBar(
    listState: LazyListState,
    gridState: LazyGridState,
    isList: Boolean,
    totalItems: Int,
    modifier: Modifier = Modifier
) {
    if (totalItems <= 0) return
    val scope = rememberCoroutineScope()
    val firstIndex = if (isList) listState.firstVisibleItemIndex else gridState.firstVisibleItemIndex
    val visibleCount = if (isList) listState.layoutInfo.visibleItemsInfo.size
    else gridState.layoutInfo.visibleItemsInfo.size
    val maxStart = (totalItems - visibleCount).coerceAtLeast(0)
    val scrollable = maxStart > 0

    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableStateOf(0f) }
    var input by remember { mutableStateOf("") }
    var lastTarget by remember { mutableStateOf(-1) }

    fun scrollToIndex(idx: Int, throttle: Boolean = false) {
        val target = idx.coerceIn(0, (totalItems - 1).coerceAtLeast(0))
        // 拖动过程中同一目标不重复触发，避免产生大量协程
        if (throttle && target == lastTarget) return
        lastTarget = target
        scope.launch {
            if (isList) listState.scrollToItem(target) else gridState.scrollToItem(target)
        }
    }

    // 拖动时使用本地值，避免与列表自身滚动状态互相覆盖
    val sliderValue = if (dragging) dragValue
    else firstIndex.toFloat().coerceIn(0f, maxStart.toFloat())

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "${(firstIndex + 1).coerceAtMost(totalItems)}/$totalItems",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
        Slider(
            value = sliderValue,
            onValueChange = { v ->
                dragging = true
                dragValue = v
                scrollToIndex(v.toInt(), throttle = true)
            },
            onValueChangeFinished = {
                dragging = false
                lastTarget = -1
            },
            valueRange = 0f..maxStart.toFloat().coerceAtLeast(1f),
            enabled = scrollable,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 6.dp)
        )
        // 序号输入：输入后按键盘"前往"跳转到第 n 项
        BasicTextField(
            value = input,
            onValueChange = { s -> input = s.filter { it.isDigit() }.take(9) },
            singleLine = true,
            textStyle = MaterialTheme.typography.labelMedium.copy(
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            ),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Go
            ),
            keyboardActions = KeyboardActions(onGo = {
                input.toIntOrNull()?.let { scrollToIndex(it - 1) }
                input = ""
            }),
            modifier = Modifier
                .width(52.dp)
                .height(30.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 4.dp),
            decorationBox = { inner ->
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    if (input.isEmpty()) {
                        Text(
                            "n",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    inner()
                }
            }
        )
    }
}

/** ".." 上级条目（列表样式）。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ParentRow(onGoUp: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .combinedClickable(onClick = onGoUp)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Rounded.ArrowUpward,
            contentDescription = stringResource(R.string.go_up),
            tint = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.size(38.dp)
        )
        Spacer(Modifier.size(12.dp))
        Text(
            "..",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.tertiary
        )
        Spacer(Modifier.weight(1f))
        Text(
            stringResource(R.string.go_up),
            style = MaterialTheme.typography.labelSmall,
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
            .padding(8.dp),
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
        if (entry.isDirectory) {
            // 文件夹：主题色底 + 居中白色文件夹图形
            Box(
                modifier = modifier.background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Folder,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.fillMaxSize(0.58f)
                )
            }
        } else {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = entryIconTint(entry),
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
    onLongPress: (VfsEntry) -> Unit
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

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                else Color.Transparent
            )
            .combinedClickable(
                onClick = { onOpen(entry) },
                onLongClick = { onLongPress(entry) }
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        EntryThumbnail(
            entry = entry,
            thumbnail = thumbnail,
            sizePx = ThumbListSize,
            iconSize = 38.dp,
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
        )
        Spacer(Modifier.size(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            // 长文件名：去掉省略号，允许手指左右滑动查看完整名称
            Text(
                text = entry.name,
                maxLines = 1,
                style = MaterialTheme.typography.bodyLarge,
                color = if (entry.isHidden) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.horizontalScroll(rememberScrollState())
            )
            Text(
                text = subtitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(start = 8.dp)
                    .size(22.dp)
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
    onLongPress: (VfsEntry) -> Unit
) {
    val sizeText = remember(entry.path, entry.size, showSizes) {
        if (entry.isDirectory || !showSizes) "" else Format.size(entry.size)
    }

    Column(
        modifier = Modifier
            .padding(2.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                else Color.Transparent
            )
            .combinedClickable(
                onClick = { onOpen(entry) },
                onLongClick = { onLongPress(entry) }
            )
            .padding(8.dp),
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
                iconSize = 44.dp,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(8.dp))
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    // 文件夹图标为白色图形 + 主题色底，选中标记用白色保证可见
                    tint = if (entry.isDirectory) Color.White else MaterialTheme.colorScheme.primary,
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
