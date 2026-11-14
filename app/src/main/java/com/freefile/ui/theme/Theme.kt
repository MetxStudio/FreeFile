package com.freefile.ui.theme

import android.app.Activity
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.freefile.data.settings.AppSettings

/** 根据预设与暗色模式生成颜色方案。 */
@Composable
private fun colorSchemeFor(preset: ThemePreset, darkTheme: Boolean) =
    if (darkTheme) darkColorScheme(
        primary = preset.darkPrimary,
        secondary = preset.darkSecondary,
        tertiary = preset.darkTertiary
    ) else lightColorScheme(
        primary = preset.lightPrimary,
        secondary = preset.lightSecondary,
        tertiary = preset.lightTertiary
    )

/** 将设置中的 darkMode 映射为 AppCompatDelegate 夜间模式常量并应用。 */
private fun applyNightMode(darkMode: String) {
    val mode = when (darkMode) {
        "light" -> AppCompatDelegate.MODE_NIGHT_NO
        "dark" -> AppCompatDelegate.MODE_NIGHT_YES
        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    }
    if (AppCompatDelegate.getDefaultNightMode() != mode) {
        AppCompatDelegate.setDefaultNightMode(mode)
    }
}

@Composable
fun FreeFileTheme(
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val settings by AppSettings.state.collectAsState()

    // 暗色模式设置变化时同步到框架层，确保系统配置与 isSystemInDarkTheme 一致
    LaunchedEffect(settings.darkMode) {
        applyNightMode(settings.darkMode)
    }

    val darkTheme = when (settings.darkMode) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }

    // 动态取色（仅 Android 12+ 且用户开启时优先）
    val useDynamic = settings.themeColor == "dynamic" &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val colorScheme = when {
        useDynamic -> {
            if (darkTheme) dynamicDarkColorScheme(context)
            else dynamicLightColorScheme(context)
        }
        else -> colorSchemeFor(findPreset(settings.themeColor), darkTheme)
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = colorScheme.primary.toArgb()
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = darkTheme
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
