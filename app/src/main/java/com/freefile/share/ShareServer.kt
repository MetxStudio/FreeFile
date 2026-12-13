package com.freefile.share

import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.io.FileInputStream

/**
 * 局域网快传服务端：Web 上传/下载、分片续传、Range 下载与 token 鉴权。
 * token 通过二维码 URL 和 mDNS 元数据分发；空 token 仅用于兼容旧调用。
 */
class ShareServer(
    private val inboxDir: File,
    port: Int = DEFAULT_PORT,
    private val accessToken: String = ""
) : NanoHTTPD(port) {

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri ?: "/"
        return try {
            if (!authorized(session)) return json(401, errorJson("unauthorized"))
            when (session.method) {
                Method.POST -> when (uri) {
                    "/upload" -> handleUpload(session)
                    "/upload/chunk" -> handleChunk(session)
                    else -> json(404, errorJson("unknown endpoint"))
                }
                Method.GET -> when (uri) {
                    "/" -> html(INDEX_HTML)
                    "/api/status" -> json(
                        200,
                        "{\"app\":\"FreeFile\",\"share\":true,\"files\":${listInbox().size}}"
                    )
                    "/files" -> json(200, filesJson())
                    "/download" -> handleDownload(session)
                    "/upload/status" -> handleChunkStatus(session)
                    else -> json(404, errorJson("unknown endpoint"))
                }
                else -> json(405, errorJson("method not allowed"))
            }
        } catch (e: Exception) {
            json(500, errorJson(e.message ?: "error"))
        }
    }

    private fun authorized(session: IHTTPSession): Boolean {
        if (accessToken.isBlank()) return true
        val supplied = session.parameters["token"]?.firstOrNull()
            ?: session.headers["x-freefile-token"]
        return supplied == accessToken
    }

    /** 兼容 App 间直传：multipart 文件字段为 file。 */
    private fun handleUpload(session: IHTTPSession): Response {
        val files = HashMap<String, String>()
        session.parseBody(files)
        val tmpPath = files["file"] ?: return json(400, errorJson("no file"))
        val tmpFile = File(tmpPath)
        if (!tmpFile.exists()) return json(400, errorJson("upload missing"))
        val fileName = session.parameters["file"]?.firstOrNull()
            ?.takeIf { it.isNotBlank() && it != tmpPath }
            ?: "upload_${System.currentTimeMillis()}"
        val dest = synchronized(this) {
            uniqueDestination(fileName).also { moveFile(tmpFile, it) }
        }
        return json(
            200,
            "{\"ok\":true,\"name\":${quote(dest.name)},\"size\":${dest.length()}}"
        )
    }

    /** 查询浏览器分片已接收状态，重选同名同大小文件后可跳过已上传分片。 */
    private fun handleChunkStatus(session: IHTTPSession): Response {
        val id = session.parameters["id"]?.firstOrNull()?.let(::safeUploadId)
            ?: return json(400, errorJson("missing id"))
        val dir = File(File(inboxDir, UPLOAD_DIR), id)
        val parts = dir.listFiles()?.mapNotNull {
            if (it.isFile && it.name.endsWith(".part")) it.name.removeSuffix(".part").toIntOrNull() else null
        }?.sorted().orEmpty()
        return json(200, "{\"ok\":true,\"chunks\":[${parts.joinToString(",")}]}")
    }

    /** 每片使用独立 multipart 请求，只有全部分片落盘后才合并成正式文件。 */
    private fun handleChunk(session: IHTTPSession): Response {
        val id = session.parameters["id"]?.firstOrNull()?.let(::safeUploadId)
            ?: return json(400, errorJson("missing id"))
        val name = session.parameters["name"]?.firstOrNull()
            ?: return json(400, errorJson("missing name"))
        val index = session.parameters["index"]?.firstOrNull()?.toIntOrNull()
            ?: return json(400, errorJson("bad index"))
        val count = session.parameters["count"]?.firstOrNull()?.toIntOrNull()
            ?: return json(400, errorJson("bad count"))
        if (count !in 1..100_000 || index !in 0 until count) {
            return json(400, errorJson("invalid chunk range"))
        }

        val files = HashMap<String, String>()
        session.parseBody(files)
        val tmpPath = files["chunk"] ?: return json(400, errorJson("no chunk"))
        val tmp = File(tmpPath)
        if (!tmp.isFile) return json(400, errorJson("chunk missing"))
        val dir = File(File(inboxDir, UPLOAD_DIR), id).apply { mkdirs() }
        moveFile(tmp, File(dir, "$index.part"))

        val complete = synchronized(this) {
            val received = dir.listFiles()?.count { it.isFile && it.name.endsWith(".part") } ?: 0
            if (received == count && (0 until count).all { File(dir, "$it.part").isFile }) {
                val dest = uniqueDestination(name)
                val assembling = File(dir, "assembling.tmp")
                assembling.outputStream().buffered().use { output ->
                    for (i in 0 until count) {
                        File(dir, "$i.part").inputStream().buffered().use { it.copyTo(output) }
                    }
                }
                moveFile(assembling, dest)
                dir.deleteRecursively()
                true
            } else false
        }
        val received = if (complete) count else dir.listFiles()?.count { it.name.endsWith(".part") } ?: 0
        return json(200, "{\"ok\":true,\"complete\":$complete,\"received\":$received}")
    }

    private fun handleDownload(session: IHTTPSession): Response {
        val name = session.parameters["n"]?.firstOrNull() ?: return json(400, errorJson("missing name"))
        val file = File(inboxDir, sanitize(name))
        if (!file.isFile) return json(404, errorJson("not found"))
        val length = file.length()
        val range = session.headers["range"]
        val start = range?.takeIf { it.startsWith("bytes=") }
            ?.removePrefix("bytes=")?.substringBefore('-')?.toLongOrNull()
        if (start != null && (start < 0 || start >= length)) {
            return json(416, errorJson("range not satisfiable")).apply {
                addHeader("Content-Range", "bytes */$length")
            }
        }
        val offset = start ?: 0L
        val input = FileInputStream(file).apply { skipFully(offset) }
        val status = if (start == null) Response.Status.OK else Response.Status.PARTIAL_CONTENT
        return newFixedLengthResponse(
            status,
            "application/octet-stream",
            input,
            length - offset
        ).apply {
            addHeader("Accept-Ranges", "bytes")
            addHeader("Content-Disposition", "attachment; filename=\"${file.name.replace("\"", "_")}\"")
            if (start != null) addHeader("Content-Range", "bytes $offset-${length - 1}/$length")
        }
    }

    private fun uniqueDestination(fileName: String): File {
        inboxDir.mkdirs()
        val clean = sanitize(fileName)
        var dest = File(inboxDir, clean)
        val base = clean.substringBeforeLast('.')
        val ext = clean.substringAfterLast('.', "")
        var i = 1
        while (dest.exists()) {
            dest = File(inboxDir, "$base($i)" + if (ext.isEmpty()) "" else ".$ext")
            i++
        }
        return dest
    }

    private fun moveFile(source: File, dest: File) {
        if (source.renameTo(dest)) return
        try {
            source.copyTo(dest, overwrite = true)
            source.delete()
        } catch (error: Throwable) {
            // 半成品不能被分片状态或文件列表误认为完整上传。
            runCatching { dest.delete() }
            throw error
        }
    }

    private fun FileInputStream.skipFully(bytes: Long) {
        var remaining = bytes
        while (remaining > 0) {
            val skipped = skip(remaining)
            if (skipped <= 0) break
            remaining -= skipped
        }
    }

    private fun listInbox(): List<File> =
        inboxDir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }.orEmpty()

    private fun filesJson(): String {
        val arr = listInbox().joinToString(",") { f ->
            "{\"name\":${quote(f.name)},\"size\":${f.length()}}"
        }
        return "{\"ok\":true,\"files\":[$arr]}"
    }

    private fun sanitize(name: String): String =
        name.replace("/", "_").replace("\\", "_").replace("..", "_").ifBlank { "upload.bin" }

    private fun safeUploadId(value: String): String? {
        val id = value.replace(Regex("[^A-Za-z0-9._-]"), "_").take(160)
        return id.takeIf { it.isNotBlank() && it != "." && it != ".." }
    }

    private fun quote(value: String): String = "\"" + value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\r", "\\r")
        .replace("\n", "\\n") + "\""

    private fun errorJson(message: String) = "{\"ok\":false,\"error\":${quote(message)}}"

    private fun json(code: Int, body: String): Response =
        newFixedLengthResponse(
            Response.Status.lookup(code) ?: Response.Status.INTERNAL_ERROR,
            "application/json; charset=utf-8",
            body
        )

    private fun html(body: String): Response =
        newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", body)

    companion object {
        const val DEFAULT_PORT = 8765
        private const val UPLOAD_DIR = ".uploads"

        private val INDEX_HTML = """
<!doctype html>
<html lang="zh">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>FreeFile 快传</title>
<style>
*{box-sizing:border-box}body{font-family:-apple-system,Segoe UI,Roboto,sans-serif;margin:0;background:#f2f4f8;color:#222}
header{background:#1976d2;color:#fff;padding:16px 20px;font-size:20px;font-weight:600}.wrap{max-width:640px;margin:20px auto;padding:0 16px}
.card{background:#fff;border-radius:12px;padding:16px;margin-bottom:16px;box-shadow:0 1px 4px rgba(0,0,0,.08)}
.drop{border:2px dashed #90a4ae;border-radius:10px;padding:24px;text-align:center;color:#607d8b;cursor:pointer}.drop.hover{border-color:#1976d2;background:#e3f2fd}
.item{display:flex;align-items:center;padding:10px 4px;border-bottom:1px solid #eee}.item .name{flex:1;word-break:break-all}.item .size{color:#90a4ae;font-size:12px;margin:0 10px;white-space:nowrap}.item a{color:#1976d2;text-decoration:none;white-space:nowrap}
.bar{height:6px;background:#e0e0e0;border-radius:3px;overflow:hidden;margin:8px 0 14px}.bar>i{display:block;height:100%;background:#1976d2;width:0}h2{font-size:16px;color:#455a64;margin:8px 0}.empty{color:#90a4ae;text-align:center;padding:20px}#status{font-size:13px;color:#607d8b;margin-top:10px}
</style>
</head>
<body>
<header>FreeFile 局域网快传</header>
<div class="wrap"><div class="card"><div class="drop" id="drop">点击选择文件，或拖拽文件到此处上传（支持分片续传）</div>
<input id="picker" type="file" multiple style="display:none"><div id="status"></div><div id="prog"></div></div>
<div class="card"><h2>已接收文件 <span id="count"></span></h2><div id="list" class="empty">加载中…</div></div></div>
<script>
var drop=document.getElementById('drop'),picker=document.getElementById('picker'),statusEl=document.getElementById('status'),prog=document.getElementById('prog');
var token=new URLSearchParams(location.search).get('token')||'',CHUNK=8*1024*1024;
function withToken(url){return url+(url.indexOf('?')<0?'?':'&')+'token='+encodeURIComponent(token)}
drop.onclick=function(){picker.click()};picker.onchange=function(){uploadFiles(picker.files);picker.value=''};
drop.ondragover=function(e){e.preventDefault();drop.classList.add('hover')};drop.ondragleave=function(){drop.classList.remove('hover')};drop.ondrop=function(e){e.preventDefault();drop.classList.remove('hover');uploadFiles(e.dataTransfer.files)};
function fmt(n){if(n<1024)return n+' B';if(n<1048576)return (n/1024).toFixed(1)+' KB';if(n<1073741824)return (n/1048576).toFixed(1)+' MB';return (n/1073741824).toFixed(2)+' GB'}
function refresh(){fetch(withToken('/files')).then(function(r){return r.json()}).then(function(d){var list=document.getElementById('list');document.getElementById('count').textContent='('+(d.files?d.files.length:0)+')';if(!d.files||!d.files.length){list.className='empty';list.textContent='暂无文件';return}list.className='';list.innerHTML='';d.files.forEach(function(f){var row=document.createElement('div');row.className='item';var nm=document.createElement('span');nm.className='name';nm.textContent=f.name;var sz=document.createElement('span');sz.className='size';sz.textContent=fmt(f.size);var a=document.createElement('a');a.href=withToken('/download?n='+encodeURIComponent(f.name));a.textContent='下载';row.appendChild(nm);row.appendChild(sz);row.appendChild(a);list.appendChild(row)})}).catch(function(){})}
function uploadFiles(files){if(!files||!files.length)return;var queue=Array.prototype.slice.call(files),done=0;statusEl.textContent='共 '+queue.length+' 个文件，开始上传…';function next(){if(!queue.length){statusEl.textContent='全部完成（'+done+' 个）';prog.innerHTML='';refresh();return}uploadOne(queue.shift(),function(ok){if(ok)done++;statusEl.textContent='已完成 '+done+' / '+queue.length+' 个';setTimeout(next,150)})}next()}
function uploadOne(f,callback){var label=document.createElement('div');label.textContent=f.name+' ('+fmt(f.size)+')';var bar=document.createElement('div');bar.className='bar';var fill=document.createElement('i');bar.appendChild(fill);prog.appendChild(label);prog.appendChild(bar);var id=f.name+'_'+f.size+'_'+f.lastModified,count=Math.max(1,Math.ceil(f.size/CHUNK));
fetch(withToken('/upload/status?id='+encodeURIComponent(id))).then(function(r){return r.json()}).then(function(state){var received=state.chunks||[],index=0;function sendNext(){while(index<count&&received.indexOf(index)>=0)index++;var uploaded=0;for(var i=0;i<index;i++)uploaded+=Math.min(CHUNK,f.size-i*CHUNK);fill.style.width=(f.size?uploaded*100/f.size:0)+'%';if(index>=count){label.textContent=f.name+' 上传完成';fill.style.width='100%';callback(true);return}var start=index*CHUNK,end=Math.min(f.size,start+CHUNK),fd=new FormData();fd.append('chunk',f.slice(start,end),f.name);var xhr=new XMLHttpRequest();xhr.upload.onprogress=function(e){if(e.lengthComputable)fill.style.width=((uploaded+e.loaded)*100/f.size)+'%'};xhr.onload=function(){if(xhr.status===200){index++;sendNext()}else fail('HTTP '+xhr.status)};xhr.onerror=function(){fail('网络错误')};xhr.open('POST',withToken('/upload/chunk?id='+encodeURIComponent(id)+'&name='+encodeURIComponent(f.name)+'&index='+index+'&count='+count));xhr.send(fd)}function fail(reason){label.textContent=f.name+' 已中断（'+reason+'），重新选择同一文件可续传';fill.style.background='#e53935';callback(false)}sendNext()}).catch(function(){label.textContent=f.name+' 无法查询续传状态';callback(false)})}
refresh();setInterval(refresh,5000);
</script>
</body></html>
        """.trimIndent()
    }
}
