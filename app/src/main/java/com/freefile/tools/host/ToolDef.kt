package com.freefile.tools.host

import androidx.activity.ComponentActivity
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import com.freefile.tools.ToolGroup

/**
 * 工具会话：宿主 Activity、入口文件列表与通用交互。
 * 所有工具页面共用一个宿主 Activity，注册中心按 id 路由到这里。
 */
class ToolSession(
    val files: List<String>,
    val activity: ComponentActivity
) {
    fun back() = activity.finish()

    fun toast(message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }
}

/**
 * 一个工具的定义：托盘中展示的元数据 + 页面内容。
 * 内容以 Composable lambda 承载，避免为每个工具重复编写 Activity/Manifest。
 */
data class ToolDef(
    val id: String,
    val name: String,
    val description: String,
    val group: ToolGroup,
    val icon: ImageVector,
    val acceptsFiles: (List<String>) -> Boolean = { true },
    val content: @Composable (ToolSession) -> Unit
)
