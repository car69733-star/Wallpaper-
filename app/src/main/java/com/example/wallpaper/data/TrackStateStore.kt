package com.example.wallpaper.data

import android.content.Context
import android.content.SharedPreferences

enum class SyncState {
    IDLE,
    PENDING,
    DOWNLOADING,
    READY,
    ERROR,
}

data class TrackState(
    val coverPath: String? = null,
    val videoUrl: String = "",
    val videoPath: String? = null,
    val version: Long = 0L,
    val syncState: SyncState = SyncState.IDLE,
    val syncMessage: String = "",
    val updatedAt: Long = 0L,
    val requestId: String = "",
) {
    val hasVideo: Boolean
        get() = !videoPath.isNullOrBlank()
}

/**
 * Stores the active track and the latest sync status.
 *
 * All writes are short and guarded by one process-wide lock. A worker can only commit
 * when its request is still the newest one, so an old download never replaces a new track.
 */
class TrackStateStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun read(): TrackState = TrackState(
        coverPath = prefs.getString(KEY_COVER_PATH, null),
        videoUrl = prefs.getString(KEY_VIDEO_URL, "").orEmpty(),
        videoPath = prefs.getString(KEY_VIDEO_PATH, null),
        version = prefs.getLong(KEY_VERSION, 0L),
        syncState = prefs.getString(KEY_SYNC_STATE, SyncState.IDLE.name)
            ?.let { runCatching { SyncState.valueOf(it) }.getOrNull() }
            ?: SyncState.IDLE,
        syncMessage = prefs.getString(KEY_SYNC_MESSAGE, "").orEmpty(),
        updatedAt = prefs.getLong(KEY_UPDATED_AT, 0L),
        requestId = prefs.getString(KEY_REQUEST_ID, "").orEmpty(),
    )

    fun addListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun removeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun markPending(requestId: String, message: String, now: Long = System.currentTimeMillis()) {
        synchronized(LOCK) {
            prefs.edit()
                .putString(KEY_REQUEST_ID, requestId)
                .putString(KEY_SYNC_STATE, SyncState.PENDING.name)
                .putString(KEY_SYNC_MESSAGE, message)
                .putLong(KEY_UPDATED_AT, now)
                .apply()
        }
    }

    fun markDownloading(requestId: String, now: Long = System.currentTimeMillis()): Boolean {
        synchronized(LOCK) {
            if (prefs.getString(KEY_REQUEST_ID, "") != requestId) return false
            prefs.edit()
                .putString(KEY_SYNC_STATE, SyncState.DOWNLOADING.name)
                .putLong(KEY_UPDATED_AT, now)
                .apply()
            return true
        }
    }

    fun markError(requestId: String, message: String, now: Long = System.currentTimeMillis()): Boolean {
        synchronized(LOCK) {
            if (prefs.getString(KEY_REQUEST_ID, "") != requestId) return false
            prefs.edit()
                .putString(KEY_SYNC_STATE, SyncState.ERROR.name)
                .putString(KEY_SYNC_MESSAGE, message)
                .putLong(KEY_UPDATED_AT, now)
                .apply()
            return true
        }
    }

    /**
     * Makes the downloaded track active. Returns false when a newer request has replaced
     * this one, in which case nothing is written.
     */
    fun commitTrack(
        requestId: String,
        coverPath: String,
        videoUrl: String,
        videoPath: String?,
        message: String,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        synchronized(LOCK) {
            if (prefs.getString(KEY_REQUEST_ID, "") != requestId) return false
            val nextVersion = prefs.getLong(KEY_VERSION, 0L) + 1L
            prefs.edit()
                .putString(KEY_COVER_PATH, coverPath)
                .putString(KEY_VIDEO_URL, videoUrl)
                .putString(KEY_VIDEO_PATH, videoPath)
                .putLong(KEY_VERSION, nextVersion)
                .putString(KEY_SYNC_STATE, SyncState.READY.name)
                .putString(KEY_SYNC_MESSAGE, message)
                .putLong(KEY_UPDATED_AT, now)
                .apply()
            return true
        }
    }

    companion object {
        const val PREFS_NAME = "wallpaper_state"
        const val KEY_COVER_PATH = "cover_path"
        const val KEY_VIDEO_URL = "video_url"
        const val KEY_VIDEO_PATH = "video_path"
        const val KEY_VERSION = "track_version"
        const val KEY_SYNC_STATE = "sync_state"
        const val KEY_SYNC_MESSAGE = "sync_message"
        const val KEY_UPDATED_AT = "updated_at"
        const val KEY_REQUEST_ID = "request_id"

        private val LOCK = Any()
    }
}
