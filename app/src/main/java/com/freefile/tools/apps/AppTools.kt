package com.freefile.tools.apps

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import com.freefile.shell.SuProvider
import com.freefile.shell.ShizukuProvider
import com.freefile.shell.withSession
import com.freefile.tools.ToolGroup
import com.freefile.tools.host.ToolDef
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.BusyRow
import com.freefile.tools.kit.EmptyHint
import com.freefile.tools.kit.OptionRow
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.SectionCard
import com.freefile.tools.kit.StatusBanner
import com.freefile.tools.kit.ToolButton
import com.freefile.tools.kit.ToolHint
import com.freefile.tools.kit.ToolInfoRow
import com.freefile.tools.kit.ToolIo
import com.freefile.tools.kit.ToolPage
import com.freefile.tools.kit.ToolSmallButton
import com.freefile.tools.kit.ToolTextField
import com.freefile.vfs.EngineSelector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * C10 应用与进程能力（F85 应用管理、F86 应用详情、F89 进程管理、F64 APK 安装）。
 * 普通操作走 PackageManager / ActivityManager；需要系统权限的操作降级到 Root 或 Shizuku。
 */
val appTools: List<ToolDef> = listOf(
    ToolDef(
        id = "app_manager",
        name = "应用管理",
        description = "查看、启动、禁用、卸载应用并提取 APK",
        group = ToolGroup.DEVICE,
        icon = Icons.Rounded.Apps
    ) { AppManagerPage(it) },
    ToolDef(
        id = "process_manager",
        name = "进程管理",
        description = "查看运行中的进程与内存占用，结束进程",
        group = ToolGroup.DEVICE,
        icon = Icons.Rounded.Memory
    ) { ProcessManagerPage(it) },
    ToolDef(
        id = "apk_installer",
        name = "APK 安装",
        description = "系统安装器或 Shizuku/Root 静默安装 APK/APKS",
        group = ToolGroup.DEVICE,
        icon = Icons.Rounded.InstallMobile
    ) { ApkInstallerPage(it) }
)

// ---------------------------------------------------------------- 应用管理

private data class AppItem(
    val packageName: String,
    val label: String,
    val system: Boolean,
    val enabled: Boolean,
    val size: Long,
    val updateTime: Long,
    val versionName: String
)

private suspend fun loadApps(context: Context): List<AppItem> = withContext(Dispatchers.IO) {
    val pm = context.packageManager
    @Suppress("DEPRECATION")
    val packages = pm.getInstalledPackages(0)
    packages.mapNotNull { pi ->
        val ai = pi.applicationInfo ?: return@mapNotNull null
        val state = runCatching { pm.getApplicationEnabledSetting(pi.packageName) }
            .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        val enabled = ai.enabled &&
            state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED &&
            state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
        val size = runCatching {
            var total = File(ai.sourceDir).length()
            ai.splitSourceDirs?.forEach { split -> total += File(split).length() }
            total
        }.getOrDefault(0L)
        AppItem(
            packageName = pi.packageName,
            label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(pi.packageName),
            system = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
            enabled = enabled,
            size = size,
            updateTime = pi.lastUpdateTime,
            versionName = pi.versionName ?: ai.loadLabel(pm).toString()
        )
    }.sortedBy { it.label.lowercase(Locale.getDefault()) }
}

@Composable
private fun AppManagerPage(session: ToolSession) {
    val context = session.activity
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf<List<AppItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var reload by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var source by remember { mutableStateOf("全部") }
    var sort by remember { mutableStateOf("名称") }
    var expanded by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var busyText by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(reload) {
        loading = true
        apps = loadApps(context)
        loading = false
    }

    val filtered = apps.filter { app ->
        val matchSource = when (source) {
            "用户" -> !app.system
            "系统" -> app.system
            else -> true
        }
        matchSource && (query.isBlank() ||
            app.label.contains(query, true) || app.packageName.contains(query, true))
    }.let { list ->
        when (sort) {
            "大小" -> list.sortedByDescending { it.size }
            "更新时间" -> list.sortedByDescending { it.updateTime }
            else -> list.sortedBy { it.label.lowercase(Locale.getDefault()) }
        }
    }

    fun reloadSoon() {
        reload++
    }

    ToolPage(title = "应用管理", onBack = { session.back() }, scrollable = false) {
        ToolHint("共 ${apps.size} 个应用（${apps.count { !it.system }} 用户 / ${apps.count { it.system }} 系统）。长按或点击条目展开操作。")
        ToolTextField(query, { query = it }, "搜索应用名或包名")
        OptionRow("来源", listOf("全部", "用户", "系统"), source) { source = it }
        OptionRow("排序", listOf("名称", "大小", "更新时间"), sort) { sort = it }
        if (message != null) StatusBanner(message!!.first, message!!.second)
        if (busyText != null) BusyRow(busyText!!)
        if (loading) {
            BusyRow("正在读取应用列表…")
        } else if (filtered.isEmpty()) {
            EmptyHint("没有匹配的应用")
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(filtered, key = { it.packageName }) { app ->
                    AppRow(
                        app = app,
                        expanded = expanded == app.packageName,
                        onToggle = { expanded = if (expanded == app.packageName) null else app.packageName },
                        onLaunch = {
                            val intent = context.packageManager.getLaunchIntentForPackage(app.packageName)
                            if (intent == null) message = "该应用没有可启动的界面" to false
                            else runCatching { context.startActivity(intent) }
                                .onFailure { message = "启动失败：${it.message}" to false }
                        },
                        onDetails = {
                            runCatching {
                                val intent = Intent("android.settings.APPLICATION_DETAILS_SETTINGS")
                                    .setData(Uri.parse("package:${app.packageName}"))
                                context.startActivity(intent)
                            }.onFailure { message = "系统设置无法打开：${it.message}" to false }
                        },
                        onToggleEnabled = {
                            scope.launch {
                                busyText = "正在${if (app.enabled) "禁用" else "启用"} ${app.label}…"
                                val result = setEnabled(context, app, !app.enabled)
                                busyText = null
                                message = if (result.isSuccess) {
                                    "已${if (app.enabled) "禁用" else "启用"} ${app.label}" to true
                                } else {
                                    "操作失败：${result.exceptionOrNull()?.message}" to false
                                }
                                if (result.isSuccess) reloadSoon()
                            }
                        },
                        onUninstall = {
                            scope.launch {
                                busyText = "正在卸载 ${app.label}…"
                                val result = uninstallApp(context, app)
                                busyText = null
                                message = result.fold(
                                    { "卸载指令已发出" to true },
                                    { "卸载失败：${it.message}" to false }
                                )
                                reloadSoon()
                            }
                        },
                        onExtract = {
                            scope.launch {
                                busyText = "正在提取 ${app.label}…"
                                val outDir = context.getExternalFilesDir(null)?.absolutePath?.let { "$it/extracted" }
                                    ?: "${context.filesDir}/extracted"
                                val result = runCatching { extractApp(context, app, outDir) }
                                busyText = null
                                message = result.fold(
                                    { "已提取到 $it" to true },
                                    { "提取失败：${it.message}" to false }
                                )
                            }
                        }
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ToolSmallButton("刷新", onClick = { reloadSoon() })
            Text(
                "数据仅本机读取，不做上传",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun AppRow(
    app: AppItem,
    expanded: Boolean,
    onToggle: () -> Unit,
    onLaunch: () -> Unit,
    onDetails: () -> Unit,
    onToggleEnabled: () -> Unit,
    onUninstall: () -> Unit,
    onExtract: () -> Unit
) {
    val pm = androidx.compose.ui.platform.LocalContext.current.packageManager
    Surface(
        modifier = Modifier.fillMaxWidth().clickable { onToggle() },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .3f)
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(pm, app.packageName)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            app.label,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (app.system) {
                            Spacer(Modifier.width(6.dp))
                            Badge("系统")
                        }
                        if (!app.enabled) {
                            Spacer(Modifier.width(4.dp))
                            Badge("已禁用", error = true)
                        }
                    }
                    Text(
                        app.packageName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "v${app.versionName} · ${ToolIo.humanSize(app.size)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    if (expanded) Icons.Rounded.Settings else Icons.Rounded.Info,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            if (expanded) {
                AppDetailPanel(app.packageName)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ActionChip("打开", Icons.Rounded.PlayArrow, onLaunch)
                    ActionChip(if (app.enabled) "禁用" else "启用", Icons.Rounded.Block, onToggleEnabled)
                    ActionChip("卸载", Icons.Rounded.Delete, onUninstall)
                    ActionChip("提取", Icons.Rounded.Android, onExtract)
                }
                ToolSmallButton("系统设置", onClick = { onDetails() })
            }
        }
    }
}

@Composable
private fun ActionChip(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.clickable { onClick() }
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
            Text(text, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun Badge(text: String, error: Boolean = false) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (error) MaterialTheme.colorScheme.errorContainer
        else MaterialTheme.colorScheme.tertiaryContainer
    ) {
        Text(
            text,
            Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
            style = MaterialTheme.typography.labelSmall
        )
    }
}

@Composable
private fun AppIcon(pm: PackageManager, packageName: String) {
    val bitmap = remember(packageName) {
        runCatching {
            pm.getApplicationIcon(packageName).toBitmap(96, 96).asImageBitmap()
        }.getOrNull()
    }
    if (bitmap != null) {
        Image(bitmap, contentDescription = null, modifier = Modifier.size(40.dp))
    } else {
        Box(
            Modifier.size(40.dp).background(
                MaterialTheme.colorScheme.primary.copy(alpha = .12f),
                RoundedCornerShape(10.dp)
            ),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.Android, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun AppDetailPanel(packageName: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val pm = context.packageManager
    val detail = remember(packageName) { loadAppDetail(pm, packageName) }
    SectionCard(title = "应用详情") {
        detail.forEach { (k, v) -> ToolInfoRow(k, v) }
    }
}

private fun loadAppDetail(pm: PackageManager, packageName: String): List<Pair<String, String>> {
    val rows = mutableListOf<Pair<String, String>>()
    runCatching {
        @Suppress("DEPRECATION")
        val pi = pm.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
        val ai = pi.applicationInfo
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        rows += "包名" to packageName
        rows += "版本" to "${pi.versionName ?: "?"} (${longVersion(pi)})"
        rows += "UID" to (ai?.uid?.toString() ?: "?")
        rows += "安装时间" to date.format(Date(pi.firstInstallTime))
        rows += "更新时间" to date.format(Date(pi.lastUpdateTime))
        if (Build.VERSION.SDK_INT >= 24) {
            rows += "minSdk" to pi.applicationInfo?.minSdkVersion?.toString().orEmpty().ifEmpty { "?" }
            rows += "targetSdk" to ai?.targetSdkVersion?.toString().orEmpty().ifEmpty { "?" }
        }
        rows += "APK 路径" to (ai?.sourceDir ?: "?")
        rows += "签名 SHA-256" to signatureSha256(pm, packageName)
        rows += "权限数量" to (pi.requestedPermissions?.size?.toString() ?: "0")
        rows += "进程" to (ai?.processName ?: "?")
    }.onFailure { rows += "读取失败" to (it.message ?: "未知错误") }
    return rows
}

@Suppress("DEPRECATION")
private fun longVersion(pi: PackageInfo): Long =
    if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()

private fun signatureSha256(pm: PackageManager, packageName: String): String = runCatching {
    val signatures = if (Build.VERSION.SDK_INT >= 28) {
        pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            .signingInfo?.apkContentsSigners
    } else {
        @Suppress("DEPRECATION")
        pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures
    }
    val bytes = signatures?.firstOrNull()?.toByteArray() ?: return "未知"
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(":") { "%02X".format(it) }
}.getOrDefault("未知")

private suspend fun setEnabled(context: Context, app: AppItem, enable: Boolean): Result<Unit> {
    val state = if (enable) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    else PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
    val direct = runCatching {
        context.packageManager.setApplicationEnabledSetting(app.packageName, state, 0)
    }
    if (direct.isSuccess) return Result.success(Unit)
    val command = if (enable) "pm enable ${app.packageName}"
    else "pm disable-user --user 0 ${app.packageName}"
    return runPrivileged(command).map { Unit }
}

private suspend fun uninstallApp(context: Context, app: AppItem): Result<Unit> {
    return runPrivileged("pm uninstall --user 0 ${app.packageName}").mapCatching { out ->
        if (out.contains("Success", true)) Unit
        else throw IllegalStateException(out.trim().ifEmpty { "未获得卸载授权" })
    }.recoverCatching {
        val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}

private suspend fun extractApp(context: Context, app: AppItem, outDir: String): String =
    withContext(Dispatchers.IO) {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val ai = pm.getApplicationInfo(app.packageName, 0)
        val safeLabel = app.label.replace(Regex("""[\\/:*?"<>|]"""), "_")
        val splits = ai.splitSourceDirs?.filterNotNull().orEmpty()
        val dir = File(outDir).apply { mkdirs() }
        if (splits.isEmpty()) {
            val target = File(dir, "$safeLabel.apk")
            File(ai.sourceDir).inputStream().use { input ->
                FileOutputStream(target).use { output -> input.copyTo(output, 256 * 1024) }
            }
            target.absolutePath
        } else {
            val target = File(dir, "$safeLabel.apks")
            ZipOutputStream(BufferedOutputStream(FileOutputStream(target))).use { zip ->
                (listOf(ai.sourceDir) + splits).forEach { path ->
                    val file = File(path)
                    zip.putNextEntry(ZipEntry(file.name))
                    file.inputStream().use { it.copyTo(zip, 256 * 1024) }
                    zip.closeEntry()
                }
            }
            target.absolutePath
        }
    }

// ---------------------------------------------------------------- 进程管理

private data class ProcItem(
    val pid: Int,
    val user: String,
    val rssKb: Long,
    val name: String,
    val packageName: String?
)

private suspend fun loadProcesses(context: Context): List<ProcItem> = withContext(Dispatchers.IO) {
    val fromPs = runPrivileged("ps -A -o PID,USER,RSS,NAME").getOrNull()
    if (!fromPs.isNullOrBlank()) {
        val list = fromPs.lineSequence().drop(1).mapNotNull { line ->
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 4) return@mapNotNull null
            val pid = parts[0].toIntOrNull() ?: return@mapNotNull null
            val rss = parts.getOrNull(2)?.toLongOrNull() ?: 0L
            ProcItem(pid, parts[1], rss, parts.drop(3).joinToString(" "), parts.drop(3).joinToString(" ").substringBefore(':'))
        }.sortedByDescending { it.rssKb }.toList()
        if (list.isNotEmpty()) return@withContext list
    }
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    am.runningAppProcesses.orEmpty().map {
        ProcItem(it.pid, "app", 0L, it.processName, it.processName.substringBefore(':'))
    }
}

@Composable
private fun ProcessManagerPage(session: ToolSession) {
    val context = session.activity
    val scope = rememberCoroutineScope()
    var processes by remember { mutableStateOf<List<ProcItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var reload by remember { mutableStateOf(0) }

    LaunchedEffect(reload) {
        loading = true
        processes = loadProcesses(context)
        loading = false
    }

    val filtered = processes.filter {
        query.isBlank() || it.name.contains(query, true) || it.pid.toString() == query.trim()
    }
    val totalRss = processes.sumOf { it.rssKb }

    ToolPage(title = "进程管理", onBack = { session.back() }, scrollable = false) {
        ToolHint("共 ${processes.size} 个进程，合计 RSS ${ToolIo.humanSize(totalRss * 1024)}。结束系统进程需要 Root/Shizuku。")
        ToolTextField(query, { query = it }, "搜索进程名或 PID")
        if (message != null) StatusBanner(message!!.first, message!!.second)
        if (loading) {
            BusyRow("正在读取进程列表…")
        } else if (filtered.isEmpty()) {
            EmptyHint("没有匹配的进程")
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(filtered, key = { it.pid }) { proc ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .3f)
                    ) {
                        Row(
                            Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(proc.name, style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "PID ${proc.pid} · ${proc.user} · ${ToolIo.humanSize(proc.rssKb * 1024)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            ToolSmallButton("结束", onClick = {
                                scope.launch {
                                    val pkg = proc.packageName
                                    val command = if (pkg != null && !pkg.startsWith("system"))
                                        "am force-stop $pkg" else "kill -9 ${proc.pid}"
                                    val result = runPrivileged(command)
                                    message = result.fold(
                                        { "已结束 ${proc.name}" to true },
                                        { "结束失败：${it.message}" to false }
                                    )
                                    reload++
                                }
                            })
                        }
                    }
                }
            }
        }
        ToolSmallButton("刷新", onClick = { reload++ })
    }
}

// ---------------------------------------------------------------- APK 安装

@Composable
private fun ApkInstallerPage(session: ToolSession) {
    val context = session.activity
    val scope = rememberCoroutineScope()
    var path by remember {
        mutableStateOf(session.files.firstOrNull { it.endsWith(".apk", true) || it.endsWith(".apks", true) || it.endsWith(".xapk", true) } ?: "")
    }
    var message by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    val privileged = remember { EngineSelector.rootAvailable() || ShizukuProvider.isReady() }

    ToolPage(title = "APK 安装", onBack = { session.back() }) {
        ToolHint("支持单 APK 与 APKS/XAPK 分包。系统安装器需要用户确认；Shizuku/Root 可静默安装。")
        PathInputRow(
            label = "APK / APKS / XAPK 文件",
            value = path,
            onValueChange = { path = it },
            mode = PickerMode.FILE,
            placeholder = "选择安装包"
        )
        if (message != null) StatusBanner(message!!.first, message!!.second)
        if (busy != null) BusyRow(busy!!)
        ToolButton(
            "用系统安装器安装",
            onClick = {
                val result = installWithSystemInstaller(context, path.trim())
                message = result.fold({ "已打开系统安装界面" to true }, { "打开失败：${it.message}" to false })
            },
            enabled = path.isNotBlank() && busy == null
        )
        ToolButton(
            if (privileged) "Shizuku/Root 静默安装" else "静默安装（需 Root/Shizuku）",
            onClick = {
                scope.launch {
                    busy = "正在安装…"
                    val result = installSilently(context, path.trim())
                    busy = null
                    message = result.fold({ "安装成功" to true }, { "安装失败：${it.message}" to false })
                }
            },
            primary = false,
            enabled = path.isNotBlank() && busy == null
        )
        SectionCard(title = "说明") {
            Text(
                "· 分包应用（APKS/XAPK）会先解压到应用缓存目录，再用 pm install-multiple 安装。\n" +
                    "· 未授予 Root/Shizuku 时自动回退到系统安装器。\n" +
                    "· 安装来源权限由系统「安装未知应用」设置控制。",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

private fun installWithSystemInstaller(context: Context, path: String): Result<Unit> = runCatching {
    val file = File(path)
    require(file.exists()) { "文件不存在" }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_INSTALL_PACKAGE)
        .setData(uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
}

private suspend fun installSilently(context: Context, path: String): Result<Unit> = withContext(Dispatchers.IO) {
    val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val apkFiles = when (ext) {
        "apk" -> listOf(File(path))
        else -> extractBundledApks(context, File(path))
    }
    if (apkFiles.isEmpty()) return@withContext Result.failure(IllegalStateException("安装包内没有找到 APK"))
    val command = if (apkFiles.size == 1) {
        "pm install -r -d ${apkFiles.first().absolutePath}"
    } else {
        "pm install-multiple -r ${apkFiles.joinToString(" ") { it.absolutePath }}"
    }
    runPrivileged(command).mapCatching { out ->
        if (out.contains("Success", true)) Unit
        else throw IllegalStateException(out.trim().ifEmpty { "无 Root/Shizuku 权限" })
    }.recoverCatching {
        // 静默安装不可用时回退系统安装器
        installWithSystemInstaller(context, apkFiles.first().absolutePath).getOrThrow()
    }
}

private fun extractBundledApks(context: Context, bundle: File): List<File> {
    if (!bundle.exists()) return emptyList()
    val outDir = File(context.cacheDir, "apk_install_${System.currentTimeMillis()}").apply { mkdirs() }
    val apks = mutableListOf<File>()
    ZipInputStream(bundle.inputStream().buffered()).use { zip ->
        var entry: ZipEntry? = zip.nextEntry
        while (entry != null && apks.size < 200) {
            val name = entry.name
            if (!entry.isDirectory && name.endsWith(".apk", true) && !name.contains("..")) {
                val target = File(outDir, File(name).name)
                FileOutputStream(target).use { output -> zip.copyTo(output, 256 * 1024) }
                apks += target
            }
            zip.closeEntry()
            entry = zip.nextEntry
        }
    }
    return apks
}

// ---------------------------------------------------------------- 通用 shell

internal suspend fun runPrivileged(command: String): Result<String> = withContext(Dispatchers.IO) {
    val provider = when {
        EngineSelector.rootAvailable() -> SuProvider
        ShizukuProvider.isReady() -> ShizukuProvider
        else -> return@withContext Result.failure(IllegalStateException("需要 Root 或 Shizuku 权限"))
    }
    runCatching { provider.withSession { exec(command) } }
}
