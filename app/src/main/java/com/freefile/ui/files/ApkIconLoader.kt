package com.freefile.ui.files

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.freefile.vfs.VfsEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** APK 应用图标解码尺寸（px）。 */
private const val APK_ICON_PX = 96

/** 内存缓存：避免滚动时重复解析同一个 APK。 */
private val apkIconCache = object : LruCache<String, ImageBitmap>(64) {}

/**
 * 异步读取 APK 的应用图标；失败或非本地路径时返回 null（回退为类型图标）。
 * 缓存 key 含路径、修改时间与大小，APK 被替换后会自动失效。
 */
@Composable
internal fun rememberApkAppIcon(entry: VfsEntry): ImageBitmap? {
    val context = LocalContext.current.applicationContext
    val key = "${entry.path}|${entry.lastModified}|${entry.size}"
    val cached = apkIconCache.get(key)
    return produceState<ImageBitmap?>(initialValue = cached, key1 = key) {
        if (value == null) {
            val icon = withContext(Dispatchers.IO) { loadApkIcon(context, entry) }
            if (icon != null) apkIconCache.put(key, icon)
            value = icon
        }
    }.value
}

private fun loadApkIcon(context: Context, entry: VfsEntry): ImageBitmap? {
    // 远程/归档内的路径无法用 PackageManager 解析
    if (entry.isDirectory || entry.path.startsWith("remote://") || entry.path.contains("#/")) {
        return null
    }
    val file = File(entry.path)
    if (!file.isFile || !file.canRead()) return null
    return try {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageArchiveInfo(entry.path, 0) ?: return null
        val app = info.applicationInfo ?: return null
        app.sourceDir = entry.path
        app.publicSourceDir = entry.path
        @Suppress("DEPRECATION")
        val drawable = app.loadIcon(context.packageManager) ?: return null
        val bitmap = Bitmap.createBitmap(APK_ICON_PX, APK_ICON_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, APK_ICON_PX, APK_ICON_PX)
        drawable.draw(canvas)
        bitmap.asImageBitmap()
    } catch (t: Throwable) {
        null
    }
}
