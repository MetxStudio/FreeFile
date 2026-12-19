package com.freefile.tools.viewer

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Article
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DataObject
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.freefile.tools.ToolGroup
import com.freefile.tools.host.ToolDef
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.SectionCard
import com.freefile.tools.kit.ToolButton
import com.freefile.tools.kit.ToolHint
import com.freefile.tools.kit.ToolPage
import com.freefile.tools.kit.ToolSmallButton
import com.freefile.tools.web.WebViewerActivity
import com.freefile.ui.TextEditorActivity

// =====================================================================================
// F25 代码编辑器入口 / F78 HTML 预览入口
// =====================================================================================

@Composable
private fun CodeEditorLauncher(session: ToolSession) {
    var path by remember { mutableStateOf(session.files.firstOrNull() ?: "") }

    fun open() {
        if (path.isBlank()) {
            session.toast("请先选择要编辑的文本文件")
            return
        }
        val intent = Intent(session.activity, TextEditorActivity::class.java)
            .putExtra(TextEditorActivity.EXTRA_FILE_PATH, path)
        session.activity.startActivity(intent)
    }

    ToolPage(title = "代码 / 文本编辑器", onBack = { session.back() }) {
        ToolHint("调用内置编辑器（sora-editor）：支持 smali、java、xml、json、properties、markdown 等语法高亮与多标签。")
        SectionCard(title = "打开文件") {
            PathInputRow("文件", path, { path = it }, mode = PickerMode.FILE)
            ToolButton("在编辑器中打开", onClick = { open() })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToolSmallButton("直接在编辑器新建", onClick = {
                    session.activity.startActivity(Intent(session.activity, TextEditorActivity::class.java))
                })
            }
        }
        SectionCard(title = "能力说明") {
            Text("• 语法高亮：smali / java / kotlin / xml / json / properties / markdown", style = MaterialTheme.typography.bodySmall)
            Text("• 编辑能力：查找替换、多光标、行操作、编码切换、另存为", style = MaterialTheme.typography.bodySmall)
            Text("• 写回方式：原子保存，避免大文件写入中断损坏原文件", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun HtmlPreviewLauncher(session: ToolSession) {
    var path by remember { mutableStateOf(session.files.firstOrNull() ?: "") }

    fun open() {
        if (path.isBlank()) {
            session.toast("请先选择 HTML 文件或输入网址")
            return
        }
        val intent = Intent(session.activity, WebViewerActivity::class.java)
        if (path.startsWith("http://") || path.startsWith("https://")) {
            intent.putExtra(WebViewerActivity.EXTRA_URL, path)
        } else {
            intent.putExtra(WebViewerActivity.EXTRA_PATH, path)
        }
        session.activity.startActivity(intent)
    }

    ToolPage(title = "HTML 预览", onBack = { session.back() }) {
        ToolHint("使用内置 WebView 浏览器渲染本地 HTML 或在线网页，支持多标签、缩放与常用调试。")
        SectionCard(title = "打开") {
            PathInputRow("HTML 文件或网址", path, { path = it }, mode = PickerMode.ANY)
            ToolButton("打开预览", onClick = { open() })
        }
        SectionCard(title = "说明") {
            Text("• 本地 HTML 使用 file:// 渲染，相对路径资源可正常加载", style = MaterialTheme.typography.bodySmall)
            Text("• 支持 http/https 网页与多标签切换", style = MaterialTheme.typography.bodySmall)
        }
    }
}

// =====================================================================================
// 查看器 / 编辑器域注册表
// =====================================================================================

val viewerTools: List<ToolDef> = listOf(
    ToolDef(
        id = "pdf_tools",
        name = "PDF 工具",
        description = "合并/分割/加密/解密/删页/提取文本",
        group = ToolGroup.EDITORS,
        icon = Icons.Rounded.PictureAsPdf
    ) { session -> PdfToolsScreen(session) },
    ToolDef(
        id = "xml_format",
        name = "XML 格式化",
        description = "格式化/压缩/校验 XML",
        group = ToolGroup.EDITORS,
        icon = Icons.Rounded.Code
    ) { session -> XmlToolScreen(session) },
    ToolDef(
        id = "json_tool",
        name = "JSON 工具",
        description = "格式化/压缩/校验/树形/JSON↔XML",
        group = ToolGroup.EDITORS,
        icon = Icons.Rounded.DataObject
    ) { session -> JsonToolScreen(session) },
    ToolDef(
        id = "code_editor",
        name = "代码 / 文本编辑器",
        description = "语法高亮编辑 smali/java/xml/json",
        group = ToolGroup.EDITORS,
        icon = Icons.Rounded.Edit
    ) { session -> CodeEditorLauncher(session) },
    ToolDef(
        id = "svg_convert",
        name = "SVG ↔ VectorDrawable",
        description = "SVG 与矢量图互转 + 预览",
        group = ToolGroup.EDITORS,
        icon = Icons.Rounded.Image
    ) { session -> SvgConvertScreen(session) },
    ToolDef(
        id = "font_preview",
        name = "字体预览",
        description = "ttf/otf 渲染预览与元数据",
        group = ToolGroup.EDITORS,
        icon = Icons.Rounded.TextFields
    ) { session -> FontPreviewScreen(session) },
    ToolDef(
        id = "hex_editor",
        name = "Hex 编辑器",
        description = "十六进制查看/查找/改字节",
        group = ToolGroup.EDITORS,
        icon = Icons.Rounded.Memory
    ) { session -> HexEditorScreen(session) },
    ToolDef(
        id = "db_editor",
        name = "数据库编辑器",
        description = "SQLite 浏览与 SQL 执行",
        group = ToolGroup.EDITORS,
        icon = Icons.Rounded.Storage
    ) { session -> DbEditorScreen(session) },
    ToolDef(
        id = "markdown_viewer",
        name = "Markdown 预览",
        description = "本地 Markdown 渲染阅读",
        group = ToolGroup.EDITORS,
        icon = Icons.Rounded.Article
    ) { session -> MarkdownViewerScreen(session) },
    ToolDef(
        id = "html_preview",
        name = "HTML 预览",
        description = "本地网页 / 网址浏览",
        group = ToolGroup.EDITORS,
        icon = Icons.Rounded.Language
    ) { session -> HtmlPreviewLauncher(session) },
    ToolDef(
        id = "ofd_viewer",
        name = "OFD 预览",
        description = "解析 OFD 版式文档并渲染",
        group = ToolGroup.EDITORS,
        icon = Icons.Rounded.Description
    ) { session -> OfdViewerScreen(session) },
    ToolDef(
        id = "office_viewer",
        name = "Office 预览",
        description = "docx/xlsx/pptx 内容预览",
        group = ToolGroup.EDITORS,
        icon = Icons.Rounded.Slideshow
    ) { session -> OfficeViewerScreen(session) }
)
