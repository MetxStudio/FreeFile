package com.freefile.ui.settings

import android.content.Context
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Handyman
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.ManageSearch
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import com.freefile.BuildConfig
import com.freefile.R
import com.freefile.core.permission.PermissionManager
import com.freefile.core.permission.PermissionMode
import com.freefile.data.settings.AppSettings
import com.freefile.search.IndexState
import com.freefile.search.SearchEngine
import com.freefile.ui.dialogs.UpdateDialog
import com.freefile.ui.theme.ThemePresets
import com.freefile.update.UpdateManager
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

/**
 * 统一设置页（需求 3）：Shizuku 权限、用户偏好、多语言等集中配置。
 * 所有修改写入 AppSettings（DataStore），即时生效。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    permSnapshot: PermissionManager.Snapshot,
    onBack: () -> Unit,
    onMessage: (String) -> Unit,
    onSetMode: (PermissionMode) -> Unit = {},
    onRefresh: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by AppSettings.state.collectAsState()
    val indexState by SearchEngine.indexState.collectAsState()

    var showLangDialog by remember { mutableStateOf(false) }
    var showDepthDialog by remember { mutableStateOf(false) }

    // ---------- 更新相关状态 ----------
    var updateChecking by remember { mutableStateOf(false) }
    var updateResult by remember { mutableStateOf<UpdateManager.CheckResult?>(null) }
    var showUpdateDialog by remember { mutableStateOf(false) }

    // Shizuku 权限请求结果监听（需求 3：设置页内请求 Shizuku 授权）
    val shizukuListener = remember {
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == SHIZUKU_REQUEST_CODE) {
                onMessage(
                    context.getString(
                        if (grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED)
                            R.string.settings_shizuku_granted
                        else R.string.settings_shizuku_not_granted
                    )
                )
                onRefresh()
            }
        }
    }
    DisposableEffect(Unit) {
        Shizuku.addRequestPermissionResultListener(shizukuListener)
        onDispose { Shizuku.removeRequestPermissionResultListener(shizukuListener) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.close)
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
        ) {
            Text(
                stringResource(R.string.settings_applied_immediately),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )

            // ==================== 通用 ====================
            SectionHeader(Icons.Rounded.Tune, stringResource(R.string.settings_general))
            SwitchRow(
                icon = { Icon(Icons.Rounded.Visibility, null, Modifier.size(22.dp)) },
                title = stringResource(R.string.settings_show_hidden),
                subtitle = stringResource(R.string.settings_show_hidden_desc),
                checked = settings.showHidden
            ) { scope.launch { AppSettings.setShowHidden(it) } }
            SwitchRow(
                icon = { Icon(Icons.Rounded.Storage, null, Modifier.size(22.dp)) },
                title = stringResource(R.string.settings_compute_sizes),
                subtitle = stringResource(R.string.settings_compute_sizes_desc),
                checked = settings.computeSizes
            ) { scope.launch { AppSettings.setComputeSizes(it) } }
            SwitchRow(
                icon = { Icon(Icons.Rounded.Image, null, Modifier.size(22.dp)) },
                title = stringResource(R.string.settings_thumbnails),
                subtitle = stringResource(R.string.settings_thumbnails_desc),
                checked = settings.thumbnails
            ) { scope.launch { AppSettings.setThumbnails(it) } }

            SectionDivider()

            // ==================== 外观 ====================
            SectionHeader(Icons.Rounded.Palette, stringResource(R.string.settings_appearance))

            // 深色模式
            Text(
                stringResource(R.string.settings_dark_mode),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ModeChip(stringResource(R.string.settings_dark_mode_system), settings.darkMode == "system") {
                    scope.launch { AppSettings.setDarkMode("system") }
                }
                ModeChip(stringResource(R.string.settings_dark_mode_light), settings.darkMode == "light") {
                    scope.launch { AppSettings.setDarkMode("light") }
                }
                ModeChip(stringResource(R.string.settings_dark_mode_dark), settings.darkMode == "dark") {
                    scope.launch { AppSettings.setDarkMode("dark") }
                }
            }

            // 主题颜色
            Text(
                stringResource(R.string.settings_theme_color),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
            // 动态取色（仅 Android 12+ 可点选）
            val dynamicEnabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ColorDot(
                    color = MaterialTheme.colorScheme.primary,
                    selected = settings.themeColor == "dynamic",
                    enabled = dynamicEnabled,
                    onClick = { scope.launch { AppSettings.setThemeColor("dynamic") } }
                )
                ThemePresets.forEach { preset ->
                    ColorDot(
                        color = preset.seedColor,
                        selected = settings.themeColor == preset.id,
                        enabled = true,
                        onClick = { scope.launch { AppSettings.setThemeColor(preset.id) } }
                    )
                }
            }
            if (settings.themeColor == "dynamic" && !dynamicEnabled) {
                Text(
                    stringResource(R.string.settings_dynamic_color_desc),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                )
            }

            SectionDivider()

            // ==================== 索引缓存 ====================
            SectionHeader(Icons.Rounded.ManageSearch, stringResource(R.string.settings_index))
            SwitchRow(
                icon = { Icon(Icons.Rounded.Handyman, null, Modifier.size(22.dp)) },
                title = stringResource(R.string.settings_index),
                subtitle = stringResource(R.string.settings_index_desc),
                checked = settings.indexEnabled
            ) { enabled ->
                scope.launch {
                    AppSettings.setIndexEnabled(enabled)
                    if (enabled) {
                        onMessage(context.getString(R.string.msg_index_started))
                        SearchEngine.buildIndex(context)
                    } else {
                        SearchEngine.clearIndex(context)
                    }
                }
            }
            val indexText = when (val st = indexState) {
                is IndexState.Building ->
                    context.getString(R.string.search_index_building) + " (${st.scanned})"
                is IndexState.Ready ->
                    context.getString(R.string.search_index_done, st.total)
                else -> ""
            }
            if (indexText.isNotEmpty()) {
                Text(
                    indexText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                )
            }
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(onClick = {
                    scope.launch {
                        onMessage(context.getString(R.string.msg_index_started))
                        SearchEngine.buildIndex(context)
                    }
                }) { Text(stringResource(R.string.search_index_build)) }
            }

            SectionDivider()

            // ==================== 搜索（已隐藏） ====================
            // SectionHeader(Icons.Rounded.Search, stringResource(R.string.settings_search))
            // ClickRow(
            //     icon = { Icon(Icons.Rounded.ManageSearch, null, Modifier.size(22.dp)) },
            //     title = stringResource(R.string.settings_search_depth),
            //     subtitle = if (settings.searchDepth <= 0)
            //         stringResource(R.string.search_depth_only_current)
            //     else stringResource(R.string.search_depth_n, settings.searchDepth),
            //     onClick = { showDepthDialog = true }
            // )
            // SwitchRow(
            //     icon = { Icon(Icons.Rounded.Code, null, Modifier.size(22.dp)) },
            //     title = stringResource(R.string.settings_search_regex),
            //     subtitle = null,
            //     checked = settings.searchRegex
            // ) { scope.launch { AppSettings.setSearchRegex(it) } }
            // SwitchRow(
            //     icon = { Icon(Icons.Rounded.TextFields, null, Modifier.size(22.dp)) },
            //     title = stringResource(R.string.settings_search_exact),
            //     subtitle = null,
            //     checked = settings.searchExact
            // ) { scope.launch { AppSettings.setSearchExact(it) } }

            SectionDivider()

            // ==================== 权限 ====================
            SectionHeader(Icons.Rounded.Shield, stringResource(R.string.settings_permission))

            // 所有文件访问
            ClickRow(
                icon = { Icon(Icons.Rounded.Storage, null, Modifier.size(22.dp)) },
                title = stringResource(R.string.settings_all_files_access),
                subtitle = stringResource(
                    if (permSnapshot.storageGranted) R.string.settings_granted
                    else R.string.settings_not_granted
                ),
                onClick = {
                    runCatching {
                        context.startActivity(PermissionManager.allFilesAccessIntent(context))
                    }
                }
            )

            // 访问模式
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text(
                    stringResource(R.string.drawer_access_mode),
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ModeChip(stringResource(R.string.mode_auto), permSnapshot.mode == PermissionMode.AUTO) {
                        onSetMode(PermissionMode.AUTO)
                    }
                    ModeChip(stringResource(R.string.mode_root), permSnapshot.mode == PermissionMode.ROOT) {
                        onSetMode(PermissionMode.ROOT)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ModeChip(stringResource(R.string.mode_shizuku), permSnapshot.mode == PermissionMode.SHIZUKU) {
                        onSetMode(PermissionMode.SHIZUKU)
                    }
                    ModeChip(stringResource(R.string.mode_local), permSnapshot.mode == PermissionMode.LOCAL_ONLY) {
                        onSetMode(PermissionMode.LOCAL_ONLY)
                    }
                }
                Text(
                    stringResource(R.string.settings_effective_engine, permSnapshot.effectiveEngine),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }

            // Shizuku 授权
            ClickRow(
                icon = { Icon(Icons.Rounded.Shield, null, Modifier.size(22.dp)) },
                title = stringResource(R.string.settings_shizuku),
                subtitle = stringResource(
                    if (permSnapshot.shizukuAvailable) R.string.settings_shizuku_granted
                    else R.string.settings_shizuku_not_granted
                ) + "\n" + stringResource(R.string.settings_shizuku_hint),
                onClick = {
                    try {
                        if (Shizuku.pingBinder()) {
                            Shizuku.requestPermission(SHIZUKU_REQUEST_CODE)
                        } else {
                            onMessage(context.getString(R.string.settings_shizuku_hint))
                        }
                    } catch (e: Exception) {
                        onMessage(context.getString(R.string.settings_shizuku_hint))
                    }
                }
            )

            SectionDivider()

            // ==================== 语言 ====================
            SectionHeader(Icons.Rounded.Language, stringResource(R.string.settings_language))
            ClickRow(
                icon = { Icon(Icons.Rounded.Language, null, Modifier.size(22.dp)) },
                title = stringResource(R.string.settings_language),
                subtitle = currentLanguageLabel(),
                onClick = { showLangDialog = true }
            )

            SectionDivider()

            // ==================== 应用更新 ====================
            SectionHeader(Icons.Rounded.Autorenew, stringResource(R.string.settings_update))
            SwitchRow(
                icon = { Icon(Icons.Rounded.Autorenew, null, Modifier.size(22.dp)) },
                title = stringResource(R.string.settings_auto_check_update),
                subtitle = stringResource(R.string.settings_auto_check_update_desc),
                checked = settings.autoCheckUpdate
            ) { scope.launch { AppSettings.setAutoCheckUpdate(it) } }
            ClickRow(
                icon = { Icon(Icons.Rounded.Refresh, null, Modifier.size(22.dp)) },
                title = stringResource(R.string.settings_check_update),
                subtitle = stringResource(
                    R.string.settings_current_version,
                    BuildConfig.VERSION_NAME,
                    BuildConfig.VERSION_CODE
                ),
                onClick = {
                    if (updateChecking) return@ClickRow
                    updateChecking = true
                    scope.launch {
                        val result = UpdateManager.checkUpdate()
                        updateResult = result
                        updateChecking = false
                        showUpdateDialog = true
                    }
                }
            )
            if (updateChecking) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }

            SectionDivider()

            // ==================== 关于 ====================
            SectionHeader(Icons.Rounded.Info, stringResource(R.string.settings_about))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Settings, null, Modifier.size(22.dp))
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        stringResource(R.string.settings_about_desc),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }

    // ---------- 语言选择对话框（即时生效） ----------
    if (showLangDialog) {
        val tags = listOf(
            "" to stringResource(R.string.settings_lang_system),
            "zh-CN" to stringResource(R.string.settings_lang_zh),
            "en" to stringResource(R.string.settings_lang_en)
        )
        val current = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        AlertDialog(
            onDismissRequest = { showLangDialog = false },
            title = { Text(stringResource(R.string.settings_language)) },
            text = {
                Column {
                    tags.forEach { (tag, label) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    applyLanguage(tag)
                                    showLangDialog = false
                                }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = tag == current ||
                                    (tag.isEmpty() && current.isBlank()),
                                onClick = {
                                    applyLanguage(tag)
                                    showLangDialog = false
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(label)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLangDialog = false }) {
                    Text(stringResource(R.string.close))
                }
            }
        )
    }

    // ---------- 搜索深度选择对话框（即时生效） ----------
    if (showDepthDialog) {
        val depths = listOf(0, 1, 2, 3, 5, 10)
        AlertDialog(
            onDismissRequest = { showDepthDialog = false },
            title = { Text(stringResource(R.string.settings_search_depth)) },
            text = {
                Column {
                    depths.forEach { d ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    scope.launch {
                                        AppSettings.setSearchDepth(d)
                                    }
                                    showDepthDialog = false
                                }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = settings.searchDepth == d,
                                onClick = {
                                    scope.launch { AppSettings.setSearchDepth(d) }
                                    showDepthDialog = false
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (d <= 0) stringResource(R.string.search_depth_only_current)
                                else stringResource(R.string.search_depth_n, d)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showDepthDialog = false }) {
                    Text(stringResource(R.string.close))
                }
            }
        )
    }

    // ---------- 更新对话框（与启动自动检查共用同一组件） ----------
    val result = updateResult
    if (showUpdateDialog && result != null) {
        UpdateDialog(
            result = result,
            onDismiss = {
                showUpdateDialog = false
                updateResult = null
            },
            onNeedPermission = onMessage
        )
    }
}

// ==================== 辅助 ====================

private const val SHIZUKU_REQUEST_CODE = 1201

/** 应用 per-app language（API 33+ 原生；低版本由 AppCompatDelegate 处理，即时生效）。 */
private fun applyLanguage(tag: String) {
    try {
        AppCompatDelegate.setApplicationLocales(
            if (tag.isBlank()) LocaleListCompat.getEmptyLocaleList()
            else LocaleListCompat.forLanguageTags(tag)
        )
    } catch (_: Exception) {
    }
}

@Composable
private fun currentLanguageLabel(): String {
    val locales = AppCompatDelegate.getApplicationLocales()
    return when {
        locales.isEmpty -> stringResource(R.string.settings_lang_system)
        else -> locales.toLanguageTags()
    }
}

@Composable
private fun SectionHeader(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String) {
    Row(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

@Composable
private fun SectionDivider() {
    Divider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
}

@Composable
private fun SwitchRow(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String?,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        icon()
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ClickRow(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String?,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        icon()
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) }
    )
}

/** 主题颜色圆点：选中时外圈带边框与对勾。 */
@Composable
private fun ColorDot(
    color: Color,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val borderColor = if (selected) MaterialTheme.colorScheme.primary
    else MaterialTheme.colorScheme.outlineVariant
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .then(
                if (enabled) Modifier.clickable(onClick = onClick)
                else Modifier
            )
            .background(
                color = color.copy(alpha = if (enabled) 1f else 0.3f),
                shape = CircleShape
            ),
        contentAlignment = Alignment.Center
    ) {
        if (selected) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .border(2.5.dp, borderColor, CircleShape)
            )
        }
    }
}
