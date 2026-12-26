package com.freefile.operations

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.freefile.R
import com.freefile.ui.TransferActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * 传输前台服务：有运行中任务时在通知栏展示汇总进度，切后台不中断。
 * 任务全部结束后自动停止。
 */
class TransferService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var collectJob: Job? = null
    private var lastNotify = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL_ALL) {
            TransferManager.tasks.value
                .filter { it.progress.state == TaskState.RUNNING }
                .forEach { TransferManager.cancel(it.progress.taskId) }
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_TOGGLE_PAUSE_ALL) {
            val running = TransferManager.tasks.value.filter { it.progress.state == TaskState.RUNNING }
            val paused = TransferManager.pausedTaskIds.value
            if (running.isNotEmpty() && running.all { it.progress.taskId in paused }) {
                running.forEach { TransferManager.resume(it.progress.taskId) }
            } else {
                running.forEach { TransferManager.pause(it.progress.taskId) }
            }
            lastNotify = 0L
        }
        ensureChannel()
        // 必须在本回调内调用 startForeground：小文件任务可能在服务启动前就已结束，
        // 若此时只 stopSelf 而不进入前台，Android 12+ 会抛
        // ForegroundServiceDidNotStartInTimeException 导致应用闪退。
        val runningNow = TransferManager.tasks.value.filter { it.progress.state == TaskState.RUNNING }
        startForeground(
            NOTIF_ID,
            buildNotification(runningNow, TransferManager.pausedTaskIds.value)
        )
        if (runningNow.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (collectJob == null) {
            collectJob = scope.launch {
                combine(TransferManager.tasks, TransferManager.pausedTaskIds) { tasks, paused ->
                    tasks to paused
                }.collect { (tasks, paused) -> onTasks(tasks, paused) }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        collectJob?.cancel()
        collectJob = null
        super.onDestroy()
    }

    private fun onTasks(list: List<TransferManager.Task>, paused: Set<Long>) {
        val running = list.filter { it.progress.state == TaskState.RUNNING }
        if (running.isEmpty()) {
            // 二次确认：避免"旧任务结束"与"新任务入队"并发时误停服务
            if (TransferManager.tasks.value.any { it.progress.state == TaskState.RUNNING }) return
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            collectJob?.cancel()
            collectJob = null
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastNotify >= 500) {
            lastNotify = now
            runCatching { startForeground(NOTIF_ID, buildNotification(running, paused)) }
        }
    }

    private fun buildNotification(
        running: List<TransferManager.Task>,
        paused: Set<Long>
    ): android.app.Notification {
        val done = running.sumOf { it.progress.bytesDone }
        val total = running.sumOf { it.progress.totalBytes }
        val percent = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else -1
        val current = running.firstOrNull()?.progress?.currentFile ?: ""
        val allPaused = running.isNotEmpty() && running.all { it.progress.taskId in paused }
        val progressText = if (percent >= 0) "$percent% · ${running.size} 项任务"
        else "${running.size} 项任务"
        val content = if (allPaused) getString(R.string.transfer_notification_paused, running.size)
        else progressText

        val openIntent = PendingIntent.getActivity(
            this, 0,
            packageManager.getLaunchIntentForPackage(packageName)
                ?: Intent(this, TransferActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val cancelIntent = PendingIntent.getService(
            this, 1,
            Intent(this, TransferService::class.java).setAction(ACTION_CANCEL_ALL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val togglePauseIntent = PendingIntent.getService(
            this, 2,
            Intent(this, TransferService::class.java).setAction(ACTION_TOGGLE_PAUSE_ALL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.transfer_notification_title))
            .setContentText(if (allPaused || current.isEmpty()) content else "$content\n$current")
            .setContentIntent(openIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, if (percent >= 0) percent else 0, percent < 0)
            .addAction(
                0,
                getString(
                    if (allPaused) R.string.transfer_notification_resume
                    else R.string.transfer_notification_pause
                ),
                togglePauseIntent
            )
            .addAction(0, getString(R.string.transfer_notification_cancel), cancelIntent)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        getString(R.string.transfer_channel_name),
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        }
    }

    companion object {
        private const val CHANNEL_ID = "transfer"
        private const val NOTIF_ID = 4101
        const val ACTION_CANCEL_ALL = "com.freefile.operations.action.CANCEL_ALL"
        const val ACTION_TOGGLE_PAUSE_ALL = "com.freefile.operations.action.TOGGLE_PAUSE_ALL"

        /** 有运行中任务时启动前台服务。 */
        fun start(context: Context) {
            val intent = Intent(context, TransferService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
