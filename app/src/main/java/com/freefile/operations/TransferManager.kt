package com.freefile.operations

import com.freefile.FreeFileApp
import com.freefile.R
import com.freefile.data.db.FreeFileDatabase
import com.freefile.data.db.TransferTaskEntity
import com.freefile.tools.unzip.CompressionEngine
import com.freefile.vfs.LocalFileMaterializer
import com.freefile.vfs.VfsEntry
import com.freefile.vfs.pathName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 传输任务管理器：全局单例，负责后台执行复制/移动/删除/解压/压缩任务。
 *
 * 关键能力：
 *  - 任务落库（Room），杀进程后重进可看到「已中断」任务并一键重试
 *  - jobs 使用 ConcurrentHashMap，完成回调通过 Job.join 而非轮询
 *  - 进度按字节回报，供前台服务通知栏展示
 */
object TransferManager {

    data class Task(
        val progress: TransferProgress,
        val kind: OpKind,
        val title: String,
        val createdAt: Long = System.currentTimeMillis(),
        /** 重试参数（JSON）。 */
        val payload: String = ""
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // 以时间戳起步，避免重启后与历史任务主键冲突
    private val idGen = AtomicLong(System.currentTimeMillis())

    private val _tasks = MutableStateFlow<List<Task>>(emptyList())
    val tasks: StateFlow<List<Task>> = _tasks.asStateFlow()

    private val jobs = ConcurrentHashMap<Long, Job>()
    private val pauseMonitor = Object()
    private val paused = mutableSetOf<Long>()
    private val _pausedTaskIds = MutableStateFlow<Set<Long>>(emptySet())
    val pausedTaskIds: StateFlow<Set<Long>> = _pausedTaskIds.asStateFlow()

    private val dao by lazy { FreeFileDatabase.get(FreeFileApp.instance).transferTaskDao() }

    @Volatile
    private var initialized = false

    /** 应用启动时调用：把上次运行中断的任务恢复为「已失败/可重试」展示。 */
    fun init() {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            initialized = true
        }
        scope.launch {
            runCatching {
                dao.getRunning().forEach { e ->
                    val broken = e.copy(
                        state = TaskState.FAILED.name,
                        error = FreeFileApp.instance.getString(R.string.task_interrupted),
                        updatedAt = System.currentTimeMillis()
                    )
                    dao.upsert(broken)
                    _tasks.update { list -> list + broken.toTask() }
                }
            }
        }
    }

    /** 入队复制任务。 */
    fun enqueueCopy(
        entries: List<VfsEntry>,
        targetDir: String,
        conflicts: List<Conflict> = emptyList(),
        resolution: ConflictResolution = ConflictResolution.OverwriteAll,
        onCompleted: (ok: Boolean, message: String) -> Unit = { _, _ -> }
    ): Long = enqueue(
        OpKind.COPY,
        FreeFileApp.instance.getString(R.string.task_copy, entries.size, targetDir),
        payloadEntries(entries, JSONObject().put("targetDir", targetDir))
    ) { progress, cancelled ->
        FileOperations.copy(
            entries, targetDir, conflicts, resolution,
            onProgress = { f, t, b, tb, cur ->
                progress(TransferProgress(0, OpKind.COPY, TaskState.RUNNING, cur, f, t, b, tb))
            },
            isCancelled = cancelled
        )
    }.also { taskId -> attachCallback(taskId, onCompleted) }

    /** 入队移动任务。 */
    fun enqueueMove(
        entries: List<VfsEntry>,
        targetDir: String,
        conflicts: List<Conflict> = emptyList(),
        resolution: ConflictResolution = ConflictResolution.OverwriteAll,
        onCompleted: (ok: Boolean, message: String) -> Unit = { _, _ -> }
    ): Long = enqueue(
        OpKind.MOVE,
        FreeFileApp.instance.getString(R.string.task_move, entries.size, targetDir),
        payloadEntries(entries, JSONObject().put("targetDir", targetDir))
    ) { progress, cancelled ->
        FileOperations.move(
            entries, targetDir, conflicts, resolution,
            onProgress = { f, t, b, tb, cur ->
                progress(TransferProgress(0, OpKind.MOVE, TaskState.RUNNING, cur, f, t, b, tb))
            },
            isCancelled = cancelled
        )
    }.also { taskId -> attachCallback(taskId, onCompleted) }

    /** 入队删除任务。 */
    fun enqueueDelete(
        entries: List<VfsEntry>,
        onCompleted: (ok: Boolean, message: String) -> Unit = { _, _ -> }
    ): Long = enqueue(
        OpKind.DELETE,
        FreeFileApp.instance.getString(R.string.task_delete, entries.size),
        payloadEntries(entries, JSONObject())
    ) { progress, cancelled ->
        FileOperations.delete(
            entries,
            onProgress = { f, t, b, tb, cur ->
                progress(TransferProgress(0, OpKind.DELETE, TaskState.RUNNING, cur, f, t, b, tb))
            },
            isCancelled = cancelled
        )
    }.also { taskId -> attachCallback(taskId, onCompleted) }

    /** 入队解压任务。 */
    fun enqueueExtract(
        archivePath: String,
        targetDir: String,
        onCompleted: (ok: Boolean, message: String) -> Unit = { _, _ -> }
    ): Long = enqueue(
        OpKind.EXTRACT,
        FreeFileApp.instance.getString(
            R.string.task_extract, com.freefile.vfs.pathName(archivePath), targetDir
        ),
        JSONObject().put("archivePath", archivePath).put("targetDir", targetDir).toString()
    ) { progress, cancelled ->
        val needsArchiveStaging = LocalFileMaterializer.requiresLocalFile(archivePath)
        val needsTargetStaging = targetDir.startsWith("remote://") || targetDir.startsWith("content://")
        if (!needsArchiveStaging && !needsTargetStaging) {
            ArchiveExtractor.extract(
                archivePath, targetDir,
                onProgress = { f, t, b, tb, cur ->
                    progress(TransferProgress(0, OpKind.EXTRACT, TaskState.RUNNING, cur, f, t, b, tb))
                },
                isCancelled = cancelled
            )
        } else {
            val staging = File(FreeFileApp.instance.cacheDir, "extract-${System.nanoTime()}").apply { mkdirs() }
            try {
                val localArchive = if (needsArchiveStaging) {
                    LocalFileMaterializer.materializeEntry(
                        FreeFileApp.instance,
                        VfsEntry(archivePath, pathName(archivePath), isDirectory = false),
                        staging
                    )
                } else File(archivePath)
                val localTarget = if (needsTargetStaging) {
                    File(staging, "output").apply { mkdirs() }
                } else File(targetDir).apply { mkdirs() }
                ArchiveExtractor.extract(
                    localArchive.absolutePath, localTarget.absolutePath,
                    onProgress = { f, t, b, tb, cur ->
                        progress(TransferProgress(0, OpKind.EXTRACT, TaskState.RUNNING, cur, f, t, b, tb))
                    },
                    isCancelled = cancelled
                )
                if (needsTargetStaging) {
                    LocalFileMaterializer.uploadTree(
                        FreeFileApp.instance, localTarget, targetDir, isCancelled = cancelled
                    )
                }
            } finally {
                staging.deleteRecursively()
            }
        }
        0
    }.also { taskId -> attachCallback(taskId, onCompleted) }

    /** 入队压缩任务。 */
    fun enqueueCompress(
        entries: List<VfsEntry>,
        destination: String,
        options: CompressionEngine.Options = CompressionEngine.Options(format = CompressionEngine.Format.ZIP),
        onCompleted: (ok: Boolean, message: String) -> Unit = { _, _ -> }
    ): Long = enqueue(
        OpKind.COMPRESS,
        FreeFileApp.instance.getString(R.string.task_compress, entries.size, destination),
        payloadEntries(
            entries,
            JSONObject()
                .put("destination", destination)
                .put("format", options.format.name)
                .put("level", options.level.name)
                .put("splitMb", options.splitMb)
        )
    ) { progress, cancelled ->
        val context = FreeFileApp.instance
        val needsSourceStaging = entries.any { LocalFileMaterializer.requiresLocalFile(it.path) }
        val needsTargetStaging = destination.startsWith("remote://") || destination.startsWith("content://")
        if (!needsSourceStaging && !needsTargetStaging) {
            CompressionEngine.compress(
                sources = entries.map { File(it.path) },
                destination = File(destination),
                options = options,
                onProgress = { p ->
                    progress(
                        TransferProgress(
                            0, OpKind.COMPRESS, TaskState.RUNNING, p.currentFile,
                            p.filesDone, p.totalFiles, p.bytesDone, p.totalBytes
                        )
                    )
                },
                isCancelled = cancelled
            )
        } else {
            val staging = File(context.cacheDir, "compress-${System.nanoTime()}").apply { mkdirs() }
            try {
                val sources = entries.mapIndexed { index, entry ->
                    LocalFileMaterializer.materializeEntry(
                        context, entry, File(staging, "source-$index").apply { mkdirs() }
                    )
                }
                val localDestination = if (needsTargetStaging) {
                    File(staging, pathName(destination))
                } else File(destination)
                CompressionEngine.compress(
                    sources = sources,
                    destination = localDestination,
                    options = options,
                    onProgress = { p ->
                        progress(
                            TransferProgress(
                                0, OpKind.COMPRESS, TaskState.RUNNING, p.currentFile,
                                p.filesDone, p.totalFiles, p.bytesDone, p.totalBytes
                            )
                        )
                    },
                    isCancelled = cancelled
                )
                if (needsTargetStaging) {
                    if (destination.startsWith("content://")) {
                        require(options.splitMb == 0L) { "SAF 目标不支持分卷压缩" }
                        LocalFileMaterializer.writeFile(
                            context, localDestination, destination, isCancelled = cancelled
                        )
                    } else {
                        val remoteDir = destination.substringBeforeLast('/')
                        val outputs = localDestination.parentFile?.listFiles()?.filter { file ->
                            file.name == localDestination.name ||
                                (options.splitMb > 0 && file.name.startsWith(localDestination.nameWithoutExtension + ".") &&
                                    file.extension.matches(Regex("z\\d+")))
                        }.orEmpty()
                        outputs.forEach { output ->
                            if (cancelled()) throw CancellationException("任务已取消")
                            LocalFileMaterializer.writeFile(
                                context, output, "$remoteDir/${output.name}", isCancelled = cancelled
                            )
                        }
                    }
                }
            } finally {
                staging.deleteRecursively()
            }
        }
        0
    }.also { taskId -> attachCallback(taskId, onCompleted) }

    /** 取消任务。 */
    fun cancel(taskId: Long) {
        jobs[taskId]?.cancel()
        resume(taskId)
    }

    /** 在下一个 I/O 检查点暂停；不会取消协程或改变任务完成状态。 */
    fun pause(taskId: Long) {
        if (jobs[taskId]?.isActive != true) return
        synchronized(pauseMonitor) {
            if (paused.add(taskId)) _pausedTaskIds.value = paused.toSet()
        }
    }

    fun resume(taskId: Long) {
        synchronized(pauseMonitor) {
            if (paused.remove(taskId)) _pausedTaskIds.value = paused.toSet()
            pauseMonitor.notifyAll()
        }
    }

    private fun awaitIfPaused(taskId: Long, job: Job?) {
        synchronized(pauseMonitor) {
            while (taskId in paused && job?.isActive == true) {
                try {
                    pauseMonitor.wait()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                }
            }
        }
    }

    /** 清理已结束任务的展示（同时删除数据库记录）。 */
    fun dismiss(taskId: Long) {
        _tasks.update { list -> list.filterNot { it.progress.taskId == taskId } }
        scope.launch { runCatching { dao.delete(taskId) } }
    }

    fun dismissFinished() {
        _tasks.update { list -> list.filter { it.progress.state == TaskState.RUNNING } }
        scope.launch { runCatching { dao.clearFinished() } }
    }

    /** 重试失败/被取消的任务：按持久化参数重新入队。 */
    fun retry(taskId: Long) {
        scope.launch {
            val task = _tasks.value.firstOrNull { it.progress.taskId == taskId }
                ?: runCatching { dao.get(taskId)?.toTask() }.getOrNull()
            val payload = task?.payload ?: return@launch
            if (payload.isEmpty()) return@launch
            runCatching { dispatchRetry(task.kind, payload) }
            dismiss(taskId)
        }
    }

    // ---------- 内部 ----------

    private fun dispatchRetry(kind: OpKind, payload: String) {
        val json = JSONObject(payload)
        val entries = parseEntries(json.optJSONArray("paths"))
        when (kind) {
            OpKind.COPY -> enqueueCopy(entries, json.getString("targetDir"))
            OpKind.MOVE -> enqueueMove(entries, json.getString("targetDir"))
            OpKind.DELETE -> enqueueDelete(entries)
            OpKind.EXTRACT -> enqueueExtract(json.getString("archivePath"), json.getString("targetDir"))
            OpKind.COMPRESS -> {
                val options = CompressionEngine.Options(
                    format = runCatching {
                        CompressionEngine.Format.valueOf(json.optString("format", "ZIP"))
                    }.getOrDefault(CompressionEngine.Format.ZIP),
                    level = runCatching {
                        CompressionEngine.Level.valueOf(json.optString("level", "NORMAL"))
                    }.getOrDefault(CompressionEngine.Level.NORMAL),
                    splitMb = json.optLong("splitMb", 0)
                )
                enqueueCompress(entries, json.getString("destination"), options)
            }
        }
    }

    private fun attachCallback(taskId: Long, onCompleted: (ok: Boolean, message: String) -> Unit) {
        scope.launch {
            jobs[taskId]?.join()
            val t = _tasks.value.firstOrNull { it.progress.taskId == taskId }
            if (t != null && t.progress.state != TaskState.RUNNING) {
                onCompleted(
                    t.progress.state == TaskState.DONE,
                    t.progress.error ?: t.progress.state.name
                )
            }
        }
    }

    private fun enqueue(
        kind: OpKind,
        title: String,
        payload: String,
        block: suspend (progress: (TransferProgress) -> Unit, cancelled: () -> Boolean) -> Int
    ): Long {
        init()
        val taskId = idGen.getAndIncrement()
        val task = Task(
            progress = TransferProgress(taskId, kind, TaskState.RUNNING, "", 0, 0, 0, 0),
            kind = kind,
            title = title,
            payload = payload
        )
        _tasks.update { it + task }
        persist(task)

        var activeJob: Job? = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                block(
                    { p -> patch(taskId) { it.copy(progress = p.copy(taskId = taskId)) } },
                    {
                        awaitIfPaused(taskId, activeJob)
                        activeJob?.isActive != true
                    }
                )
                if (activeJob?.isActive != true) throw CancellationException("任务已取消")
                patch(taskId) {
                    it.copy(progress = it.progress.copy(state = TaskState.DONE, currentFile = ""))
                }
            } catch (e: CancellationException) {
                patch(taskId) {
                    it.copy(progress = it.progress.copy(state = TaskState.CANCELLED, error = null))
                }
            } catch (e: Exception) {
                patch(taskId) {
                    it.copy(
                        progress = it.progress.copy(
                            state = TaskState.FAILED,
                            error = e.message ?: e.javaClass.simpleName
                        )
                    )
                }
            } finally {
                jobs.remove(taskId)
                resume(taskId)
            }
        }
        activeJob = job
        jobs[taskId] = job
        job.start()
        // 有运行中任务时保持前台服务，切后台不中断
        runCatching { TransferService.start(FreeFileApp.instance) }
        return taskId
    }

    private fun patch(taskId: Long, transform: (Task) -> Task) {
        var updated: Task? = null
        _tasks.update { list ->
            list.map {
                if (it.progress.taskId == taskId) transform(it).also { t -> updated = t } else it
            }
        }
        updated?.let { t ->
            if (t.progress.state != TaskState.RUNNING) persist(t) else persistThrottled(t)
        }
    }

    // ---------- 持久化 ----------

    private val lastPersist = ConcurrentHashMap<Long, Long>()

    private fun persist(task: Task) {
        scope.launch { runCatching { dao.upsert(task.toEntity()) } }
    }

    /** 运行中的进度写库节流（500ms），避免高频 IO。 */
    private fun persistThrottled(task: Task) {
        val now = System.currentTimeMillis()
        val last = lastPersist[task.progress.taskId] ?: 0L
        if (now - last < 500) return
        lastPersist[task.progress.taskId] = now
        persist(task)
    }

    private fun Task.toEntity(): TransferTaskEntity = TransferTaskEntity(
        id = progress.taskId,
        kind = kind.name,
        title = title,
        state = progress.state.name,
        currentFile = progress.currentFile,
        filesDone = progress.filesDone,
        totalFiles = progress.totalFiles,
        bytesDone = progress.bytesDone,
        totalBytes = progress.totalBytes,
        error = progress.error,
        createdAt = createdAt,
        updatedAt = System.currentTimeMillis(),
        payload = payload
    )

    private fun TransferTaskEntity.toTask(): Task = Task(
        progress = TransferProgress(
            taskId = id,
            kind = runCatching { OpKind.valueOf(kind) }.getOrDefault(OpKind.COPY),
            state = runCatching { TaskState.valueOf(state) }.getOrDefault(TaskState.FAILED),
            currentFile = currentFile,
            filesDone = filesDone,
            totalFiles = totalFiles,
            bytesDone = bytesDone,
            totalBytes = totalBytes,
            error = error
        ),
        kind = runCatching { OpKind.valueOf(kind) }.getOrDefault(OpKind.COPY),
        title = title,
        createdAt = createdAt,
        payload = payload
    )

    // ---------- 重试参数序列化 ----------

    private fun payloadEntries(entries: List<VfsEntry>, extra: JSONObject): String {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(
                JSONObject()
                    .put("path", e.path)
                    .put("name", e.name)
                    .put("isDirectory", e.isDirectory)
                    .put("size", e.size)
            )
        }
        extra.put("paths", arr)
        return extra.toString()
    }

    private fun parseEntries(arr: JSONArray?): List<VfsEntry> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            VfsEntry(
                path = o.getString("path"),
                name = o.optString("name"),
                isDirectory = o.optBoolean("isDirectory"),
                size = o.optLong("size")
            )
        }
    }
}
