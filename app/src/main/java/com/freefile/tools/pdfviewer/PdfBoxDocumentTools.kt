package com.freefile.tools.pdfviewer

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper

/** PdfBox-Android (Apache-2.0) document outline entry, with a zero-based page index. */
data class PdfOutlineEntry(
    val title: String,
    val pageIndex: Int,
    val depth: Int
)

/** One page containing at least one text match. */
data class PdfTextMatch(
    val pageIndex: Int,
    val matchCount: Int,
    val snippet: String
)

/** Short-lived PdfBox operations. Every PDDocument is confined to one IO operation and closed. */
internal object PdfBoxDocumentTools {
    private val whitespace = Regex("\\s+")

    @Synchronized
    private fun initialize(context: Context) {
        PDFBoxResourceLoader.init(context.applicationContext)
    }

    suspend fun readOutline(context: Context, uri: Uri): List<PdfOutlineEntry> =
        withContext(Dispatchers.IO) {
            initialize(context)
            val operationContext = currentCoroutineContext()
            operationContext.ensureActive()
            withDocument(context, uri) { document ->
                val outline = document.documentCatalog.documentOutline ?: return@withDocument emptyList()
                val result = mutableListOf<PdfOutlineEntry>()
                val visited = Collections.newSetFromMap(
                    IdentityHashMap<PDOutlineItem, Boolean>()
                )

                fun visit(item: PDOutlineItem?, depth: Int) {
                    operationContext.ensureActive()
                    if (item == null || depth > 64 || visited.size >= 5_000 || !visited.add(item)) return
                    val page = runCatching { item.findDestinationPage(document) }.getOrNull()
                    if (page != null) {
                        val pageIndex = document.pages.indexOf(page)
                        if (pageIndex in 0 until document.numberOfPages) {
                            result += PdfOutlineEntry(
                                title = item.title.orEmpty().trim(),
                                pageIndex = pageIndex,
                                depth = depth
                            )
                        }
                    }
                    visit(item.firstChild, depth + 1)
                    visit(item.nextSibling, depth)
                }

                visit(outline.firstChild, 0)
                result
            }
        }

    suspend fun searchText(context: Context, uri: Uri, rawQuery: String): List<PdfTextMatch> =
        withContext(Dispatchers.IO) {
            val query = rawQuery.trim()
            if (query.isEmpty()) return@withContext emptyList()
            initialize(context)
            val operationContext = currentCoroutineContext()
            operationContext.ensureActive()
            withDocument(context, uri) { document ->
                val results = mutableListOf<PdfTextMatch>()
                val stripper = PDFTextStripper()
                for (pageIndex in 0 until document.numberOfPages) {
                    operationContext.ensureActive()
                    stripper.startPage = pageIndex + 1
                    stripper.endPage = pageIndex + 1
                    val text = stripper.getText(document)
                        .replace(whitespace, " ")
                        .trim()
                    operationContext.ensureActive()
                    if (text.isEmpty()) continue

                    var matchCount = 0
                    var firstMatch = -1
                    var matchIndex = text.indexOf(query, ignoreCase = true)
                    while (matchIndex >= 0) {
                        if (firstMatch < 0) firstMatch = matchIndex
                        matchCount++
                        matchIndex = text.indexOf(
                            query,
                            startIndex = matchIndex + query.length,
                            ignoreCase = true
                        )
                    }
                    if (matchCount > 0) {
                        results += PdfTextMatch(
                            pageIndex = pageIndex,
                            matchCount = matchCount,
                            snippet = snippetAround(text, firstMatch, query.length)
                        )
                    }
                }
                results
            }
        }

    private fun snippetAround(text: String, matchStart: Int, queryLength: Int): String {
        val start = (matchStart - 48).coerceAtLeast(0)
        val end = (matchStart + queryLength + 96).coerceAtMost(text.length)
        return buildString {
            if (start > 0) append('…')
            append(text.substring(start, end))
            if (end < text.length) append('…')
        }
    }

    private fun <T> withDocument(context: Context, uri: Uri, block: (PDDocument) -> T): T {
        return if (uri.scheme == ContentResolver.SCHEME_FILE || uri.scheme == null) {
            val file = File(uri.path ?: throw IOException("Invalid PDF path"))
            PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use(block)
        } else {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Cannot open PDF")
            input.buffered().use { buffered ->
                PDDocument.load(buffered, MemoryUsageSetting.setupTempFileOnly()).use(block)
            }
        }
    }
}
