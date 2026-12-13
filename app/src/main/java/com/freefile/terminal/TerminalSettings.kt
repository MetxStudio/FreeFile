package com.freefile.terminal

import android.content.Context
import com.termux.terminal.TerminalSession
import com.termux.terminal.TextStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 可配置的终端快捷键。存储时使用枚举名，避免本地化后丢失设置。 */
enum class TerminalShortcut(val row: Int, val enabledByDefault: Boolean = true) {
    CTRL(1), ALT(1), ESC(1), TAB(1),
    UP(1), DOWN(1), LEFT(1), RIGHT(1),
    HOME(1), END(1), PAGE_UP(1), PAGE_DOWN(1), FN(1),
    CTRL_C(2), CTRL_D(2), CTRL_L(2), CTRL_Z(2), CTRL_R(2),
    PIPE(2), DASH(2), TILDE(2), COPY(2), PASTE(2);

    companion object {
        val defaults: List<TerminalShortcut> = values().filter { it.enabledByDefault }
    }
}

data class TerminalSettings(
    val fontSizeSp: Int = 14,
    val paletteId: String = TerminalPalettes.CLASSIC,
    val shortcutBarVisible: Boolean = true,
    val shortcuts: List<TerminalShortcut> = TerminalShortcut.defaults
)

data class TerminalPalette(
    val id: String,
    val foreground: Int,
    val background: Int,
    val cursor: Int,
    val ansi: IntArray
)

/** 多套完整 ANSI 配色；前景、背景和光标也写入 Termux 的扩展颜色槽。 */
object TerminalPalettes {
    const val CLASSIC = "classic"
    const val LIGHT = "light"
    const val SOLARIZED = "solarized"
    const val GRUVBOX = "gruvbox"

    private fun rgb(value: Int): Int = 0xFF000000.toInt() or value

    val all = listOf(
        TerminalPalette(
            CLASSIC, rgb(0xF2F2F2), rgb(0x000000), rgb(0xFFFFFF),
            intArrayOf(
                rgb(0x000000), rgb(0xCD3131), rgb(0x0DBC79), rgb(0xE5E510),
                rgb(0x2472C8), rgb(0xBC3FBC), rgb(0x11A8CD), rgb(0xE5E5E5),
                rgb(0x666666), rgb(0xF14C4C), rgb(0x23D18B), rgb(0xF5F543),
                rgb(0x3B8EEA), rgb(0xD670D6), rgb(0x29B8DB), rgb(0xFFFFFF)
            )
        ),
        TerminalPalette(
            LIGHT, rgb(0x24292F), rgb(0xFFFFFF), rgb(0x24292F),
            intArrayOf(
                rgb(0x24292F), rgb(0xCF222E), rgb(0x116329), rgb(0x4D2D00),
                rgb(0x0969DA), rgb(0x8250DF), rgb(0x1B7C83), rgb(0x6E7781),
                rgb(0x57606A), rgb(0xA40E26), rgb(0x1A7F37), rgb(0x633C01),
                rgb(0x218BFF), rgb(0xA475F9), rgb(0x3192AA), rgb(0x8C959F)
            )
        ),
        TerminalPalette(
            SOLARIZED, rgb(0x839496), rgb(0x002B36), rgb(0x93A1A1),
            intArrayOf(
                rgb(0x073642), rgb(0xDC322F), rgb(0x859900), rgb(0xB58900),
                rgb(0x268BD2), rgb(0xD33682), rgb(0x2AA198), rgb(0xEEE8D5),
                rgb(0x002B36), rgb(0xCB4B16), rgb(0x586E75), rgb(0x657B83),
                rgb(0x839496), rgb(0x6C71C4), rgb(0x93A1A1), rgb(0xFDF6E3)
            )
        ),
        TerminalPalette(
            GRUVBOX, rgb(0xEBDBB2), rgb(0x282828), rgb(0xEBDBB2),
            intArrayOf(
                rgb(0x282828), rgb(0xCC241D), rgb(0x98971A), rgb(0xD79921),
                rgb(0x458588), rgb(0xB16286), rgb(0x689D6A), rgb(0xA89984),
                rgb(0x928374), rgb(0xFB4934), rgb(0xB8BB26), rgb(0xFABD2F),
                rgb(0x83A598), rgb(0xD3869B), rgb(0x8EC07C), rgb(0xEBDBB2)
            )
        )
    )

    fun get(id: String): TerminalPalette = all.firstOrNull { it.id == id } ?: all.first()

    fun apply(session: TerminalSession?, palette: TerminalPalette) {
        val colors = session?.getEmulator()?.mColors ?: return
        colors.reset()
        palette.ansi.copyInto(colors.mCurrentColors, endIndex = 16)
        colors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND] = palette.foreground
        colors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND] = palette.background
        colors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] = palette.cursor
    }
}

/** SharedPreferences 足以保存少量终端偏好，避免让终端生命周期依赖页面 DataStore。 */
class TerminalSettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<TerminalSettings> = _state.asStateFlow()

    @Synchronized
    fun update(transform: (TerminalSettings) -> TerminalSettings) {
        val value = transform(_state.value).let {
            it.copy(
                fontSizeSp = it.fontSizeSp.coerceIn(8, 32),
                paletteId = TerminalPalettes.get(it.paletteId).id,
                shortcuts = it.shortcuts.distinct()
            )
        }
        _state.value = value
        prefs.edit()
            .putInt(KEY_FONT_SIZE, value.fontSizeSp)
            .putString(KEY_PALETTE, value.paletteId)
            .putBoolean(KEY_BAR_VISIBLE, value.shortcutBarVisible)
            .putString(KEY_SHORTCUTS, value.shortcuts.joinToString(",") { it.name })
            .apply()
    }

    fun reset() {
        update { TerminalSettings() }
    }

    private fun load(): TerminalSettings {
        val shortcuts = prefs.getString(KEY_SHORTCUTS, null)
            ?.split(',')
            ?.mapNotNull { name -> runCatching { TerminalShortcut.valueOf(name) }.getOrNull() }
            ?.distinct()
            ?: TerminalShortcut.defaults
        return TerminalSettings(
            fontSizeSp = prefs.getInt(KEY_FONT_SIZE, 14).coerceIn(8, 32),
            paletteId = TerminalPalettes.get(
                prefs.getString(KEY_PALETTE, TerminalPalettes.CLASSIC) ?: TerminalPalettes.CLASSIC
            ).id,
            shortcutBarVisible = prefs.getBoolean(KEY_BAR_VISIBLE, true),
            shortcuts = shortcuts
        )
    }

    private companion object {
        const val PREFS_NAME = "terminal_w1_settings"
        const val KEY_FONT_SIZE = "font_size"
        const val KEY_PALETTE = "palette"
        const val KEY_BAR_VISIBLE = "shortcut_bar_visible"
        const val KEY_SHORTCUTS = "shortcuts"
    }
}
