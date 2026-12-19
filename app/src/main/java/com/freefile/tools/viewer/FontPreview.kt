package com.freefile.tools.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.BusyRow
import com.freefile.tools.kit.EmptyHint
import com.freefile.tools.kit.InfoGrid
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.SectionCard
import com.freefile.tools.kit.StatusBanner
import com.freefile.tools.kit.ToolButton
import com.freefile.tools.kit.ToolHint
import com.freefile.tools.kit.ToolIo
import com.freefile.tools.kit.ToolPage
import com.freefile.tools.kit.ToolTextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.charset.Charset

// =====================================================================================
// F58 字体预览：Typeface 渲染 + sfnt 元数据
// =====================================================================================

private object FontToolkit {

    data class Result(val bitmap: Bitmap, val info: List<Pair<String, String>>)

    private fun u16(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    private fun u32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)

    fun inspect(bytes: ByteArray): List<Pair<String, String>> {
        val info = ArrayList<Pair<String, String>>()
        info.add("文件大小" to ToolIo.humanSize(bytes.size.toLong()))
        if (bytes.size < 12) {
            info.add("格式" to "无法识别（文件过小）")
            return info
        }
        val version = u32(bytes, 0)
        val flavor = when (version) {
            0x00010000L -> "TrueType (1.0)"
            0x4F54544FL -> "OpenType (CFF)"
            0x74727565L -> "TrueType (Apple)"
            0x74746366L -> "TrueType Collection"
            else -> "未知（0x${version.toString(16)}）"
        }
        info.add("容器格式" to flavor)
        val tableCount = u16(bytes, 4)
        info.add("表数量" to tableCount.toString())
        val tags = ArrayList<String>()
        var nameOffset = -1L
        var nameLength = 0L
        for (index in 0 until tableCount) {
            val record = 12 + index * 16
            if (record + 16 > bytes.size) break
            val tag = String(bytes, record, 4, Charsets.US_ASCII)
            tags.add(tag)
            if (tag == "name") {
                nameOffset = u32(bytes, record + 8)
                nameLength = u32(bytes, record + 12)
            }
        }
        if (tags.isNotEmpty()) info.add("表标签" to tags.joinToString(" "))
        if (nameOffset > 0 && nameOffset + 6 <= bytes.size) {
            readNames(bytes, nameOffset.toInt(), nameLength.toInt(), info)
        }
        return info
    }

    private fun readNames(bytes: ByteArray, start: Int, length: Int, info: MutableList<Pair<String, String>>) {
        if (start + 6 > bytes.size) return
        val count = u16(bytes, start + 2)
        val stringOffset = start + u16(bytes, start + 4)
        val wanted = mapOf(1 to "字体族", 2 to "字重/风格", 4 to "完整名称", 5 to "版本", 6 to "PostScript")
        val found = HashMap<Int, String>()
        for (index in 0 until count) {
            val record = start + 6 + index * 12
            if (record + 12 > bytes.size) break
            val platform = u16(bytes, record)
            val nameId = u16(bytes, record + 6)
            val textLength = u16(bytes, record + 8)
            val textOffset = u16(bytes, record + 10)
            if (!wanted.containsKey(nameId)) continue
            val from = stringOffset + textOffset
            val to = (from + textLength).coerceAtMost(bytes.size).coerceAtMost(start + length.coerceAtLeast(0))
            if (from < 0 || from >= to) continue
            val text = runCatching {
                if (platform == 0 || platform == 3) {
                    String(bytes, from, to - from, Charset.forName("UTF-16BE"))
                } else {
                    String(bytes, from, to - from, Charset.forName("ISO-8859-1"))
                }
            }.getOrNull()?.trim().orEmpty()
            if (text.isNotEmpty() && !found.containsKey(nameId)) found[nameId] = text
        }
        wanted.forEach { (id, label) ->
            found[id]?.let { info.add(label to it) }
        }
    }

    fun render(file: java.io.File, bytes: ByteArray, sample: String): Bitmap {
        val typeface = Typeface.createFromFile(file)
        val sizes = listOf(14f, 18f, 24f, 32f, 44f)
        val width = 1080
        val lineGap = 10f
        var height = 24f
        sizes.forEach { height += it * 1.5f + lineGap }
        val bitmap = Bitmap.createBitmap(width, height.toInt().coerceAtLeast(120), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            color = Color.BLACK
        }
        var y = 20f
        sizes.forEach { size ->
            paint.textSize = size
            y += size
            canvas.drawText(sample, 20f, y, paint)
            y += lineGap
        }
        return bitmap
    }
}

@Composable
fun FontPreviewScreen(session: ToolSession) {
    var path by remember { mutableStateOf(session.files.firstOrNull() ?: "") }
    var sample by remember { mutableStateOf("中文预览 Aa Bb Cc 0123") }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var info by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var statusOk by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()

    fun load() {
        if (path.isBlank()) {
            session.toast("请先选择字体文件")
            return
        }
        scope.launch {
            busy = true
            status = ""
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val cache = cacheCopy(
                        session.activity,
                        path,
                        "font_" + safeFileName(ToolIo.fileName(path))
                    )
                    val bytes = ToolIo.readBytes(cache.absolutePath)
                    val rendered = FontToolkit.render(cache, bytes, sample.ifBlank { "Aa 中文" })
                    FontToolkit.Result(rendered, FontToolkit.inspect(bytes))
                }
            }
            busy = false
            statusOk = result.isSuccess
            if (result.isSuccess) {
                val value = result.getOrThrow()
                bitmap = value.bitmap
                info = value.info
                status = "已加载字体"
            } else {
                status = "加载失败：${result.exceptionOrNull()?.message}"
            }
        }
    }

    ToolPage(title = "字体预览", onBack = { session.back() }) {
        ToolHint("预览 ttf / otf / ttc 字体渲染效果，并解析 sfnt 表与 name 元数据。")
        SectionCard(title = "字体文件") {
            PathInputRow("字体", path, { path = it }, mode = PickerMode.FILE)
            ToolTextField(sample, { sample = it }, "预览文字")
            ToolButton("加载字体", onClick = { load() }, enabled = !busy)
            if (busy) BusyRow("解析中…")
        }
        if (status.isNotEmpty()) StatusBanner(status, statusOk)
        if (info.isNotEmpty()) {
            SectionCard(title = "字体信息") {
                InfoGrid(info)
            }
        }
        bitmap?.let { image ->
            SectionCard(title = "渲染预览") {
                Image(
                    bitmap = image.asImageBitmap(),
                    contentDescription = "字体预览",
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "提示：位图按 1080 宽度渲染，可放大查看字形细节",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        if (bitmap == null && !busy && status.isEmpty()) {
            EmptyHint("选择字体文件后点击加载")
        }
    }
}
