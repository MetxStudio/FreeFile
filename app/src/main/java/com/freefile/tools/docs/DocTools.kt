package com.freefile.tools.docs

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PictureAsPdf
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
import androidx.exifinterface.media.ExifInterface
import com.freefile.tools.ToolGroup
import com.freefile.tools.host.ToolDef
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.BusyRow
import com.freefile.tools.kit.OptionRow
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.ResultPanel
import com.freefile.tools.kit.SectionCard
import com.freefile.tools.kit.StatusBanner
import com.freefile.tools.kit.ToolButton
import com.freefile.tools.kit.ToolHint
import com.freefile.tools.kit.ToolIo
import com.freefile.tools.kit.ToolPage
import com.freefile.tools.kit.ToolSmallButton
import com.freefile.tools.kit.ToolTextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * F53 文档转换 + F98 图片工具箱：
 * 图片→PDF、PDF→长图、图片拼接长图、批量压缩/转格式、应用图标密度生成、EXIF 查看、视频抽帧。
 */
val docTools: List<ToolDef> = listOf(
    ToolDef(
        id = "doc_convert",
        name = "文档 / 图片转换",
        description = "图片转 PDF、PDF 转长图、拼接长图与批量图片处理",
        group = ToolGroup.EDITORS,
        icon = Icons.Rounded.PictureAsPdf
    ) { DocConvertPage(it) },
    ToolDef(
        id = "image_toolbox",
        name = "图片工具箱",
        description = "批量压缩、格式转换、图标密度、EXIF 与视频抽帧",
        group = ToolGroup.EDITORS,
        icon = Icons.Rounded.Image
    ) { ImageToolboxPage(it) }
)

private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "bmp", "gif", "heic", "heif")

@Composable
private fun DocConvertPage(session: ToolSession) = SharedConvertPage(
    session = session,
    title = "文档 / 图片转换",
    functions = listOf("图片→PDF", "PDF→长图", "图片拼接长图"),
    allowDirectoryInput = false
)

@Composable
private fun ImageToolboxPage(session: ToolSession) = SharedConvertPage(
    session = session,
    title = "图片工具箱",
    functions = listOf("批量压缩", "格式转换", "图标密度", "EXIF 信息", "视频抽帧"),
    allowDirectoryInput = true
)

@Composable
private fun SharedConvertPage(
    session: ToolSession,
    title: String,
    functions: List<String>,
    allowDirectoryInput: Boolean
) {
    val scope = rememberCoroutineScope()
    var function by remember { mutableStateOf(functions.first()) }
    var input by remember {
        mutableStateOf(session.files.firstOrNull().orEmpty())
    }
    var outputDir by remember {
        mutableStateOf(session.files.firstOrNull()?.substringBeforeLast('/') ?: "/storage/emulated/0/Download")
    }
    var targetWidth by remember { mutableStateOf("1080") }
    var maxSide by remember { mutableStateOf("1920") }
    var quality by remember { mutableStateOf("85") }
    var format by remember { mutableStateOf("JPEG") }
    var frameSecond by remember { mutableStateOf("1") }
    var busy by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var log by remember { mutableStateOf("") }

    ToolPage(title = title, onBack = { session.back() }) {
        ToolHint("本地处理，不上传。多个输入文件用「;」分隔；批量压缩/格式转换支持传入目录。")
        OptionRow("功能", functions, function) { function = it }
        PathInputRow(
            label = if (function == "视频抽帧") "视频文件" else "输入路径（多个用 ; 分隔）",
            value = input,
            onValueChange = { input = it },
            mode = if (function == "批量压缩" || function == "格式转换" || function == "图标密度") {
                if (allowDirectoryInput) PickerMode.ANY else PickerMode.FILE
            } else PickerMode.FILE,
            placeholder = "选择文件"
        )
        PathInputRow(
            label = "输出目录",
            value = outputDir,
            onValueChange = { outputDir = it },
            mode = PickerMode.DIRECTORY,
            placeholder = "选择目录"
        )
        when (function) {
            "PDF→长图", "图片拼接长图" -> ToolTextField(targetWidth, { targetWidth = it }, "输出宽度（px）")
            "批量压缩" -> {
                OptionRow("最大边", listOf("1080", "1920", "2560", "原图"), maxSide) { maxSide = it }
                OptionRow("质量", listOf("95", "85", "75", "60"), quality) { quality = it }
            }
            "格式转换" -> OptionRow("目标格式", listOf("JPEG", "PNG", "WEBP"), format) { format = it }
            "视频抽帧" -> ToolTextField(frameSecond, { frameSecond = it }, "抽帧时间（秒）")
        }
        if (busy != null) BusyRow(busy!!)
        status?.let { StatusBanner(it.first, it.second) }
        ToolButton("开始处理", onClick = {
            scope.launch {
                busy = "处理中…"
                status = null
                val paths = resolveInputs(input, allowDirectoryInput)
                val result = runCatching {
                    withContext(Dispatchers.IO) {
                        when (function) {
                        "图片→PDF" -> {
                            val target = uniqueTarget(outputDir, "合并文档", "pdf")
                            val pages = imagesToPdf(paths, target)
                            log = "已生成 $pages 页 PDF\n$target"
                            "已生成 PDF：$target"
                        }
                        "PDF→长图" -> {
                            val target = uniqueTarget(outputDir, ToolIo.baseName(paths.first()), "_long.png")
                            val size = pdfToLongImage(paths.first(), target, targetWidth.toIntOrNull() ?: 1080)
                            log = "尺寸 ${size.first}×${size.second}\n$target"
                            "已生成长图：$target"
                        }
                        "图片拼接长图" -> {
                            val target = uniqueTarget(outputDir, "拼接长图", ".png")
                            val size = imagesToLongImage(paths, target, targetWidth.toIntOrNull() ?: 1080)
                            log = "尺寸 ${size.first}×${size.second}\n$target"
                            "已生成长图：$target"
                        }
                        "批量压缩" -> {
                            val outputs = batchConvert(
                                paths = paths,
                                outDir = outputDir,
                                maxSide = maxSide.toIntOrNull() ?: 0,
                                quality = quality.toIntOrNull() ?: 85,
                                formatName = "JPEG",
                                suffix = "_compressed"
                            )
                            log = outputs.joinToString("\n")
                            "完成 ${outputs.size} 张（JPEG）"
                        }
                        "格式转换" -> {
                            val outputs = batchConvert(
                                paths = paths,
                                outDir = outputDir,
                                maxSide = 0,
                                quality = quality.toIntOrNull() ?: 90,
                                formatName = format,
                                suffix = ""
                            )
                            log = outputs.joinToString("\n")
                            "完成 ${outputs.size} 张（$format）"
                        }
                        "图标密度" -> {
                            val outputs = makeIconDensities(paths.first(), outputDir, ToolIo.baseName(paths.first()))
                            log = outputs.joinToString("\n")
                            "已生成 ${outputs.size} 个密度图标"
                        }
                        "EXIF 信息" -> {
                            val rows = readExif(paths.first())
                            log = rows.joinToString("\n") { "${it.first}: ${it.second}" }
                            "已读取 EXIF"
                        }
                        else -> {
                            val target = uniqueTarget(outputDir, ToolIo.baseName(paths.first()), "_frame.png")
                            val ok = extractVideoFrame(paths.first(), target, (frameSecond.toFloatOrNull() ?: 1f) * 1000f)
                            if (!ok) error("抽帧失败，请确认视频可解码")
                            log = target
                            "已保存帧：$target"
                        }
                        }
                    }
                }
                busy = null
                result.onSuccess { status = it to true }
                    .onFailure { status = ("处理失败：${it.message}") to false }
            }
        }, enabled = busy == null && input.isNotBlank())
        if (log.isNotBlank()) {
            SectionCard(title = "输出") { ResultPanel(text = log, maxHeight = 260) }
        }
        SectionCard(title = "能力说明") {
            Text(
                "· 图片→PDF：按 A4 页面等比居中排版。\n" +
                    "· PDF→长图：逐页渲染后纵向拼接，适合聊天记录、发票等长文档。\n" +
                    "· 批量处理：自动按最长边缩放，输出到指定目录。\n" +
                    "· 图标密度：一次生成 mdpi~xxxhdpi 五档 PNG。",
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall
            )
        }
    }
}

/** 解析输入：支持 ; 分隔；目录输入时递归收集图片。 */
private suspend fun resolveInputs(input: String, allowDirectory: Boolean): List<String> =
    withContext(Dispatchers.IO) {
        val raw = input.split(';', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        val out = mutableListOf<String>()
        raw.forEach { path ->
            val file = File(path)
            if (file.isDirectory && allowDirectory) {
                file.walkTopDown()
                    .filter { it.isFile && it.extension.lowercase(Locale.ROOT) in IMAGE_EXTENSIONS }
                    .take(500)
                    .forEach { out += it.absolutePath }
            } else {
                out += path
            }
        }
        out.ifEmpty { error("没有可处理的输入文件") }
    }

private fun uniqueTarget(dir: String, baseName: String, ext: String): String {
    File(dir).mkdirs()
    var candidate = File(dir, "$baseName$ext")
    var index = 1
    while (candidate.exists()) {
        candidate = File(dir, "${baseName}_$index$ext")
        index++
    }
    return candidate.absolutePath
}

private fun decodeSampled(path: String, maxSide: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    if (maxSide > 0) {
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
    }
    val options = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val bitmap = BitmapFactory.decodeFile(path, options) ?: return null
    val longest = max(bitmap.width, bitmap.height)
    if (maxSide > 0 && longest > maxSide) {
        val scale = maxSide.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true
        )
        if (scaled != bitmap) bitmap.recycle()
        return scaled
    }
    return bitmap
}

private fun imagesToPdf(paths: List<String>, target: String): Int {
    val document = PdfDocument()
    var pages = 0
    try {
        paths.forEach { path ->
            val bitmap = decodeSampled(path, 1800) ?: return@forEach
            val pageInfo = PdfDocument.PageInfo.Builder(595, 842, pages + 1).create()
            val page = document.startPage(pageInfo)
            val canvas = page.canvas
            val margin = 24f
            val availableWidth = 595 - margin * 2
            val availableHeight = 842 - margin * 2
            val scale = min(availableWidth / bitmap.width, availableHeight / bitmap.height)
            val width = bitmap.width * scale
            val height = bitmap.height * scale
            val left = (595 - width) / 2f
            val top = (842 - height) / 2f
            canvas.drawBitmap(
                bitmap,
                null,
                RectF(left, top, left + width, top + height),
                Paint(Paint.FILTER_BITMAP_FLAG)
            )
            document.finishPage(page)
            bitmap.recycle()
            pages++
        }
        if (pages == 0) error("没有可转换的图片")
        File(target).parentFile?.mkdirs()
        FileOutputStream(target).use { document.writeTo(it) }
    } finally {
        document.close()
    }
    return pages
}

private fun pdfToLongImage(pdfPath: String, target: String, targetWidth: Int): Pair<Int, Int> {
    val file = File(pdfPath)
    if (!file.exists()) error("PDF 不存在")
    val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    val renderer = PdfRenderer(descriptor)
    try {
        val pages = mutableListOf<Bitmap>()
        var totalHeight = 0
        val maxTotalHeight = min(22000, 16_000_000 / targetWidth.coerceIn(320, 2160))
        for (index in 0 until renderer.pageCount) {
            val page = renderer.openPage(index)
            try {
                val width = targetWidth.coerceIn(320, 2160)
                val height = (page.height.toFloat() / page.width * width).toInt().coerceAtLeast(1)
                if (totalHeight + height > maxTotalHeight) break
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                pages += bitmap
                totalHeight += height
            } finally {
                page.close()
            }
        }
        if (pages.isEmpty()) error("PDF 无可渲染页面")
        val width = pages.maxOf { it.width }
        val result = Bitmap.createBitmap(width, totalHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawColor(Color.WHITE)
        var top = 0
        pages.forEach { bitmap ->
            canvas.drawBitmap(bitmap, (width - bitmap.width) / 2f, top.toFloat(), null)
            top += bitmap.height
            bitmap.recycle()
        }
        saveBitmap(target, result, Bitmap.CompressFormat.PNG, 100)
        val size = result.width to result.height
        result.recycle()
        return size
    } finally {
        renderer.close()
        descriptor.close()
    }
}

private fun imagesToLongImage(paths: List<String>, target: String, targetWidth: Int): Pair<Int, Int> {
    val bitmaps = paths.mapNotNull { decodeSampled(it, targetWidth.coerceIn(320, 2160)) }
    if (bitmaps.isEmpty()) error("没有可拼接的图片")
    val width = bitmaps.maxOf { it.width }
    val totalHeight = bitmaps.sumOf {
        (it.height.toFloat() * width / it.width).toInt().coerceAtLeast(1)
    }.coerceAtMost(min(24000, 16_000_000 / width))
    val result = Bitmap.createBitmap(width, totalHeight, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(result)
    canvas.drawColor(Color.WHITE)
    var top = 0
    for (bitmap in bitmaps) {
        if (top >= totalHeight) break
        val height = (bitmap.height.toFloat() * width / bitmap.width).toInt().coerceAtLeast(1)
        canvas.drawBitmap(
            bitmap,
            null,
            RectF(0f, top.toFloat(), width.toFloat(), (top + height).toFloat()),
            Paint(Paint.FILTER_BITMAP_FLAG)
        )
        top += height
        bitmap.recycle()
    }
    saveBitmap(target, result, Bitmap.CompressFormat.PNG, 100)
    val size = result.width to result.height
    result.recycle()
    return size
}

private suspend fun batchConvert(
    paths: List<String>,
    outDir: String,
    maxSide: Int,
    quality: Int,
    formatName: String,
    suffix: String
): List<String> = withContext(Dispatchers.IO) {
    File(outDir).mkdirs()
    val format = when (formatName) {
        "PNG" -> Bitmap.CompressFormat.PNG
        "WEBP" -> Bitmap.CompressFormat.WEBP
        else -> Bitmap.CompressFormat.JPEG
    }
    val extension = when (formatName) {
        "PNG" -> "png"
        "WEBP" -> "webp"
        else -> "jpg"
    }
    val outputs = mutableListOf<String>()
    paths.forEach { path ->
        val bitmap = decodeSampled(path, if (maxSide > 0) maxSide else 0) ?: return@forEach
        val name = ToolIo.baseName(path) + suffix + "." + extension
        val target = uniqueTarget(outDir, name.substringBeforeLast('.'), "." + extension)
        saveBitmap(target, bitmap, format, quality)
        bitmap.recycle()
        outputs += target
    }
    if (outputs.isEmpty()) error("没有可处理的图片")
    outputs
}

private fun makeIconDensities(input: String, outDir: String, baseName: String): List<String> {
    File(outDir).mkdirs()
    val source = decodeSampled(input, 512) ?: error("无法解码源图")
    val densities = listOf("mdpi" to 48, "hdpi" to 72, "xhdpi" to 96, "xxhdpi" to 144, "xxxhdpi" to 192)
    val outputs = mutableListOf<String>()
    densities.forEach { (density, size) ->
        val scaled = Bitmap.createScaledBitmap(source, size, size, true)
        val target = File(outDir, "${baseName}_$density.png").absolutePath
        saveBitmap(target, scaled, Bitmap.CompressFormat.PNG, 100)
        if (scaled != source) scaled.recycle()
        outputs += target
    }
    source.recycle()
    return outputs
}

private fun readExif(path: String): List<Pair<String, String>> {
    val exif = ExifInterface(path)
    val rows = mutableListOf<Pair<String, String>>()
    fun add(label: String, tag: String) {
        exif.getAttribute(tag)?.takeIf { it.isNotBlank() }?.let { rows += label to it }
    }
    add("拍摄时间", ExifInterface.TAG_DATETIME)
    add("制造商", ExifInterface.TAG_MAKE)
    add("机型", ExifInterface.TAG_MODEL)
    add("方向", ExifInterface.TAG_ORIENTATION)
    add("光圈", ExifInterface.TAG_F_NUMBER)
    add("曝光时间", ExifInterface.TAG_EXPOSURE_TIME)
    add("ISO", ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
    add("焦距", ExifInterface.TAG_FOCAL_LENGTH)
    add("宽度", ExifInterface.TAG_IMAGE_WIDTH)
    add("高度", ExifInterface.TAG_IMAGE_LENGTH)
    val latLong = exif.latLong
    if (latLong != null) rows += "GPS" to String.format(Locale.US, "%.5f, %.5f", latLong[0], latLong[1])
    if (rows.isEmpty()) rows += "结果" to "该图片没有可读取的 EXIF 信息"
    return rows
}

private fun extractVideoFrame(videoPath: String, target: String, timeMs: Float): Boolean {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(videoPath)
        val bitmap = retriever.getFrameAtTime(
            (timeMs * 1000).toLong(),
            MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        ) ?: return false
        saveBitmap(target, bitmap, Bitmap.CompressFormat.PNG, 100)
        bitmap.recycle()
        true
    } finally {
        retriever.release()
    }
}

private fun saveBitmap(path: String, bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int) {
    File(path).parentFile?.mkdirs()
    ToolIo.openOutput(path).use { output ->
        if (!bitmap.compress(format, quality, output)) error("写入图片失败")
        output.flush()
    }
}
