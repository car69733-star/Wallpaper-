package com.example.wallpaper.track

import android.content.Context
import android.util.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.wallpaper.R
import com.example.wallpaper.data.TrackStateStore
import java.util.UUID

/** Queues a track download. A newer request replaces an older download. */
object TrackUpdateScheduler {
    private const val TAG = "TrackUpdateScheduler"

    const val UNIQUE_WORK_NAME = "track-update"
    const val KEY_URL = "url"
    const val KEY_COVER = "cover"
    const val KEY_REQUEST_ID = "request_id"
    const val KEY_IS_BROADCAST = "is_broadcast"

    fun enqueue(
        context: Context,
        url: String,
        cover: String,
        isBroadcast: Boolean = true,
    ): Boolean {
        val store = TrackStateStore(context)
        val requestId = UUID.randomUUID().toString()
        store.markPending(
            requestId = requestId,
            url = url,
            cover = cover,
            message = context.getString(R.string.status_pending_message),
            isBroadcast = isBroadcast,
        )

        return try {
            val request = OneTimeWorkRequestBuilder<TrackUpdateWorker>()
                .setInputData(
                    workDataOf(
                        KEY_URL to url,
                        KEY_COVER to cover,
                        KEY_REQUEST_ID to requestId,
                        KEY_IS_BROADCAST to isBroadcast,
                    ),
                )
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .addTag(UNIQUE_WORK_NAME)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request,
            )
            true
        } catch (e: RuntimeException) {
            Log.e(TAG, "Could not queue the track update", e)
            store.markError(requestId, context.getString(R.string.status_enqueue_failed))
            false
        }
    }
}
