package com.freefile

import android.os.Build
import android.util.Log
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.decode.VideoFrameDecoder
import coil.request.CachePolicy
import com.freefile.core.permission.PermissionManager
import com.freefile.data.repo.Repository
import com.freefile.data.settings.AppSettings
import com.freefile.operations.FileOperations
import com.freefile.search.SearchEngine
import com.freefile.tools.virtualbox.VirtualBoxApp
import com.freefile.vfs.FileEngine
import com.freefile.vfs.joinPath
import com.freefile.vfs.pathName
import com.freefile.vfs.remote.RemoteEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 应用入口：承载全局单例（Repository、PermissionManager、PluginManager）。
 *
 * 继承 [VirtualBoxApp]：使 NewBlackbox（BlackBoxCore）在 attachBaseContext / onCreate
 * 阶段完成虚拟环境初始化；FreeFile 自身的初始化在父类 onCreate 之后执行，互不干扰。
 *
 * 关键初始化在 onCreate 同步完成，避免子模块首次访问时未就绪导致冷启动崩溃。
 */
class FreeFileApp : VirtualBoxApp(), ImageLoaderFactory {

    /**
     * 全局 Coil ImageLoader：
     *  - API 28+ 使用 ImageDecoder 支持 GIF / 动态 WebP，低版本回退 GifDecoder
     *  - 注册 VideoFrameDecoder，支持视频 Uri 首帧缩略图
     *  - 开启内存与磁盘缓存，供媒体查看器相邻图片预加载复用
     */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .components {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                add(ImageDecoderDecoder.Factory())
            } else {
                add(GifDecoder.Factory())
            }
            add(VideoFrameDecoder.Factory())
        }
        .memoryCache {
            MemoryCache.Builder(this).maxSizePercent(0.25).build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(cacheDir.resolve("image_cache"))
                .maxSizePercent(0.02)
                .build()
        }
        .crossfade(true)
        .memoryCachePolicy(CachePolicy.ENABLED)
        .diskCachePolicy(CachePolicy.ENABLED)
        .build()

    lateinit var repository: Repository
        private set
    lateinit var permissionManager: PermissionManager
        private set

    /** 应用级主线程作用域（生命周期与进程一致），供后台任务完成回调安全地更新 UI，
     *  避免依赖 Compose 组合 scope 在异步回调时已被取消而抛出 StandaloneCoroutine cancelled。 */
    val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "onCreate: start")
        instance = this
        // 必须在任何使用 AppSettings.state 的组件（如 FileViewModel）初始化前完成
        AppSettings.init(this)
        Log.d(TAG, "onCreate: AppSettings ready")
        repository = Repository(this)
        Log.d(TAG, "onCreate: Repository ready")
        // 注册覆盖前备份：本地/root/shizuku 走回收站；远程在同目录建 .trash 重命名，避免下载大文件
        FileOperations.overwriteBackup = { engine: FileEngine, path: String ->
            if (RemoteEngine.isRemotePath(path)) {
                val parent = path.substringBeforeLast('/').ifEmpty { "/" }
                val name = pathName(path)
                val trashDir = joinPath(parent, ".trash")
                try {
                    engine.mkdirs(trashDir)
                    var dest = joinPath(trashDir, name)
                    var i = 1
                    while (engine.exists(dest)) {
                        val dot = name.lastIndexOf('.')
                        val base = if (dot > 0) name.substring(0, dot) else name
                        val ext = if (dot > 0) name.substring(dot) else ""
                        dest = joinPath(trashDir, "$base ($i)$ext")
                        i++
                    }
                    engine.rename(path, dest)
                } catch (e: Exception) {
                    false
                }
            } else {
                repository.movePathToTrash(path)
            }
        }
        permissionManager = PermissionManager(this)
        Log.d(TAG, "onCreate: PermissionManager ready, init done")
        // 恢复搜索索引就绪状态（Room 中已有数据则标记为 Ready，避免重启后显示未就绪）
        CoroutineScope(Dispatchers.IO).launch { SearchEngine.restoreIndexState(this@FreeFileApp) }
        // 恢复上次中断的传输任务（标记为可重试）
        com.freefile.operations.TransferManager.init()
    }

    companion object {
        @Volatile
        lateinit var instance: FreeFileApp
            private set

        private const val TAG = "FreeFileApp"
    }
}
