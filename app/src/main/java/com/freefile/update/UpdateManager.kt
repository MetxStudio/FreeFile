package com.freefile.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.FileProvider
import com.freefile.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * 应用更新管理器。
 *
 * 工作流：
 *  1. [checkUpdate] 从阿里云 OSS bucket 拉取版本 JSON
 *  2. 使用 [BuildConfig.VERSION_CODE] 与远端 versionCode 对比
 *  3. 有更新时调用 [downloadApk] 下载 APK（目标为 GitHub Release downloadUrl）
 *  4. 下载完成后调用 [installApk] 触发系统安装
 *
 * 版本 JSON 格式（由阿里云 bucket 托管）：
 * ```json
 * {
 *   "versionName": "FreeFile X1",
 *   "versionCode": 2,
 *   "downloadUrl": "https://github.com/MetxStudio/FreeFile/releases/download/vX0/freefile.apk",
 *   "releaseNotes": "更新内容...",
 *   "fileSize": 12345678
 * }
 * ```
 */
object UpdateManager {

    /** 阿里云 bucket 上的版本 JSON 地址。发布时替换为实际 URL。 */
    private const val VERSION_CHECK_URL =
        "https://metxandroid.oss-cn-beijing.aliyuncs.com/json/freefile_version.json"

    private val client = OkHttpClient()

    // ---------- 待处理的更新（启动自动检查后写入） ----------

    private val _pendingUpdate = MutableStateFlow<RemoteVersion?>(null)
    /** 启动自动检查发现的新版本信息，供任意 UI 观察。 */
    val pendingUpdate: StateFlow<RemoteVersion?> = _pendingUpdate.asStateFlow()

    /** 启动时便捷检查：根据 [com.freefile.data.settings.AppSettings] 的
     *  autoCheckUpdate 开关决定是否请求远端版本，有更新时写入 [pendingUpdate]。
     *  同一进程只执行一次，避免 Activity 重建 / 旋转屏幕时重复请求。
     */
    @Volatile
    private var checkedThisProcess = false

    suspend fun checkOnLaunch(autoEnabled: Boolean) {
        if (!autoEnabled || checkedThisProcess) return
        checkedThisProcess = true
        when (val result = checkUpdate()) {
            is CheckResult.HasUpdate -> _pendingUpdate.value = result.remote
            else -> _pendingUpdate.value = null
        }
    }

    /** 清除待处理更新（用户忽略后调用）。 */
    fun clearPendingUpdate() { _pendingUpdate.value = null }

    // ---------- 版本检查 ----------

    /** 远端版本信息。 */
    data class RemoteVersion(
        val versionName: String,
        val versionCode: Int,
        val downloadUrl: String,
        val releaseNotes: String,
        val fileSize: Long
    )

    /** 更新检查结果。 */
    sealed interface CheckResult {
        data class HasUpdate(val remote: RemoteVersion) : CheckResult
        data object AlreadyLatest : CheckResult
        data class Failed(val message: String) : CheckResult
    }

    /** 同步检查远端是否有新版本。IO 线程调用。 */
    suspend fun checkUpdate(): CheckResult = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url(VERSION_CHECK_URL).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use CheckResult.Failed("HTTP ${response.code}")
                val body = response.body?.string()
                    ?: return@use CheckResult.Failed("响应为空")
                val json = JSONObject(body)
                val remote = RemoteVersion(
                    versionName = json.optString("versionName"),
                    versionCode = json.optInt("versionCode", 0),
                    downloadUrl = json.optString("downloadUrl"),
                    releaseNotes = json.optString("releaseNotes"),
                    fileSize = json.optLong("fileSize", 0L)
                )
                if (remote.versionCode > BuildConfig.VERSION_CODE) {
                    CheckResult.HasUpdate(remote)
                } else {
                    CheckResult.AlreadyLatest
                }
            }
        } catch (e: Exception) {
            CheckResult.Failed(e.message ?: "未知错误")
        }
    }

    // ---------- APK 下载 ----------

    data class DownloadProgress(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val speedBytesPerSecond: Long
    )

    sealed interface DownloadState {
        data object Idle : DownloadState
        data object Connecting : DownloadState
        data class Downloading(val progress: DownloadProgress) : DownloadState
        data class Completed(val file: File) : DownloadState
        data class Failed(val message: String) : DownloadState
        data object Cancelled : DownloadState
    }

    private val _downloadState = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val downloadState: StateFlow<DownloadState> = _downloadState.asStateFlow()

    @Volatile
    private var cancelRequested = false

    /** 下载 APK 到应用外部下载目录，持续更新 [downloadState]。 */
    suspend fun downloadApk(context: Context, remote: RemoteVersion): File? {
        cancelRequested = false
        _downloadState.value = DownloadState.Connecting
        return withContext(Dispatchers.IO) {
            try {
                val directory = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: context.cacheDir
                directory.mkdirs()
                val target = File(directory, "FreeFile_${remote.versionCode}.apk")
                if (target.exists()) target.delete()

                val request = Request.Builder().url(remote.downloadUrl).build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        _downloadState.value = DownloadState.Failed("HTTP ${response.code}")
                        return@withContext null
                    }
                    val body = response.body
                        ?: run {
                            _downloadState.value = DownloadState.Failed("响应为空")
                            return@withContext null
                        }
                    val totalBytes = body.contentLength()
                    var downloadedBytes = 0L
                    var lastUpdateNanos = System.nanoTime()
                    var lastUpdateBytes = 0L

                    body.byteStream().use { input ->
                        target.outputStream().use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                if (cancelRequested) {
                                    target.delete()
                                    _downloadState.value = DownloadState.Cancelled
                                    return@withContext null
                                }
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloadedBytes += read
                                val now = System.nanoTime()
                                if (now - lastUpdateNanos >= PROGRESS_INTERVAL_NS) {
                                    val elapsedSec =
                                        (now - lastUpdateNanos) / 1_000_000_000.0
                                    val speed = if (elapsedSec > 0)
                                        ((downloadedBytes - lastUpdateBytes) / elapsedSec).toLong()
                                    else 0L
                                    _downloadState.value = DownloadState.Downloading(
                                        DownloadProgress(downloadedBytes, totalBytes, speed)
                                    )
                                    lastUpdateNanos = now
                                    lastUpdateBytes = downloadedBytes
                                }
                            }
                            output.flush()
                        }
                    }
                }

                if (!target.exists() || target.length() == 0L) {
                    _downloadState.value = DownloadState.Failed("APK 文件为空")
                    return@withContext null
                }
                _downloadState.value = DownloadState.Completed(target)
                target
            } catch (e: Exception) {
                _downloadState.value = DownloadState.Failed(e.message ?: "下载失败")
                null
            }
        }
    }

    /** 请求取消当前下载（下一次读循环生效）。 */
    fun cancelDownload() {
        cancelRequested = true
    }

    /** 重置下载状态。 */
    fun resetDownloadState() {
        _downloadState.value = DownloadState.Idle
    }

    // ---------- APK 安装 ----------

    /** 触发系统安装 APK。Android O+ 需要先授予未知来源安装权限。 */
    fun installApk(context: Context, apk: File, onNeedPermission: () -> Unit = {}) {
        if (!apk.exists() || apk.length() == 0L) {
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            onNeedPermission()
            context.startActivity(Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apk
            )
            context.startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (e: Exception) {
            // 兜底：部分系统 FileProvider 路径映射失败时直接走 file://
            val uri = Uri.fromFile(apk)
            context.startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
    }

    // ---------- 工具 ----------

    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "0 B"
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble() / 1024.0
        var idx = 0
        while (value >= 1024 && idx < units.lastIndex) {
            value /= 1024.0
            idx++
        }
        val pattern = if (value < 10) "%.2f" else "%.1f"
        return String.format(java.util.Locale.US, "$pattern %s", value, units[idx])
    }

    private const val PROGRESS_INTERVAL_NS = 150_000_000L // 150ms
}
