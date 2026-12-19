package com.freefile.tools

import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.SendToMobile
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.TextFields
import com.freefile.R
import com.freefile.data.externaltools.ExternalToolsStore
import com.freefile.tools.ai.AgentActivity
import com.freefile.tools.ai.AgentConstants
import com.freefile.tools.host.ToolCatalog
import com.freefile.tools.host.ToolHostActivity
import com.freefile.tools.pdfviewer.PdfViewerActivity
import com.freefile.tools.web.WebViewerActivity
import com.freefile.ui.ScriptActivity
import com.freefile.ui.TerminalActivity
import com.freefile.ui.TextEditorActivity
import com.freefile.ui.TransferActivity
import org.json.JSONObject

/** 外部 APK 元数据；ui.tools.ToolInfo 的兼容类型别名仍保留给既有下载/存储入口。 */
data class ToolInfo(
    val id: String,
    val name: String,
    val apkFile: String,
    val packageName: String,
    val launchActivity: String,
    val version: String,
    val description: String,
    val intentAction: String = "",
    val intentCategory: String = "",
    val intentData: String = "",
    val intentExtra: String = "",
    val intentFlags: String = ""
)

enum class ToolGroup(@StringRes val labelRes: Int) {
    BUILT_IN(R.string.tool_tray_group_builtin),
    EDITORS(R.string.tool_tray_group_editors),
    DEVICE(R.string.tool_tray_group_device),
    EXTERNAL(R.string.tool_tray_group_external)
}

/** 托盘统一展示模型；内置入口与外部 APK 仅在启动/安装区域有差异。 */
data class ToolRegistration(
    val id: String,
    val name: String,
    val description: String,
    val group: ToolGroup,
    val icon: ImageVector,
    val available: Boolean,
    val unavailableReason: String? = null,
    val external: ToolInfo? = null,
    val attachPendingFiles: Boolean = false,
    val createIntent: ((Context, List<String>) -> Intent)? = null
)

private data class BuiltInTool(
    val id: String,
    @StringRes val nameRes: Int = 0,
    @StringRes val descriptionRes: Int = 0,
    val nameText: String? = null,
    val descriptionText: String? = null,
    val group: ToolGroup,
    val icon: ImageVector,
    val requiresFile: Boolean = false,
    val acceptsFiles: (List<String>) -> Boolean = { it.isEmpty() },
    val attachPendingFiles: Boolean = false,
    val intent: (Context, List<String>) -> Intent
)

/**
 * 工具唯一注册中心。新增内置工具只需加入 [builtIns]；新增外部工具仍只需登记 index.json。
 * [load] 含 assets、外部配置及 PackageManager 访问，调用方应在 IO 线程执行。
 */
object ToolRegistry {
    fun load(context: Context, pendingFilePaths: List<String>): List<ToolRegistration> {
        val builtInRegistrations = builtIns.map { tool ->
            val reason = when {
                tool.requiresFile && pendingFilePaths.isEmpty() ->
                    context.getString(R.string.tool_tray_requires_file)
                !tool.acceptsFiles(pendingFilePaths) ->
                    context.getString(R.string.tool_tray_unavailable_files)
                else -> null
            }
            ToolRegistration(
                id = "builtin:${tool.id}",
                name = tool.nameText ?: context.getString(tool.nameRes),
                description = tool.descriptionText ?: context.getString(tool.descriptionRes),
                group = tool.group,
                icon = tool.icon,
                available = reason == null,
                unavailableReason = reason,
                attachPendingFiles = tool.attachPendingFiles,
                createIntent = tool.intent
            )
        }
        val externalRegistrations = readExternalTools(context).map { tool ->
            val installed = isInstalled(context, tool.packageName)
            ToolRegistration(
                id = "external:${toolKey(tool)}",
                name = tool.name,
                description = tool.description,
                group = ToolGroup.EXTERNAL,
                icon = Icons.Rounded.Apps,
                available = installed,
                unavailableReason = if (installed) null
                else context.getString(R.string.tool_tray_unavailable_not_installed),
                external = tool
            )
        }
        return builtInRegistrations + externalRegistrations
    }

    private val builtIns = listOf(
        BuiltInTool(
            id = "terminal",
            nameRes = R.string.tool_terminal,
            descriptionRes = R.string.tool_terminal_sub,
            group = ToolGroup.DEVICE,
            icon = Icons.Rounded.Terminal,
            acceptsFiles = { true },
            intent = { context, paths ->
                Intent(context, TerminalActivity::class.java)
                    .putStringArrayListExtra(
                        TerminalActivity.EXTRA_INITIAL_PATHS,
                        ArrayList(paths)
                    )
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        ),
        BuiltInTool(
            id = "text_editor",
            nameRes = R.string.text_editor_title,
            descriptionRes = R.string.text_editor_title,
            group = ToolGroup.EDITORS,
            icon = Icons.Rounded.TextFields,
            acceptsFiles = { true },
            intent = { context, paths ->
                Intent(context, TextEditorActivity::class.java)
                    .putStringArrayListExtra(
                        TextEditorActivity.EXTRA_FILE_PATHS,
                        ArrayList(paths)
                    )
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        ),
        BuiltInTool(
            id = "web_viewer",
            nameRes = R.string.web_viewer_title,
            descriptionRes = R.string.web_viewer_title,
            group = ToolGroup.EDITORS,
            icon = Icons.Rounded.Language,
            acceptsFiles = { it.size <= 1 },
            attachPendingFiles = true,
            intent = { context, _ ->
                Intent(context, WebViewerActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        ),
        BuiltInTool(
            id = "pdf_viewer",
            nameRes = R.string.pdf_viewer_title,
            descriptionRes = R.string.pdf_viewer_title,
            group = ToolGroup.EDITORS,
            icon = Icons.Rounded.PictureAsPdf,
            requiresFile = true,
            acceptsFiles = { it.size == 1 },
            attachPendingFiles = true,
            intent = { context, _ ->
                Intent(context, PdfViewerActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        ),
        BuiltInTool(
            id = "scripts",
            nameRes = R.string.tool_script,
            descriptionRes = R.string.tool_script_sub,
            group = ToolGroup.BUILT_IN,
            icon = Icons.Rounded.Code,
            intent = { context, _ ->
                Intent(context, ScriptActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        ),
        BuiltInTool(
            id = "transfer",
            nameRes = R.string.tool_share,
            descriptionRes = R.string.tool_share_sub,
            group = ToolGroup.DEVICE,
            icon = Icons.Rounded.SendToMobile,
            intent = { context, _ ->
                Intent(context, TransferActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        ),
        BuiltInTool(
            id = "agent",
            nameRes = R.string.ai_onboard_title,
            descriptionRes = R.string.ai_onboard_title,
            group = ToolGroup.BUILT_IN,
            icon = Icons.Rounded.SmartToy,
            acceptsFiles = { true },
            intent = { context, paths ->
                Intent(context, AgentActivity::class.java)
                    .putStringArrayListExtra(AgentConstants.EXTRA_PATHS, ArrayList(paths))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    ) + ToolCatalog.all.map { definition ->
        BuiltInTool(
            id = definition.id,
            nameText = definition.name,
            descriptionText = definition.description,
            group = definition.group,
            icon = definition.icon,
            acceptsFiles = definition.acceptsFiles,
            attachPendingFiles = true,
            intent = { context, paths ->
                Intent(context, ToolHostActivity::class.java)
                    .putExtra(ToolHostActivity.EXTRA_TOOL_ID, definition.id)
                    .putStringArrayListExtra(ToolHostActivity.EXTRA_FILE_PATHS, ArrayList(paths))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    }

    private fun readExternalTools(context: Context): List<ToolInfo> {
        val json = context.assets.open("apk/index.json").use {
            it.readBytes().toString(Charsets.UTF_8)
        }
        val root = JSONObject(json)
        val array = root.optJSONArray("tools") ?: return emptyList()
        val bundled = ArrayList<ToolInfo>(array.length())
        for (index in 0 until array.length()) {
            array.optJSONObject(index)?.let { bundled += toolFromJson(it) }
        }
        val external = try {
            ExternalToolsStore(context).read()
        } catch (_: Exception) {
            null
        }
        if (external.isNullOrBlank()) return bundled
        val externalArray = JSONObject(external).optJSONArray("tools") ?: return bundled
        val merged = LinkedHashMap<String, ToolInfo>()
        bundled.forEach { merged[toolKey(it)] = it }
        for (index in 0 until externalArray.length()) {
            externalArray.optJSONObject(index)?.let {
                val tool = toolFromJson(it)
                merged[toolKey(tool)] = tool
            }
        }
        return merged.values.toList()
    }

    private fun toolFromJson(json: JSONObject) = ToolInfo(
        id = json.optString("id").ifBlank { json.optString("packageName") },
        name = json.optString("name").ifBlank { json.optString("packageName") },
        apkFile = json.optString("apkFile"),
        packageName = json.optString("packageName"),
        launchActivity = json.optString("launchActivity"),
        version = json.optString("version"),
        description = json.optString("description").ifBlank { json.optString("summary") },
        intentAction = json.optString("intentAction"),
        intentCategory = json.optString("intentCategory"),
        intentData = json.optString("intentData"),
        intentExtra = json.optString("intentExtra"),
        intentFlags = json.optString("intentFlags")
    )

    private fun toolKey(tool: ToolInfo): String =
        if (tool.packageName.isNotBlank()) "pkg:${tool.packageName}" else "id:${tool.id}"

    private fun isInstalled(context: Context, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, 0)
            true
        } catch (_: Throwable) {
            false
        }
    }
}

/** 最近成功启动的工具 id，按时间倒序持久化；列表中置顶且去重。 */
class ToolUsageStore(context: Context) {
    private val preferences = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun recentIds(): List<String> = preferences.getString(KEY_RECENT, null)
        ?.split(',')?.filter { it.isNotBlank() }.orEmpty()

    @Synchronized
    fun markUsed(id: String): List<String> {
        val updated = buildList {
            add(id)
            recentIds().filterTo(this) { it != id }
        }.take(MAX_RECENT)
        preferences.edit().putString(KEY_RECENT, updated.joinToString(",")).apply()
        return updated
    }

    private companion object {
        const val PREFS = "tool_tray_w1"
        const val KEY_RECENT = "recent_tool_ids"
        const val MAX_RECENT = 8
    }
}
