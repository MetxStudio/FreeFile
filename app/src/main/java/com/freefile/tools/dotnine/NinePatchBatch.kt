package com.freefile.tools.dotnine

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.documentfile.provider.DocumentFile

data class DotNineBatchSource(
    val uri: Uri,
    val displayName: String
)

data class DotNineBatchItemResult(
    val sourceName: String,
    val outputName: String? = null,
    val error: String? = null
) {
    val success: Boolean get() = error == null
}

data class DotNineBatchReport(
    val items: List<DotNineBatchItemResult>
) {
    val successCount: Int get() = items.count { it.success }
    val failureCount: Int get() = items.size - successCount
}

/** 在调用方提供的后台线程中批量转换，所有输出均为新建文件。 */
fun exportNinePatchBatch(
    context: Context,
    sources: List<DotNineBatchSource>,
    destination: Uri,
    onProgress: (completed: Int, total: Int) -> Unit = { _, _ -> }
): DotNineBatchReport {
    val directory = DocumentFile.fromTreeUri(context, destination)
        ?: throw IllegalArgumentException("无法打开导出目录")
    val usedNames = directory.listFiles()
        .mapNotNullTo(mutableSetOf()) { it.name?.lowercase() }
    val results = mutableListOf<DotNineBatchItemResult>()

    sources.forEachIndexed { index, source ->
        var output: DocumentFile? = null
        var bitmap: Bitmap? = null
        try {
            val pair = context.contentResolver.openInputStream(source.uri)?.use {
                loadNinePatch(it, source.displayName)
            } ?: throw IllegalArgumentException("无法读取源图片")
            bitmap = pair.first

            var nameIndex = 0
            var outputName = ninePatchOutputName(source.displayName, nameIndex)
            while (!usedNames.add(outputName.lowercase())) {
                nameIndex++
                outputName = ninePatchOutputName(source.displayName, nameIndex)
            }

            val created = directory.createFile("image/png", outputName)
                ?: throw IllegalStateException("无法创建输出文件")
            output = created
            context.contentResolver.openOutputStream(created.uri, "wt")?.use {
                writeNinePatch(it, pair.first, pair.second)
            } ?: throw IllegalStateException("无法写入输出文件")
            val actualName = created.name ?: outputName
            usedNames.add(actualName.lowercase())
            results.add(DotNineBatchItemResult(source.displayName, outputName = actualName))
        } catch (e: Exception) {
            runCatching { output?.delete() }
            results.add(DotNineBatchItemResult(
                sourceName = source.displayName,
                error = e.message ?: e.javaClass.simpleName
            ))
        } finally {
            bitmap?.takeIf { !it.isRecycled }?.recycle()
            onProgress(index + 1, sources.size)
        }
    }
    return DotNineBatchReport(results)
}
