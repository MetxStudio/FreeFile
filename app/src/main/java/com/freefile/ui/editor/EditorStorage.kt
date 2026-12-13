package com.freefile.ui.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** 编辑器偏好的轻量持久化（SharedPreferences，同步读写，避免 UI 首帧空档）。 */
class EditorPrefs(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences("editor_prefs", Context.MODE_PRIVATE)

    fun loadSettings(): EditorSettings = EditorSettings(
        lineNumbers = sp.getBoolean("line_numbers", true),
        wordWrap = sp.getBoolean("word_wrap", true),
        fontSize = sp.getInt("font_size", 14),
        tabWidth = sp.getInt("tab_width", 4),
        useTabs = sp.getBoolean("use_tabs", false),
        highlightCurrentLine = sp.getBoolean("highlight_current_line", true),
        highlightBracketPair = sp.getBoolean("highlight_bracket_pair", true),
        showWhitespace = sp.getBoolean("show_whitespace", false),
        showLineBreak = sp.getBoolean("show_line_break", false),
        ligatures = sp.getBoolean("ligatures", false),
        autoSave = sp.getBoolean("auto_save", true),
        undoLimit = sp.getInt("undo_limit", 500),
        clipboardHistory = sp.getBoolean("clipboard_history", true)
    )

    fun saveSettings(s: EditorSettings) {
        sp.edit()
            .putBoolean("line_numbers", s.lineNumbers)
            .putBoolean("word_wrap", s.wordWrap)
            .putInt("font_size", s.fontSize)
            .putInt("tab_width", s.tabWidth)
            .putBoolean("use_tabs", s.useTabs)
            .putBoolean("highlight_current_line", s.highlightCurrentLine)
            .putBoolean("highlight_bracket_pair", s.highlightBracketPair)
            .putBoolean("show_whitespace", s.showWhitespace)
            .putBoolean("show_line_break", s.showLineBreak)
            .putBoolean("ligatures", s.ligatures)
            .putBoolean("auto_save", s.autoSave)
            .putInt("undo_limit", s.undoLimit)
            .putBoolean("clipboard_history", s.clipboardHistory)
            .apply()
    }

    fun saveSession(json: String, activeIndex: Int) {
        sp.edit().putString("session_json", json).putInt("session_active", activeIndex).apply()
    }

    fun loadSessionJson(): String? = sp.getString("session_json", null)

    fun loadSessionActiveIndex(): Int = sp.getInt("session_active", 0)
}

/** 草稿元信息（用于崩溃恢复与跨进程恢复）。 */
data class DraftMeta(
    val name: String,
    val sourceType: String,
    val sourceValue: String,
    val encoding: String,
    val eol: String
)

data class Draft(
    val text: String,
    val savedAt: Long,
    val meta: DraftMeta?
)

/**
 * 未保存草稿存储：每个文档一个 UTF-8 文本文件 + 一个元信息 JSON。
 * 保存成功后立即删除，进程被杀后可据此恢复。
 */
class DraftStore(context: Context) {

    private val dir: File = File(context.applicationContext.filesDir, "editor_drafts").apply { mkdirs() }

    private fun base(key: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun load(key: String): Draft? {
        val b = base(key)
        val textFile = File(dir, "$b.txt")
        if (!textFile.exists()) return null
        val text = runCatching { textFile.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        val metaFile = File(dir, "$b.json")
        val savedAt = if (metaFile.exists()) {
            runCatching { JSONObject(metaFile.readText()).optLong("savedAt") }.getOrDefault(0L)
        } else 0L
        val meta = if (metaFile.exists()) {
            runCatching {
                val o = JSONObject(metaFile.readText())
                DraftMeta(
                    name = o.optString("name"),
                    sourceType = o.optString("sourceType"),
                    sourceValue = o.optString("sourceValue"),
                    encoding = o.optString("encoding"),
                    eol = o.optString("eol")
                )
            }.getOrNull()
        } else null
        return Draft(text, if (savedAt > 0) savedAt else textFile.lastModified(), meta)
    }

    fun save(key: String, text: String, meta: DraftMeta) {
        val b = base(key)
        val textFile = File(dir, "$b.txt")
        val tmp = File(dir, "$b.txt.tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(textFile)) {
            textFile.writeText(text, Charsets.UTF_8)
            tmp.delete()
        }
        val json = JSONObject()
            .put("name", meta.name)
            .put("sourceType", meta.sourceType)
            .put("sourceValue", meta.sourceValue)
            .put("encoding", meta.encoding)
            .put("eol", meta.eol)
            .put("savedAt", System.currentTimeMillis())
        File(dir, "$b.json").writeText(json.toString(), Charsets.UTF_8)
    }

    fun delete(key: String) {
        val b = base(key)
        File(dir, "$b.txt").delete()
        File(dir, "$b.txt.tmp").delete()
        File(dir, "$b.json").delete()
    }
}

/**
 * 剪贴板历史：监听系统剪贴板变化，保留最近条目并支持固定。
 * 仅保留文本，单条上限 100K 字符；关闭记录后不再监听。
 */
object ClipboardHistory {

    data class Entry(
        val id: Long,
        val text: String,
        val pinned: Boolean,
        val time: Long
    )

    private const val MAX_ENTRIES = 100
    private const val MAX_TEXT = 100_000

    val entries = mutableStateListOf<Entry>()

    private var appContext: Context? = null
    private var listener: ClipboardManager.OnPrimaryClipChangedListener? = null
    private var recordEnabled = true
    private var loaded = false
    private var sequence = 0L

    fun start(context: Context, enabled: Boolean) {
        appContext = context.applicationContext
        recordEnabled = enabled
        if (!loaded) {
            load()
            loaded = true
        }
        register()
    }

    fun stop() {
        unregister()
    }

    fun setEnabled(enabled: Boolean) {
        recordEnabled = enabled
        if (enabled) register() else unregister()
    }

    private fun register() {
        val ctx = appContext ?: return
        if (!recordEnabled || listener != null) return
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val l = ClipboardManager.OnPrimaryClipChangedListener { capture(cm) }
        listener = l
        runCatching { cm.addPrimaryClipChangedListener(l) }
    }

    private fun unregister() {
        val ctx = appContext ?: return
        val l = listener ?: return
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        runCatching { cm?.removePrimaryClipChangedListener(l) }
        listener = null
    }

    private fun capture(cm: ClipboardManager) {
        if (!recordEnabled) return
        val text = runCatching {
            val clip: ClipData = cm.primaryClip ?: return
            if (clip.itemCount <= 0) return
            clip.getItemAt(0).coerceToText(appContext)?.toString()
        }.getOrNull()
        if (!text.isNullOrEmpty()) add(text)
    }

    fun add(text: String) {
        val trimmed = if (text.length > MAX_TEXT) text.substring(0, MAX_TEXT) else text
        if (trimmed.isBlank()) return
        if (entries.firstOrNull { !it.pinned }?.text == trimmed) return
        entries.removeAll { it.text == trimmed && !it.pinned }
        entries.add(0, Entry(sequence++, trimmed, false, System.currentTimeMillis()))
        trimUnpinned()
        persist()
    }

    fun remove(entry: Entry) {
        entries.remove(entry)
        persist()
    }

    fun togglePin(entry: Entry) {
        val index = entries.indexOf(entry)
        if (index < 0) return
        entries[index] = entry.copy(pinned = !entry.pinned)
        trimUnpinned()
        persist()
    }

    fun clearUnpinned() {
        entries.removeAll { !it.pinned }
        persist()
    }

    private fun trimUnpinned() {
        var unpinned = entries.count { !it.pinned }
        if (unpinned <= MAX_ENTRIES) return
        for (i in entries.indices.reversed()) {
            if (unpinned <= MAX_ENTRIES) break
            if (!entries[i].pinned) {
                entries.removeAt(i)
                unpinned--
            }
        }
    }

    private fun persist() {
        val ctx = appContext ?: return
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(
                JSONObject()
                    .put("text", e.text)
                    .put("pinned", e.pinned)
                    .put("time", e.time)
            )
        }
        ctx.getSharedPreferences("editor_clipboard", Context.MODE_PRIVATE)
            .edit().putString("entries", arr.toString()).apply()
    }

    private fun load() {
        val ctx = appContext ?: return
        val raw = ctx.getSharedPreferences("editor_clipboard", Context.MODE_PRIVATE)
            .getString("entries", null) ?: return
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return
        entries.clear()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            entries.add(
                Entry(
                    id = sequence++,
                    text = o.optString("text"),
                    pinned = o.optBoolean("pinned"),
                    time = o.optLong("time")
                )
            )
        }
    }
}
