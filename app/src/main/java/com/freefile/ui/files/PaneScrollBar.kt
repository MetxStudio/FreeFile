package com.freefile.ui.files

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 列表/网格右侧可拖动滚动条。
 *
 * 在轨道任意位置上下拖动都会按比例跳转到对应条目；滑块高度反映可见条目占比。
 */
@Composable
fun PaneScrollBar(
    listState: LazyListState,
    gridState: LazyGridState,
    isList: Boolean,
    totalItems: Int,
    modifier: Modifier = Modifier
) {
    if (totalItems <= 0) return

    val scope = rememberCoroutineScope()
    val firstIndex = if (isList) listState.firstVisibleItemIndex else gridState.firstVisibleItemIndex
    val visibleCount = if (isList) {
        listState.layoutInfo.visibleItemsInfo.size
    } else {
        gridState.layoutInfo.visibleItemsInfo.size
    }
    val thumbFraction = (visibleCount.toFloat() / totalItems).coerceIn(0.08f, 1f)
    val maxStart = (totalItems - visibleCount).coerceAtLeast(1)
    val progress = (firstIndex.toFloat() / maxStart).coerceIn(0f, 1f)

    var trackHeightPx by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }

    BoxWithConstraints(
        modifier = modifier
            .width(14.dp)
            .onSizeChanged { trackHeightPx = it.height }
            .pointerInput(isList, totalItems) {
                detectVerticalDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false }
                ) { change, _ ->
                    change.consume()
                    val heightPx = trackHeightPx.toFloat().coerceAtLeast(1f)
                    val fraction = (change.position.y / heightPx).coerceIn(0f, 1f)
                    val target = (fraction * (totalItems - 1)).roundToInt()
                    scope.launch {
                        if (isList) listState.scrollToItem(target)
                        else gridState.scrollToItem(target)
                    }
                }
            }
    ) {
        val trackHeight = maxHeight
        val thumbHeight = (trackHeight * thumbFraction).coerceAtLeast(28.dp)
        val maxOffset = (trackHeight - thumbHeight).coerceAtLeast(0.dp)

        // 轨道
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxHeight()
                .width(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f))
        )
        // 滑块
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset(y = maxOffset * progress)
                .width(6.dp)
                .height(thumbHeight)
                .clip(RoundedCornerShape(3.dp))
                .background(
                    if (dragging) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
                )
        )
    }
}
