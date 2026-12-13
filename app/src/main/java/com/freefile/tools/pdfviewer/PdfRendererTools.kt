package com.freefile.tools.pdfviewer

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.print.pdf.PrintedPdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.util.LruCache
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private class PdfRendererHandle(
    val descriptor: ParcelFileDescriptor,
    val renderer: PdfRenderer
) {
    fun close() {
        runCatching { renderer.close() }
        runCatching { descriptor.close() }
    }
}

private fun openRenderer(context: Context, uri: Uri): PdfRendererHandle {
    val descriptor = if (uri.scheme == ContentResolver.SCHEME_FILE || uri.scheme == null) {
        ParcelFileDescriptor.open(
            File(uri.path ?: throw IOException("Invalid PDF path")),
            ParcelFileDescriptor.MODE_READ_ONLY
        )
    } else {
        context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IOException("Cannot open PDF")
    }
    return try {
        PdfRendererHandle(descriptor, PdfRenderer(descriptor))
    } catch (t: Throwable) {
        runCatching { descriptor.close() }
        throw t
    }
}

/** Serial PdfRenderer thumbnail access with a small bitmap cache. */
internal class PdfThumbnailProvider private constructor(
    private val handle: PdfRendererHandle
) {
    private val closed = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "pdf-thumbnails").apply { isDaemon = true }
    }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val cache = LruCache<Int, Bitmap>(24)

    suspend fun render(pageIndex: Int, targetWidth: Int, targetHeight: Int): Bitmap? =
        withContext(dispatcher) {
            currentCoroutineContext().ensureActive()
            if (closed.get() || pageIndex !in 0 until handle.renderer.pageCount) return@withContext null
            cache.get(pageIndex)?.let { return@withContext it }

            val source = handle.renderer.openPage(pageIndex)
            try {
                currentCoroutineContext().ensureActive()
                val scale = min(
                    targetWidth.toFloat() / source.width.coerceAtLeast(1),
                    targetHeight.toFloat() / source.height.coerceAtLeast(1)
                ).coerceAtLeast(0.01f)
                val width = (source.width * scale).toInt().coerceAtLeast(1)
                val height = (source.height * scale).toInt().coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                source.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                cache.put(pageIndex, bitmap)
                bitmap
            } finally {
                source.close()
            }
        }

    /** Thread-safe and idempotent; actual renderer close runs after queued thumbnail work. */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        executor.execute { handle.close() }
        executor.shutdown()
    }

    companion object {
        suspend fun open(context: Context, uri: Uri): PdfThumbnailProvider =
            withContext(Dispatchers.IO) {
                val provider = PdfThumbnailProvider(openRenderer(context, uri))
                try {
                    currentCoroutineContext().ensureActive()
                    provider
                } catch (t: Throwable) {
                    provider.close()
                    throw t
                }
            }
    }
}

/** PrintManager adapter backed by a serially accessed PdfRenderer. */
private class PdfPrintDocumentAdapter(
    context: Context,
    private val uri: Uri,
    private val jobName: String
) : PrintDocumentAdapter() {
    private val appContext = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "pdf-print").apply { isDaemon = true }
    }
    @Volatile private var handle: PdfRendererHandle? = null
    @Volatile private var attributes: PrintAttributes? = null
    @Volatile private var finished = false

    override fun onLayout(
        oldAttributes: PrintAttributes,
        newAttributes: PrintAttributes,
        cancellationSignal: CancellationSignal,
        callback: LayoutResultCallback,
        extras: Bundle
    ) {
        executor.execute {
            if (finished) return@execute
            try {
                val renderer = ensureHandle().renderer
                attributes = newAttributes
                if (cancellationSignal.isCanceled) {
                    callback.onLayoutCancelled()
                    return@execute
                }
                val info = PrintDocumentInfo.Builder(jobName)
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .setPageCount(renderer.pageCount)
                    .build()
                callback.onLayoutFinished(info, true)
            } catch (t: Throwable) {
                callback.onLayoutFailed(t.message ?: t.javaClass.simpleName)
            }
        }
    }

    override fun onWrite(
        pages: Array<PageRange>,
        destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal,
        callback: WriteResultCallback
    ) {
        executor.execute {
            if (finished) {
                destination.close()
                return@execute
            }
            var printed: PrintedPdfDocument? = null
            var writeCancelled = false
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(destination).use { output ->
                    val renderer = ensureHandle().renderer
                    val requestedPages = expandPages(pages, renderer.pageCount)
                    val outputDocument = PrintedPdfDocument(
                        appContext,
                        attributes ?: defaultPrintAttributes()
                    )
                    printed = outputDocument
                    for ((outputIndex, pageIndex) in requestedPages.withIndex()) {
                        if (cancellationSignal.isCanceled || writeCancelled) {
                            writeCancelled = true
                            break
                        }
                        val source = renderer.openPage(pageIndex)
                        try {
                            val target = outputDocument.startPage(outputIndex)
                            try {
                                val canvas = target.canvas
                                canvas.drawColor(Color.WHITE)
                                val scale = min(
                                    canvas.width.toFloat() / source.width.coerceAtLeast(1),
                                    canvas.height.toFloat() / source.height.coerceAtLeast(1)
                                )
                                val saveCount = canvas.save()
                                canvas.translate(
                                    (canvas.width - source.width * scale) / 2f,
                                    (canvas.height - source.height * scale) / 2f
                                )
                                canvas.scale(scale, scale)
                                val bitmap = Bitmap.createBitmap(
                                    source.width.coerceAtLeast(1),
                                    source.height.coerceAtLeast(1),
                                    Bitmap.Config.ARGB_8888
                                )
                                try {
                                    bitmap.eraseColor(Color.WHITE)
                                    source.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                    canvas.drawBitmap(bitmap, 0f, 0f, null)
                                } finally {
                                    bitmap.recycle()
                                }
                                canvas.restoreToCount(saveCount)
                            } finally {
                                outputDocument.finishPage(target)
                            }
                        } finally {
                            source.close()
                        }
                    }
                    if (cancellationSignal.isCanceled) writeCancelled = true
                    if (!writeCancelled) {
                        outputDocument.writeTo(output)
                        output.flush()
                    }
                }
                if (writeCancelled) callback.onWriteCancelled() else callback.onWriteFinished(pages)
            } catch (t: Throwable) {
                if (cancellationSignal.isCanceled || writeCancelled) {
                    callback.onWriteCancelled()
                } else {
                    callback.onWriteFailed(t.message ?: t.javaClass.simpleName)
                }
            } finally {
                runCatching { printed?.close() }
            }
        }
    }

    override fun onFinish() {
        if (finished) return
        finished = true
        executor.execute {
            handle?.close()
            handle = null
        }
        executor.shutdown()
    }

    private fun ensureHandle(): PdfRendererHandle =
        handle ?: openRenderer(appContext, uri).also { handle = it }

    private fun expandPages(ranges: Array<PageRange>, pageCount: Int): List<Int> {
        if (pageCount <= 0) return emptyList()
        val result = linkedSetOf<Int>()
        ranges.forEach { range ->
            val start = range.start.coerceAtLeast(0)
            val end = range.end.coerceAtMost(pageCount - 1)
            if (start <= end && start < pageCount) {
                for (pageIndex in start..end) result += pageIndex
            }
        }
        if (result.isEmpty() && ranges.isEmpty()) result.addAll(0 until pageCount)
        return result.toList()
    }

    private fun defaultPrintAttributes(): PrintAttributes =
        PrintAttributes.Builder()
            .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
            .setResolution(PrintAttributes.Resolution("pdf", "PDF", 300, 300))
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build()
}

internal object PdfSystemPrinter {
    fun print(context: Context, uri: Uri, jobName: String) {
        val manager = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
        val attributes = PrintAttributes.Builder()
            .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build()
        manager.print(
            jobName,
            PdfPrintDocumentAdapter(context, uri, jobName),
            attributes
        )
    }
}
