package com.freefile.tools.unzip

import com.github.luben.zstd.ZstdOutputStream
import kotlinx.coroutines.CancellationException
import net.jpountz.lz4.LZ4FrameOutputStream
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream

/** 本地归档创建引擎。所有方法均为阻塞方法，应在 IO 调度器中调用。 */
object CompressionEngine {

	/** 包装输入流并在读取时回调累计字节数，用于实时压缩进度。 */
	private class CountingInputStream(
		input: InputStream,
		private val onBytesRead: (Long) -> Unit
	) : FilterInputStream(input) {
		private var totalRead = 0L
		override fun read(): Int {
			val b = super.read()
			if (b != -1) onBytesRead(++totalRead)
			return b
		}
		override fun read(b: ByteArray, off: Int, len: Int): Int {
			val n = super.read(b, off, len)
			if (n > 0) {
				totalRead += n
				onBytesRead(totalRead)
			}
			return n
		}
	}
	enum class Format(val extension: String) {
		ZIP("zip"), SEVEN_Z("7z"), TAR("tar"), TAR_GZ("tar.gz"), TAR_BZ2("tar.bz2"),
		TAR_XZ("tar.xz"), TAR_ZST("tar.zst"), TAR_LZ4("tar.lz4"),
		GZIP("gz"), XZ("xz"), ZSTD("zst"), LZ4("lz4")
	}

	enum class Level { STORE, FAST, NORMAL, MAXIMUM }

	data class Options(
		val format: Format = Format.ZIP,
		val level: Level = Level.NORMAL,
		val splitMb: Long = 0,
		val deleteSource: Boolean = false,
		val compressEach: Boolean = false
	)

	data class Progress(
		val filesDone: Int,
		val totalFiles: Int,
		val bytesDone: Long,
		val totalBytes: Long,
		val currentFile: String
	)

	fun compress(
		sources: List<File>,
		destination: File,
		options: Options = Options(),
		onProgress: (Progress) -> Unit = {},
		isCancelled: () -> Boolean = { false }
	) {
		require(sources.isNotEmpty()) { "压缩源不能为空" }
		require(sources.all { it.exists() }) { "压缩源不存在" }
		require(options.format == Format.ZIP || options.splitMb == 0L) {
			"分卷仅支持 ZIP 格式"
		}

		val sources = sources.map { it.absoluteFile }
		val output = destination.absoluteFile
		val fileList = sources.flatMap(::collectFiles)
		require(fileList.none { it == output }) { "目标压缩包不能位于压缩源内" }
		val totalBytes = fileList.sumOf { it.length() }
		val totalFiles = fileList.size
		var doneFiles = 0
		var doneBytes = 0L
		// 当前正在压缩的文件已读取字节数（实时进度）
		val currentFileBytes = LongArray(1)
		var lastPercent = -1

		fun checkCancelled() {
			if (isCancelled()) throw CancellationException("已取消")
		}
		fun report(name: String) = onProgress(
			Progress(doneFiles, totalFiles, doneBytes + currentFileBytes[0], totalBytes, name)
		)
		fun completed(file: File) {
			doneFiles++
			doneBytes += file.length()
			currentFileBytes[0] = 0L
			lastPercent = -1
			report(file.name)
		}
		// 实时字节进度回调：仅在百分比变化时上报，避免高频刷新
		fun onBytes(bytes: Long, name: String) {
			currentFileBytes[0] = bytes
			val percent = if (totalBytes > 0)
				((doneBytes + bytes) * 100 / totalBytes).toInt().coerceIn(0, 100) else 0
			if (percent != lastPercent) {
				lastPercent = percent
				report(name)
			}
		}

		// 立即上报总量，使进度条变为确定态（避免一直显示 0/0 与不确定动画）
		report("")

		val jobs: List<Pair<List<File>, File>> = if (options.compressEach) {
			sources.map { source ->
				val base = output.absolutePath.substringBeforeLast('.', output.absolutePath)
				listOf(source) to File("${base}_${source.name}.${options.format.extension}")
			}
		} else listOf(sources to output)

		for ((jobSources, target) in jobs) {
			checkCancelled()
			target.parentFile?.mkdirs()
			if (target.exists()) target.delete()
			when (options.format) {
				Format.ZIP -> writeZip(jobSources, target, options, ::checkCancelled, ::completed, ::onBytes)
				Format.SEVEN_Z -> writeSevenZip(jobSources, target, ::checkCancelled, ::completed, ::onBytes)
				Format.TAR, Format.TAR_GZ, Format.TAR_BZ2, Format.TAR_XZ,
				Format.TAR_ZST, Format.TAR_LZ4 ->
					writeTar(jobSources, target, options.format, ::checkCancelled, ::completed, ::onBytes)
				Format.GZIP, Format.XZ, Format.ZSTD, Format.LZ4 ->
					writeSingle(jobSources, target, options.format, ::checkCancelled, ::completed, ::onBytes)
			}
			if (options.deleteSource) jobSources.forEach { it.deleteRecursively() }
		}
	}

	private fun collectFiles(source: File): List<File> =
		if (source.isFile) listOf(source) else source.walkTopDown().filter { it.isFile }.toList()

	private fun relativePath(root: File, file: File): String =
		if (root.isFile) root.name else file.relativeTo(root).path.replace(File.separatorChar, '/')

	private fun zipParameters(options: Options) = ZipParameters().apply {
		compressionMethod = if (options.level == Level.STORE) CompressionMethod.STORE else CompressionMethod.DEFLATE
		compressionLevel = when (options.level) {
			Level.STORE -> CompressionLevel.NO_COMPRESSION
			Level.FAST -> CompressionLevel.FASTEST
			Level.NORMAL -> CompressionLevel.NORMAL
			Level.MAXIMUM -> CompressionLevel.MAXIMUM
		}
	}

	private fun writeZip(
		sources: List<File>, target: File, options: Options,
		checkCancelled: () -> Unit, completed: (File) -> Unit,
		onBytes: (Long, String) -> Unit
	) {
		val split = options.splitMb > 0
		val splitLength = options.splitMb * 1024L * 1024L
		ZipFile(target).use { zip ->
			for (source in sources) {
				checkCancelled()
				if (source.isFile) {
					if (split) {
						zip.createSplitZipFile(listOf(source), zipParameters(options), true, splitLength)
					} else {
						val params = zipParameters(options).apply { fileNameInZip = source.name }
						FileInputStream(source).use { fis ->
							zip.addStream(CountingInputStream(fis) { onBytes(it, source.name) }, params)
						}
					}
					completed(source)
				} else {
					if (split) {
						zip.createSplitZipFileFromFolder(source, zipParameters(options), true, splitLength)
						source.walkTopDown().filter { it.isFile }.forEach { checkCancelled(); completed(it) }
					} else {
						// 逐个文件以计数流方式写入，实现实时字节进度
						source.walkTopDown().filter { it.isFile }.forEach { file ->
							checkCancelled()
							val rel = relativePath(source, file)
							val params = zipParameters(options).apply { fileNameInZip = rel }
							FileInputStream(file).use { fis ->
								zip.addStream(CountingInputStream(fis) { onBytes(it, file.name) }, params)
							}
							completed(file)
						}
					}
				}
			}
		}
	}

	private fun writeSevenZip(
		sources: List<File>, target: File,
		checkCancelled: () -> Unit, completed: (File) -> Unit,
		onBytes: (Long, String) -> Unit
	) {
		SevenZOutputFile(target).use { output ->
			for (source in sources) {
				source.walkTopDown().forEach { file ->
					checkCancelled()
					val entry = output.createArchiveEntry(
						file,
						relativePath(source, file) + if (file.isDirectory) "/" else ""
					)
					output.putArchiveEntry(entry)
					if (file.isFile) {
						FileInputStream(file).use { fis ->
							output.write(CountingInputStream(fis) { onBytes(it, file.name) })
						}
						completed(file)
					}
					output.closeArchiveEntry()
				}
			}
		}
	}

	private fun writeTar(
		sources: List<File>, target: File, format: Format,
		checkCancelled: () -> Unit, completed: (File) -> Unit,
		onBytes: (Long, String) -> Unit
	) {
		BufferedOutputStream(FileOutputStream(target)).use { fileOutput ->
			compressor(fileOutput, format).use { compressed ->
				TarArchiveOutputStream(compressed).use { tar ->
					tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
					for (source in sources) {
						source.walkTopDown().forEach { file ->
							checkCancelled()
							val entry = TarArchiveEntry(file, relativePath(source, file))
							tar.putArchiveEntry(entry)
							if (file.isFile) {
								FileInputStream(file).use { fis ->
									CountingInputStream(fis) { onBytes(it, file.name) }.copyTo(tar, 128 * 1024)
								}
								completed(file)
							}
							tar.closeArchiveEntry()
						}
					}
					tar.finish()
				}
			}
		}
	}

	private fun writeSingle(
		sources: List<File>, target: File, format: Format,
		checkCancelled: () -> Unit, completed: (File) -> Unit,
		onBytes: (Long, String) -> Unit
	) {
		require(sources.size == 1 && sources[0].isFile) {
			"独立 gz/xz/zst/lz4 仅支持单个文件；目录或多文件请使用对应 TAR 格式"
		}
		val source = sources[0]
		checkCancelled()
		BufferedOutputStream(FileOutputStream(target)).use { raw ->
			singleCompressor(raw, format).use { output ->
				FileInputStream(source).use { input ->
					CountingInputStream(input) { onBytes(it, source.name) }.copyTo(output, 128 * 1024)
				}
			}
		}
		completed(source)
	}

	private fun singleCompressor(output: OutputStream, format: Format): OutputStream = when (format) {
		Format.GZIP -> GzipCompressorOutputStream(output)
		Format.XZ -> XZCompressorOutputStream(output)
		Format.ZSTD -> ZstdOutputStream(output)
		Format.LZ4 -> LZ4FrameOutputStream(output)
		else -> error("不是单文件压缩格式")
	}

	private fun compressor(output: OutputStream, format: Format): OutputStream = when (format) {
		Format.TAR -> output
		Format.TAR_GZ -> GzipCompressorOutputStream(output)
		Format.TAR_BZ2 -> BZip2CompressorOutputStream(output)
		Format.TAR_XZ -> XZCompressorOutputStream(output)
		Format.TAR_ZST -> ZstdOutputStream(output)
		Format.TAR_LZ4 -> LZ4FrameOutputStream(output)
		else -> error("不是 TAR 格式")
	}
}
