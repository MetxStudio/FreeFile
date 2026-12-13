package com.freefile.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors

private const val WORKSPACE_TAG = "TerminalWorkspace"
private const val MAX_HISTORY = 200
private const val MAX_SNAPSHOT_CHARS = 64 * 1024

private data class SavedTab(
    val id: String,
    val title: String,
    val mode: TerminalManager.Mode,
    val customShell: String?,
    val snapshot: String,
    val history: List<String>
)

private data class SavedWorkspace(val activeId: String?, val tabs: List<SavedTab>)

/** 串行写入，保证较新的快照不会被较旧的后台写入覆盖。 */
private class TerminalSnapshotStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "terminal-snapshot-writer").apply { isDaemon = true }
    }

    fun load(): SavedWorkspace {
        val raw = prefs.getString(KEY_WORKSPACE, null) ?: return SavedWorkspace(null, emptyList())
        return runCatching {
            val root = JSONObject(raw)
            val array = root.optJSONArray("tabs") ?: JSONArray()
            val restored = mutableListOf<SavedTab>()
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val id = item.optString("id")
                if (id.isBlank()) continue
                val mode = runCatching {
                    TerminalManager.Mode.valueOf(item.optString("mode"))
                }.getOrNull() ?: continue
                val historyJson = item.optJSONArray("history") ?: JSONArray()
                val history = buildList {
                    for (historyIndex in 0 until historyJson.length()) {
                        historyJson.optString(historyIndex, null)?.let { value -> add(value) }
                    }
                }
                restored.add(
                    SavedTab(
                        id = id,
                        title = item.optString("title").ifBlank { mode.name },
                        mode = mode,
                        customShell = if (item.isNull("customShell")) null
                        else item.optString("customShell"),
                        snapshot = item.optString("snapshot").takeLast(MAX_SNAPSHOT_CHARS),
                        history = history.takeLast(MAX_HISTORY)
                    )
                )
            }
            SavedWorkspace(root.optString("activeId", null), restored)
        }.getOrElse {
            Log.w(WORKSPACE_TAG, "Ignoring damaged terminal snapshot", it)
            SavedWorkspace(null, emptyList())
        }
    }

    fun save(activeId: String?, tabs: List<SavedTab>) {
        val root = JSONObject()
            .put("version", 1)
            .put("activeId", activeId ?: JSONObject.NULL)
        val array = JSONArray()
        tabs.forEach { tab ->
            array.put(
                JSONObject()
                    .put("id", tab.id)
                    .put("title", tab.title)
                    .put("mode", tab.mode.name)
                    .put("customShell", tab.customShell ?: JSONObject.NULL)
                    .put("snapshot", tab.snapshot.takeLast(MAX_SNAPSHOT_CHARS))
                    .put("history", JSONArray().apply { tab.history.forEach { value -> put(value) } })
            )
        }
        root.put("tabs", array)
        val serialized = root.toString()
        writer.execute {
            runCatching { prefs.edit().putString(KEY_WORKSPACE, serialized).commit() }
                .onFailure { Log.w(WORKSPACE_TAG, "Saving terminal snapshot failed", it) }
        }
    }

    private companion object {
        const val PREFS_NAME = "terminal_w1_snapshots"
        const val KEY_WORKSPACE = "workspace"
    }
}

/** 只记录输入编辑，不解析或打印命令内容。所有公开方法均可在主线程调用。 */
internal class SessionCommandHistory(
    initial: List<String>,
    private val onCommitted: () -> Unit
) {
    private val entries = initial.filter { it.isNotBlank() }.takeLast(MAX_HISTORY).toMutableList()
    private val line = StringBuilder()
    private var cursor = 0
    private var browsingIndex = -1
    private var draftBeforeBrowsing = ""

    @Synchronized
    fun entriesSnapshot(): List<String> = entries.toList()

    @Synchronized
    fun onCodePoint(codePoint: Int, ctrlDown: Boolean = false) {
        val mapped = if (ctrlDown) mapControlCodePoint(codePoint) else codePoint
        when (mapped) {
            10, 13 -> commitLine()
            8, 127 -> backspace()
            1 -> moveCursor(0)
            4 -> deleteAtCursor()
            5 -> moveCursor(line.length)
            11 -> deleteRange(cursor, line.length)
            21 -> deleteRange(0, cursor)
            23 -> deletePreviousWord()
            3 -> clearLine()
            9, 12, 27 -> Unit
            in 32..0x10FFFF -> insert(String(Character.toChars(mapped)))
        }
    }

    @Synchronized
    fun onText(text: String, pasted: Boolean = false) {
        if (pasted) {
            text.codePoints().forEach { codePoint ->
                when (codePoint) {
                    10, 13 -> {
                        if (codePoint == 13 && text.contains("\r\n")) return@forEach
                        commitLine()
                    }
                    9 -> insert("\t")
                    else -> onCodePoint(codePoint)
                }
            }
        } else {
            text.codePoints().forEach { onCodePoint(it) }
        }
    }

    @Synchronized
    fun onKeyDown(keyCode: Int) {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> moveCursor(previousCodePointOffset(cursor))
            KeyEvent.KEYCODE_DPAD_RIGHT -> moveCursor(nextCodePointOffset(cursor))
            KeyEvent.KEYCODE_MOVE_HOME -> moveCursor(0)
            KeyEvent.KEYCODE_MOVE_END -> moveCursor(line.length)
            KeyEvent.KEYCODE_DEL -> backspace()
            KeyEvent.KEYCODE_FORWARD_DEL -> deleteAtCursor()
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> commitLine()
        }
    }

    /** 返回 null 表示无历史可调；返回空字符串表示恢复到进入历史浏览前的空输入。 */
    @Synchronized
    fun recall(direction: Int): String? {
        if (direction < 0) {
            if (entries.isEmpty()) return null
            if (browsingIndex == -1) {
                draftBeforeBrowsing = line.toString()
                browsingIndex = entries.size
            }
            if (browsingIndex > 0) browsingIndex--
            return replaceLine(entries[browsingIndex])
        }
        if (browsingIndex == -1) return null
        return if (browsingIndex < entries.lastIndex) {
            browsingIndex++
            replaceLine(entries[browsingIndex])
        } else {
            browsingIndex = -1
            replaceLine(draftBeforeBrowsing)
        }
    }

    private fun insert(text: String) {
        line.insert(cursor, text)
        cursor += text.length
        browsingIndex = -1
    }

    private fun backspace() {
        if (cursor <= 0) return
        val start = previousCodePointOffset(cursor)
        deleteRange(start, cursor)
    }

    private fun deleteAtCursor() {
        if (cursor >= line.length) return
        deleteRange(cursor, nextCodePointOffset(cursor))
    }

    private fun deletePreviousWord() {
        var start = cursor
        while (start > 0 && line[start - 1].isWhitespace()) start--
        while (start > 0 && !line[start - 1].isWhitespace()) start--
        deleteRange(start, cursor)
    }

    private fun deleteRange(start: Int, end: Int) {
        if (start == end) return
        line.delete(start, end)
        cursor = start
        browsingIndex = -1
    }

    private fun moveCursor(position: Int) {
        cursor = position.coerceIn(0, line.length)
    }

    private fun clearLine() {
        line.clear()
        cursor = 0
        browsingIndex = -1
    }

    private fun replaceLine(value: String): String {
        line.clear()
        line.append(value)
        cursor = line.length
        return value
    }

    private fun commitLine() {
        val command = line.toString()
        if (command.isNotBlank() && entries.lastOrNull() != command) {
            entries.add(command)
            if (entries.size > MAX_HISTORY) entries.removeAt(0)
            onCommitted()
        }
        clearLine()
    }

    private fun previousCodePointOffset(position: Int): Int =
        if (position <= 0) 0 else line.offsetByCodePoints(position, -1)

    private fun nextCodePointOffset(position: Int): Int =
        if (position >= line.length) line.length else line.offsetByCodePoints(position, 1)
}

internal fun mapControlCodePoint(codePoint: Int): Int = when (codePoint) {
    in 'a'.code..'z'.code -> codePoint - 'a'.code + 1
    in 'A'.code..'Z'.code -> codePoint - 'A'.code + 1
    ' '.code, '2'.code -> 0
    '['.code, '3'.code -> 27
    '\\'.code, '4'.code -> 28
    ']'.code, '5'.code -> 29
    '^'.code, '6'.code -> 30
    '_'.code, '7'.code, '/'.code -> 31
    '8'.code -> 127
    else -> codePoint
}

class TerminalTab internal constructor(
    val id: String,
    val mode: TerminalManager.Mode,
    title: String,
    val customShell: String?,
    internal val session: TerminalSession?,
    internal val shizukuBridge: ShizukuTerminalBridge?,
    internal val history: SessionCommandHistory,
    snapshotText: String,
    val restoredSnapshot: Boolean
) {
    var title: String = title
        internal set
    var finished: Boolean = false
        internal set
    internal var snapshotText: String = snapshotText

    val isRunning: Boolean
        get() = !finished && session?.isRunning == true && shizukuBridge?.isRunning != false
}

data class TerminalWorkspaceState(
    val tabs: List<TerminalTab> = emptyList(),
    val activeId: String? = null,
    val revision: Long = 0
)

/**
 * 应用进程级终端工作区。Compose/Activity 只绑定视图，不拥有 PTY，因此切页不会结束 shell。
 */
object TerminalWorkspace {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val tabs = mutableListOf<TerminalTab>()
    private val _state = MutableStateFlow(TerminalWorkspaceState())
    val state: StateFlow<TerminalWorkspaceState> = _state.asStateFlow()

    private lateinit var appContext: Context
    private lateinit var snapshotStore: TerminalSnapshotStore
    private lateinit var settingsStore: TerminalSettingsStore
    private var initialized = false
    private var snapshotSavePosted = false

    val settings: StateFlow<TerminalSettings>
        get() = settingsStore.state

    fun initialize(context: Context) {
        synchronized(lock) {
            if (initialized) return
            appContext = context.applicationContext
            settingsStore = TerminalSettingsStore(appContext)
            snapshotStore = TerminalSnapshotStore(appContext)
            val saved = snapshotStore.load()
            saved.tabs.forEach { savedTab ->
                tabs.add(
                    TerminalTab(
                        id = savedTab.id,
                        mode = savedTab.mode,
                        title = savedTab.title,
                        customShell = savedTab.customShell,
                        session = null,
                        shizukuBridge = null,
                        history = SessionCommandHistory(savedTab.history) {},
                        snapshotText = savedTab.snapshot,
                        restoredSnapshot = true
                    )
                )
            }
            initialized = true
            publish(saved.activeId?.takeIf { id -> tabs.any { it.id == id } } ?: tabs.firstOrNull()?.id)
        }
    }

    fun ensureInitialTab() {
        if (tabs.isEmpty()) createTab(TerminalManager.Mode.NORMAL)
    }

    /** 创建成功并加入列表后才算切换成功；任何启动失败都会清理已分配资源。 */
    fun createTab(
        mode: TerminalManager.Mode,
        customShell: String? = null,
        inheritedHistory: List<String> = emptyList()
    ): TerminalTab {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Terminal sessions must be created on main thread" }
        val id = UUID.randomUUID().toString()
        val history = SessionCommandHistory(inheritedHistory) { scheduleSnapshotSave() }
        val client = TabSessionClient(
            tabId = id,
            onChanged = { onSessionChanged(id) },
            onFinished = { onSessionFinished(id) },
            onCopy = { copyToClipboard(it) },
            onPaste = { pasteFromClipboard(id) }
        )
        val session = TerminalManager.createSession(
            context = appContext,
            mode = mode,
            client = client,
            customShell = customShell
        )
        val bridge = try {
            if (mode == TerminalManager.Mode.SHIZUKU) {
                ShizukuTerminalBridge(
                    onOutput = { bytes -> appendShizukuOutput(id, session, bytes) },
                    onFinished = { onSessionFinished(id) }
                )
            } else null
        } catch (error: Throwable) {
            session.finishIfRunning()
            throw error
        }
        val title = when (mode) {
            TerminalManager.Mode.NORMAL -> "sh"
            TerminalManager.Mode.ROOT -> "root"
            TerminalManager.Mode.SHIZUKU -> "shizuku"
            TerminalManager.Mode.TERMUX -> "bash"
            TerminalManager.Mode.CUSTOM -> customShell?.substringAfterLast('/') ?: "custom"
        }
        val tab = TerminalTab(
            id = id,
            mode = mode,
            title = title,
            customShell = customShell,
            session = session,
            shizukuBridge = bridge,
            history = history,
            snapshotText = "",
            restoredSnapshot = false
        )
        tabs.add(tab)
        TerminalPalettes.apply(session, TerminalPalettes.get(settings.value.paletteId))
        publish(id)
        persistNow()
        return tab
    }

    fun selectTab(id: String) {
        if (tabs.any { it.id == id }) publish(id)
    }

    fun renameTab(id: String, title: String) {
        val tab = findTab(id) ?: return
        if (title.isNotBlank()) tab.title = title.trim()
        publish(_state.value.activeId)
        scheduleSnapshotSave()
    }

    /** 只有用户显式关闭标签才销毁进程。 */
    fun closeTab(id: String): Boolean {
        val index = tabs.indexOfFirst { it.id == id }
        if (index < 0) return tabs.isEmpty()
        val tab = tabs.removeAt(index)
        tab.finished = true
        tab.shizukuBridge?.close()
        tab.session?.finishIfRunning()
        val nextActive = when {
            tabs.isEmpty() -> null
            _state.value.activeId == id -> tabs.getOrElse(index.coerceAtMost(tabs.lastIndex)) { tabs.last() }.id
            else -> _state.value.activeId
        }
        publish(nextActive)
        persistNow()
        return tabs.isEmpty()
    }

    fun writeText(id: String, text: String, trackInput: Boolean = true) {
        val tab = runningTab(id) ?: return
        if (trackInput) tab.history.onText(text)
        if (tab.mode == TerminalManager.Mode.SHIZUKU) {
            tab.shizukuBridge?.write(text)
        } else {
            tab.session?.write(text)
        }
    }

    fun writeCodePoint(id: String, codePoint: Int, ctrlDown: Boolean, altDown: Boolean) {
        val tab = runningTab(id) ?: return
        tab.history.onCodePoint(codePoint, ctrlDown)
        if (tab.mode == TerminalManager.Mode.SHIZUKU) {
            tab.shizukuBridge?.writeCodePoint(codePoint, ctrlDown, altDown)
        }
    }

    fun recordSpecialKey(id: String, keyCode: Int) {
        findTab(id)?.history?.onKeyDown(keyCode)
    }

    fun recallHistory(id: String, direction: Int): Boolean {
        val tab = runningTab(id) ?: return true
        if (tab.session?.getEmulator()?.isAlternateBufferActive == true) return false
        val command = tab.history.recall(direction) ?: return true
        // Ctrl+A + Ctrl+K 清除 readline 整行；不会执行召回的命令。
        writeText(id, "\u0001\u000b", trackInput = false)
        if (command.isNotEmpty()) writeText(id, command, trackInput = false)
        return true
    }

    fun pasteFromClipboard(id: String): Boolean {
        val tab = runningTab(id) ?: return false
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip ?: return false
        if (clip.itemCount == 0) return false
        val text = clip.getItemAt(0).coerceToText(appContext)?.toString().orEmpty()
        if (text.isEmpty()) return false
        tab.history.onText(text, pasted = true)
        if (tab.mode == TerminalManager.Mode.SHIZUKU) {
            tab.shizukuBridge?.write(text)
        } else {
            val emulator = tab.session?.getEmulator()
            if (emulator != null) emulator.paste(text) else tab.session?.write(text)
        }
        return true
    }

    fun copyToClipboard(text: String) {
        if (text.isEmpty()) return
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("terminal", text))
    }

    fun visibleText(id: String, topRow: Int = 0): String {
        val tab = findTab(id) ?: return ""
        val emulator = tab.session?.getEmulator() ?: return tab.snapshotText
        return runCatching {
            emulator.screen.getSelectedText(0, topRow, emulator.mColumns, topRow + emulator.mRows).trim()
        }.getOrDefault("")
    }

    fun updateSettings(transform: (TerminalSettings) -> TerminalSettings) {
        settingsStore.update(transform)
        val palette = TerminalPalettes.get(settings.value.paletteId)
        tabs.forEach { TerminalPalettes.apply(it.session, palette) }
        publish(_state.value.activeId)
    }

    fun resetSettings() {
        settingsStore.reset()
        val palette = TerminalPalettes.get(settings.value.paletteId)
        tabs.forEach { TerminalPalettes.apply(it.session, palette) }
        publish(_state.value.activeId)
    }

    fun persistNow() {
        if (!initialized) return
        mainHandler.removeCallbacks(snapshotSaver)
        snapshotSavePosted = false
        val activeId = _state.value.activeId
        val records = tabs.map { tab ->
            tab.snapshotText = captureSnapshot(tab)
            SavedTab(
                id = tab.id,
                title = tab.title,
                mode = tab.mode,
                customShell = tab.customShell,
                snapshot = tab.snapshotText,
                history = tab.history.entriesSnapshot()
            )
        }
        snapshotStore.save(activeId, records)
    }

    private fun captureSnapshot(tab: TerminalTab): String {
        val emulator = tab.session?.getEmulator() ?: return tab.snapshotText.takeLast(MAX_SNAPSHOT_CHARS)
        return runCatching { emulator.screen.transcriptText.takeLast(MAX_SNAPSHOT_CHARS) }
            .getOrElse { tab.snapshotText.takeLast(MAX_SNAPSHOT_CHARS) }
    }

    private fun appendShizukuOutput(id: String, session: TerminalSession, bytes: ByteArray) {
        runOnMain {
            val tab = findTab(id)
            if (tab == null || tab.session !== session || tab.finished) return@runOnMain
            runCatching { session.getEmulator()?.append(bytes, bytes.size) }
            onSessionChanged(id)
        }
    }

    private fun onSessionChanged(id: String) {
        runOnMain {
            if (findTab(id) == null) return@runOnMain
            publish(_state.value.activeId)
            scheduleSnapshotSave()
        }
    }

    private fun onSessionFinished(id: String) {
        runOnMain {
            val tab = findTab(id) ?: return@runOnMain
            if (tab.finished) return@runOnMain
            tab.finished = true
            // Shizuku 的显示 PTY 与远程管道必须成对关闭，避免任一端退出后遗留进程。
            if (tab.mode == TerminalManager.Mode.SHIZUKU) {
                tab.shizukuBridge?.close()
                tab.session?.finishIfRunning()
            }
            publish(_state.value.activeId)
            persistNow()
        }
    }

    private val snapshotSaver = Runnable {
        snapshotSavePosted = false
        persistNow()
    }

    private fun scheduleSnapshotSave() {
        if (!initialized || Looper.myLooper() != Looper.getMainLooper()) return
        if (snapshotSavePosted) return
        snapshotSavePosted = true
        mainHandler.postDelayed(snapshotSaver, 500L)
    }

    private fun runningTab(id: String): TerminalTab? = findTab(id)?.takeIf { it.isRunning }

    private fun findTab(id: String): TerminalTab? = tabs.firstOrNull { it.id == id }

    private fun publish(activeId: String?) {
        _state.value = TerminalWorkspaceState(
            tabs = tabs.toList(),
            activeId = activeId,
            revision = _state.value.revision + 1
        )
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }
}

private class TabSessionClient(
    private val tabId: String,
    private val onChanged: () -> Unit,
    private val onFinished: (String) -> Unit,
    private val onCopy: (String) -> Unit,
    private val onPaste: () -> Unit
) : TerminalSessionClient {
    override fun onTextChanged(changedSession: TerminalSession?) = onChanged()
    override fun onTitleChanged(changedSession: TerminalSession?) = onChanged()
    override fun onSessionFinished(finishedSession: TerminalSession?) = onFinished(tabId)
    override fun onCopyTextToClipboard(session: TerminalSession?, text: String?) {
        if (!text.isNullOrEmpty()) onCopy(text)
    }
    override fun onPasteTextFromClipboard(session: TerminalSession?) = onPaste()
    override fun onBell(session: TerminalSession?) {}
    override fun onColorsChanged(session: TerminalSession?) = onChanged()
    override fun onTerminalCursorStateChange(visible: Boolean) = onChanged()
    override fun getTerminalCursorStyle(): Int = 0
    override fun logError(tag: String?, msg: String?) { Log.e(tag ?: WORKSPACE_TAG, msg.orEmpty()) }
    override fun logWarn(tag: String?, msg: String?) { Log.w(tag ?: WORKSPACE_TAG, msg.orEmpty()) }
    override fun logInfo(tag: String?, msg: String?) {}
    override fun logDebug(tag: String?, msg: String?) {}
    override fun logVerbose(tag: String?, msg: String?) {}
    override fun logStackTraceWithMessage(tag: String?, msg: String?, e: Exception?) {
        Log.e(tag ?: WORKSPACE_TAG, msg.orEmpty(), e)
    }
    override fun logStackTrace(tag: String?, e: Exception?) {
        Log.e(tag ?: WORKSPACE_TAG, "Terminal session error", e)
    }
}
