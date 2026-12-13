package com.freefile.vfs.remote

import com.freefile.FreeFileApp
import com.freefile.data.db.FreeFileDatabase
import com.freefile.data.db.NetworkLocation
import com.freefile.vfs.FileEngine
import com.freefile.vfs.VfsEntry
import com.freefile.vfs.VfsException
import kotlinx.coroutines.delay
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * 网络位置引擎（Sprint 5）。
 * 路径语法：remote://<locationId>/<位置内子路径>（如 remote://a1b2/Docs/file.txt）。
 * 按 location.type 分发到 WebDav/Ftp/Smb/S3 客户端。
 */
object RemoteEngine : FileEngine {

    override val id = "remote"

    const val SCHEME = "remote://"

    private val dao get() = FreeFileDatabase.get(FreeFileApp.instance).networkLocationDao()

    /** 构造 remote 路径。 */
    fun locationPath(locationId: String, subPath: String): String {
        val sub = if (subPath.isEmpty() || subPath == "/") "" else "/${subPath.trim('/')}"
        return "$SCHEME$locationId$sub"
    }

    fun isRemotePath(path: String): Boolean = path.startsWith(SCHEME)

    /** 提取 locationId。 */
    fun locationIdOf(path: String): String =
        path.removePrefix(SCHEME).substringBefore('/')

    /** 提取位置内子路径（"/" 开头）。 */
    fun subPathOf(path: String): String {
        val rest = path.removePrefix(SCHEME)
        val sub = rest.substringAfter('/', "")
        return if (sub.isEmpty()) "/" else "/$sub".replace("//", "/")
    }

    private data class CachedEntries(val timestamp: Long, val entries: List<VfsEntry>)

    private val directoryCache = ConcurrentHashMap<Pair<String, String>, CachedEntries>()

    private suspend fun locationOf(path: String): NetworkLocation {
        val stored = dao.get(locationIdOf(path))
            ?: throw VfsException("网络位置不存在（可能已被删除）")
        if (stored.password.isNotEmpty() && !RemoteCredentials.isEncrypted(stored)) {
            dao.upsert(RemoteCredentials.encrypt(stored))
        }
        return RemoteCredentials.decrypt(stored)
    }

    private fun clientFor(location: NetworkLocation): RemoteClient = when (val type = location.type) {
        RemoteTypes.WEBDAV -> WebDavClient(location)
        RemoteTypes.FTP, RemoteTypes.FTPS -> FtpClient(location)
        RemoteTypes.SFTP -> SftpClient(location)
        RemoteTypes.SMB -> SmbClient(location)
        RemoteTypes.S3 -> S3Client(location)
        else -> throw VfsException("不支持的网络类型: $type")
    }

    private suspend fun clientFor(path: String): RemoteClient = clientFor(locationOf(path))

    private suspend fun <T> withRetry(block: suspend () -> T): T {
        var last: Exception? = null
        repeat(2) { attempt ->
            try {
                return block()
            } catch (e: Exception) {
                last = e
                if (attempt == 0) delay(300)
            }
        }
        throw last ?: VfsException("远程操作失败")
    }

    private fun invalidate(locationId: String) {
        directoryCache.keys.removeIf { it.first == locationId }
    }

    // ---------- FileEngine 实现 ----------

    override fun isAvailable(): Boolean = true

    override fun canAccess(path: String): Boolean = isRemotePath(path)

    override suspend fun list(path: String): List<VfsEntry> {
        val key = locationIdOf(path) to subPathOf(path)
        directoryCache[key]?.let { cached ->
            if (System.currentTimeMillis() - cached.timestamp < 20_000L) return cached.entries
        }
        val entries = withRetry { clientFor(path).use { it.list(key.second) } }
        directoryCache[key] = CachedEntries(System.currentTimeMillis(), entries)
        return entries
    }

    override suspend fun stat(path: String): VfsEntry? =
        withRetry { clientFor(path).use { it.stat(subPathOf(path)) } }

    override suspend fun exists(path: String): Boolean =
        try { stat(path) != null } catch (_: Exception) { false }

    override suspend fun mkdir(path: String): Boolean {
        clientFor(path).use { it.mkdir(subPathOf(path)) }
        invalidate(locationIdOf(path))
        return true
    }

    override suspend fun mkdirs(path: String): Boolean {
        clientFor(path).use { client ->
            val sub = subPathOf(path)
            var cur = ""
            for (seg in sub.trim('/').split('/').filter { it.isNotEmpty() }) {
                cur = "$cur/$seg"
                try {
                    client.mkdir(cur)
                } catch (e: Exception) {
                    val existing = client.stat(cur)
                    if (existing?.isDirectory != true) throw e
                }
            }
        }
        invalidate(locationIdOf(path))
        return true
    }

    override suspend fun rename(oldPath: String, newPath: String): Boolean {
        require(isRemotePath(newPath)) { "rename 目标必须是 remote:// 路径" }
        require(locationIdOf(oldPath) == locationIdOf(newPath)) { "rename 不能跨网络位置" }
        clientFor(oldPath).use { it.rename(subPathOf(oldPath), subPathOf(newPath)) }
        invalidate(locationIdOf(oldPath))
        return true
    }

    override suspend fun delete(path: String, recursive: Boolean): Boolean {
        clientFor(path).use { it.delete(subPathOf(path), recursive) }
        invalidate(locationIdOf(path))
        return true
    }

    override fun openInputStream(path: String): InputStream = openRemoteInputStream(path, 0L)

    /** 供本地暂存文件断点续传使用。 */
    fun openRemoteInputStream(path: String, offset: Long): InputStream {
        // 同步接口：内部仍走阻塞 IO（调用方已在 IO 上下文）
        return blockingClient(path).use { it.read(subPathOf(path), offset) }
    }

    override fun openOutputStream(path: String): OutputStream {
        invalidate(locationIdOf(path))
        return blockingClient(path).use { it.write(subPathOf(path)) }
    }

    private fun blockingClient(path: String): RemoteClient =
        clientFor(kotlinx.coroutines.runBlocking { locationOf(path) })

    /** 网络目录大小不递归计算（避免流量消耗），返回 0。 */
    override suspend fun sizeOf(path: String): Long = 0

    // ---------- 工具 ----------

    private inline fun <T> RemoteClient.use(block: (RemoteClient) -> T): T =
        try { block(this) } finally { close() }
}
