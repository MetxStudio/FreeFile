package com.freefile.ui.terminal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.freefile.R
import com.freefile.terminal.TerminalManager
import com.freefile.terminal.TerminalPalettes
import com.freefile.terminal.TerminalShortcut
import com.freefile.terminal.TerminalWorkspace
import kotlin.math.roundToInt

@Composable
internal fun TerminalSettingsDialog(
    workspace: TerminalWorkspace,
    onDismiss: () -> Unit
) {
    val settings by workspace.settings.collectAsState()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.terminal_w1_settings)) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    stringResource(R.string.terminal_w1_font_size, settings.fontSizeSp),
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = settings.fontSizeSp.toFloat(),
                    onValueChange = { value ->
                        workspace.updateSettings { it.copy(fontSizeSp = value.roundToInt()) }
                    },
                    valueRange = 8f..32f,
                    steps = 23
                )

                Text(
                    stringResource(R.string.terminal_w1_palette),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
                )
                TerminalPalettes.all.forEach { palette ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                workspace.updateSettings { it.copy(paletteId = palette.id) }
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = settings.paletteId == palette.id,
                            onClick = { workspace.updateSettings { it.copy(paletteId = palette.id) } }
                        )
                        Spacer(Modifier.width(4.dp))
                        Row(
                            modifier = Modifier
                                .size(24.dp)
                                .background(Color(palette.background), CircleShape)
                                .padding(6.dp)
                        ) {
                            Spacer(
                                Modifier
                                    .fillMaxWidth()
                                    .height(12.dp)
                                    .background(Color(palette.foreground), CircleShape)
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(paletteLabel(palette.id)))
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.terminal_w1_shortcut_bar))
                        Text(
                            stringResource(R.string.terminal_w1_shortcut_bar_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.shortcutBarVisible,
                        onCheckedChange = { visible ->
                            workspace.updateSettings { it.copy(shortcutBarVisible = visible) }
                        }
                    )
                }
                Text(
                    stringResource(R.string.terminal_w1_shortcut_keys),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(vertical = 6.dp)
                )
                TerminalShortcut.values().forEach { shortcut ->
                    val checked = settings.shortcuts.contains(shortcut)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                workspace.updateSettings { current ->
                                    val keys = if (checked) current.shortcuts - shortcut
                                    else current.shortcuts + shortcut
                                    current.copy(shortcuts = keys)
                                }
                            }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { enabled ->
                                workspace.updateSettings { current ->
                                    current.copy(
                                        shortcuts = if (enabled) current.shortcuts + shortcut
                                        else current.shortcuts - shortcut
                                    )
                                }
                            }
                        )
                        Text(shortcutLabel(shortcut))
                    }
                }
                Text(
                    stringResource(R.string.terminal_w1_process_restore_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp)
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        },
        dismissButton = {
            TextButton(onClick = { workspace.resetSettings() }) {
                Text(stringResource(R.string.terminal_w1_reset_defaults))
            }
        }
    )
}

@Composable
internal fun ExecutionIdentityDialog(
    currentMode: TerminalManager.Mode?,
    busy: Boolean,
    onSelect: (TerminalManager.Mode) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.terminal_w1_identity_title)) },
        text = {
            Column {
                if (currentMode != null) {
                    Text(
                        stringResource(R.string.terminal_w1_current_identity, identityLabel(currentMode)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    stringResource(R.string.terminal_w1_identity_description),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
                IdentityButton(
                    label = stringResource(R.string.terminal_w1_identity_normal),
                    detail = "/system/bin/sh",
                    enabled = !busy,
                    onClick = { onSelect(TerminalManager.Mode.NORMAL) }
                )
                IdentityButton(
                    label = stringResource(R.string.terminal_w1_identity_root),
                    detail = "su",
                    enabled = !busy,
                    onClick = { onSelect(TerminalManager.Mode.ROOT) }
                )
                IdentityButton(
                    label = stringResource(R.string.terminal_w1_identity_shizuku),
                    detail = stringResource(R.string.terminal_w1_shizuku_pipe_note),
                    enabled = !busy,
                    onClick = { onSelect(TerminalManager.Mode.SHIZUKU) }
                )
                if (busy) {
                    Text(
                        stringResource(R.string.terminal_w1_identity_checking),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
private fun IdentityButton(
    label: String,
    detail: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun identityLabel(mode: TerminalManager.Mode): String = when (mode) {
    TerminalManager.Mode.NORMAL -> stringResource(R.string.terminal_w1_identity_normal)
    TerminalManager.Mode.ROOT -> stringResource(R.string.terminal_w1_identity_root)
    TerminalManager.Mode.SHIZUKU -> stringResource(R.string.terminal_w1_identity_shizuku)
    TerminalManager.Mode.TERMUX -> stringResource(R.string.terminal_mode_termux)
    TerminalManager.Mode.CUSTOM -> stringResource(R.string.terminal_custom_open)
}

private fun paletteLabel(id: String): Int = when (id) {
    TerminalPalettes.LIGHT -> R.string.terminal_w1_palette_light
    TerminalPalettes.SOLARIZED -> R.string.terminal_w1_palette_solarized
    TerminalPalettes.GRUVBOX -> R.string.terminal_w1_palette_gruvbox
    else -> R.string.terminal_w1_palette_classic
}

internal fun shortcutLabel(shortcut: TerminalShortcut): String = when (shortcut) {
    TerminalShortcut.CTRL -> "Ctrl"
    TerminalShortcut.ALT -> "Alt"
    TerminalShortcut.ESC -> "Esc"
    TerminalShortcut.TAB -> "Tab"
    TerminalShortcut.UP -> "↑"
    TerminalShortcut.DOWN -> "↓"
    TerminalShortcut.LEFT -> "←"
    TerminalShortcut.RIGHT -> "→"
    TerminalShortcut.HOME -> "Home"
    TerminalShortcut.END -> "End"
    TerminalShortcut.PAGE_UP -> "PgUp"
    TerminalShortcut.PAGE_DOWN -> "PgDn"
    TerminalShortcut.FN -> "Fn"
    TerminalShortcut.CTRL_C -> "C-c"
    TerminalShortcut.CTRL_D -> "C-d"
    TerminalShortcut.CTRL_L -> "C-l"
    TerminalShortcut.CTRL_Z -> "C-z"
    TerminalShortcut.CTRL_R -> "C-r"
    TerminalShortcut.PIPE -> "|"
    TerminalShortcut.DASH -> "-"
    TerminalShortcut.TILDE -> "~"
    TerminalShortcut.COPY -> "Copy"
    TerminalShortcut.PASTE -> "Paste"
}
