package com.freefile.vfs

import com.freefile.shell.SuProvider
import com.freefile.shell.ShizukuProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 权限/引擎模式：用户可手动指定，默认自动。
 * 自动策略：路径用 File 可直达 → Local；不可直达 → Root > Shizuku > 抛错引导授权。
 */
enum class AccessMode { AUTO, ROOT_FIRST, SHIZUKU_FIRST, LOCAL_ONLY }

/**
 * 引擎选择器：统一入口。按路径与当前可用引擎自动选择最优引擎，
 * 并记忆「路径前缀 → 引擎」映射，避免重复探测。
 */
object EngineSelector {

    private val rootEngine by lazy { ShellEngine(SuProvider) }
    private val shizukuEngine by lazy { ShellEngine(ShizukuProvider) }

    /**
     * 缓存：目录路径 → 引擎。同一目录下的条目权限一致，按目录缓存可避免重复探测。
     * 使用 LRU（访问顺序 LinkedHashMap）限制容量，避免长会话无界增长。
     */
    private val engineCache = object : LinkedHashMap<String, FileEngine>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, FileEngine>?) = size > 512
    }

    private val _mode = MutableStateFlow(AccessMode.AUTO)
    val mode: StateFlow<AccessMode> = _mode.asStateFlow()

    fun setMode(m: AccessMode) {
        _mode.value = m
        synchronized(engineCache) { engineCache.clear() }
    }

    /** Root/Shizuku 可用性变化时调用，清空缓存避免固化旧决策。 */
    fun invalidateCache() {
        synchronized(engineCache) { engineCache.clear() }
    }

    /** 按优先级返回当前可用的特权引擎（Root 优先）。 */
    fun availablePrivilegedEngines(): List<FileEngine> {
        val list = mutableListOf<FileEngine>()
        if (rootEngine.isAvailable()) list.add(rootEngine)
        if (shizukuEngine.isAvailable()) list.add(shizukuEngine)
        return list
    }

    fun rootAvailable(): Boolean = rootEngine.isAvailable()
    fun shizukuAvailable(): Boolean = shizukuEngine.isAvailable()

    /** 缓存键：取路径所属目录。根路径与无分隔路径统一归为 "/"。 */
    private fun cacheKey(path: String): String {
        val idx = path.lastIndexOf('/')
        return if (idx <= 0) "/" else path.substring(0, idx)
    }

    /** 为路径选择引擎。 */
    fun select(path: String): FileEngine {
        // 网络位置（Sprint 5）→ RemoteEngine 专门处理
        if (com.freefile.vfs.remote.RemoteEngine.isRemotePath(path)) {
            return com.freefile.vfs.remote.RemoteEngine
        }
        // 压缩包虚拟路径（含 '#'）→ ArchiveEngine 专门处理
        if (ArchiveEngine.isArchivePath(path)) return ArchiveEngine
        val key = cacheKey(path)
        synchronized(engineCache) {
            engineCache[key]?.let { return it }
        }
        val engine = when (_mode.value) {
            AccessMode.LOCAL_ONLY -> LocalEngine
            AccessMode.ROOT_FIRST -> pickPrivileged(rootFirst = true) ?: LocalEngine
            AccessMode.SHIZUKU_FIRST -> pickPrivileged(rootFirst = false) ?: LocalEngine
            AccessMode.AUTO -> {
                if (LocalEngine.canAccess(path)) LocalEngine
                else pickPrivileged(rootFirst = true) ?: LocalEngine
            }
        }
        synchronized(engineCache) { engineCache[key] = engine }
        return engine
    }

    private fun pickPrivileged(rootFirst: Boolean): FileEngine? {
        val engines = if (rootFirst) {
            listOf(rootEngine, shizukuEngine)
        } else {
            listOf(shizukuEngine, rootEngine)
        }
        return engines.firstOrNull { it.isAvailable() }
    }
}
