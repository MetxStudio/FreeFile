package com.freefile.ui.terminal

import android.view.KeyEvent
import android.view.MotionEvent
import com.freefile.terminal.TerminalManager
import com.freefile.terminal.TerminalPalettes
import com.freefile.terminal.TerminalWorkspace
import com.termux.terminal.KeyHandler
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient

internal enum class ModState { OFF, ONCE, LOCK }

/** 将 Termux 的 IME/实体键事件接入每会话历史，并为 Shizuku 转发真实远程输入。 */
internal class W1TerminalViewClient(
    val tabId: String,
    private val workspace: TerminalWorkspace,
    private val ctrlState: () -> ModState,
    private val altState: () -> ModState,
    private val onModifierUsed: () -> Unit,
    private val onSingleTap: () -> Unit,
    private val onCopyModeChanged: (Boolean) -> Unit
) : TerminalViewClient {
    override fun onScale(scale: Float): Float = 1.0f

    override fun onSingleTapUp(e: MotionEvent?) = onSingleTap()

    override fun shouldBackButtonBeMappedToEscape(): Boolean = false
    override fun shouldEnforceCharBasedInput(): Boolean = false
    override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
    override fun isTerminalViewSelected(): Boolean = true

    override fun copyModeChanged(copyMode: Boolean) = onCopyModeChanged(copyMode)

    override fun onKeyDown(keyCode: Int, event: KeyEvent?, session: TerminalSession?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) return false
        val tab = workspace.state.value.tabs.firstOrNull { it.id == tabId } ?: return false
        if (!tab.isRunning) return true
        if (event?.action == KeyEvent.ACTION_MULTIPLE && keyCode == KeyEvent.KEYCODE_UNKNOWN) {
            event.characters?.let { workspace.writeText(tabId, it) }
            return true
        }
        val hasModifier = event?.isCtrlPressed == true || event?.isAltPressed == true ||
            ctrlState() != ModState.OFF || altState() != ModState.OFF
        if (!hasModifier && (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN)) {
            return workspace.recallHistory(tabId, if (keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1)
        }
        if (tab.mode == TerminalManager.Mode.SHIZUKU) {
            var keyMod = 0
            if (event?.isCtrlPressed == true || ctrlState() != ModState.OFF) keyMod = keyMod or KeyHandler.KEYMOD_CTRL
            if (event?.isAltPressed == true || altState() != ModState.OFF) keyMod = keyMod or KeyHandler.KEYMOD_ALT
            if (event?.isShiftPressed == true) keyMod = keyMod or KeyHandler.KEYMOD_SHIFT
            if (event?.isNumLockOn == true) keyMod = keyMod or KeyHandler.KEYMOD_NUM_LOCK
            val emulator = tab.session?.getEmulator()
            val sequence = if (emulator == null) null else KeyHandler.getCode(
                keyCode, keyMod, emulator.isCursorKeysApplicationMode(), emulator.isKeypadApplicationMode()
            )
            if (sequence != null) {
                workspace.recordSpecialKey(tabId, keyCode)
                workspace.writeText(tabId, sequence, trackInput = false)
                onModifierUsed()
                return true
            }
            return false
        }
        workspace.recordSpecialKey(tabId, keyCode)
        return false
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean = false
    override fun onLongPress(event: MotionEvent?): Boolean = false

    override fun readControlKey(): Boolean = ctrlState() != ModState.OFF
    override fun readAltKey(): Boolean = altState() != ModState.OFF
    override fun readShiftKey(): Boolean = false
    override fun readFnKey(): Boolean = false

    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession?): Boolean {
        val tab = workspace.state.value.tabs.firstOrNull { it.id == tabId } ?: return false
        workspace.writeCodePoint(tabId, codePoint, ctrlDown, readAltKey())
        onModifierUsed()
        return tab.mode == TerminalManager.Mode.SHIZUKU
    }

    override fun onEmulatorSet() {
        val tab = workspace.state.value.tabs.firstOrNull { it.id == tabId } ?: return
        TerminalPalettes.apply(tab.session, TerminalPalettes.get(workspace.settings.value.paletteId))
    }

    override fun logError(tag: String?, message: String?) {}
    override fun logWarn(tag: String?, message: String?) {}
    override fun logInfo(tag: String?, message: String?) {}
    override fun logDebug(tag: String?, message: String?) {}
    override fun logVerbose(tag: String?, message: String?) {}
    override fun logStackTraceWithMessage(tag: String?, message: String?, e: java.lang.Exception?) {}
    override fun logStackTrace(tag: String?, e: java.lang.Exception?) {}
}
