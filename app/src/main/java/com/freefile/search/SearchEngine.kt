package com.freefile.search

import android.content.Context
import com.freefile.data.db.FreeFileDatabase
import com.freefile.data.db.SearchIndexEntry
import com.freefile.vfs.EngineSelector
import com.freefile.vfs.FileEngine
import com.freefile.vfs.VfsEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.ArrayDeque

/**
 * 搜索选项。
 *
 * 基础：
 *  - [searchDepth] 搜索深度：0 = 仅当前目录；-1 = 无限递归；N(>0) = 最多递归 N 层。
 *  - [regex] 文件名按正则解析；否则按通配符 / 子串解析：
 *      · 含 `*` 或 `?` → 通配符整串匹配（`*` 任意长度，`?` 单字符）
 *      · 不含通配符 → 文件名包含关键词（子串匹配）
 *  - [exactName] 完全匹配：文件名必须整体等于查询（正则时为整串匹配）。
 *  - [caseSensitive] 区分大小写。
 *  - [searchInResults] 在已显示的搜索结果中继续收窄（仅当列表已处于搜索模式时生效）。
 *  - [advanced] 是否启用高级搜索（AND 关系：文件名 + 大小 + 时间 + 内容）。
 *
 * 高级（仅当 [advanced]=true 时生效）：
 *  - [sizeOp] / [sizeBytes] 按文件大小过滤。
 *  - [timeFrom] / [timeTo] 按修改时间过滤（0 表示不限）。
 *  - [contentPattern] 文件内容包含（文本）；为空跳过内容检查。
 *  - [useIndex] 高级搜索时是否优先使用索引（索引未就绪自动回退实时）。
 */
data class SearchOptions(
    val searchDepth: Int = -1,
    val advanced: Boolean = false,
    val regex: Boolean = false,
    val caseSensitive: Boolean = false,
    val exactName: Boolean = false,
    val searchInResults: Boolean = false,
    val sizeOp: SizeOp = SizeOp.NONE,
    val sizeBytes: Long = 0,
    val timeFrom: Long = 0,
    val timeTo: Long = 0,
    val contentPattern: String = "",
    val useIndex: Boolean = false
) {
    /** 是否递归子目录（深度 != 0）。 */
    val searchSubDirs: Boolean get() = searchDepth != 0
}

/** 文件大小比较操作符。 */
enum class SizeOp { NONE, GE, LE, GT, LT, EQ }

/** 索引状态。 */
sealed class IndexState {
    object Idle : IndexState()
    data class Building(val scanned: Int) : IndexState()
    data class Ready(val total: Int) : IndexState()
}

/**
 * 预编译文件名匹配器：一次编译，整个搜索过程复用。
 * 避免在递归遍历中对每个文件名重复构造正则（大目录下性能差异明显）。
 */
class NameMatcher internal constructor(private val test: (String) -> Boolean) {
    /** 文件名是否命中；内部异常一律视为不命中（如非法正则）。 */
    fun matches(name: String): Boolean = try {
        test(name)
    } catch (_: Exception) {
        false
    }
}

/**
 * 搜索引擎：
 * - 实时模式：按 [SearchOptions.searchDepth] 控制递归深度遍历目录
 * - 索引模式：后台全量扫描入 Room，搜索时查库（秒出）
 *
 * 高级搜索条件之间为 AND 关系。
 */
object SearchEngine {

    private val _indexState = MutableStateFlow<IndexState>(IndexState.Idle)
    val indexState: StateFlow<IndexState> = _indexState.asStateFlow()

    /**
     * 启动时从数据库恢复索引就绪状态：若 Room 中已有索引数据，则直接标记为 Ready，
     * 避免应用重启后索引仍显示"未就绪"而要求用户重新构建。
     */
    suspend fun restoreIndexState(context: Context) = withContext(Dispatchers.IO) {
        val count = FreeFileDatabase.get(context).searchIndexDao().count()
        _indexState.value = if (count > 0) IndexState.Ready(count) else IndexState.Idle
    }

    /**
     * 文件名匹配。
     *
     * 规则（三者互斥，优先正则）：
     *  1. [SearchOptions.regex] 为 true：查询串按正则解析，默认"包含"匹配，
     *     [SearchOptions.exactName]=true 时要求整串匹配。
     *  2. 查询串含 `*` / `?`：按通配符整串匹配（`*` 任意长度，`?` 单字符），
     *     其余正则特殊字符会被转义，因此 `[ ] ( ) + .` 等均按字面量处理。
     *  3. 普通关键词：按子串"包含"匹配（默认忽略大小写）。
     *
     * 正则非法时返回 false（调用方应先用 [compileMatcher] 校验并提示用户）。
     */
    fun matches(name: String, query: String, opts: SearchOptions): Boolean =
        compileMatcher(query, opts)?.matches(name) ?: false

    /**
     * 预编译匹配器；正则非法时返回 null。
     * 大目录搜索请在循环外调用一次，避免逐条编译正则。
     */
    fun compileMatcher(query: String, opts: SearchOptions): NameMatcher? {
        if (query.isEmpty()) return NameMatcher { true }
        return try {
            when {
                opts.regex -> {
                    val r = if (opts.caseSensitive) Regex(query)
                    else Regex(query, RegexOption.IGNORE_CASE)
                    if (opts.exactName) NameMatcher { name -> r.matches(name) }
                    else NameMatcher { name -> r.containsMatchIn(name) }
                }
                opts.exactName ->
                    NameMatcher { name -> name.equals(query, ignoreCase = !opts.caseSensitive) }
                query.contains('*') || query.contains('?') -> {
                    val pattern = wildcardToRegex(query)
                    val r = if (opts.caseSensitive) Regex(pattern)
                    else Regex(pattern, RegexOption.IGNORE_CASE)
                    NameMatcher { name -> r.matches(name) }
                }
                else ->
                    NameMatcher { name -> name.contains(query, ignoreCase = !opts.caseSensitive) }
            }
        } catch (_: Exception) {
            null
        }
    }

    /** 查询串是否可解析（正则需要能编译）。 */
    fun isValidQuery(query: String, opts: SearchOptions): Boolean =
        compileMatcher(query, opts) != null

    /**
     * 通配符转等价正则：
     * `*` → `.*`，`?` → `.`，其余正则特殊字符全部转义后整串匹配。
     */
    private fun wildcardToRegex(pattern: String): String {
        val sb = StringBuilder("^")
        for (c in pattern) {
            when (c) {
                '*' -> sb.append(".*")
                '?' -> sb.append(".")
                in "\\^$.|+(){}[]" -> sb.append("\\").append(c)
                else -> sb.append(c)
            }
        }
        sb.append('$')
        return sb.toString()
    }

    /** 预编译内容搜索正则（仅高级 + 正则 + 内容非空时返回；非法返回 null）。 */
    fun compileContentRegex(opts: SearchOptions): Regex? {
        if (!opts.advanced || opts.contentPattern.isBlank() || !opts.regex) return null
        return try {
            if (opts.caseSensitive) Regex(opts.contentPattern)
            else Regex(opts.contentPattern, RegexOption.IGNORE_CASE)
        } catch (_: Exception) {
            null
        }
    }

    /** 内容搜索正则是否非法（用于界面提示）。 */
    fun isContentPatternInvalid(opts: SearchOptions): Boolean =
        opts.advanced && opts.contentPattern.isNotBlank() && opts.regex &&
            compileContentRegex(opts) == null

    // ==================== 高级条件过滤（共享，避免重复实现） ====================

    /**
     * 大小 / 时间条件过滤（不含文件名与内容）。
     * 实时搜索、索引搜索与"在结果中搜索"共用，避免逻辑分叉。
     */
    fun passesMetaFilter(entry: VfsEntry, opts: SearchOptions): Boolean {
        if (!opts.advanced) return true
        if (opts.sizeOp != SizeOp.NONE && !entry.isDirectory) {
            val sz = entry.size
            val ok = when (opts.sizeOp) {
                SizeOp.GE -> sz >= opts.sizeBytes
                SizeOp.LE -> sz <= opts.sizeBytes
                SizeOp.GT -> sz > opts.sizeBytes
                SizeOp.LT -> sz < opts.sizeBytes
                SizeOp.EQ -> sz == opts.sizeBytes
                SizeOp.NONE -> true
            }
            if (!ok) return false
        }
        if (opts.timeFrom > 0 && entry.lastModified < opts.timeFrom) return false
        if (opts.timeTo > 0 && entry.lastModified > opts.timeTo) return false
        return true
    }

    /** 是否需要读取文件内容参与匹配。 */
    private fun needsContent(opts: SearchOptions): Boolean =
        opts.advanced && opts.contentPattern.isNotBlank()

    /**
     * 综合条目匹配（AND 关系）：文件名 + 大小 + 修改时间 + 内容。
     * 高级搜索关闭时仅匹配文件名。
     */
    suspend fun entryMatches(
        engine: FileEngine,
        entry: VfsEntry,
        query: String,
        opts: SearchOptions
    ): Boolean = entryMatches(
        entry = entry,
        matcher = compileMatcher(query, opts),
        opts = opts,
        contentRegex = compileContentRegex(opts),
        engine = engine
    )

    /**
     * 综合条目匹配（预编译版本）：[matcher] / [contentRegex] 在循环外编译一次即可。
     * [engine] 为空时按条目路径自动选择引擎（仅在需要读内容时使用）。
     */
    suspend fun entryMatches(
        entry: VfsEntry,
        matcher: NameMatcher?,
        opts: SearchOptions,
        contentRegex: Regex? = null,
        engine: FileEngine? = null
    ): Boolean {
        if (matcher != null && !matcher.matches(entry.name)) return false
        if (!passesMetaFilter(entry, opts)) return false
        if (!needsContent(opts) || entry.isDirectory) return true

        // 内容搜索：流式读取至多 4MB，避免大文件一次性读入导致 OOM
        val hasContent = try {
            val eng = engine ?: EngineSelector.select(entry.path)
            eng.openInputStream(entry.path).use { input ->
                val text = readTextLimited(input, CONTENT_READ_LIMIT)
                when {
                    // 正则模式下必须有可用的预编译正则（非法时不命中）
                    opts.regex -> contentRegex?.containsMatchIn(text) ?: false
                    else -> text.contains(opts.contentPattern, ignoreCase = !opts.caseSensitive)
                }
            }
        } catch (_: Exception) {
            false
        }
        return hasContent
    }

    /** 从输入流读取至多 [limit] 字节并按 UTF-8 解码。 */
    private fun readTextLimited(input: java.io.InputStream, limit: Int): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var remaining = limit
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size, remaining))
            if (n <= 0) break
            out.write(buf, 0, n)
            remaining -= n
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    // ==================== 实时搜索 ====================

    /**
     * 实时递归搜索：从 root 开始按 BFS 遍历。
     * [SearchOptions.searchDepth] 控制递归深度：
     *   0  → 仅当前目录（不进子目录）
     *   -1 → 无限递归
     *   N  → 最多 N 层
     * 上限 1000 条结果 + 200000 节点访问兜底，防止卡顿。
     *
     * [onProgress] 每扫描约 100 个节点回调一次（已找到数量），用于界面进度提示。
     */
    suspend fun searchLive(
        root: String,
        query: String,
        opts: SearchOptions,
        isCancelled: () -> Boolean = { false },
        onProgress: (found: Int, scanned: Int) -> Unit = { _, _ -> }
    ): List<VfsEntry> = withContext(Dispatchers.IO) {
        val matcher = compileMatcher(query, opts) ?: return@withContext emptyList()
        val contentRegex = compileContentRegex(opts)
        val results = ArrayList<VfsEntry>()
        val engine = EngineSelector.select(root)
        data class Node(val path: String, val level: Int)
        val queue = ArrayDeque<Node>()
        queue.add(Node(root, 0))
        var visited = 0
        var lastReported = 0
        val unlimited = opts.searchDepth < 0
        while (queue.isNotEmpty() && results.size < 1000 && !isCancelled()) {
            val node = queue.poll()
            if (++visited > 200000) break
            val children = try { engine.list(node.path) } catch (_: Exception) { continue }
            for (c in children) {
                if (entryMatches(c, matcher, opts, contentRegex, engine)) results.add(c)
                // 深度控制：下一层 level+1 必须 <= searchDepth（无限时跳过判断）
                if (c.isDirectory && (unlimited || node.level + 1 <= opts.searchDepth)) {
                    queue.add(Node(c.path, node.level + 1))
                }
            }
            if (visited - lastReported >= 100) {
                lastReported = visited
                onProgress(results.size, visited)
            }
        }
        onProgress(results.size, visited)
        results
    }

    // ==================== 索引搜索 ====================

    /**
     * 索引搜索：查库后内存过滤（文件名 + 大小 + 时间）。
     * 内容搜索无法走索引，调用方应在高级 + 内容模式下回退到 [searchLive]。
     *
     * @param root 限定搜索范围（包含该目录及其子目录）；为空表示不限。
     *             索引覆盖整个存储空间，不限定会与"搜索子目录"语义不一致。
     */
    suspend fun searchIndexed(
        context: Context,
        query: String,
        opts: SearchOptions,
        root: String? = null
    ): List<VfsEntry> = withContext(Dispatchers.IO) {
        val matcher = compileMatcher(query, opts) ?: return@withContext emptyList()
        val dao = FreeFileDatabase.get(context).searchIndexDao()
        // LIKE 子查询只适用于"普通关键词"；正则 / 完全匹配 / 通配符 / 含 LIKE 元字符时取全量内存匹配
        val likeUnsafe = query.any { it == '*' || it == '?' || it == '%' || it == '_' }
        val rows: List<SearchIndexEntry> =
            if (opts.regex || opts.exactName || likeUnsafe) dao.loadAll()
            else dao.searchFuzzy(query)
        val scope = root?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        rows.filter { matcher.matches(it.name) }
            .map {
                VfsEntry(
                    path = it.path,
                    name = it.name,
                    isDirectory = it.isDirectory,
                    size = it.size,
                    lastModified = it.lastModified,
                    isHidden = it.name.startsWith(".")
                )
            }
            .filter { entry ->
                scope == null || entry.path == scope || entry.path.startsWith("$scope/")
            }
            .filter { entry -> passesMetaFilter(entry, opts) }
    }

    // ==================== 索引构建 ====================

    /** 内容搜索单文件最大读取字节数（流式读取，避免 OOM）。 */
    private const val CONTENT_READ_LIMIT = 4 * 1024 * 1024

    private const val INDEX_MAX_ITEMS = 500_000
    private const val INDEX_MAX_DEPTH = 20
    private const val INDEX_BATCH_SIZE = 500
    /** 索引状态更新频率（每扫描 N 条更新一次，避免每文件触发状态流）。 */
    private const val INDEX_STATE_INTERVAL = 100

    /**
     * 后台构建索引：全量扫描内部存储主根目录，清空重建。
     * 使用 java.io.File 直接扫描（本地索引无需走 VFS shell 开销）。
     * 状态更新按 [INDEX_STATE_INTERVAL] 批量推送，避免 50 万次状态流刷新。
     */
    suspend fun buildIndex(context: Context) = withContext(Dispatchers.IO) {
        _indexState.value = IndexState.Building(0)
        val dao = FreeFileDatabase.get(context).searchIndexDao()
        dao.clear()
        var total = 0
        var lastReported = 0
        val batch = ArrayList<SearchIndexEntry>(INDEX_BATCH_SIZE)
        suspend fun flush() {
            if (batch.isEmpty()) return
            dao.insertAll(ArrayList(batch))
            batch.clear()
        }
        suspend fun walk(dir: File, level: Int) {
            if (total >= INDEX_MAX_ITEMS || level > INDEX_MAX_DEPTH) return
            val files = try { dir.listFiles() } catch (_: Exception) { return } ?: return
            for (f in files) {
                if (total >= INDEX_MAX_ITEMS) return
                batch.add(
                    SearchIndexEntry(
                        path = f.absolutePath,
                        name = f.name,
                        parent = dir.absolutePath,
                        size = if (f.isFile) f.length() else 0,
                        lastModified = f.lastModified(),
                        isDirectory = f.isDirectory
                    )
                )
                total++
                if (batch.size >= INDEX_BATCH_SIZE) flush()
                if (total - lastReported >= INDEX_STATE_INTERVAL) {
                    lastReported = total
                    _indexState.value = IndexState.Building(total)
                }
                if (f.isDirectory) walk(f, level + 1)
            }
        }
        for (root in listOf(
            File("/storage/emulated/0"),
            File("/sdcard").takeIf { it.exists() && it.absolutePath != "/storage/emulated/0" }
        ).filterNotNull().distinctBy { it.absolutePath }) {
            walk(root, 0)
        }
        flush()
        _indexState.value = IndexState.Ready(total)
    }

    /** 清空索引（设置页关闭索引缓存开关时调用）。 */
    suspend fun clearIndex(context: Context) = withContext(Dispatchers.IO) {
        FreeFileDatabase.get(context).searchIndexDao().clear()
        _indexState.value = IndexState.Idle
    }
}
