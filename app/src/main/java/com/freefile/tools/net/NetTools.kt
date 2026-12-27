package com.freefile.tools.net

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.freefile.tools.ToolGroup
import com.freefile.tools.host.ToolDef
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.BusyRow
import com.freefile.tools.kit.EmptyHint
import com.freefile.tools.kit.OptionRow
import com.freefile.tools.kit.ResultPanel
import com.freefile.tools.kit.SectionCard
import com.freefile.tools.kit.StatusBanner
import com.freefile.tools.kit.ToolButton
import com.freefile.tools.kit.ToolHint
import com.freefile.tools.kit.ToolInfoRow
import com.freefile.tools.kit.ToolPage
import com.freefile.tools.kit.ToolSmallButton
import com.freefile.tools.kit.ToolTextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * C3 网络工具（F41 FreePing）：请求构建器 + 响应查看 + 历史 + 连通性测试。
 * 面向接口联调：支持自定义方法/头/体，JSON 自动格式化，响应头与耗时一目了然。
 */
val netTools: List<ToolDef> = listOf(
    ToolDef(
        id = "npman",
        name = "FreePing 网络请求",
        description = "HTTP 请求构建、响应查看、历史记录与连通性测试",
        group = ToolGroup.DEVICE,
        icon = Icons.Rounded.Language
    ) { FreePingPage(it) }
)

private data class NetRecord(
    val method: String,
    val url: String,
    val status: Int,
    val elapsed: Long,
    val size: Long,
    val body: String,
    val headers: String
)

@Composable
private fun FreePingPage(session: ToolSession) {
    val scope = rememberCoroutineScope()
    var method by remember { mutableStateOf("GET") }
    var url by remember { mutableStateOf("https://httpbin.org/get") }
    var headers by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var timeout by remember { mutableStateOf("20") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var response by remember { mutableStateOf<NetRecord?>(null) }
    var showHeaders by remember { mutableStateOf(false) }
    val history = remember { mutableStateListOf<NetRecord>() }

    // 连通性测试
    var host by remember { mutableStateOf("8.8.8.8") }
    var port by remember { mutableStateOf("53") }
    var pingResult by remember { mutableStateOf<String?>(null) }
    var pingLoading by remember { mutableStateOf(false) }

    fun send() {
        if (loading || url.isBlank()) return
        loading = true
        error = null
        scope.launch {
            val result = runCatching {
                executeRequest(
                    method = method,
                    url = url.trim(),
                    headersText = headers,
                    bodyText = body,
                    timeoutSeconds = timeout.toLongOrNull()?.coerceIn(3, 120) ?: 20
                )
            }
            loading = false
            result.onSuccess {
                response = it
                history.add(0, it)
                if (history.size > 20) history.removeAt(history.lastIndex)
            }.onFailure {
                response = null
                error = it.message ?: it.javaClass.simpleName
            }
        }
    }

    ToolPage(title = "FreePing 网络请求", onBack = { session.back() }) {
        ToolHint("支持 GET/POST/PUT/PATCH/DELETE/HEAD；请求头每行一条 Key: Value；JSON 响应自动格式化。")
        OptionRow("方法", listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD"), method) { method = it }
        ToolTextField(url, { url = it }, "请求 URL")
        ToolTextField(headers, { headers = it }, "请求头（每行 Key: Value）", singleLine = false, minLines = 3)
        if (method != "GET" && method != "HEAD") {
            ToolTextField(body, { body = it }, "请求体", singleLine = false, minLines = 4)
        }
        ToolTextField(timeout, { timeout = it }, "超时（秒）")
        if (error != null) StatusBanner("请求失败：$error", false)
        if (loading) BusyRow("请求中…")
        ToolButton("发送请求", onClick = { send() }, enabled = !loading && url.isNotBlank())

        response?.let { record ->
            SectionCard(title = "响应") {
                ToolInfoRow("状态", "${record.status} ${statusText(record.status)}")
                ToolInfoRow("耗时", "${record.elapsed} ms")
                ToolInfoRow("大小", formatSize(record.size))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ToolSmallButton(if (showHeaders) "隐藏响应头" else "查看响应头", onClick = {
                        showHeaders = !showHeaders
                    })
                }
                if (showHeaders) {
                    Text(
                        record.headers.ifBlank { "（无响应头）" },
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
            ResultPanel(text = prettyBody(record.body), maxHeight = 420)
        }

        SectionCard(title = "连通性测试") {
            ToolHint("对目标主机做 TCP 连接探测，避免 ICMP 被系统限制。")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) { ToolTextField(host, { host = it }, "主机") }
                Column(Modifier.weight(0.45f)) { ToolTextField(port, { port = it }, "端口") }
            }
            ToolButton("开始探测", onClick = {
                scope.launch {
                    pingLoading = true
                    pingResult = "探测中…"
                    try {
                        pingResult = withContext(Dispatchers.IO) {
                            probeTcp(host.trim(), port.trim().toIntOrNull() ?: 80)
                        }
                    } finally {
                        pingLoading = false
                    }
                }
            }, primary = false, enabled = !pingLoading)
            pingResult?.let { StatusBanner(it, !it.contains("失败") && !it.contains("超时")) }
        }

        if (history.isNotEmpty()) {
            SectionCard(title = "历史（${history.size}/20）") {
                history.forEachIndexed { index, item ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(Modifier.padding(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "${item.method} ${item.url}",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1
                                )
                                Text(
                                    "${item.status} · ${item.elapsed}ms · ${formatSize(item.size)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            ToolSmallButton("重放", onClick = {
                                method = item.method
                                url = item.url
                                send()
                            })
                            ToolSmallButton("删除", onClick = { history.removeAt(index) })
                        }
                    }
                }
                Row {
                    ToolSmallButton("清空历史", onClick = { history.clear() })
                }
            }
        }
        if (history.isEmpty() && response == null && !loading) {
            EmptyHint("还没有请求记录，填写 URL 后点击发送")
        }
    }
}

private suspend fun executeRequest(
    method: String,
    url: String,
    headersText: String,
    bodyText: String,
    timeoutSeconds: Long
): NetRecord = withContext(Dispatchers.IO) {
    val client = OkHttpClient.Builder()
        .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
        .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
        .writeTimeout(timeoutSeconds, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    val headerLines = headersText.lineSequence()
        .map { it.trim() }
        .filter { it.contains(':') }
        .toList()
    val contentType = headerLines.firstOrNull { it.substringBefore(':').trim().equals("Content-Type", true) }
        ?.substringAfter(':')?.trim()
        ?: "application/json; charset=utf-8"

    val requestBody = when (method) {
        "GET", "HEAD" -> null
        else -> bodyText.toRequestBody(contentType.toMediaTypeOrNull())
    }
    val builder = Request.Builder().url(url).method(method, requestBody)
    headerLines.forEach { line ->
        val key = line.substringBefore(':').trim()
        val value = line.substringAfter(':').trim()
        if (key.isNotEmpty()) runCatching { builder.header(key, value) }
    }
    // 若用户没有显式设置 Accept，补一个通用值
    if (headerLines.none { it.substringBefore(':').trim().equals("Accept", true) }) {
        builder.header("Accept", "application/json, text/plain, */*")
    }

    val started = System.currentTimeMillis()
    client.newCall(builder.build()).execute().use { resp ->
        val elapsed = System.currentTimeMillis() - started
        val peek = resp.peekBody(512 * 1024)
        val bytes = peek.bytes()
        val text = bytes.toString(Charsets.UTF_8)
        val headerText = buildString {
            resp.headers.names().forEach { name ->
                resp.headers.values(name).forEach { value -> appendLine("$name: $value") }
            }
        }
        NetRecord(
            method = method,
            url = url,
            status = resp.code,
            elapsed = elapsed,
            size = resp.body?.contentLength()?.takeIf { it >= 0 } ?: bytes.size.toLong(),
            body = text,
            headers = headerText
        )
    }
}

private fun prettyBody(text: String): String {
    val trimmed = text.trim()
    if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
        runCatching {
            val pretty = if (trimmed.startsWith("{")) {
                org.json.JSONObject(trimmed).toString(2)
            } else {
                org.json.JSONArray(trimmed).toString(2)
            }
            return pretty
        }
    }
    return text.ifBlank { "（空响应体）" }
}

private fun probeTcp(host: String, port: Int): String {
    if (host.isBlank()) return "请填写主机"
    return runCatching {
        val address = InetSocketAddress(host, port)
        val samples = mutableListOf<Long>()
        repeat(4) {
            val started = System.currentTimeMillis()
            Socket().use { socket ->
                socket.connect(address, 2000)
            }
            samples += System.currentTimeMillis() - started
        }
        val avg = samples.average().toLong()
        "连接成功：$host:$port  平均 ${avg}ms（${samples.joinToString("/")}）"
    }.getOrElse { "连接失败：${it.message ?: "超时或被拒绝"}" }
}

private fun statusText(code: Int): String = when {
    code in 200..299 -> "成功"
    code in 300..399 -> "重定向"
    code in 400..499 -> "客户端错误"
    code in 500..599 -> "服务端错误"
    else -> ""
}

private fun formatSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    return if (kb < 1024) String.format(java.util.Locale.US, "%.1f KB", kb)
    else String.format(java.util.Locale.US, "%.2f MB", kb / 1024)
}
