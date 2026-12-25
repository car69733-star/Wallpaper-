package com.example.wallpaper.wallpaper

import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.SurfaceHolder
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import com.example.wallpaper.R
import com.example.wallpaper.data.AllowedHttpsDataSource
import com.example.wallpaper.data.MediaUrl
import com.example.wallpaper.data.TrackStateStore
import com.example.wallpaper.util.CoverBitmapLoader
import java.io.File

/**
 * Plays the active track on the wallpaper surface with Media3 ExoPlayer.
 *
 * ExoPlayer writes video frames into an OpenGL texture through a SurfaceTexture. The same
 * EGL surface draws the video or the cover, so the cover still shows after video has used
 * the surface. Direct files come from the download cache. HLS playlists (.m3u8) are
 * streamed over HTTPS with a Media3 segment cache.
 *
 * The system creates one engine for each surface it hosts (home screen, lock screen or
 * preview). Each engine owns its player. Playback pauses when the wallpaper is hidden.
 */
@UnstableApi
class VideoWallpaperService : WallpaperService() {

    private var hlsCache: SimpleCache? = null

    override fun onCreateEngine(): Engine = VideoEngine()

    override fun onDestroy() {
        runCatching { hlsCache?.release() }
        hlsCache = null
        super.onDestroy()
    }

    private fun getHlsCache(): SimpleCache {
        hlsCache?.let { return it }
        val cache = SimpleCache(
            File(cacheDir, HLS_CACHE_DIR),
            LeastRecentlyUsedCacheEvictor(HLS_CACHE_BYTES),
            StandaloneDatabaseProvider(this),
        )
        hlsCache = cache
        return cache
    }

    private inner class VideoEngine : Engine(), SharedPreferences.OnSharedPreferenceChangeListener {
        private val store = TrackStateStore(this@VideoWallpaperService)
        private val mainHandler = Handler(Looper.getMainLooper())

        private var renderer: GlWallpaperRenderer? = null
        private var surfaceReady = false
        private var visible = false
        private var active = false
        private var renderedVersion = -1L
        private var coverMode = false
        private var player: ExoPlayer? = null
        private var videoWidth = 0
        private var videoHeight = 0
        private var frameDrawScheduled = false
        private var destroyed = false

        override fun onCreate(holder: SurfaceHolder) {
            super.onCreate(holder)
            store.addListener(this)
        }

        override fun onDestroy() {
            destroyed = true
            store.removeListener(this)
            mainHandler.removeCallbacksAndMessages(null)
            releasePlayer()
            renderer?.detach()
            renderer = null
            surfaceReady = false
            super.onDestroy()
        }

        override fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) {
            if (destroyed || key != TrackStateStore.KEY_VERSION) return

            if (visible && surfaceReady) {
                render()
            } else {
                // Do not keep the old video's decoder while the new track waits to be shown.
                deactivate()
            }
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            surfaceReady = true
            active = false
            coverMode = false
            frameDrawScheduled = false

            val glRenderer = GlWallpaperRenderer(mainHandler) { onVideoFrameAvailable() }
            if (glRenderer.attach(holder)) {
                renderer = glRenderer
            } else {
                Log.w(TAG, "Could not create the OpenGL renderer")
                renderer = null
            }
            if (visible) render()
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            renderer?.onSurfaceSizeChanged()
            if (!visible || !active) return
            if (coverMode) {
                drawCoverFrame()
            } else if (player != null) {
                scheduleVideoFrame()
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            super.onSurfaceDestroyed(holder)
            surfaceReady = false
            active = false
            coverMode = false
            frameDrawScheduled = false
            mainHandler.removeCallbacksAndMessages(null)
            releasePlayer()
            renderer?.detach()
            renderer = null
        }

        override fun onVisibilityChanged(visible: Boolean) {
            super.onVisibilityChanged(visible)
            this.visible = visible

            if (visible) {
                if (!surfaceReady) return
                val state = store.read()
                when {
                    !active || renderedVersion != state.version -> render()
                    player != null -> {
                        player?.play()
                        store.setPlayerStatus(
                            renderedVersion,
                            getString(
                                if (player?.isPlaying == true) R.string.player_playing
                                else R.string.player_buffering,
                            ),
                        )
                    }
                    coverMode -> drawCoverFrame()
                }
            } else {
                // Pause playback while the wallpaper is hidden.
                player?.pause()
                if (player != null) {
                    store.setPlayerStatus(renderedVersion, getString(R.string.player_paused))
                }
            }
        }

        private fun render() {
            val glRenderer = renderer ?: return
            if (!visible || !surfaceReady || destroyed) return

            releasePlayer()
            coverMode = false
            frameDrawScheduled = false

            val state = store.read()
            renderedVersion = state.version
            active = true

            val videoFile = state.videoPath
                ?.takeIf { it.isNotBlank() }
                ?.let(::File)

            when {
                state.videoUrl.isNotBlank() &&
                    videoFile != null &&
                    videoFile.isFile &&
                    videoFile.length() > 0L -> {
                    // Show the cover while the player prepares the first video frame.
                    drawCoverFrame()
                    startVideo(state.version, videoFile, hlsUrl = null)
                }
                MediaUrl.isHls(state.videoUrl) && MediaUrl.isAllowed(state.videoUrl) -> {
                    drawCoverFrame()
                    startVideo(state.version, localFile = null, hlsUrl = state.videoUrl)
                }
                state.coverPath.isNullOrBlank() && state.videoUrl.isBlank() -> {
                    coverMode = true
                    glRenderer.clear()
                    store.setPlayerStatus(
                        state.version,
                        getString(R.string.player_waiting),
                        error = "",
                    )
                }
                else -> showCoverFallback(state.version, error = null)
            }
        }

        private fun startVideo(version: Long, localFile: File?, hlsUrl: String?) {
            val glRenderer = renderer ?: return
            val surface = glRenderer.videoSurface()
            if (surface == null || !surface.isValid) {
                showCoverFallback(version, "video surface is not available")
                return
            }

            val exoPlayer = ExoPlayer.Builder(this@VideoWallpaperService).build()
            player = exoPlayer
            videoWidth = 0
            videoHeight = 0

            try {
                exoPlayer.volume = 0f
                exoPlayer.repeatMode = Player.REPEAT_MODE_ONE
                // Crop is done in the OpenGL shader. Disable the audio track as well as volume.
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .build()

                exoPlayer.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        if (player !== exoPlayer) return
                        Log.w(TAG, "Video playback failed; showing the cover", error)
                        showCoverFallback(version, describeError(error))
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (player !== exoPlayer) return
                        store.setPlayerStatus(version, stateText(playbackState))
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (player !== exoPlayer) return
                        val text = when {
                            !visible -> R.string.player_paused
                            isPlaying -> R.string.player_playing
                            else -> R.string.player_buffering
                        }
                        store.setPlayerStatus(version, getString(text))
                    }

                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        if (player !== exoPlayer) return
                        videoWidth = videoSize.width
                        videoHeight = videoSize.height
                    }
                })

                exoPlayer.setVideoSurface(surface)
                if (hlsUrl != null) {
                    exoPlayer.setMediaSource(buildHlsSource(hlsUrl))
                } else if (localFile != null) {
                    exoPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(localFile)))
                } else {
                    throw IllegalStateException("video source is missing")
                }
                exoPlayer.prepare()
                if (player === exoPlayer) {
                    exoPlayer.playWhenReady = visible
                    store.setPlayerStatus(
                        version,
                        getString(R.string.player_preparing),
                        error = "",
                    )
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "Could not start video playback; showing the cover", e)
                if (player === exoPlayer) {
                    player = null
                    runCatching { exoPlayer.clearVideoSurface() }
                    runCatching { exoPlayer.release() }
                }
                val detail = e.message?.trim()?.take(120)?.ifEmpty { null } ?: e.javaClass.simpleName
                showCoverFallback(version, getString(R.string.player_start_failed, detail))
            }
        }

        private fun buildHlsSource(url: String): MediaSource {
            // The data source follows redirects itself and checks every URL and redirect
            // against the HTTPS and domain rules.
            val upstream = AllowedHttpsDataSource.Factory()
            val cacheFactory = CacheDataSource.Factory()
                .setCache(getHlsCache())
                .setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            return HlsMediaSource.Factory(cacheFactory)
                .createMediaSource(MediaItem.fromUri(Uri.parse(url)))
        }

        private fun stateText(playbackState: Int): String = getString(
            when (playbackState) {
                Player.STATE_BUFFERING -> R.string.player_buffering
                Player.STATE_READY -> if (visible) R.string.player_playing else R.string.player_paused
                Player.STATE_ENDED -> R.string.player_ended
                else -> R.string.player_preparing
            },
        )

        private fun describeError(error: PlaybackException): String {
            val cause = error.cause?.message?.trim()?.take(100)
            val detail = if (cause.isNullOrBlank()) {
                error.errorCodeName
            } else {
                "${error.errorCodeName}: $cause"
            }
            return getString(R.string.player_error, detail.take(160))
        }

        private fun onVideoFrameAvailable() {
            if (destroyed || !visible || !surfaceReady) return
            scheduleVideoFrame()
        }

        private fun scheduleVideoFrame() {
            if (destroyed || !visible || player == null || frameDrawScheduled) return
            frameDrawScheduled = true
            mainHandler.post {
                frameDrawScheduled = false
                drawVideoFrame()
            }
        }

        private fun drawVideoFrame() {
            val glRenderer = renderer ?: return
            if (destroyed || !visible || !surfaceReady || player == null) return
            glRenderer.drawVideoFrame(videoWidth, videoHeight)
        }

        private fun showCoverFallback(version: Long, error: String?) {
            releasePlayer()
            coverMode = true
            if (visible && surfaceReady) {
                drawCoverFrame()
            }
            val stateText = getString(
                if (error != null) R.string.player_cover_error else R.string.player_cover,
            )
            store.setPlayerStatus(version, stateText, error = error.orEmpty())
        }

        private fun drawCoverFrame() {
            val glRenderer = renderer ?: return
            if (!visible || !surfaceReady) return

            val targetWidth = glRenderer.surfaceWidth().coerceAtLeast(1)
            val targetHeight = glRenderer.surfaceHeight().coerceAtLeast(1)
            val coverPath = store.read().coverPath
            val bitmap = CoverBitmapLoader.load(coverPath, targetWidth, targetHeight)

            if (bitmap != null) {
                val drawn = try {
                    glRenderer.drawCover(bitmap)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Could not draw the cover", e)
                    false
                }
                bitmap.recycle()
                if (drawn) return
            }
            glRenderer.clear()
        }

        private fun releasePlayer() {
            val current = player ?: return
            player = null
            videoWidth = 0
            videoHeight = 0
            frameDrawScheduled = false
            try {
                current.clearVideoSurface()
                current.release()
            } catch (e: RuntimeException) {
                Log.w(TAG, "Player release failed", e)
            }
        }

        private fun deactivate() {
            active = false
            renderedVersion = -1L
            coverMode = false
            releasePlayer()
        }
    }

    private companion object {
        const val TAG = "VideoWallpaper"
        const val HLS_CACHE_DIR = "hls_cache"
        const val HLS_CACHE_BYTES = 150L * 1024L * 1024L
    }
}
