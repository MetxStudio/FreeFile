package com.freefile.ui.files

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.freefile.FreeFileApp
import com.freefile.R
import com.freefile.data.repo.Repository
import com.freefile.data.settings.AppSettings
import com.freefile.operations.FileChangeBus
import com.freefile.operations.OpKind
import com.freefile.operations.TransferManager
import com.freefile.search.IndexState
import com.freefile.search.SearchEngine
import com.freefile.search.SearchOptions
import com.freefile.ui.core.MainViewPreferences
import com.freefile.vfs.EngineSelector
import com.freefile.vfs.SortBy
import com.freefile.vfs.VfsEntry
import com.freefile.vfs.sortedForDisplay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 视图模式：列表 / 网格 / 大图标。 */
enum class ViewMode(val labelRes: Int) {
    LIST(R.string.view_mode_list),
    GRID(R.string.view_mode_grid),
    LARGE_ICON(R.string.view_mode_large_icon)
}

/** 基础过滤模式。 */
enum class FilterMode(val labelRes: Int) {
    ALL(R.string.filter_all),
    FOLDERS_ONLY(R.string.filter_folders),
    FILES_ONLY(R.string.filter_files)
}

/** 文件类型分类（与列表图标分类一致）。 */
object FileTypes {
    const val IMAGE = "image"
    const val VIDEO = "video"
    const val AUDIO = "audio"
    const val ARCHIVE = "archive"
    const val DOC = "doc"
    const val CODE = "code"
    const val APK = "apk"
    const val OTHER = "other"

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "svg")
    private val VIDEO_EXT = setOf("mp4", "mkv", "avi", "mov", "flv", "wmv")
    private val AUDIO_EXT = setOf("mp3", "flac", "wav", "ogg", "m4a", "aac")
    private val ARCHIVE_EXT = setOf("zip", "rar", "7z", "tar", "gz", "xz", "bz2", "apk")
    private val DOC_EXT = setOf("txt", "md", "log", "pdf", "doc", "docx")
    private val CODE_EXT = setOf("java", "kt", "smali", "xml", "json", "py", "lua", "c", "cpp", "h")

    fun categoryOf(entry: VfsEntry): String = when {
        entry.isDirectory -> OTHER
        entry.extension == "apk" -> APK
        entry.extension in IMAGE_EXT -> IMAGE
        entry.extension in VIDEO_EXT -> VIDEO
        entry.extension in AUDIO_EXT -> AUDIO
        entry.extension in ARCHIVE_EXT -> ARCHIVE
        entry.extension in DOC_EXT -> DOC
        entry.extension in CODE_EXT -> CODE
        else -> OTHER
    }
}

/**
 * 列表/网格滚动位置快照（首个可见项索引 + 像素偏移）。
 * 双窗格左右交换前记录，交换后在新目录加载完成时恢复，避免跳回顶部。
 */
data class ScrollSnapshot(
    val path: String = "",
    val listIndex: Int = 0,
    val listOffset: Int = 0,
    val gridIndex: Int = 0,
    val gridOffset: Int = 0
)

/**
 * 全局文件剪贴板：复制/剪切暂存，粘贴到目标目录。
 */
object FileClipboard {
    data class Clip(val kind: OpKind, val entries: List<VfsEntry>)

    private val _clip = MutableStateFlow<Clip?>(null)
    val clip: StateFlow<Clip?> = _clip.asStateFlow()

    fun copy(entries: List<VfsEntry>) { _clip.value = Clip(OpKind.COPY, entries) }
    fun cut(entries: List<VfsEntry>) { _clip.value = Clip(OpKind.MOVE, entries) }
    fun clear() { _clip.value = null }
    fun takeCut(): Clip? = _clip.value?.also { if (it.kind == OpKind.MOVE) _clip.value = null }
}

/**
 * 文件窗格 ViewModel（每窗格一例）。
 * 集成：后台 IO 加载 / 排序过滤后台重算 / 深度搜索（正则/完全匹配/索引缓存）/
 * 类型过滤 / 多选范围选择 / 前进后退 / 剪贴板粘贴 / 设置即时生效。
 */
class FileViewModel(
    val paneId: Int,
    private val repo: Repository
) : ViewModel() {

    data class UiState(
        val path: String = "",
        /** 已过滤 + 排序后的显示列表（后台预计算，避免主线程卡顿）。 */
        val entries: List<VfsEntry> = emptyList(),
        /** 当前目录原始条目数。 */
        val totalCount: Int = 0,
        val loading: Boolean = false,
        val error: String? = null,
        val sortBy: SortBy = SortBy.NAME,
        val sortAsc: Boolean = true,
        val viewMode: ViewMode = ViewMode.LIST,
        val selection: Set<String> = emptySet(),
        val searchQuery: String = "",
        /** 搜索结果模式（深度/索引搜索时为 true）。 */
        val searchMode: Boolean = false,
        /** 深度搜索过程中已找到的结果数（用于底部进度提示）。 */
        val searchFound: Int = 0,
        /** 是否有深度搜索正在进行（用于底部实时进度提示）。 */
        val searching: Boolean = false,
        val searchOptions: SearchOptions = SearchOptions(),
        val showHidden: Boolean = false,
        val showSizes: Boolean = false,
        /** 设置"预览缩略图"：图片/视频以缩略图替代图标（分页加载）。 */
        val showThumbnails: Boolean = false,
        val filterMode: FilterMode = FilterMode.ALL,
        /** 类型过滤集合（空 = 不过滤）。 */
        val typeFilters: Set<String> = emptySet(),
        val indexEnabled: Boolean = false,
        val engineId: String = "local",
        val isBookmarked: Boolean = false,
        val canBack: Boolean = false,
        val canForward: Boolean = false,
        /** 定位目标：加载完成后自动选中并滚动到此条目（用于最近文件跳转定位）。 */
        val highlightPath: String? = null,
        /** 返回上级后需要滚动定位到的条目（通常是刚离开的子目录）。 */
        val scrollToPath: String? = null,
        /** 双窗格交换后的一次性滚动恢复目标；由新的目录加载完成后消费（load 会清空）。 */
        val scrollRestore: ScrollSnapshot? = null
    ) {
        val inMultiSelect: Boolean get() = selection.isNotEmpty()
    }

    private val ctx = FreeFileApp.instance
    private val persistedSort = MainViewPreferences.sort(ctx, paneId)

    private val _ui = MutableStateFlow(
        UiState(
            sortBy = persistedSort.first,
            sortAsc = persistedSort.second,
            showHidden = AppSettings.state.value.showHidden,
            showSizes = AppSettings.state.value.computeSizes,
            showThumbnails = AppSettings.state.value.thumbnails,
            indexEnabled = AppSettings.state.value.indexEnabled,
            viewMode = runCatching {
                AppSettings.state.value.viewMode.let { ViewMode.valueOf(it) }
            }.getOrDefault(ViewMode.LIST),
            searchOptions = SearchOptions(
                searchDepth = AppSettings.state.value.searchDepth,
                exactName = AppSettings.state.value.searchExact
            )
        )
    )
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    /**
     * 列表/网格滚动状态：提升到 ViewModel，避免单/双窗格切换时
     * FileListContent 重组导致 rememberLazyListState 重建而滚动回顶部。
     */
    val listState = LazyListState()
    val gridState = LazyGridState()

    /** 原始目录数据（未过滤未排序）。 */
    private var allEntries: List<VfsEntry> = emptyList()

    /**
     * 最近一次"全量搜索"的完整结果集。
     * 用于"在结果中搜索"逐级收窄：收窄时以上一次全量结果为基础，
     * 因此删除关键词可以扩大回上一级结果，而无需重新扫描目录。
     */
    private var searchResults: List<VfsEntry> = emptyList()

    private var loadJob: Job? = null
    private var computeJob: Job? = null
    private var searchJob: Job? = null

    /** 搜索输入防抖时长（毫秒）。 */
    private val SEARCH_DEBOUNCE_MS = 180L

    private val backStack = ArrayDeque<String>()
    private val forwardStack = ArrayDeque<String>()

    private var selectionAnchor: String? = null

    init {
        // 设置变化即时生效（需求 3）
        viewModelScope.launch {
            AppSettings.state.collect { s ->
                val st = _ui.value
                var changed = false
                var next = st
                if (st.showHidden != s.showHidden) {
                    next = next.copy(showHidden = s.showHidden); changed = true
                }
                if (st.showSizes != s.computeSizes) {
                    next = next.copy(showSizes = s.computeSizes)
                    // 大小计算开关切换后重载当前目录（需求 8：按需计算）
                    changed = true
                }
                if (st.showThumbnails != s.thumbnails) {
                    next = next.copy(showThumbnails = s.thumbnails); changed = true
                }
                if (st.indexEnabled != s.indexEnabled) {
                    next = next.copy(indexEnabled = s.indexEnabled); changed = true
                }
                // 视图模式持久化（需求 3）：设置页或其他窗格切换时即时同步
                val persistedMode = runCatching { ViewMode.valueOf(s.viewMode) }.getOrDefault(ViewMode.LIST)
                if (next.viewMode != persistedMode) {
                    next = next.copy(viewMode = persistedMode)
                    changed = true
                }
                // 搜索选项：仅"默认深度"跟随设置；正则/完全匹配/大小写由搜索对话框逐次决定，
                // 不能被设置流覆盖（否则用户勾选的正则会被悄悄重置为 false）。
                if (next.searchOptions.searchDepth != s.searchDepth) {
                    next = next.copy(
                        searchOptions = next.searchOptions.copy(searchDepth = s.searchDepth)
                    )
                }
                if (changed) {
                    _ui.value = next
                    if (st.showSizes != s.computeSizes && !next.searchMode) refresh()
                    else if (!next.searchMode) applyView()
                }
            }
        }
        load("/storage/emulated/0")
    }

    private fun msg(resId: Int, vararg args: Any): String =
        ctx.getString(resId, *args)

    // ---------- 浏览 / 导航 ----------

    fun open(path: String, scrollTo: String? = null) {
        val current = _ui.value.path
        if (current.isNotBlank() && current != path) {
            backStack.addLast(current)
            forwardStack.clear()
        }
        load(path, scrollTo)
    }

    fun openExternal(path: String) {
        if (path.isBlank() || path == _ui.value.path) return
        load(path)
    }

    fun back() {
        val target = backStack.removeLastOrNull() ?: return
        val from = _ui.value.path
        if (from.isNotBlank()) forwardStack.addLast(from)
        // 退回上一目录时定位到刚离开的那个目录
        load(target, scrollTo = from.takeIf { it.isNotBlank() })
    }

    fun forward() {
        val target = forwardStack.removeLastOrNull() ?: return
        _ui.value.path.takeIf { it.isNotBlank() }?.let { backStack.addLast(it) }
        load(target)
    }

    private fun load(path: String, scrollTo: String? = null) {
        loadJob?.cancel()
        computeJob?.cancel()
        searchJob?.cancel()
        searchResults = emptyList()
        _ui.update {
            it.copy(
                loading = true, error = null, selection = emptySet(),
                path = path, searchQuery = "", searchMode = false,
                searching = false, searchFound = 0,
                canBack = backStack.isNotEmpty(),
                canForward = forwardStack.isNotEmpty(),
                scrollToPath = scrollTo,
                // 新的目录加载会作废旧的一次性滚动恢复，避免残留标记一直抑制"复位到顶部"
                scrollRestore = null
            )
        }
        selectionAnchor = null
        loadJob = viewModelScope.launch {
            try {
                val engine = EngineSelector.select(path)
                val list = withContext(Dispatchers.IO) { engine.list(path) }
                allEntries = list
                applyView(resetLoading = true)
                // 加载完成后若存在定位目标，则选中该条目（单选高亮）
                val target = _ui.value.highlightPath
                if (target != null) {
                    _ui.update {
                        it.copy(highlightPath = null, selection = setOf(target))
                    }
                    selectionAnchor = target
                } else {
                    _ui.update { it.copy(highlightPath = null) }
                }
                // 查询书签状态（若用户已切换目录则丢弃本次结果，避免覆盖新目录状态）
                val bookmarked = repo.hasBookmark(path)
                _ui.update {
                    if (it.path != path) it
                    else it.copy(
                        loading = false,
                        engineId = engine.id,
                        isBookmarked = bookmarked
                    )
                }
                repo.recordHistory(path)
            } catch (e: Exception) {
                allEntries = emptyList()
                // 即使目录加载失败（如无法访问），仍刷新书签状态，保证按钮显示正确
                val bookmarked = repo.hasBookmark(path)
                _ui.update {
                    if (it.path != path) it
                    else it.copy(
                        loading = false,
                        error = e.message ?: "N/A",
                        entries = emptyList(),
                        totalCount = 0,
                        highlightPath = null,
                        isBookmarked = bookmarked
                    )
                }
            }
        }
    }

    /**
     * 跳转并定位：打开 [filePath] 所在目录，加载完成后高亮选中该文件。
     * 用于"最近文件"列表点击 → 直接跳转定位到所在目录。
     */
    fun locateTo(filePath: String) {
        val parent = filePath.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }
        open(parent)
        _ui.update { it.copy(highlightPath = filePath) }
    }

    /** 后台重算显示列表（过滤 + 排序）。仅在目录浏览模式使用；搜索结果由 [search] 维护。 */
    private fun applyView(resetLoading: Boolean = false) {
        val snapshot = _ui.value
        val source = allEntries
        computeJob?.cancel()
        computeJob = viewModelScope.launch(Dispatchers.IO) {
            val filtered = source
                .asSequence()
                .filter { snapshot.showHidden || !it.isHidden }
                .filter {
                    when (snapshot.filterMode) {
                        FilterMode.ALL -> true
                        FilterMode.FOLDERS_ONLY -> it.isDirectory
                        FilterMode.FILES_ONLY -> !it.isDirectory
                    }
                }
                .filter {
                    snapshot.typeFilters.isEmpty() ||
                        snapshot.typeFilters.contains(FileTypes.categoryOf(it))
                }
                .toList()
            val sorted = filtered.sortedForDisplay(snapshot.sortBy, snapshot.sortAsc)
            withContext(Dispatchers.Main) {
                _ui.update {
                    // 搜索期间目录视图的重算结果不得覆盖搜索结果
                    if (it.searchMode) it
                    else it.copy(
                        entries = sorted,
                        totalCount = source.size,
                        loading = if (resetLoading) false else it.loading
                    )
                }
            }
        }
    }

    fun refresh() {
        val p = _ui.value.path
        if (p.isNotBlank()) load(p)
    }

    fun openParent() {
        val p = _ui.value.path
        val parent = if (p.startsWith("remote://")) {
            // remote://<id>/sub → 逐级回退；位置根无上级
            val rest = p.removePrefix("remote://").trimEnd('/')
            if (!rest.contains('/')) return
            "remote://" + rest.substringBeforeLast('/') + "/"
        } else {
            val up = p.trimEnd('/').substringBeforeLast('/')
            up.ifEmpty { "/" }
        }
        // 回到父目录后滚动定位到刚离开的子目录
        open(parent, scrollTo = p)
    }

    /** 列表完成滚动定位后调用，清空一次性定位标记。 */
    fun consumeScrollTo() {
        _ui.update { if (it.scrollToPath == null) it else it.copy(scrollToPath = null) }
    }

    /** 记录当前滚动位置（列表/网格的首个可见项与偏移），供双窗格交换后恢复。 */
    fun scrollSnapshot(): ScrollSnapshot = ScrollSnapshot(
        path = _ui.value.path,
        listIndex = listState.firstVisibleItemIndex,
        listOffset = listState.firstVisibleItemScrollOffset,
        gridIndex = gridState.firstVisibleItemIndex,
        gridOffset = gridState.firstVisibleItemScrollOffset
    )

    /**
     * 登记双窗格交换后的滚动恢复位置，等待 [targetPath] 加载完成、列表完成布局后由
     * FileListContent 恢复。必须在 [openExternal]/[open] 之后调用：加载会清空旧标记。
     */
    fun requestScrollRestore(targetPath: String, snapshot: ScrollSnapshot) {
        _ui.update { it.copy(scrollRestore = snapshot.copy(path = targetPath)) }
    }

    /** 滚动位置恢复完成，清空一次性标记。 */
    fun consumeScrollRestore() {
        _ui.update { if (it.scrollRestore == null) it else it.copy(scrollRestore = null) }
    }

    // ---------- 排序 / 视图 ----------

    fun setSortBy(sortBy: SortBy) {
        _ui.update {
            if (it.sortBy == sortBy) it.copy(sortAsc = !it.sortAsc)
            else it.copy(sortBy = sortBy, sortAsc = true)
        }
        val sort = _ui.value
        MainViewPreferences.saveSort(ctx, paneId, sort.sortBy, sort.sortAsc)
        if (_ui.value.searchMode) {
            _ui.update { st ->
                st.copy(entries = st.entries.sortedForDisplay(st.sortBy, st.sortAsc))
            }
        } else applyView()
    }

    fun toggleViewMode() {
        // 三态循环：LIST → GRID → LARGE_ICON → LIST
        val next = when (_ui.value.viewMode) {
            ViewMode.LIST -> ViewMode.GRID
            ViewMode.GRID -> ViewMode.LARGE_ICON
            ViewMode.LARGE_ICON -> ViewMode.LIST
        }
        setViewMode(next)
    }

    /** 直接设置视图模式并持久化到 DataStore（需求 3）。 */
    fun setViewMode(mode: ViewMode) {
        if (_ui.value.viewMode == mode) return
        _ui.update { it.copy(viewMode = mode) }
        viewModelScope.launch { AppSettings.setViewMode(mode.name) }
    }

    /** 主页隐藏文件开关与设置页共用 DataStore，保证跨页面及重启后一致。 */
    fun setShowHidden(show: Boolean) {
        if (_ui.value.showHidden == show) return
        _ui.update { it.copy(showHidden = show) }
        if (!_ui.value.searchMode) applyView()
        viewModelScope.launch { AppSettings.setShowHidden(show) }
    }

    // ---------- 搜索（需求 5：深度 / 正则 / 完全匹配 / 索引缓存） ----------

    fun setSearchOptions(opts: SearchOptions) {
        _ui.update { it.copy(searchOptions = opts) }
    }

    /**
     * 发起搜索。
     *
     * - 空查询：退出搜索，回到当前目录视图。
     * - 在结果中搜索（[SearchOptions.searchInResults] 且列表已在搜索模式）：
     *   以上一次全量搜索结果为基准收窄，不重新扫描目录。
     * - 当前目录（深度 0）且无内容搜索：直接对已加载的目录条目做内存过滤。
     * - 其余情况：实时递归（或索引）搜索。
     *
     * 所有分支使用同一套文件名匹配规则（正则 / 通配符 / 子串 / 完全匹配），
     * 保证浅搜索与深度搜索结果一致。
     */
    fun search(query: String) {
        val snapshot = _ui.value
        val opts = snapshot.searchOptions
        if (query.isBlank()) {
            // 清空搜索 → 回到目录视图
            searchJob?.cancel()
            searchResults = emptyList()
            _ui.update { it.copy(searchQuery = "", searchMode = false, searching = false, searchFound = 0) }
            applyView()
            return
        }
        // 非法正则：直接提示，不执行搜索（保留当前列表）
        if (!SearchEngine.isValidQuery(query, opts) || SearchEngine.isContentPatternInvalid(opts)) {
            _messages.tryEmit(ctx.getString(R.string.msg_search_invalid_pattern))
            return
        }

        searchJob?.cancel()
        val refine = snapshot.searchMode && opts.searchInResults
        val root = snapshot.path
        _ui.update {
            it.copy(
                searchQuery = query,
                searchMode = true,
                searching = true,
                loading = false,
                // 搜索会替换列表内容，先清空选中，避免短按被"多选切换"截获而无法跳转
                selection = emptySet(),
                searchFound = if (refine) it.searchFound else 0
            )
        }
        selectionAnchor = null

        searchJob = viewModelScope.launch {
            // 输入防抖：连续输入只执行最后一次，避免每个字符都触发全盘扫描
            delay(SEARCH_DEBOUNCE_MS)
            try {
                val results: List<VfsEntry> = withContext(Dispatchers.IO) {
                    when {
                        // 1) 在结果中搜索：收窄上一次全量结果（基准保持不变，删字符可回退）
                        refine -> filterEntries(searchResults, query, opts)
                        // 2) 浅搜索：直接过滤当前目录已加载条目，无需再次列目录
                        opts.searchDepth == 0 &&
                            !(opts.advanced && opts.contentPattern.isNotBlank()) ->
                            filterEntries(allEntries, query, opts)
                        // 3) 索引搜索（限定在当前目录范围内，保持"搜索子目录"语义一致）
                        opts.useIndex &&
                            SearchEngine.indexState.value is IndexState.Ready &&
                            !(opts.advanced && opts.contentPattern.isNotBlank()) ->
                            SearchEngine.searchIndexed(ctx, query, opts, root)
                        // 4) 实时递归搜索
                        else -> SearchEngine.searchLive(
                            root = root,
                            query = query,
                            opts = opts,
                            // 用户已修改关键词 / 离开搜索 → 立即停止扫描
                            isCancelled = { _ui.value.searchQuery != query },
                            onProgress = { found, _ ->
                                if (_ui.value.searchQuery == query && _ui.value.searching) {
                                    _ui.update { it.copy(searchFound = found) }
                                }
                            }
                        )
                    }
                }
                // 结果已过期（用户又输入了新的关键词）→ 丢弃
                if (_ui.value.searchQuery != query) return@launch
                val sorted = results.sortedForDisplay(_ui.value.sortBy, _ui.value.sortAsc)
                // 收窄搜索不覆盖全量基准，保证删除关键词时能扩大范围
                if (!refine) searchResults = results
                _ui.update {
                    if (it.searchQuery != query) it
                    else it.copy(
                        entries = sorted,
                        totalCount = results.size,
                        loading = false,
                        searching = false,
                        searchFound = results.size
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                _ui.update {
                    if (it.searchQuery != query) it
                    else it.copy(loading = false, searching = false, error = e.message ?: "N/A")
                }
            }
        }
    }

    /** 按统一匹配规则过滤给定条目集合（文件名 + 大小/时间 + 内容）。 */
    private suspend fun filterEntries(
        base: List<VfsEntry>,
        query: String,
        opts: SearchOptions
    ): List<VfsEntry> {
        val matcher = SearchEngine.compileMatcher(query, opts) ?: return emptyList()
        val contentRegex = SearchEngine.compileContentRegex(opts)
        val out = ArrayList<VfsEntry>()
        for (e in base) {
            if (SearchEngine.entryMatches(e, matcher, opts, contentRegex)) out.add(e)
        }
        return out
    }

    // ---------- 过滤（需求 6：基础模式 + 类型多选） ----------

    fun setFilterMode(mode: FilterMode) {
        _ui.update { it.copy(filterMode = mode) }
        applyView()
    }

    fun toggleTypeFilter(type: String) {
        _ui.update {
            val set = it.typeFilters.toMutableSet()
            if (set.contains(type)) set.remove(type) else set.add(type)
            it.copy(typeFilters = set)
        }
        applyView()
    }

    fun clearTypeFilters() {
        _ui.update { it.copy(typeFilters = emptySet()) }
        applyView()
    }

    // ---------- 多选 ----------

    fun toggleSelect(path: String) {
        selectionAnchor = path
        _ui.update { st ->
            val sel = st.selection.toMutableSet()
            if (sel.contains(path)) sel.remove(path) else sel.add(path)
            st.copy(selection = sel)
        }
    }

    /** 范围选择：从锚点到目标之间（按当前显示顺序）全部选中。 */
    fun selectRangeTo(targetPath: String) {
        val anchor = selectionAnchor ?: return toggleSelect(targetPath)
        val order = _ui.value.entries.map { it.path }
        val a = order.indexOf(anchor)
        val b = order.indexOf(targetPath)
        if (a < 0 || b < 0) return toggleSelect(targetPath)
        val range = if (a <= b) order.subList(a, b + 1) else order.subList(b, a + 1)
        _ui.update { st -> st.copy(selection = st.selection + range) }
    }

    fun selectAll() {
        selectionAnchor = _ui.value.entries.firstOrNull()?.path
        _ui.update { st ->
            st.copy(selection = st.entries.map { it.path }.toSet())
        }
    }

    fun invertSelection() {
        _ui.update { st ->
            val all = st.entries.map { it.path }.toSet()
            st.copy(selection = all - st.selection)
        }
    }

    fun clearSelection() {
        selectionAnchor = null
        _ui.update { it.copy(selection = emptySet()) }
    }

    /** 是否已设置区间选择锚点（用于"区间选择"按钮 UI 反馈，需求 4）。 */
    fun hasSelectionAnchor(): Boolean = selectionAnchor != null

    /**
     * 启用区间选择锚点（需求 4）。
     * 取当前选中项的第一个作为锚点；若无选中则取列表首项。
     * 用户随后点击列表项时会调用 [selectRangeTo] 完成区间选择。
     */
    fun enableRangeAnchor() {
        val current = _ui.value
        selectionAnchor = current.selection.firstOrNull()
            ?: current.entries.firstOrNull()?.path
        if (selectionAnchor == null) {
            // 空列表，提示
            _messages.tryEmit(ctx.getString(R.string.msg_range_no_anchor))
        }
    }

    fun selectedEntries(): List<VfsEntry> {
        val st = _ui.value
        return st.entries.filter { st.selection.contains(it.path) }
    }

    // ---------- 剪贴板（需求 2：复制 / 剪切 / 粘贴） ----------

    fun copyToClipboard(entries: List<VfsEntry>) {
        FileClipboard.copy(entries)
    }

    fun cutToClipboard(entries: List<VfsEntry>) {
        FileClipboard.cut(entries)
    }

    /** 粘贴剪贴板内容到当前目录。返回是否发起了任务。 */
    fun pasteFromClipboard(onStarted: (String) -> Unit): Boolean {
        val clip = FileClipboard.clip.value ?: return false
        if (clip.entries.isEmpty()) return false
        val targetDir = _ui.value.path
        val kindLabel = ctx.getString(
            if (clip.kind == OpKind.COPY) R.string.copy else R.string.cut
        )
        onStarted(msg(R.string.msg_paste_started, kindLabel, clip.entries.size))
        if (clip.kind == OpKind.COPY) {
            TransferManager.enqueueCopy(clip.entries, targetDir) { _, _ ->
                viewModelScope.launch { refresh() }
            }
        } else {
            val moving = clip.entries
            FileClipboard.clear()  // 剪切粘贴一次性
            TransferManager.enqueueMove(moving, targetDir) { _, _ ->
                viewModelScope.launch { refresh() }
            }
        }
        return true
    }

    // ---------- 增删改 ----------

    fun createFolder(name: String) {
        viewModelScope.launch {
            try {
                val engine = EngineSelector.select(_ui.value.path)
                val target = com.freefile.vfs.joinPath(_ui.value.path, name)
                engine.mkdirs(target)
                _messages.emit(msg(R.string.msg_folder_created, name))
                refresh()
            } catch (e: Exception) {
                _messages.emit(msg(R.string.msg_create_failed, e.message ?: ""))
            }
        }
    }

    fun createFile(name: String) {
        viewModelScope.launch {
            try {
                val engine = EngineSelector.select(_ui.value.path)
                val target = com.freefile.vfs.joinPath(_ui.value.path, name)
                engine.openOutputStream(target).use { it.write(ByteArray(0)) }
                _messages.emit(msg(R.string.msg_file_created, name))
                refresh()
            } catch (e: Exception) {
                _messages.emit(msg(R.string.msg_create_failed, e.message ?: ""))
            }
        }
    }

    fun rename(entry: VfsEntry, newName: String) {
        viewModelScope.launch {
            try {
                val engine = EngineSelector.select(entry.path)
                val newPath = com.freefile.vfs.joinPath(
                    entry.path.substringBeforeLast('/'), newName
                )
                if (engine.exists(newPath)) {
                    _messages.emit(msg(R.string.msg_target_exists))
                    return@launch
                }
                engine.rename(entry.path, newPath)
                _messages.emit(msg(R.string.msg_renamed))
                refresh()
            } catch (e: Exception) {
                _messages.emit(msg(R.string.msg_rename_failed, e.message ?: ""))
            }
        }
    }

    fun deleteToTrash(entries: List<VfsEntry>) {
        viewModelScope.launch {
            val ok = repo.moveToTrash(entries)
            _messages.emit(
                if (ok) msg(R.string.msg_moved_to_trash, entries.size)
                else msg(R.string.msg_trash_partial_fail)
            )
            refresh()
            FileChangeBus.notify(_ui.value.path)
        }
    }

    fun deletePermanently(entries: List<VfsEntry>) {
        viewModelScope.launch {
            try {
                TransferManager.enqueueDelete(entries) { ok, _ ->
                    viewModelScope.launch {
                        _messages.emit(
                            if (ok) msg(R.string.msg_deleted_permanent, entries.size)
                            else msg(R.string.msg_delete_failed, "")
                        )
                        refresh()
                        FileChangeBus.notify(_ui.value.path)
                    }
                }
            } catch (e: Exception) {
                _messages.emit(msg(R.string.msg_delete_failed, e.message ?: ""))
            }
        }
    }

    // ---------- 书签 / 最近 ----------

    fun toggleBookmark() {
        viewModelScope.launch {
            val path = _ui.value.path
            if (_ui.value.isBookmarked) {
                repo.removeBookmark(path)
                _ui.update { it.copy(isBookmarked = false) }
                _messages.emit(msg(R.string.msg_bookmark_removed))
            } else {
                repo.addBookmark(path.substringAfterLast('/').ifEmpty { path }, path)
                _ui.update { it.copy(isBookmarked = true) }
                _messages.emit(msg(R.string.msg_bookmark_added))
            }
        }
    }

    fun recordRecentFile(path: String) {
        viewModelScope.launch { repo.recordRecent(path) }
    }
}
