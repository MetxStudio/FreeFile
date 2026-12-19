package com.freefile.tools.kit

import com.freefile.ui.editor.TextCodec
import com.freefile.ui.editor.TextEncoding
import com.freefile.vfs.EngineSelector
import com.freefile.vfs.VfsEntry
import com.freefile.vfs.joinPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

/**
 * 工具层通用 IO：统一走 FileEngine，避免各工具重复拼接路径/编码探测/原子写。
 * 所有方法均为挂起函数，内部切 IO 线程。
 */
object ToolIo {

    /** 全量读取上限：超过则该工具应改用分块/流式策略。 */
    const val MAX_FULL_READ = 32L * 1024 * 1024

    /** 读取文本（含编码探测），默认最多 8MB。 */
    suspend fun readText(path: String, maxBytes: Int = 8 * 1024 * 1024): Pair<String, TextEncoding> =
        withContext(Dispatchers.IO) {
            val raw = readBytes(path, maxBytes)
            val encoding = TextCodec.detect(raw)
            TextCodec.decode(raw, encoding) to encoding
        }

    suspend fun readBytes(path: String, maxBytes: Int = Int.MAX_VALUE): ByteArray =
        withContext(Dispatchers.IO) {
            val engine = EngineSelector.select(path)
            engine.openInputStream(path).use { input ->
                input.readAtMost(maxBytes)
            }
        }

    /** 读取文件前缀（用于大文件探测/预览）。 */
    suspend fun readPrefix(path: String, maxBytes: Int): ByteArray =
        withContext(Dispatchers.IO) {
            val engine = EngineSelector.select(path)
            engine.openInputStream(path).use { input -> input.readAtMost(maxBytes) }
        }

    /** 原子写入：临时文件 + 重命名，失败不破坏原文件。 */
    suspend fun writeAtomic(path: String, bytes: ByteArray) = withContext(Dispatchers.IO) {
        val engine = EngineSelector.select(path)
        TextCodec.saveAtomically(engine, path, bytes)
    }

    suspend fun writeText(path: String, text: String, encoding: TextEncoding = TextEncoding.UTF8) =
        writeAtomic(path, TextCodec.encode(text, encoding))

    /** 分块拷贝：避免大文件全量入内存。 */
    suspend fun copyEntry(source: String, target: String, onProgress: (Long) -> Unit = {}) =
        withContext(Dispatchers.IO) {
            val srcEngine = EngineSelector.select(source)
            val dstEngine = EngineSelector.select(target)
            var written = 0L
            srcEngine.openInputStream(source).use { input ->
                dstEngine.openOutputStream(target).use { output ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        output.write(buf, 0, read)
                        written += read
                        onProgress(written)
                    }
                    output.flush()
                }
            }
            written
        }

    suspend fun stat(path: String): VfsEntry? = withContext(Dispatchers.IO) {
        runCatching { EngineSelector.select(path).stat(path) }.getOrNull()
    }

    suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { EngineSelector.select(path).exists(path) }.getOrDefault(false)
    }

    suspend fun list(path: String): List<VfsEntry> = withContext(Dispatchers.IO) {
        runCatching { EngineSelector.select(path).list(path) }.getOrDefault(emptyList())
    }

    /** 递归列出目录下所有文件（限制最大条目数，防止误选超大目录卡死）。 */
    suspend fun listFilesRecursive(
        root: String,
        maxEntries: Int = 20000,
        onProgress: (Int) -> Unit = {}
    ): List<VfsEntry> = withContext(Dispatchers.IO) {
        val out = ArrayList<VfsEntry>()
        val stack = ArrayDeque<String>()
        stack.addLast(root)
        while (stack.isNotEmpty() && out.size < maxEntries) {
            val dir = stack.removeLast()
            val children = runCatching { EngineSelector.select(dir).list(dir) }.getOrDefault(emptyList())
            children.forEach { child ->
                if (child.isDirectory) stack.addLast(child.path) else out.add(child)
            }
            onProgress(out.size)
        }
        out
    }

    /** 工具默认输出路径：同目录追加后缀。 */
    fun siblingPath(path: String, suffix: String): String {
        val dir = path.substringBeforeLast('/', "")
        val name = path.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        return joinPath(dir.ifEmpty { "/" }, "$base$suffix$ext")
    }

    /** 输出目录 + 文件名拼接。 */
    fun outputIn(dir: String, name: String): String = joinPath(dir, name)

    fun extensionOf(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    fun baseName(path: String): String {
        val name = path.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) else name
    }

    fun fileName(path: String): String = path.substringAfterLast('/').ifEmpty { path }

    /** 可读大小。 */
    fun humanSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble() / 1024
        var index = 0
        while (value >= 1024 && index < units.lastIndex) {
            value /= 1024
            index++
        }
        return String.format(Locale.US, "%.2f %s", value, units[index])
    }

    /** 唯一输出路径：已存在时自动追加 (n)。 */
    suspend fun uniquePath(dir: String, name: String): String = withContext(Dispatchers.IO) {
        val engine = EngineSelector.select(dir)
        if (!runCatching { engine.exists(joinPath(dir, name)) }.getOrDefault(false)) {
            return@withContext joinPath(dir, name)
        }
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (i < 1000) {
            val candidate = joinPath(dir, "$base($i)$ext")
            if (!runCatching { engine.exists(candidate) }.getOrDefault(false)) return@withContext candidate
            i++
        }
        joinPath(dir, "$base(${System.currentTimeMillis()})$ext")
    }

    private fun InputStream.readAtMost(maxBytes: Int): ByteArray {
        if (maxBytes == Int.MAX_VALUE) return readBytes()
        val out = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
        val buf = ByteArray(64 * 1024)
        var remaining = maxBytes
        while (remaining > 0) {
            val read = read(buf, 0, minOf(buf.size, remaining))
            if (read < 0) break
            out.write(buf, 0, read)
            remaining -= read
        }
        return out.toByteArray()
    }

    fun openOutput(path: String): OutputStream = EngineSelector.select(path).openOutputStream(path)

    fun openInput(path: String): InputStream = EngineSelector.select(path).openInputStream(path)
}
