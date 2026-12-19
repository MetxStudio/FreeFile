package com.freefile.tools.host

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import com.freefile.ui.theme.FreeFileTheme

/**
 * 非 APK 工具统一宿主：按 [EXTRA_TOOL_ID] 从 [ToolCatalog] 取页面内容渲染。
 *
 * 入口参数与既有工具保持一致：
 *  - [EXTRA_FILE_PATH]  : String
 *  - [EXTRA_FILE_PATHS] : ArrayList<String>
 */
class ToolHostActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val toolId = intent.getStringExtra(EXTRA_TOOL_ID).orEmpty()
        val paths = intent.getStringArrayListExtra(EXTRA_FILE_PATHS)
            ?: listOfNotNull(intent.getStringExtra(EXTRA_FILE_PATH)).filter { it.isNotBlank() }
        val definition = ToolCatalog.find(toolId)
        if (definition == null) {
            finish()
            return
        }
        setContent {
            FreeFileTheme {
                definition.content(ToolSession(paths, this))
            }
        }
    }

    companion object {
        const val EXTRA_TOOL_ID = "tool_id"
        const val EXTRA_FILE_PATH = "file_path"
        const val EXTRA_FILE_PATHS = "file_paths"
    }
}
