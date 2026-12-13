package com.freefile.tools.dotnine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * 点九（NinePatch）引导线模型。
 *
 * 一张 .9.png 是在内容图外围加一圈 1px 边框：
 *  - 上边（row=0）：水平可拉伸区域
 *  - 左边（col=0）：垂直可拉伸区域
 *  - 下边（row=h+1）：水平内容（内边距）区域
 *  - 右边（col=w+1）：垂直内容（内边距）区域
 * 引导像素为纯黑不透明（#FF000000），其余边框像素透明。
 */
data class NinePatchGuide(
    val contentWidth: Int,
    val contentHeight: Int,
    val top: BooleanArray,
    val left: BooleanArray,
    val bottom: BooleanArray,
    val right: BooleanArray
) {
    fun copyOf(): NinePatchGuide = NinePatchGuide(
        contentWidth = contentWidth,
        contentHeight = contentHeight,
        top = top.copyOf(),
        left = left.copyOf(),
        bottom = bottom.copyOf(),
        right = right.copyOf()
    )

    /** 用另一个同尺寸快照原地覆盖（保持数组引用，供撤销/重做使用）。 */
    fun restoreFrom(other: NinePatchGuide) {
        System.arraycopy(other.top, 0, top, 0, top.size)
        System.arraycopy(other.left, 0, left, 0, left.size)
        System.arraycopy(other.bottom, 0, bottom, 0, bottom.size)
        System.arraycopy(other.right, 0, right, 0, right.size)
    }

    fun clear() {
        top.fill(false)
        left.fill(false)
        bottom.fill(false)
        right.fill(false)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NinePatchGuide) return false
        return contentWidth == other.contentWidth &&
            contentHeight == other.contentHeight &&
            top.contentEquals(other.top) &&
            left.contentEquals(other.left) &&
            bottom.contentEquals(other.bottom) &&
            right.contentEquals(other.right)
    }

    override fun hashCode(): Int {
        var result = contentWidth
        result = 31 * result + contentHeight
        result = 31 * result + top.contentHashCode()
        result = 31 * result + left.contentHashCode()
        result = 31 * result + bottom.contentHashCode()
        result = 31 * result + right.contentHashCode()
        return result
    }
}

/** 判断文件名是否为点九文件。 */
fun isNinePatchFile(name: String): Boolean =
    name.endsWith(".9.png", ignoreCase = true)

/** 从本地文件加载点九：返回（内容位图，引导线）。 */
fun loadNinePatch(file: File): Pair<Bitmap, NinePatchGuide> =
    file.inputStream().use { loadNinePatch(it, file.name) }

/** 从输入流加载点九（content:// 等场景）。 */
fun loadNinePatch(input: InputStream, displayName: String): Pair<Bitmap, NinePatchGuide> {
    val full = BitmapFactory.decodeStream(input)
        ?: throw IllegalArgumentException("无法解码图片：$displayName")
    return if (isNinePatchFile(displayName) && full.width > 2 && full.height > 2) {
        // 必须在回收全图前提取引导线
        val guide = extractGuide(full)
        val content = Bitmap.createBitmap(full, 1, 1, full.width - 2, full.height - 2)
        if (content !== full) full.recycle()
        content to guide
    } else {
        // 普通 PNG 也要能直接转换为合法点九：上/左至少各有一个拉伸段。
        // 默认只拉伸中心像素，下/右覆盖全部内容，尽量避免改变原图四角的观感。
        full to defaultGuide(full.width, full.height)
    }
}

/** 从带边框的位图中提取引导线（黑像素视为已标记）。 */
private fun extractGuide(bmp: Bitmap): NinePatchGuide {
    val w = bmp.width - 2
    val h = bmp.height - 2
    val top = BooleanArray(w) { isBlackPixel(bmp.getPixel(it + 1, 0)) }
    val left = BooleanArray(h) { isBlackPixel(bmp.getPixel(0, it + 1)) }
    val bottom = BooleanArray(w) { isBlackPixel(bmp.getPixel(it + 1, bmp.height - 1)) }
    val right = BooleanArray(h) { isBlackPixel(bmp.getPixel(bmp.width - 1, it + 1)) }
    return NinePatchGuide(w, h, top, left, bottom, right)
}

private fun defaultGuide(w: Int, h: Int) = NinePatchGuide(
    contentWidth = w,
    contentHeight = h,
    top = BooleanArray(w).also { it[w / 2] = true },
    left = BooleanArray(h).also { it[h / 2] = true },
    bottom = BooleanArray(w) { true },
    right = BooleanArray(h) { true }
)

private fun withRequiredStretchMarkers(guide: NinePatchGuide): NinePatchGuide {
    if (guide.top.any { it } && guide.left.any { it }) return guide
    return guide.copyOf().also {
        if (!it.top.any { mark -> mark }) it.top[it.contentWidth / 2] = true
        if (!it.left.any { mark -> mark }) it.left[it.contentHeight / 2] = true
    }
}

private fun isBlackPixel(color: Int): Boolean {
    val alpha = (color ushr 24) and 0xFF
    val r = (color shr 16) and 0xFF
    val g = (color shr 8) and 0xFF
    val b = color and 0xFF
    return alpha >= 128 && r < 128 && g < 128 && b < 128
}

/** 合成带 1px 边框的标准点九位图，边框只包含纯黑和全透明像素。 */
fun renderNinePatch(content: Bitmap, guide: NinePatchGuide): Bitmap {
    val w = content.width
    val h = content.height
    require(guide.contentWidth == w && guide.contentHeight == h) { "引导线尺寸与图片不一致" }
    val safeGuide = withRequiredStretchMarkers(guide)
    val out = Bitmap.createBitmap(w + 2, h + 2, Bitmap.Config.ARGB_8888)
    out.eraseColor(AndroidColor.TRANSPARENT)

    val pixels = IntArray(w * h)
    content.getPixels(pixels, 0, w, 0, 0, w, h)
    out.setPixels(pixels, 0, w + 2, 1, 1, w, h)
    for (x in 0 until w) {
        if (safeGuide.top[x]) out.setPixel(x + 1, 0, AndroidColor.BLACK)
        if (safeGuide.bottom[x]) out.setPixel(x + 1, h + 1, AndroidColor.BLACK)
    }
    for (y in 0 until h) {
        if (safeGuide.left[y]) out.setPixel(0, y + 1, AndroidColor.BLACK)
        if (safeGuide.right[y]) out.setPixel(w + 1, y + 1, AndroidColor.BLACK)
    }
    return out
}

/**
 * 原子保存为 .9.png。先写同目录临时文件，替换失败时恢复原文件，避免截断原图。
 * replaceExisting=false 用于转换输出，目标已存在时直接失败而不覆盖。
 */
fun saveNinePatch(
    file: File,
    content: Bitmap,
    guide: NinePatchGuide,
    replaceExisting: Boolean = true
) {
    val parent = file.absoluteFile.parentFile
        ?: throw IOException("无法确定输出目录")
    if (!parent.exists() && !parent.mkdirs()) throw IOException("无法创建输出目录")
    val suffix = "${System.nanoTime()}.tmp"
    val temp = File(parent, ".${file.name}.$suffix")
    var backup: File? = null
    try {
        temp.outputStream().buffered().use { writeNinePatch(it, content, guide) }
        if (!replaceExisting && file.exists()) throw IOException("输出文件已存在")
        if (file.exists()) {
            if (!replaceExisting) throw IOException("输出文件已存在")
            backup = File(parent, ".${file.name}.$suffix.bak")
            if (!file.renameTo(backup)) throw IOException("无法备份原文件")
        }
        if (!temp.renameTo(file)) {
            backup?.renameTo(file)
            throw IOException("无法写入输出文件")
        }
        backup?.delete()
    } finally {
        temp.delete()
        val old = backup
        if (old != null && old.exists() && !file.exists()) old.renameTo(file)
    }
}

/** 点九输出基础名；同时去掉普通 .png 和已有 .9.png 后缀。 */
fun ninePatchBaseName(name: String): String = when {
    isNinePatchFile(name) -> name.dropLast(5)
    name.endsWith(".png", ignoreCase = true) -> name.dropLast(4)
    else -> name
}.ifEmpty { "image" }

/** 所有候选名都以 .9.png 结尾，确保 Android 构建链按点九资源处理。 */
fun ninePatchOutputName(sourceName: String, index: Int): String {
    val base = ninePatchBaseName(sourceName)
    return if (index == 0) "$base.9.png" else "$base-$index.9.png"
}

/** 为普通 PNG 或已有 .9.png 选择不覆盖自身、也不覆盖其他文件的新输出名。 */
fun nextAvailableNinePatchFile(source: File): File {
    val parent = source.absoluteFile.parentFile
        ?: throw IOException("无法确定输出目录")
    var index = 0
    while (true) {
        val candidate = File(parent, ninePatchOutputName(source.name, index))
        if (!candidate.exists() && candidate.absoluteFile != source.absoluteFile) return candidate
        index++
    }
}

/** 写入 .9.png 到任意输出流（SAF 导出场景）。 */
fun writeNinePatch(out: OutputStream, content: Bitmap, guide: NinePatchGuide) {
    val bmp = renderNinePatch(content, guide)
    try {
        if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) {
            throw IOException("PNG 编码失败")
        }
    } finally {
        bmp.recycle()
    }
    out.flush()
}

/** 单轴的九宫格切分：[0, start) 固定前段、[start, end) 拉伸段、[end, length) 固定后段。 */
private data class AxisSlice(
    val length: Int,
    val stretchStart: Int,
    val stretchEnd: Int,
    val hasStretch: Boolean
) {
    /** 给定目标尺寸，返回三段各自的像素长度（无拉伸段时后两段为 0，保持原尺寸）。 */
    fun targetSegments(target: Int): IntArray {
        if (!hasStretch) return intArrayOf(length, 0, 0)
        val fixed = stretchStart + (length - stretchEnd)
        val stretchDst = (target - fixed).coerceAtLeast(0)
        return intArrayOf(stretchStart, stretchDst, length - stretchEnd)
    }
}

private fun sliceAxis(length: Int, marks: BooleanArray): AxisSlice {
    var start = -1
    var end = -1
    for (i in 0 until length) {
        if (marks[i]) {
            if (start == -1) start = i
            end = i + 1
        } else if (start != -1) break // 只取第一个连续段
    }
    return if (start == -1) AxisSlice(length, 0, 0, false)
    else AxisSlice(length, start, end, true)
}

/**
 * 按点九规则把内容图绘制到目标尺寸（单拉伸段，与系统 NinePatch 单段效果一致）。
 * 同时根据下/右引导线绘制紫色内容区（内边距）指示框。
 */
fun drawNinePatchPreview(
    canvas: AndroidCanvas,
    content: Bitmap,
    guide: NinePatchGuide,
    targetW: Int,
    targetH: Int,
    drawContentPadding: Boolean = true
) {
    val col = sliceAxis(content.width, guide.top)
    val row = sliceAxis(content.height, guide.left)
    val cw = col.targetSegments(targetW)
    val ch = row.targetSegments(targetH)

    val srcX = intArrayOf(0, col.stretchStart, col.stretchEnd)
    val srcXEnd = intArrayOf(col.stretchStart, col.stretchEnd, content.width)
    val srcY = intArrayOf(0, row.stretchStart, row.stretchEnd)
    val srcYEnd = intArrayOf(row.stretchStart, row.stretchEnd, content.height)

    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    val src = Rect()
    val dst = RectF()
    var dy = 0f
    for (r in 0..2) {
        if (ch[r] <= 0) { dy += ch[r]; continue }
        var dx = 0f
        for (cIdx in 0..2) {
            if (cw[cIdx] > 0 && srcXEnd[cIdx] > srcX[cIdx] && srcYEnd[r] > srcY[r]) {
                src.set(srcX[cIdx], srcY[r], srcXEnd[cIdx], srcYEnd[r])
                dst.set(dx, dy, dx + cw[cIdx], dy + ch[r])
                canvas.drawBitmap(content, src, dst, paint)
            }
            dx += cw[cIdx]
        }
        dy += ch[r]
    }

    if (drawContentPadding) {
        val padCol = sliceAxis(content.width, guide.bottom)
        val padRow = sliceAxis(content.height, guide.right)
        if (padCol.hasStretch && padRow.hasStretch) {
            val pcw = padCol.targetSegments(targetW)
            val pch = padRow.targetSegments(targetH)
            val left = pcw[0].toFloat()
            val top = pch[0].toFloat()
            val right = targetW - pcw[2].toFloat()
            val bottom = targetH - pch[2].toFloat()
            val padPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AndroidColor.parseColor("#AA7B1FA2")
                style = Paint.Style.STROKE
                strokeWidth = 2f
            }
            canvas.drawRect(left, top, right, bottom, padPaint)
        }
    }
}
