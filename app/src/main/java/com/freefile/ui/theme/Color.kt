package com.freefile.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * 主题预设：每种主题包含亮/暗两套主色、次色、三级色。
 * seedColor 用于设置页颜色圆点预览。
 */
data class ThemePreset(
    val id: String,
    val seedColor: Color,
    val lightPrimary: Color,
    val lightSecondary: Color,
    val lightTertiary: Color,
    val darkPrimary: Color,
    val darkSecondary: Color,
    val darkTertiary: Color
)

/** 内置主题预设列表。 */
val ThemePresets: List<ThemePreset> = listOf(
    ThemePreset(
        id = "purple",
        seedColor = Color(0xFF6650a4),
        lightPrimary = Color(0xFF6650a4),
        lightSecondary = Color(0xFF625b71),
        lightTertiary = Color(0xFF7D5260),
        darkPrimary = Color(0xFFD0BCFF),
        darkSecondary = Color(0xFFCCC2DC),
        darkTertiary = Color(0xFFEFB8C8)
    ),
    ThemePreset(
        id = "blue",
        seedColor = Color(0xFF1B6FDB),
        lightPrimary = Color(0xFF1B6FDB),
        lightSecondary = Color(0xFF575E71),
        lightTertiary = Color(0xFF715A71),
        darkPrimary = Color(0xFFAAC7FF),
        darkSecondary = Color(0xFFBFC2DC),
        darkTertiary = Color(0xFFDDBADD)
    ),
    ThemePreset(
        id = "green",
        seedColor = Color(0xFF2E7D32),
        lightPrimary = Color(0xFF2E7D32),
        lightSecondary = Color(0xFF55624B),
        lightTertiary = Color(0xFF386569),
        darkPrimary = Color(0xFFB4D9A4),
        darkSecondary = Color(0xFFBFD1B4),
        darkTertiary = Color(0xFFB2E5EA)
    ),
    ThemePreset(
        id = "orange",
        seedColor = Color(0xFFE65100),
        lightPrimary = Color(0xFFE65100),
        lightSecondary = Color(0xFF75584A),
        lightTertiary = Color(0xFF6C5733),
        darkPrimary = Color(0xFFFFB691),
        darkSecondary = Color(0xFFE4BFA9),
        darkTertiary = Color(0xFFF9C77C)
    ),
    ThemePreset(
        id = "red",
        seedColor = Color(0xFFC62828),
        lightPrimary = Color(0xFFC62828),
        lightSecondary = Color(0xFF765553),
        lightTertiary = Color(0xFF70562E),
        darkPrimary = Color(0xFFFFB4AB),
        darkSecondary = Color(0xFFE5BDB7),
        darkTertiary = Color(0xFFFFD9A6)
    ),
    ThemePreset(
        id = "teal",
        seedColor = Color(0xFF00897B),
        lightPrimary = Color(0xFF00897B),
        lightSecondary = Color(0xFF4A635F),
        lightTertiary = Color(0xFF426274),
        darkPrimary = Color(0xFF80DED9),
        darkSecondary = Color(0xFFB2CCC7),
        darkTertiary = Color(0xFFA9C7DD)
    ),
    ThemePreset(
        id = "pink",
        seedColor = Color(0xFFAD1457),
        lightPrimary = Color(0xFFAD1457),
        lightSecondary = Color(0xFF705560),
        lightTertiary = Color(0xFF7C5634),
        darkPrimary = Color(0xFFFFB0C7),
        darkSecondary = Color(0xFFDDBDC7),
        darkTertiary = Color(0xFFFFD6A9)
    ),
    ThemePreset(
        id = "indigo",
        seedColor = Color(0xFF283593),
        lightPrimary = Color(0xFF283593),
        lightSecondary = Color(0xFF595D72),
        lightTertiary = Color(0xFF755168),
        darkPrimary = Color(0xFFBCC3FF),
        darkSecondary = Color(0xFFC1C4DB),
        darkTertiary = Color(0xFFE0B6CB)
    )
)

/** 按 id 查找预设；未找到返回首个（紫色）。 */
fun findPreset(id: String?): ThemePreset =
    ThemePresets.firstOrNull { it.id == id } ?: ThemePresets.first()
