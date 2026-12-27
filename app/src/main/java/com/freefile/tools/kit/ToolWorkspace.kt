package com.freefile.tools.kit

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 编辑器/工作区风格骨架：顶部标题栏 + 工具栏 + 全屏工作区 + 底部状态栏。
 *
 * 与 [ToolPage] 的卡片堆叠布局区分开：凡是「边看边改」「边看边操作」类工具
 * （Hex、对比、数据库、Markdown、JSON/XML 等）统一使用本骨架，保证只有一个
 * 主内容区，参数与操作收进工具栏，避免一层层功能卡片把内容挤压掉。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ToolWorkspace(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    toolbar: (@Composable RowScope.() -> Unit)? = null,
    status: (@Composable () -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val navBlue = Color(0xFF1976D2)
    Scaffold(
        topBar = {
            Column(modifier = Modifier.fillMaxWidth().background(navBlue)) {
                TopAppBar(
                    colors = TopAppBarDefaults.smallTopAppBarColors(
                        containerColor = navBlue,
                        titleContentColor = Color.White,
                        navigationIconContentColor = Color.White,
                        actionIconContentColor = Color.White
                    ),
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.Rounded.ArrowBack, contentDescription = "返回")
                        }
                    },
                    title = {
                        Text(title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    actions = actions
                )
                if (toolbar != null) {
                    Surface(color = MaterialTheme.colorScheme.surface) {
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            content = toolbar
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        },
        bottomBar = {
            if (status != null) {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)) {
                    // 自动换行：信息较多时折成两行，避免被裁切或需要横向滚动
                    FlowRow(
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        status()
                    }
                }
            }
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            content()
        }
    }
}

/** 工作区工具栏按钮：图标 + 文本的小胶囊。 */
@Composable
fun WorkChip(
    text: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    selected: Boolean = false,
    enabled: Boolean = true
) {
    val bg = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        selected -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.secondaryContainer
    }
    val fg = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
        selected -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onSecondaryContainer
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = bg,
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(15.dp))
            }
            Text(text, style = MaterialTheme.typography.labelMedium, color = fg, maxLines = 1)
        }
    }
}

/** 标题栏动作按钮（白色图标，未启用时半透明）。 */
@Composable
fun WorkIconButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    enabled: Boolean = true
) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(
            icon,
            contentDescription = description,
            tint = if (enabled) Color.White else Color.White.copy(alpha = 0.4f),
            modifier = Modifier.size(21.dp)
        )
    }
}

/** 状态栏文本片段（等宽，适合展示偏移/行号/大小）。 */
@Composable
fun WorkStatus(text: String, mono: Boolean = false, emphasis: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
            fontWeight = if (emphasis) FontWeight.SemiBold else FontWeight.Normal
        ),
        color = if (emphasis) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1
    )
}

/**
 * 工作区可拖动纵向滚动条（LazyColumn）。
 * 滑块同时反映可见条目比例和当前条目内部偏移，拖动时直接定位到目标条目。
 */
@Composable
fun WorkVerticalScrollbar(state: LazyListState, modifier: Modifier = Modifier) {
    val layout = state.layoutInfo
    val total = layout.totalItemsCount
    val visible = layout.visibleItemsInfo.size
    if (total <= 0 || visible <= 0 || total <= visible) return
    val firstSize = layout.visibleItemsInfo.firstOrNull()?.size?.coerceAtLeast(1) ?: 1
    val position = state.firstVisibleItemIndex +
        state.firstVisibleItemScrollOffset.toFloat() / firstSize
    val maxPosition = (total - visible).coerceAtLeast(1).toFloat()
    WorkScrollbarTrack(
        thumbFraction = visible.toFloat() / total,
        progress = (position / maxPosition).coerceIn(0f, 1f),
        modifier = modifier,
        onSeek = { fraction ->
            val target = (fraction * (total - 1)).roundToInt().coerceIn(0, total - 1)
            state.scrollToItem(target)
        }
    )
}

/** 供 WebView 等外部滚动容器使用的可拖动纵向滚动条。 */
@Composable
fun WorkVerticalScrollbar(
    progress: Float,
    thumbFraction: Float,
    modifier: Modifier = Modifier,
    onSeek: suspend (Float) -> Unit
) {
    if (thumbFraction <= 0f || thumbFraction >= 1f) return
    WorkScrollbarTrack(
        thumbFraction = thumbFraction,
        progress = progress.coerceIn(0f, 1f),
        modifier = modifier,
        onSeek = onSeek
    )
}

/** 工作区可拖动纵向滚动条（verticalScroll），按像素精确定位。 */
@Composable
fun WorkVerticalScrollbar(state: ScrollState, modifier: Modifier = Modifier) {
    if (state.maxValue <= 0 || state.maxValue == Int.MAX_VALUE) return
    WorkScrollbarTrack(
        thumbFraction = 0f,
        progress = state.value.toFloat() / state.maxValue,
        modifier = modifier,
        scrollRangePx = state.maxValue,
        onSeek = { fraction -> state.scrollTo((fraction * state.maxValue).roundToInt()) }
    )
}

@Composable
private fun WorkScrollbarTrack(
    thumbFraction: Float,
    progress: Float,
    modifier: Modifier,
    scrollRangePx: Int? = null,
    onSeek: suspend (Float) -> Unit
) {
    val scope = rememberCoroutineScope()
    val currentOnSeek by rememberUpdatedState(onSeek)
    var trackHeightPx by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }

    fun seek(y: Float) {
        val fraction = (y / trackHeightPx.coerceAtLeast(1)).coerceIn(0f, 1f)
        scope.launch { currentOnSeek(fraction) }
    }

    BoxWithConstraints(
        modifier = modifier
            .width(14.dp)
            .onSizeChanged { trackHeightPx = it.height }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { offset ->
                        dragging = true
                        seek(offset.y)
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false }
                ) { change, _ ->
                    change.consume()
                    seek(change.position.y)
                }
            }
    ) {
        val visibleFraction = scrollRangePx?.let { range ->
            trackHeightPx.toFloat() / (range + trackHeightPx).coerceAtLeast(1)
        } ?: thumbFraction
        val thumbHeight = (maxHeight * visibleFraction.coerceIn(0.04f, 1f))
            .coerceAtLeast(28.dp).coerceAtMost(maxHeight)
        val maxOffset = (maxHeight - thumbHeight).coerceAtLeast(0.dp)
        Box(
            modifier = Modifier.align(Alignment.Center).fillMaxHeight().width(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f))
        )
        Box(
            modifier = Modifier.align(Alignment.TopCenter)
                .offset(y = maxOffset * progress.coerceIn(0f, 1f))
                .width(if (dragging) 8.dp else 6.dp).height(thumbHeight)
                .clip(RoundedCornerShape(4.dp))
                .background(
                    if (dragging) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                )
        )
    }
}

/**
 * 多行源码输入框。输入框随内容增高，由外部 ScrollState 统一滚动，
 * 因而右侧滑块可以精确定位，同时保留选区、查找选择和输入法行为。
 */
@Composable
fun WorkTextEditor(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current
) {
    WorkTextEditorContainer(modifier) { fieldModifier ->
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = fieldModifier,
            label = label?.let { { Text(it) } },
            placeholder = placeholder?.let { { Text(it) } },
            readOnly = readOnly,
            textStyle = textStyle
        )
    }
}

/** TextFieldValue 版本保留光标与选区，供查找替换等源码编辑能力使用。 */
@Composable
fun WorkTextEditor(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current
) {
    WorkTextEditorContainer(modifier) { fieldModifier ->
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = fieldModifier,
            label = label?.let { { Text(it) } },
            placeholder = placeholder?.let { { Text(it) } },
            readOnly = readOnly,
            textStyle = textStyle
        )
    }
}

@Composable
private fun WorkTextEditorContainer(
    modifier: Modifier,
    content: @Composable (Modifier) -> Unit
) {
    val scroll = rememberScrollState()
    BoxWithConstraints(modifier) {
        content(
            Modifier.fillMaxWidth()
                .padding(end = 12.dp)
                .verticalScroll(scroll)
                .defaultMinSize(minHeight = maxHeight)
        )
        WorkVerticalScrollbar(
            state = scroll,
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp)
        )
    }
}

/** 工作区空态：图标 + 说明 + 主操作。 */
@Composable
fun WorkEmpty(
    icon: ImageVector,
    title: String,
    hint: String,
    actionText: String,
    onAction: () -> Unit
) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(46.dp),
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
            )
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            ToolSmallButton(actionText, onClick = onAction)
        }
    }
}
