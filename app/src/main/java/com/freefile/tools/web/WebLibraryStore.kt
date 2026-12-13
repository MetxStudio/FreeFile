package com.freefile.tools.web

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class WebBookmark(
    val id: Long,
    val title: String,
    val url: String,
    val createdAt: Long
)

data class WebHistoryEntry(
    val url: String,
    val title: String,
    val visitedAt: Long
)

/** 网页查看器私有书签与历史，避免和文件管理器共享 Room 表。 */
class WebLibraryStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("web_viewer_library", Context.MODE_PRIVATE)
    private val ids = AtomicLong(System.currentTimeMillis())
    private val lock = Any()

    private val _bookmarks = MutableStateFlow(loadBookmarks())
    val bookmarks: StateFlow<List<WebBookmark>> = _bookmarks.asStateFlow()
    private val _history = MutableStateFlow(loadHistory())
    val history: StateFlow<List<WebHistoryEntry>> = _history.asStateFlow()

    fun addBookmark(title: String, url: String): Boolean {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) return false
        synchronized(lock) {
            if (_bookmarks.value.any { it.url == cleanUrl }) return false
            val entry = WebBookmark(
                id = ids.incrementAndGet(),
                title = title.trim().ifBlank { cleanUrl },
                url = cleanUrl,
                createdAt = System.currentTimeMillis()
            )
            _bookmarks.value = (_bookmarks.value + entry).sortedBy { it.createdAt }
            saveBookmarks()
            return true
        }
    }

    fun removeBookmark(id: Long) {
        synchronized(lock) {
            _bookmarks.value = _bookmarks.value.filterNot { it.id == id }
            saveBookmarks()
        }
    }

    fun isBookmarked(url: String): Boolean = _bookmarks.value.any { it.url == url }

    fun recordHistory(url: String, title: String) {
        val cleanUrl = url.trim()
        if (!isRecordable(cleanUrl)) return
        synchronized(lock) {
            val entry = WebHistoryEntry(
                url = cleanUrl,
                title = title.trim().ifBlank { cleanUrl },
                visitedAt = System.currentTimeMillis()
            )
            _history.value = (listOf(entry) + _history.value.filterNot { it.url == cleanUrl })
                .take(MAX_HISTORY)
            saveHistory()
        }
    }

    fun clearHistory() {
        synchronized(lock) {
            _history.value = emptyList()
            prefs.edit().remove(KEY_HISTORY).apply()
        }
    }

    private fun isRecordable(url: String): Boolean =
        url.startsWith("http://") || url.startsWith("https://") || url.startsWith("file://")

    private fun loadBookmarks(): List<WebBookmark> = try {
        val array = JSONArray(prefs.getString(KEY_BOOKMARKS, "[]") ?: "[]")
        buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val url = item.optString("url")
                if (url.isBlank()) continue
                add(
                    WebBookmark(
                        id = item.optLong("id", System.currentTimeMillis() + i),
                        title = item.optString("title", url),
                        url = url,
                        createdAt = item.optLong("createdAt", 0L)
                    )
                )
            }
        }.sortedBy { it.createdAt }
    } catch (_: Exception) {
        emptyList()
    }

    private fun loadHistory(): List<WebHistoryEntry> = try {
        val array = JSONArray(prefs.getString(KEY_HISTORY, "[]") ?: "[]")
        buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val url = item.optString("url")
                if (url.isBlank()) continue
                add(
                    WebHistoryEntry(
                        url = url,
                        title = item.optString("title", url),
                        visitedAt = item.optLong("visitedAt", 0L)
                    )
                )
            }
        }.sortedByDescending { it.visitedAt }.take(MAX_HISTORY)
    } catch (_: Exception) {
        emptyList()
    }

    private fun saveBookmarks() {
        val array = JSONArray()
        _bookmarks.value.forEach { entry ->
            array.put(JSONObject().apply {
                put("id", entry.id)
                put("title", entry.title)
                put("url", entry.url)
                put("createdAt", entry.createdAt)
            })
        }
        prefs.edit().putString(KEY_BOOKMARKS, array.toString()).apply()
    }

    private fun saveHistory() {
        val array = JSONArray()
        _history.value.forEach { entry ->
            array.put(JSONObject().apply {
                put("title", entry.title)
                put("url", entry.url)
                put("visitedAt", entry.visitedAt)
            })
        }
        prefs.edit().putString(KEY_HISTORY, array.toString()).apply()
    }

    private companion object {
        const val KEY_BOOKMARKS = "bookmarks"
        const val KEY_HISTORY = "history"
        const val MAX_HISTORY = 500
    }
}
