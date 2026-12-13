package com.freefile.vfs.remote

import com.freefile.data.db.NetworkLocation
import com.freefile.vfs.VfsEntry
import com.freefile.vfs.VfsException
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream

/** SFTP 客户端：每次操作使用独立会话，流关闭时同时释放 channel/session。 */
class SftpClient(private val loc: NetworkLocation) : RemoteClient {

    private data class Connection(val session: Session, val channel: ChannelSftp) {
        fun close() {
            runCatching { channel.disconnect() }
            runCatching { session.disconnect() }
        }
    }

    private fun connect(): Connection {
        val session = JSch().getSession(loc.username, loc.host, loc.port)
        return try {
            session.setPassword(loc.password)
            session.setConfig("StrictHostKeyChecking", "no")
            session.timeout = CONNECT_TIMEOUT_MS
            session.setServerAliveInterval(15_000)
            session.setServerAliveCountMax(2)
            session.connect(CONNECT_TIMEOUT_MS)
            val channel = session.openChannel("sftp") as ChannelSftp
            channel.connect(CONNECT_TIMEOUT_MS)
            Connection(session, channel)
        } catch (e: Exception) {
            runCatching { session.disconnect() }
            throw VfsException("SFTP 连接失败: ${e.message ?: e.javaClass.simpleName}", e)
        }
    }

    private suspend fun <T> withSftp(block: (ChannelSftp) -> T): T = withContext(Dispatchers.IO) {
        val connection = connect()
        try {
            block(connection.channel)
        } catch (e: SftpException) {
            throw VfsException("SFTP 操作失败: ${e.message}", e)
        } finally {
            connection.close()
        }
    }

    private fun remote(path: String): String {
        val base = loc.basePath.trim().trim('/')
        val sub = path.trim('/')
        return when {
            base.isEmpty() && sub.isEmpty() -> "/"
            base.isEmpty() -> "/$sub"
            sub.isEmpty() -> "/$base"
            else -> "/$base/$sub"
        }
    }

    private fun logical(path: String): String = if (path.startsWith("/")) path else "/$path"

    private fun join(dir: String, name: String): String =
        (if (dir == "/") "" else dir.trimEnd('/')) + "/" + name

    private fun entry(path: String, name: String, attrs: ChannelSftp.LsEntry): VfsEntry =
        VfsEntry(
            path = RemoteEngine.locationPath(loc.id, join(logical(path), name)),
            name = name,
            isDirectory = attrs.attrs.isDir,
            size = attrs.attrs.size,
            lastModified = attrs.attrs.mTime.toLong() * 1000L,
            isHidden = name.startsWith(".")
        )

    override suspend fun list(dir: String): List<VfsEntry> = withSftp { channel ->
        channel.ls(remote(dir)).mapNotNull { item ->
            val name = item.filename
            if (name == "." || name == "..") null else entry(dir, name, item)
        }
    }

    override suspend fun stat(path: String): VfsEntry? = withSftp { channel ->
        try {
            val attrs = channel.lstat(remote(path))
            val name = path.trimEnd('/').substringAfterLast('/').ifEmpty { loc.name }
            VfsEntry(
                path = RemoteEngine.locationPath(loc.id, logical(path)),
                name = name,
                isDirectory = attrs.isDir,
                size = attrs.size,
                lastModified = attrs.mTime.toLong() * 1000L,
                isHidden = name.startsWith(".")
            )
        } catch (e: SftpException) {
            if (e.id == 2) null else throw e
        }
    }

    override suspend fun mkdir(path: String) = withSftp { channel ->
        channel.mkdir(remote(path))
    }

    override suspend fun delete(path: String, recursive: Boolean): Unit = withSftp { channel ->
        deleteRecursive(channel, path, recursive)
    }

    private fun deleteRecursive(channel: ChannelSftp, path: String, recursive: Boolean) {
        val rp = remote(path)
        val attrs = channel.lstat(rp)
        if (attrs.isDir) {
            if (recursive) {
                channel.ls(rp).forEach { item ->
                    if (item.filename != "." && item.filename != "..") {
                        deleteRecursive(channel, join(path, item.filename), true)
                    }
                }
            }
            channel.rmdir(rp)
        } else {
            channel.rm(rp)
        }
    }

    override suspend fun rename(oldPath: String, newPath: String) = withSftp { channel ->
        channel.rename(remote(oldPath), remote(newPath))
    }

    override fun read(path: String): InputStream = read(path, 0L)

    override fun read(path: String, offset: Long): InputStream {
        val connection = connect()
        val stream = try {
            if (offset > 0L) connection.channel.get(remote(path), null, offset)
            else connection.channel.get(remote(path))
        } catch (e: Exception) {
            connection.close()
            throw VfsException("SFTP 打开文件失败", e)
        }
        return object : InputStream() {
            override fun read(): Int = stream.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = stream.read(b, off, len)
            override fun available(): Int = stream.available()
            override fun close() {
                runCatching { stream.close() }
                connection.close()
            }
        }
    }

    override fun write(path: String): OutputStream {
        val connection = connect()
        val stream = try {
            connection.channel.put(remote(path), ChannelSftp.OVERWRITE)
        } catch (e: Exception) {
            connection.close()
            throw VfsException("SFTP 写入失败", e)
        }
        return object : OutputStream() {
            override fun write(b: Int) = stream.write(b)
            override fun write(b: ByteArray, off: Int, len: Int) = stream.write(b, off, len)
            override fun flush() = stream.flush()
            override fun close() {
                runCatching { stream.close() }
                connection.close()
            }
        }
    }

    override fun close() = Unit

    private companion object {
        const val CONNECT_TIMEOUT_MS = 15_000
    }
}
