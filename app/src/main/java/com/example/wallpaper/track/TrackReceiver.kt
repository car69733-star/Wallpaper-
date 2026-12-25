package com.example.wallpaper.track

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Receives com.example.TRACK from the music app.
 *
 * The receiver is exported so BitChord can send tracks. It reads the extras and hands the
 * download to WorkManager, because a receiver must return fast. URL checks happen in the
 * updater before any download.
 */
class TrackReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TrackContract.ACTION_TRACK) return

        val url = intent.getStringExtra(TrackContract.EXTRA_URL).orEmpty().trim()
        val cover = intent.getStringExtra(TrackContract.EXTRA_COVER).orEmpty().trim()

        try {
            TrackUpdateScheduler.enqueue(context.applicationContext, url = url, cover = cover)
        } catch (e: RuntimeException) {
            Log.e(TAG, "Could not handle the track broadcast", e)
        }
    }

    private companion object {
        const val TAG = "TrackReceiver"
    }
}
