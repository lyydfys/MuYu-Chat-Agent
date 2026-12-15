package com.muyuchat.mca.storage

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.muyuchat.mca.R

/**
 * Keeps long-running model storage relocations (`filesDir` <-> `Download/MCA`) protected as a
 * foreground `dataSync` service while reporting progress to the system tray.
 */
internal class ModelStorageRelocationService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannel(this)
        val completed = intent?.getIntExtra(EXTRA_COMPLETED_FILES, 0) ?: 0
        val total = intent?.getIntExtra(EXTRA_TOTAL_FILES, 0) ?: 0
        val currentFile = intent?.getStringExtra(EXTRA_CURRENT_FILE).orEmpty()
        val notification = buildNotification(this, completed, total, currentFile)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "mca_model_storage_relocation"
        private const val NOTIFICATION_ID = 4108
        private const val ACTION_PROGRESS = "com.muyuchat.mca.storage.ACTION_PROGRESS"
        private const val ACTION_STOP = "com.muyuchat.mca.storage.ACTION_STOP"
        private const val EXTRA_COMPLETED_FILES = "completed_files"
        private const val EXTRA_TOTAL_FILES = "total_files"
        private const val EXTRA_CURRENT_FILE = "current_file"

        fun updateProgress(
            context: Context,
            completedFiles: Int,
            totalFiles: Int,
            currentFile: String
        ) {
            val intent = Intent(context, ModelStorageRelocationService::class.java)
                .setAction(ACTION_PROGRESS)
                .putExtra(EXTRA_COMPLETED_FILES, completedFiles)
                .putExtra(EXTRA_TOTAL_FILES, totalFiles)
                .putExtra(EXTRA_CURRENT_FILE, currentFile)
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, ModelStorageRelocationService::class.java)
                .setAction(ACTION_STOP)
            runCatching { context.stopService(intent) }
        }

        private fun ensureNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Model Storage Relocation",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Shows progress while relocating downloaded AI image models."
                }
            )
        }

        private fun buildNotification(
            context: Context,
            completedFiles: Int,
            totalFiles: Int,
            currentFile: String
        ): Notification {
            val contentText = when {
                totalFiles <= 0 -> "Preparing model relocation..."
                currentFile.isNotBlank() -> "$completedFiles / $totalFiles · $currentFile"
                else -> "$completedFiles / $totalFiles"
            }
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("Relocating MCA Image Models")
                .setContentText(contentText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(totalFiles.coerceAtLeast(1), completedFiles.coerceAtLeast(0), totalFiles <= 0)
                .build()
        }
    }
}
