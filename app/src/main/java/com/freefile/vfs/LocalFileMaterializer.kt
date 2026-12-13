package com.freefile.vfs

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import com.freefile.vfs.remote.RemoteEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.UUID

/** 将 SAF、远程或压缩包内文件流式落到缓存，供只接受本地文件的查看器使用。 */
object LocalFileMaterializer {

    fun materialize(context: Context, sourcePath: String, cacheGroup: String): File {
        val dir = File(context.cacheDir, cacheGroup).apply { mkdirs() }
        val sourceName = sourcePath.substringAfterLast('/').substringAfterLast('#')
            .ifBlank { "document" }
        val id = UUID.nameUUIDFromBytes(sourcePath.toByteArray(Charsets.UTF_8)).toString()
        val dest = File(dir, "$id-$sourceName")
        val temp = File(dir, "$id.part")
        val meta = File(dir, "$id.meta")
        val remote = sourcePath.startsWith("remote://")
        val remoteEntry = if (remote) {
            runCatching { runBlocking { RemoteEngine.stat(sourcePath) } }.getOrNull()
        } else null
        val signature = remoteEntry?.let { "${it.size}:${it.lastModified}" }.orEmpty()
        val matchingTemp = temp.isFile && signature.isNotEmpty() &&
            runCatching { meta.readText() }.getOrNull() == signature
        if (temp.exists() && remote && !matchingTemp) temp.delete()
        val complete = matchingTemp && remoteEntry != null && temp.length() == remoteEntry.size
        try {
            if (!complete) {
                val resume = matchingTemp && temp.length() > 0L
                val input = when {
                    remote -> RemoteEngine.openRemoteInputStream(
                        sourcePath, if (resume) temp.length() else 0L
                    )
                    sourcePath.startsWith("content://") ->
                        context.contentResolver.openInputStream(Uri.parse(sourcePath))
                            ?: throw VfsException("无法打开 $sourcePath")
                    else -> EngineSelector.select(sourcePath).openInputStream(sourcePath)
                }
                if (remote && signature.isNotEmpty()) meta.writeText(signature) else meta.delete()
                input.buffered().use { source ->
                    FileOutputStream(temp, resume).buffered().use { source.copyTo(it) }
                }
            }
            if (dest.exists() && !dest.delete()) throw VfsException("无法替换缓存文件")
            if (!temp.renameTo(dest)) {
                temp.copyTo(dest, overwrite = true)
                temp.delete()
            }
            meta.delete()
            return dest
        } catch (t: Throwable) {
            if (!remote || signature.isEmpty()) {
                temp.delete()
                meta.delete()
            }
            throw t
        }
    }

    /** 保留目录结构暂存 VFS 条目，供归档等本地库处理。 */
    suspend fun materializeEntry(context: Context, entry: VfsEntry, destDir: File): File {
        if (!requiresLocalFile(entry.path)) return File(entry.path)
        val dest = File(destDir, entry.name.replace("/", "_").replace("\\", "_"))
        if (entry.isDirectory) {
            dest.mkdirs()
            EngineSelector.select(entry.path).list(entry.path).forEach { child ->
                materializeEntry(context, child, dest)
            }
            return dest
        }
        val temp = File(destDir, "${dest.name}.part")
        try {
            val input = if (entry.path.startsWith("content://")) {
                context.contentResolver.openInputStream(Uri.parse(entry.path))
                    ?: throw VfsException("无法打开 ${entry.path}")
            } else {
                EngineSelector.select(entry.path).openInputStream(entry.path)
            }
            input.buffered().use { source ->
                temp.outputStream().buffered().use { source.copyTo(it) }
            }
            if (dest.exists()) dest.delete()
            if (!temp.renameTo(dest)) {
                temp.copyTo(dest, overwrite = true)
                temp.delete()
            }
            return dest
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    fun writeFile(
        context: Context,
        source: File,
        destinationPath: String,
        isCancelled: () -> Boolean = { false }
    ) {
        if (isCancelled()) throw CancellationException("任务已取消")
        val output = if (destinationPath.startsWith("content://")) {
            context.contentResolver.openOutputStream(Uri.parse(destinationPath), "wt")
                ?: throw VfsException("无法写入 $destinationPath")
        } else {
            EngineSelector.select(destinationPath).openOutputStream(destinationPath)
        }
        output.buffered().use { target -> copyWithCheckpoint(source, target, isCancelled) }
    }

    suspend fun uploadTree(
        context: Context,
        source: File,
        destinationPath: String,
        isCancelled: () -> Boolean = { false }
    ) {
        if (isCancelled()) throw CancellationException("任务已取消")
        if (destinationPath.startsWith("content://")) {
            val root = DocumentFile.fromTreeUri(context, Uri.parse(destinationPath))
                ?: throw VfsException("无法打开 SAF 目标目录")
            require(source.isDirectory) { "SAF 目录上传需要本地源目录" }
            source.listFiles()?.forEach { uploadSafEntry(context, it, root, isCancelled) }
            return
        }
        if (source.isDirectory) {
            EngineSelector.select(destinationPath).mkdirs(destinationPath)
            source.listFiles()?.forEach { child ->
                uploadTree(context, child, joinPath(destinationPath, child.name), isCancelled)
            }
        } else {
            writeFile(context, source, destinationPath, isCancelled)
        }
    }

    private fun uploadSafEntry(
        context: Context,
        source: File,
        parent: DocumentFile,
        isCancelled: () -> Boolean
    ) {
        if (isCancelled()) throw CancellationException("任务已取消")
        if (source.isDirectory) {
            val existing = parent.findFile(source.name)
            val target = when {
                existing == null -> parent.createDirectory(source.name)
                existing.isDirectory -> existing
                else -> throw VfsException("SAF 目标存在同名文件: ${source.name}")
            } ?: throw VfsException("无法在 SAF 目标创建目录: ${source.name}")
            source.listFiles()?.forEach { uploadSafEntry(context, it, target, isCancelled) }
            return
        }
        val extension = source.extension.lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: "application/octet-stream"
        val existing = parent.findFile(source.name)
        val target = when {
            existing == null -> parent.createFile(mime, source.name)
            existing.isFile -> existing
            else -> throw VfsException("SAF 目标存在同名目录: ${source.name}")
        } ?: throw VfsException("无法在 SAF 目标创建文件: ${source.name}")
        context.contentResolver.openOutputStream(target.uri, "wt")?.buffered()?.use { output ->
            copyWithCheckpoint(source, output, isCancelled)
        } ?: throw VfsException("无法写入 SAF 文件: ${source.name}")
    }

    private fun copyWithCheckpoint(source: File, target: OutputStream, isCancelled: () -> Boolean) {
        source.inputStream().buffered().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                if (isCancelled()) throw CancellationException("任务已取消")
                val count = input.read(buffer)
                if (count < 0) break
                target.write(buffer, 0, count)
            }
            target.flush()
        }
    }

    fun requiresLocalFile(path: String): Boolean =
        path.startsWith("remote://") || path.startsWith("content://") || path.contains("#/")
}
