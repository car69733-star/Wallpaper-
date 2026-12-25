package com.example.wallpaper.track

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.example.wallpaper.R
import com.example.wallpaper.data.TrackStateStore
import com.example.wallpaper.data.TrackUpdater
import kotlinx.coroutines.CancellationException

/** Downloads the new cover and video, then makes them active together. */
class TrackUpdateWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val requestId = inputData.getString(TrackUpdateScheduler.KEY_REQUEST_ID) ?: return Result.success()
        val store = TrackStateStore(applicationContext)

        if (!store.markDownloading(requestId)) {
            // A newer broadcast has replaced this work. Do not touch the active wallpaper.
            return Result.success()
        }

        val url = inputData.getString(TrackUpdateScheduler.KEY_URL).orEmpty()
        val cover = inputData.getString(TrackUpdateScheduler.KEY_COVER).orEmpty()

        return try {
            TrackUpdater(applicationContext).update(requestId, rawUrl = url, rawCover = cover)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = e.message?.trim()?.take(140)?.ifEmpty { null } ?: e.javaClass.simpleName
            store.markError(
                requestId,
                applicationContext.getString(R.string.track_unexpected_error, reason),
            )
            Result.failure()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val context = applicationContext
        createNotificationChannel(context)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.download_notification_title))
            .setContentText(context.getString(R.string.download_notification_text))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.download_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.download_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private companion object {
        const val CHANNEL_ID = "track_downloads"
        const val NOTIFICATION_ID = 4101
    }
}
