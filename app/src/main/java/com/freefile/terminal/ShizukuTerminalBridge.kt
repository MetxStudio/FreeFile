package com.freefile.terminal

import com.freefile.shell.ShizukuProvider
import rikka.shizuku.Shizuku
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shizuku 的真实远程 shell 流。Shizuku 13 的 newProcess 是隐藏 API，且返回管道而非 PTY；
 * UI 使用本地 TerminalEmulator 显示输出，所有输入只写入远程进程，不写入本地显示进程。
 */
internal class ShizukuTerminalBridge(
    private val onOutput: (ByteArray) -> Unit,
    private val onFinished: () -> Unit
) {
    private val process: Process
    private val writeLock = Any()
    private val finishNotified = AtomicBoolean(false)
    private var outputStream: OutputStream? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    init {
        check(ShizukuProvider.isReady()) { "Shizuku 服务未连接或未授权" }
        check(Shizuku.getVersion() >= 10) { "Shizuku 版本过低，需要 API 10+" }
        process = try {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            method.isAccessible = true
            method.invoke(null, arrayOf("sh", "-i"), null, null) as Process
        } catch (error: Throwable) {
            throw IllegalStateException("当前 Shizuku API 无法启动远程 shell", error)
        }
        outputStream = process.outputStream
        isRunning = true
        startReader(process.inputStream)
        startReader(process.errorStream)
    }

    fun write(text: String) {
        write(text.toByteArray(Charsets.UTF_8))
    }

    fun writeCodePoint(codePoint: Int, ctrlDown: Boolean, altDown: Boolean) {
        val mapped = if (ctrlDown) mapControlCodePoint(codePoint) else codePoint
        if (mapped < 0 || mapped > 0x10FFFF) return
        val text = String(Character.toChars(mapped))
        write((if (altDown) "\u001b" else "") + text)
    }

    private fun write(bytes: ByteArray) {
        synchronized(writeLock) {
            if (!isRunning) return
            try {
                outputStream?.write(bytes)
                outputStream?.flush()
            } catch (error: Throwable) {
                close()
                notifyFinished()
            }
        }
    }

    private fun startReader(stream: InputStream) {
        Thread {
            val buffer = ByteArray(8192)
            try {
                while (isRunning) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    if (count > 0) onOutput(buffer.copyOf(count))
                }
            } catch (_: Throwable) {
                // close() 会关闭流并唤醒读线程；正常退出无需上报两次。
            } finally {
                val endedNaturally = isRunning
                close()
                if (endedNaturally) notifyFinished()
            }
        }.apply {
            name = "terminal-shizuku-reader"
            isDaemon = true
            start()
        }
    }

    fun close() {
        if (!isRunning && outputStream == null) return
        isRunning = false
        synchronized(writeLock) {
            runCatching { outputStream?.close() }
            outputStream = null
        }
        runCatching { process.inputStream.close() }
        runCatching { process.errorStream.close() }
        runCatching { process.destroy() }
    }

    private fun notifyFinished() {
        if (finishNotified.compareAndSet(false, true)) onFinished()
    }
}
