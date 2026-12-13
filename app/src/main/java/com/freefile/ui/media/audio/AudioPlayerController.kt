package com.freefile.ui.media.audio

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.freefile.FreeFileApp
import com.freefile.ui.media.MediaItem
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors

/**
 * 全局音频播放控制器：连接 [AudioPlaybackService] 的 MediaController。
 *
 *  - 所有音频页复用同一个播放器，切页不再新建/释放、不再暂停
 *  - 支持目录队列（通知栏可切歌、连续播放）
 *  - 进度记忆：周期性把每首的播放位置写入 SharedPreferences，进程被杀后重进可续播
 */
object AudioPlayerController {

    private val app get() = FreeFileApp.instance
    private val mainHandler = Handler(Looper.getMainLooper())

    private var controllerFuture: ListenableFuture<MediaController>? = null

    @Volatile
    private var controller: MediaController? = null

    @Volatile
    private var persistenceController: MediaController? = null

    private val prefs by lazy { app.getSharedPreferences("audio_playback", Context.MODE_PRIVATE) }

    /** 在主线程获取控制器后执行 block（未连接时先异步连接）。 */
    fun withController(block: (MediaController) -> Unit) {
        controller?.let { c ->
            mainHandler.post { block(c) }
            return
        }
        mainHandler.post {
            if (controllerFuture == null) {
                val token = SessionToken(app, ComponentName(app, AudioPlaybackService::class.java))
                controllerFuture = MediaController.Builder(app, token).buildAsync()
            }
            controllerFuture?.addListener({
                val c = runCatching { controllerFuture?.get() }.getOrNull() ?: return@addListener
                controller = c
                if (persistenceController !== c) {
                    persistenceController = c
                    attachPersistence(c)
                }
                block(c)
            }, MoreExecutors.directExecutor())
        }
    }

    /** 播放目录队列：若当前已是该队列且正在播放目标曲目则不重置。 */
    fun playQueue(items: List<MediaItem>, index: Int) {
        if (items.isEmpty()) return
        val target = items.getOrNull(index.coerceIn(0, items.lastIndex)) ?: return
        withController { c ->
            val sameTrack = c.currentMediaItem?.mediaId == target.uri.toString()
            if (sameTrack && c.mediaItemCount > 0) {
                // 只是切回当前页：保持现状（不重启、不暂停）
                return@withController
            }
            val mediaItems = items.map { item ->
                androidx.media3.common.MediaItem.Builder()
                    .setUri(item.uri)
                    .setMediaId(item.uri.toString())
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(item.title)
                            .setDisplayTitle(item.title)
                            .build()
                    )
                    .build()
            }
            c.setMediaItems(mediaItems, index.coerceIn(0, items.lastIndex), 0L)
            c.prepare()
            // 进度记忆：恢复上次位置
            val saved = prefs.getLong(positionKey(target.uri.toString()), 0L)
            if (saved > 0L) c.seekTo(index.coerceIn(0, items.lastIndex), saved)
            c.playWhenReady = true
        }
    }

    private fun attachPersistence(c: MediaController) {
        c.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                val id = player.currentMediaItem?.mediaId ?: return
                val pos = player.currentPosition
                val duration = player.duration
                when {
                    player.playbackState == Player.STATE_ENDED ||
                        (duration > 0 && duration - pos <= 5_000L) ->
                        prefs.edit().remove(positionKey(id)).apply()
                    pos > 0 -> prefs.edit().putLong(positionKey(id), pos).apply()
                }
            }
        })
        // 周期性保存（onEvents 在拖动进度等场景才触发，定时器兜底）
        mainHandler.postDelayed(object : Runnable {
            override fun run() {
                val cur = controller
                if (cur != null && cur.isPlaying) {
                    val id = cur.currentMediaItem?.mediaId
                    if (id != null) prefs.edit().putLong(positionKey(id), cur.currentPosition).apply()
                }
                mainHandler.postDelayed(this, 5000)
            }
        }, 5000)
    }

    private fun positionKey(uri: String) = "pos_$uri"
}
