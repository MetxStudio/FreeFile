package com.freefile.tools.web

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import com.freefile.R
import com.freefile.vfs.EngineSelector
import com.freefile.vfs.LocalFileMaterializer
import com.freefile.vfs.joinPath
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

enum class WebDownloadStatus { RUNNING, SUCCESS, FAILED, CANCELLED }
enum class WebDownloadKind { NETWORK, BLOB }

/** 可持久化下载记录；source/destination 供失败重试与 VFS 落盘使用。 */
data class WebDownloadTask(
    val id: Long,
    val name: String,
    val bytes: Long = 0L,
    val total: Long = -1L,
    val status: WebDownloadStatus = WebDownloadStatus.RUNNING,
    val path: String = "",
    val url: String = "",
    val userAgent: String = "",
    val contentDisposition: String = "",
    val mimeType: String = "",
    val destination: String = "",
    val kind: WebDownloadKind = WebDownloadKind.NETWORK,
    val error: String = "",
    val createdAt: Long = System.currentTimeMillis()
) {
    val progress: Float?
        get() = if (total > 0L) (bytes.toFloat() / total).coerceIn(0f, 1f) else null
}

/** 普通网络下载和 blob 分块下载共用的任务、取消、重试与落盘中心。 */
object WebDownloadCenter {
    private val seq = AtomicLong(System.currentTimeMillis())
    private val initialized = AtomicBoolean(false)
    private val lock = Any()
    private val _tasks = MutableStateFlow<List<WebDownloadTask>>(emptyList())
    val tasks: StateFlow<List<WebDownloadTask>> = _tasks.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val httpClient = OkHttpClient()
    private val jobs = mutableMapOf<Long, Job>()
    private val blobCancellers = mutableMapOf<Long, () -> Unit>()
    private lateinit var app: Context

    fun init(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val restored = mutableListOf<WebDownloadTask>()
        try {
            val array = JSONArray(prefs.getString(KEY_TASKS, "[]") ?: "[]")
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val task = WebDownloadTask(
                    id = item.optLong("id"),
                    name = item.optString("name", "download"),
                    bytes = item.optLong("bytes", 0L),
                    total = item.optLong("total", -1L),
                    status = runCatching {
                        WebDownloadStatus.valueOf(item.optString("status"))
                    }.getOrDefault(WebDownloadStatus.FAILED),
                    path = item.optString("path"),
                    url = item.optString("url"),
                    userAgent = item.optString("userAgent"),
                    contentDisposition = item.optString("contentDisposition"),
                    mimeType = item.optString("mimeType"),
                    destination = item.optString("destination"),
                    kind = runCatching {
                        WebDownloadKind.valueOf(item.optString("kind"))
                    }.getOrDefault(WebDownloadKind.NETWORK),
                    error = item.optString("error"),
                    createdAt = item.optLong("createdAt", item.optLong("id"))
                )
                restored += if (task.status == WebDownloadStatus.RUNNING) {
                    task.copy(
                        status = WebDownloadStatus.FAILED,
                        error = app.getString(R.string.web_download_interrupted)
                    )
                } else task
            }
        } catch (_: Exception) {
        }
        _tasks.value = restored.takeLast(MAX_TASKS)
        seq.set(maxOf(System.currentTimeMillis(), restored.maxOfOrNull { it.id } ?: 0L))
        persist()
    }

    internal fun startNetwork(
        context: Context,
        url: String,
        name: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String
    ): Long {
        init(context)
        val task = WebDownloadTask(
            id = seq.incrementAndGet(),
            name = sanitizeFilename(name),
            url = url,
            userAgent = userAgent,
            contentDisposition = contentDisposition,
            mimeType = mimeType,
            destination = WebSettingsStore(app).downloadDirectory
        )
        upsert(task)
        launchNetwork(task)
        return task.id
    }

    fun beginBlob(
        context: Context,
        name: String,
        url: String,
        mimeType: String,
        total: Long,
        destination: String
    ): Long {
        init(context)
        val id = seq.incrementAndGet()
        upsert(
            WebDownloadTask(
                id = id,
                name = sanitizeFilename(name),
                total = total,
                url = url,
                mimeType = mimeType,
                destination = destination,
                kind = WebDownloadKind.BLOB
            )
        )
        return id
    }

    fun progress(id: Long, bytes: Long, total: Long = -1L) {
        mutateRunning(id, persist = false) { task ->
            task.copy(bytes = bytes, total = if (total > 0L) total else task.total)
        }
    }

    fun fail(id: Long, message: String = "") {
        mutateRunning(id) {
            it.copy(status = WebDownloadStatus.FAILED, error = message)
        }
        synchronized(lock) {
            jobs.remove(id)
            blobCancellers.remove(id)
        }
    }

    fun cancel(id: Long) {
        mutateRunning(id) {
            it.copy(status = WebDownloadStatus.CANCELLED, error = "")
        }
        val (job, blobCancel) = synchronized(lock) {
            jobs.remove(id) to blobCancellers.remove(id)
        }
        job?.cancel(CancellationException("Cancelled by user"))
        blobCancel?.let { action -> scope.launch { action() } }
    }

    fun clear(id: Long) {
        if (_tasks.value.firstOrNull { it.id == id }?.status == WebDownloadStatus.RUNNING) {
            cancel(id)
        }
        mutate { list -> list.filterNot { it.id == id } }
    }

    fun clearFinished() {
        mutate { list -> list.filter { it.status == WebDownloadStatus.RUNNING } }
    }

    fun retry(context: Context, id: Long): Boolean {
        init(context)
        val task = _tasks.value.firstOrNull { it.id == id } ?: return false
        if (task.kind != WebDownloadKind.NETWORK ||
            (task.status != WebDownloadStatus.FAILED && task.status != WebDownloadStatus.CANCELLED)
        ) return false
        val restarted = task.copy(
            status = WebDownloadStatus.RUNNING,
            bytes = 0L,
            total = -1L,
            path = "",
            error = ""
        )
        upsert(restarted)
        launchNetwork(restarted)
        return true
    }

    fun isRunning(id: Long): Boolean =
        _tasks.value.firstOrNull { it.id == id }?.status == WebDownloadStatus.RUNNING

    fun registerBlobCanceller(id: Long, action: () -> Unit) {
        synchronized(lock) {
            if (isRunning(id)) blobCancellers[id] = action else action()
        }
    }

    fun commitBlob(context: Context, id: Long, staged: File) {
        init(context)
        val task = _tasks.value.firstOrNull { it.id == id }
        if (task == null || task.status != WebDownloadStatus.RUNNING) {
            staged.delete()
            return
        }
        synchronized(lock) { blobCancellers.remove(id) }
        launchJob(id) {
            try {
                val path = commitStaged(task, staged)
                currentCoroutineContext().ensureActive()
                complete(id, path)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                fail(id, t.message ?: t.javaClass.simpleName)
            } finally {
                staged.delete()
            }
        }
    }

    private fun launchNetwork(task: WebDownloadTask) {
        val cookie = try {
            CookieManager.getInstance().getCookie(task.url).orEmpty()
        } catch (_: Throwable) {
            ""
        }
        launchJob(task.id) {
            val staged = stagedFile(task.id)
            try {
                when {
                    task.url.startsWith("content://") -> downloadContent(task, staged)
                    task.url.startsWith("http://") || task.url.startsWith("https://") ->
                        downloadHttp(task, staged, cookie)
                    else -> throw IOException("Unsupported download URL")
                }
                currentCoroutineContext().ensureActive()
                val path = commitStaged(task, staged)
                currentCoroutineContext().ensureActive()
                complete(task.id, path)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                fail(task.id, t.message ?: t.javaClass.simpleName)
            } finally {
                staged.delete()
            }
        }
    }

    private fun launchJob(id: Long, block: suspend () -> Unit) {
        val job = scope.launch {
            try {
                block()
            } finally {
                synchronized(lock) { jobs.remove(id) }
            }
        }
        synchronized(lock) {
            jobs.remove(id)?.cancel()
            if (isRunning(id)) jobs[id] = job else job.cancel()
        }
    }

    private suspend fun downloadHttp(task: WebDownloadTask, staged: File, cookie: String) {
        val builder = Request.Builder().url(task.url)
        if (task.userAgent.isNotBlank()) builder.header("User-Agent", task.userAgent)
        if (cookie.isNotBlank()) builder.header("Cookie", cookie)
        val call = httpClient.newCall(builder.build())
        currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }
        call.execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body ?: throw IOException("Empty response")
            val total = body.contentLength()
            body.byteStream().use { input ->
                copyToStage(task.id, input, staged, total)
            }
        }
    }

    private suspend fun downloadContent(task: WebDownloadTask, staged: File) {
        val uri = Uri.parse(task.url)
        var total = -1L
        try {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) {
                    val index = it.getColumnIndex(OpenableColumns.SIZE)
                    if (index >= 0 && !it.isNull(index)) total = it.getLong(index)
                }
            }
        } catch (_: Throwable) {
        }
        val input = app.contentResolver.openInputStream(uri)
            ?: throw IOException("Cannot open content URI")
        input.use { copyToStage(task.id, it, staged, total) }
    }

    private suspend fun copyToStage(
        id: Long,
        input: InputStream,
        staged: File,
        total: Long
    ) {
        var written = 0L
        FileOutputStream(staged).buffered().use { output ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
                written += count
                progress(id, written, total)
            }
        }
        progress(id, written, if (total > 0L) total else written)
    }

    private fun stagedFile(id: Long): File {
        val dir = File(app.cacheDir, "web-downloads").apply { mkdirs() }
        return File(dir, "$id.part").apply { delete() }
    }

    internal fun createBlobStage(context: Context, id: Long): File {
        val dir = File(context.cacheDir, "web-downloads").apply { mkdirs() }
        return File(dir, "$id.part").apply { delete() }
    }

    private suspend fun commitStaged(task: WebDownloadTask, staged: File): String = when {
        task.destination.startsWith("content://") -> commitSaf(task, staged)
        task.destination.isNotBlank() -> commitVfs(task.destination, task, staged)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> commitMediaStore(task, staged)
        else -> {
            val public = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val dir = if (public != null && (public.exists() || public.mkdirs()) && public.canWrite()) {
                public
            } else {
                app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: File(app.filesDir, Environment.DIRECTORY_DOWNLOADS)
            }
            commitVfs(dir.absolutePath, task, staged)
        }
    }

    private suspend fun commitMediaStore(task: WebDownloadTask, staged: File): String {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, task.name)
            put(
                MediaStore.MediaColumns.MIME_TYPE,
                task.mimeType.ifBlank { "application/octet-stream" }
            )
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Cannot create download")
        try {
            LocalFileMaterializer.writeFile(app, staged, uri.toString())
            currentCoroutineContext().ensureActive()
            app.contentResolver.update(
                uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null,
                null
            )
            return uri.toString()
        } catch (t: Throwable) {
            app.contentResolver.delete(uri, null, null)
            throw t
        }
    }

    private suspend fun commitSaf(task: WebDownloadTask, staged: File): String {
        val tree = DocumentFile.fromTreeUri(app, Uri.parse(task.destination))
            ?: throw IOException("Cannot open selected directory")
        if (!tree.canWrite()) throw IOException("Selected directory is not writable")
        val name = uniqueSafName(tree, task.name)
        val target = tree.createFile(
            task.mimeType.ifBlank { "application/octet-stream" }, name
        ) ?: throw IOException("Cannot create destination file")
        try {
            LocalFileMaterializer.writeFile(app, staged, target.uri.toString())
            currentCoroutineContext().ensureActive()
            return target.uri.toString()
        } catch (t: Throwable) {
            target.delete()
            throw t
        }
    }

    private suspend fun commitVfs(directory: String, task: WebDownloadTask, staged: File): String {
        val engine = EngineSelector.select(directory)
        engine.mkdirs(directory)
        var target = joinPath(directory, task.name)
        var index = 1
        while (engine.exists(target)) {
            target = joinPath(directory, numberedName(task.name, index++))
        }
        try {
            LocalFileMaterializer.writeFile(app, staged, target)
            currentCoroutineContext().ensureActive()
            return target
        } catch (t: Throwable) {
            engine.delete(target, recursive = false)
            throw t
        }
    }

    private fun uniqueSafName(tree: DocumentFile, name: String): String {
        if (tree.findFile(name) == null) return name
        var index = 1
        while (true) {
            val candidate = numberedName(name, index++)
            if (tree.findFile(candidate) == null) return candidate
        }
    }

    private fun complete(id: Long, path: String) {
        mutateRunning(id) {
            it.copy(status = WebDownloadStatus.SUCCESS, path = path, error = "")
        }
        if (_tasks.value.none { it.id == id && it.status == WebDownloadStatus.SUCCESS }) return
        mainHandler.post {
            if (::app.isInitialized) {
                Toast.makeText(
                    app,
                    app.getString(R.string.web_download_saved, path),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun upsert(task: WebDownloadTask) {
        mutate { list -> list.filterNot { it.id == task.id } + task }
    }

    private fun mutateRunning(
        id: Long,
        persist: Boolean = true,
        transform: (WebDownloadTask) -> WebDownloadTask
    ) {
        mutate(if (persist) Unit else null) { list ->
            list.map { if (it.id == id && it.status == WebDownloadStatus.RUNNING) transform(it) else it }
        }
    }

    private fun mutate(transform: (List<WebDownloadTask>) -> List<WebDownloadTask>) {
        mutate(Unit, transform)
    }

    private fun mutate(
        persistMarker: Unit?,
        transform: (List<WebDownloadTask>) -> List<WebDownloadTask>
    ) {
        synchronized(lock) {
            _tasks.value = transform(_tasks.value).takeLast(MAX_TASKS)
        }
        if (persistMarker != null) persist()
    }

    private fun persist() {
        if (!::app.isInitialized) return
        val snapshot = synchronized(lock) { _tasks.value }
        val array = JSONArray()
        snapshot.forEach { task ->
            array.put(JSONObject().apply {
                put("id", task.id)
                put("name", task.name)
                put("bytes", task.bytes)
                put("total", task.total)
                put("status", task.status.name)
                put("path", task.path)
                put("url", task.url)
                put("userAgent", task.userAgent)
                put("contentDisposition", task.contentDisposition)
                put("mimeType", task.mimeType)
                put("destination", task.destination)
                put("kind", task.kind.name)
                put("error", task.error)
                put("createdAt", task.createdAt)
            })
        }
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_TASKS, array.toString()).apply()
    }

    private const val PREFS = "web_viewer_downloads"
    private const val KEY_TASKS = "tasks"
    private const val MAX_TASKS = 200
}

/** blob/data 的 JS 分块桥；先写缓存，结束后按任务目标提交到 SAF 或 VFS。 */
class WebDownloadBridge(private val context: Context) {
    private val lock = Any()
    private var output: java.io.OutputStream? = null
    private var stage: File? = null
    private var taskId = 0L
    private var written = 0L
    private var totalBytes = -1L
    private var failed = false

    @JavascriptInterface
    fun start(name: String, mime: String, size: Double): Boolean = synchronized(lock) {
        val previous = taskId
        cleanupLocked()
        if (previous != 0L) WebDownloadCenter.cancel(previous)
        failed = false
        written = 0L
        totalBytes = if (size > 0) size.toLong() else -1L
        val id = WebDownloadCenter.beginBlob(
            context = context,
            name = name,
            url = "blob:",
            mimeType = mime,
            total = totalBytes,
            destination = WebSettingsStore(context).downloadDirectory
        )
        taskId = id
        try {
            val target = WebDownloadCenter.createBlobStage(context, id)
            stage = target
            output = FileOutputStream(target).buffered()
            WebDownloadCenter.registerBlobCanceller(id) { cancelFromCenter(id) }
            true
        } catch (t: Throwable) {
            cleanupLocked()
            WebDownloadCenter.fail(id, t.message ?: t.javaClass.simpleName)
            false
        }
    }

    @JavascriptInterface
    fun reportError(name: String, message: String) {
        val id = WebDownloadCenter.beginBlob(
            context = context,
            name = name,
            url = "blob:",
            mimeType = "",
            total = -1L,
            destination = WebSettingsStore(context).downloadDirectory
        )
        WebDownloadCenter.fail(id, message.ifBlank { "Blob request failed" })
    }

    @JavascriptInterface
    fun append(base64: String): Boolean = synchronized(lock) {
        val out = output ?: return false
        val id = taskId
        if (!WebDownloadCenter.isRunning(id)) return false
        try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            out.write(bytes)
            written += bytes.size
            WebDownloadCenter.progress(id, written, totalBytes)
            true
        } catch (_: Throwable) {
            failed = true
            false
        }
    }

    @JavascriptInterface
    fun finish(): String = synchronized(lock) {
        val id = taskId
        val staged = stage
        try {
            output?.flush()
            output?.close()
        } catch (_: Throwable) {
            failed = true
        }
        output = null
        stage = null
        taskId = 0L
        if (failed || staged == null || id == 0L || !WebDownloadCenter.isRunning(id)) {
            staged?.delete()
            if (id != 0L) WebDownloadCenter.fail(id, "Blob transfer failed")
            return@synchronized ""
        }
        WebDownloadCenter.commitBlob(context, id, staged)
        id.toString()
    }

    @JavascriptInterface
    fun abort() {
        val id: Long
        synchronized(lock) {
            id = taskId
            cleanupLocked()
        }
        if (id != 0L) WebDownloadCenter.fail(id, "Blob transfer aborted")
    }

    private fun cancelFromCenter(id: Long) {
        synchronized(lock) {
            if (taskId == id) cleanupLocked()
        }
    }

    private fun cleanupLocked() {
        try {
            output?.close()
        } catch (_: Throwable) {
        }
        output = null
        stage?.delete()
        stage = null
        taskId = 0L
        failed = false
    }
}

/** 普通 http(s)/content 下载入口与 blob/data 页面钩子。 */
object WebDownloads {
    val HOOK_JS: String = """
        (function(){
          if(window.__ffDownloadHook)return;
          window.__ffDownloadHook=true;
          var CHUNK=3*1024*1024;
          function saveBlob(blob,name){
            if(!window.FreeFileDownload)return;
            if(!FreeFileDownload.start(name||'download',blob.type||'application/octet-stream',blob.size||0))return;
            var offset=0;
            function next(){
              if(offset>=blob.size){FreeFileDownload.finish();return;}
              var end=Math.min(offset+CHUNK,blob.size);
              var slice=blob.slice(offset,end);
              offset=end;
              var fr=new FileReader();
              fr.onload=function(){
                var s=String(fr.result||'');
                var i=s.indexOf(',');
                if(i>=0)s=s.slice(i+1);
                if(s&&!FreeFileDownload.append(s)){FreeFileDownload.abort();return;}
                next();
              };
              fr.onerror=function(){FreeFileDownload.abort();};
              fr.readAsDataURL(slice);
            }
            next();
          }
          window.__ffSaveBlobUrl=function(href,name){
            if(!window.FreeFileDownload)return;
            fetch(href).then(function(r){return r.blob();}).then(function(b){
              saveBlob(b,name||'download');
            }).catch(function(e){
              FreeFileDownload.reportError(name||'download',String((e&&e.message)||e||'Blob request failed'));
            });
          };
          document.addEventListener('click',function(e){
            if(!window.FreeFileDownload)return;
            var el=e.target;
            while(el&&el!==document){
              if(el.tagName==='A'&&el.hasAttribute&&el.hasAttribute('download'))break;
              el=el.parentNode;
            }
            if(!el||el===document||!el.tagName||el.tagName!=='A')return;
            var href=el.href||'';
            if(href.indexOf('blob:')!==0&&href.indexOf('data:')!==0)return;
            e.preventDefault();
            e.stopPropagation();
            var name=el.getAttribute('download')||'download';
            fetch(href).then(function(r){return r.blob();}).then(function(b){
              saveBlob(b,name);
            }).catch(function(e){
              FreeFileDownload.reportError(name||'download',String((e&&e.message)||e||'Blob request failed'));
            });
          },true);
        })();
    """.trimIndent()

    fun enqueue(
        context: Context,
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String
    ): Long {
        if (!(url.startsWith("http://") || url.startsWith("https://") || url.startsWith("content://"))) {
            return -1L
        }
        val name = URLUtil.guessFileName(url, contentDisposition, mimeType)
        return WebDownloadCenter.startNetwork(
            context, url, name, userAgent, contentDisposition, mimeType
        )
    }
}

private fun sanitizeFilename(name: String): String =
    name.substringAfterLast('/').substringAfterLast('\\')
        .replace(Regex("[\\p{Cntrl}]"), "_")
        .trim().ifBlank { "download" }

private fun numberedName(name: String, index: Int): String {
    val base = name.substringBeforeLast('.')
    val extension = name.substringAfterLast('.', "")
    return if (extension.isNotEmpty()) "$base ($index).$extension" else "$base ($index)"
}
