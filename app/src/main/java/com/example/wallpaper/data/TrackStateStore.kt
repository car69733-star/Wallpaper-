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
    val coverUrl: String = "",
    val videoUrl: String = "",
    val videoPath: String? = null,
    val version: Long = 0L,
    val syncState: SyncState = SyncState.IDLE,
    val syncMessage: String = "",
    val updatedAt: Long = 0L,
    val requestId: String = "",
    val lastBroadcastAt: Long = 0L,
    val broadcastVideoUrl: String = "",
    val broadcastCoverUrl: String = "",
    val rejectedUrls: String = "",
    val playerState: String = "",
    val playerError: String = "",
) {
    val hasVideo: Boolean
        get() = !videoPath.isNullOrBlank() || (videoUrl.isNotBlank() && MediaUrl.isHls(videoUrl))
}

/**
 * Stores the active track, the latest sync status, and diagnostics.
 *
 * All writes are short and guarded by one process-wide lock. A worker can only commit
 * when its request is still the newest one, so an old download never replaces a new track.
 */
class TrackStateStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun read(): TrackState = TrackState(
        coverPath = prefs.getString(KEY_COVER_PATH, null),
        coverUrl = prefs.getString(KEY_COVER_URL, "").orEmpty(),
        videoUrl = prefs.getString(KEY_VIDEO_URL, "").orEmpty(),
        videoPath = prefs.getString(KEY_VIDEO_PATH, null),
        version = prefs.getLong(KEY_VERSION, 0L),
        syncState = prefs.getString(KEY_SYNC_STATE, SyncState.IDLE.name)
            ?.let { runCatching { SyncState.valueOf(it) }.getOrNull() }
            ?: SyncState.IDLE,
        syncMessage = prefs.getString(KEY_SYNC_MESSAGE, "").orEmpty(),
        updatedAt = prefs.getLong(KEY_UPDATED_AT, 0L),
        requestId = prefs.getString(KEY_REQUEST_ID, "").orEmpty(),
        lastBroadcastAt = prefs.getLong(KEY_LAST_BROADCAST_AT, 0L),
        broadcastVideoUrl = prefs.getString(KEY_BROADCAST_VIDEO_URL, "").orEmpty(),
        broadcastCoverUrl = prefs.getString(KEY_BROADCAST_COVER_URL, "").orEmpty(),
        rejectedUrls = prefs.getString(KEY_REJECTED_URLS, "").orEmpty(),
        playerState = prefs.getString(KEY_PLAYER_STATE, "").orEmpty(),
        playerError = prefs.getString(KEY_PLAYER_ERROR, "").orEmpty(),
    )

    fun addListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun removeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun markPending(
        requestId: String,
        url: String,
        cover: String,
        message: String,
        isBroadcast: Boolean = true,
        now: Long = System.currentTimeMillis(),
    ) {
        synchronized(LOCK) {
            val editor = prefs.edit()
                .putString(KEY_REQUEST_ID, requestId)
                .putString(KEY_SYNC_STATE, SyncState.PENDING.name)
                .putString(KEY_SYNC_MESSAGE, message)
                .putLong(KEY_UPDATED_AT, now)
                .putString(KEY_BROADCAST_VIDEO_URL, url)
                .putString(KEY_BROADCAST_COVER_URL, cover)
                .putString(KEY_REJECTED_URLS, "")
            if (isBroadcast) {
                editor.putLong(KEY_LAST_BROADCAST_AT, now)
            }
            editor.apply()
        }
    }

    /** Records a URL that failed the HTTPS or domain check for the current request. */
    fun setRejectedUrls(requestId: String, text: String): Boolean {
        synchronized(LOCK) {
            if (prefs.getString(KEY_REQUEST_ID, "") != requestId) return false
            prefs.edit()
                .putString(KEY_REJECTED_URLS, text)
                .apply()
            return true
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
        coverUrl: String,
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
                .putString(KEY_COVER_URL, coverUrl)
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

    /**
     * Records the player state of a wallpaper engine. [version] makes sure an old engine
     * cannot overwrite the state of a newer track. A null [error] keeps the last error.
     */
    fun setPlayerStatus(
        version: Long,
        state: String,
        error: String? = null,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        synchronized(LOCK) {
            if (prefs.getLong(KEY_VERSION, 0L) != version) return false
            val editor = prefs.edit()
                .putString(KEY_PLAYER_STATE, state)
                .putLong(KEY_PLAYER_UPDATED_AT, now)
            if (error != null) {
                editor.putString(KEY_PLAYER_ERROR, error)
            }
            editor.apply()
            return true
        }
    }

    companion object {
        const val PREFS_NAME = "wallpaper_state"
        const val KEY_COVER_PATH = "cover_path"
        const val KEY_COVER_URL = "cover_url"
        const val KEY_VIDEO_URL = "video_url"
        const val KEY_VIDEO_PATH = "video_path"
        const val KEY_VERSION = "track_version"
        const val KEY_SYNC_STATE = "sync_state"
        const val KEY_SYNC_MESSAGE = "sync_message"
        const val KEY_UPDATED_AT = "updated_at"
        const val KEY_REQUEST_ID = "request_id"
        const val KEY_LAST_BROADCAST_AT = "last_broadcast_at"
        const val KEY_BROADCAST_VIDEO_URL = "broadcast_video_url"
        const val KEY_BROADCAST_COVER_URL = "broadcast_cover_url"
        const val KEY_REJECTED_URLS = "rejected_urls"
        const val KEY_PLAYER_STATE = "player_state"
        const val KEY_PLAYER_ERROR = "player_error"
        const val KEY_PLAYER_UPDATED_AT = "player_updated_at"

        private val LOCK = Any()
    }
}
