package com.example.wallpaper.wallpaper

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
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
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.example.wallpaper.R
import com.example.wallpaper.data.TrackStateStore
import com.example.wallpaper.util.CenterCrop
import com.example.wallpaper.util.CoverBitmapLoader
import java.io.File

/**
 * Draws a muted, looping, center-cropped video on the wallpaper surface.
 *
 * The system creates one engine for each surface it hosts (home screen, lock screen or
 * preview). Each engine owns its player. If the video is missing or playback fails, the
 * engine draws the current cover instead.
 */
@UnstableApi
class VideoWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = VideoEngine()

    private inner class VideoEngine : Engine(), SharedPreferences.OnSharedPreferenceChangeListener {
        private val store = TrackStateStore(this@VideoWallpaperService)
        private val mainHandler = Handler(Looper.getMainLooper())

        private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
        }

        private var surfaceHolder: SurfaceHolder? = null
        private var surfaceReady = false
        private var visible = false
        private var active = false
        private var renderedVersion = -1L
        private var coverMode = false
        private var player: ExoPlayer? = null
        private var coverBitmap: Bitmap? = null
        private var coverBitmapKey: String? = null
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
            recycleCoverBitmap()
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
            surfaceHolder = holder
            surfaceReady = true
            active = false
            render()
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            // The video scales itself. A cover or placeholder must be redrawn for the new size.
            if (visible && active && surfaceReady && player == null) {
                drawCover(force = false)
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            super.onSurfaceDestroyed(holder)
            surfaceReady = false
            surfaceHolder = null
            active = false
            coverMode = false
            releasePlayer()
            recycleCoverBitmap()
        }

        override fun onVisibilityChanged(visible: Boolean) {
            super.onVisibilityChanged(visible)
            this.visible = visible

            if (visible) {
                if (!surfaceReady) return
                val state = store.read()
                when {
                    !active || renderedVersion != state.version -> render()
                    player != null -> player?.play()
                    coverMode -> drawCover(force = false)
                }
            } else {
                // Pause playback while the wallpaper is hidden.
                player?.pause()
            }
        }

        private fun render() {
            val holder = surfaceHolder ?: return
            if (!visible || !surfaceReady || destroyed) return

            releasePlayer()
            recycleCoverBitmap()
            coverMode = false

            val state = store.read()
            renderedVersion = state.version
            active = true

            val videoFile = state.videoPath
                ?.takeIf { it.isNotBlank() }
                ?.let(::File)

            if (state.videoUrl.isNotBlank() &&
                videoFile != null &&
                videoFile.isFile &&
                videoFile.length() > 0L
            ) {
                startVideo(holder, videoFile)
            } else {
                showCoverFallback()
            }
        }

        private fun startVideo(holder: SurfaceHolder, file: File) {
            val surface = holder.surface
            if (surface == null || !surface.isValid) {
                showCoverFallback()
                return
            }

            val exoPlayer = ExoPlayer.Builder(this@VideoWallpaperService).build()
            player = exoPlayer

            try {
                exoPlayer.volume = 0f
                exoPlayer.repeatMode = Player.REPEAT_MODE_ONE
                exoPlayer.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                // Disable the audio track as well as setting volume to zero.
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .build()

                exoPlayer.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        if (player !== exoPlayer) return
                        Log.w(TAG, "Video playback failed; showing the cover", error)
                        showCoverFallback()
                    }
                })

                exoPlayer.setVideoSurface(surface)
                exoPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                exoPlayer.prepare()
                if (player === exoPlayer) {
                    exoPlayer.playWhenReady = visible
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "Could not start video playback; showing the cover", e)
                if (player === exoPlayer) {
                    player = null
                    runCatching { exoPlayer.release() }
                }
                showCoverFallback()
            }
        }

        private fun showCoverFallback() {
            releasePlayer()
            coverMode = true
            if (visible && surfaceReady) {
                drawCover(force = true)
            }
        }

        private fun releasePlayer() {
            val current = player ?: return
            player = null
            try {
                current.clearVideoSurface()
                current.release()
            } catch (e: RuntimeException) {
                Log.w(TAG, "Player release failed", e)
            }
        }

        private fun drawCover(force: Boolean) {
            val holder = surfaceHolder ?: return
            if (!visible || !surfaceReady) return
            val surface = holder.surface
            if (surface == null || !surface.isValid) return

            val frame = holder.surfaceFrame
            val targetWidth = frame.width()
            val targetHeight = frame.height()
            if (targetWidth <= 0 || targetHeight <= 0) return

            val coverPath = store.read().coverPath
            val expectedKey = "$coverPath:$targetWidth:$targetHeight"
            if (force || coverBitmap == null || coverBitmapKey != expectedKey) {
                recycleCoverBitmap()
                coverBitmap = CoverBitmapLoader.load(coverPath, targetWidth, targetHeight)
                coverBitmapKey = expectedKey
            }

            val canvas = try {
                holder.lockCanvas()
            } catch (e: RuntimeException) {
                Log.w(TAG, "Could not lock the wallpaper canvas", e)
                null
            } ?: return

            try {
                val width = canvas.width
                val height = canvas.height
                canvas.drawColor(Color.rgb(17, 22, 37))

                val bitmap = coverBitmap
                if (bitmap != null) {
                    val crop = CenterCrop.sourceRect(bitmap.width, bitmap.height, width, height)
                    canvas.drawBitmap(
                        bitmap,
                        Rect(crop.left, crop.top, crop.right, crop.bottom),
                        Rect(0, 0, width, height),
                        bitmapPaint,
                    )
                } else {
                    drawPlaceholder(canvas)
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "Could not draw the cover", e)
            } finally {
                try {
                    holder.unlockCanvasAndPost(canvas)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Could not post the cover frame", e)
                }
            }
        }

        private fun drawPlaceholder(canvas: Canvas) {
            val width = canvas.width.toFloat()
            val height = canvas.height.toFloat()
            val density = resources.displayMetrics.density
            val scaledDensity = resources.displayMetrics.scaledDensity
            val minSide = minOf(width, height)
            val centerX = width / 2f
            val radius = (minSide * 0.085f).coerceAtLeast(24f * density)
            val centerY = height / 2f - radius * 0.7f

            shapePaint.style = Paint.Style.FILL
            shapePaint.color = Color.rgb(79, 70, 229)
            canvas.drawCircle(centerX, centerY, radius, shapePaint)

            val triangle = Path().apply {
                moveTo(centerX - radius * 0.28f, centerY - radius * 0.45f)
                lineTo(centerX + radius * 0.5f, centerY)
                lineTo(centerX - radius * 0.28f, centerY + radius * 0.45f)
                close()
            }
            shapePaint.color = Color.WHITE
            canvas.drawPath(triangle, shapePaint)

            val titleBaseline = centerY + radius + 34f * density
            textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            textPaint.color = Color.WHITE
            textPaint.textSize = 18f * scaledDensity
            canvas.drawText(getString(R.string.wallpaper_waiting), centerX, titleBaseline, textPaint)

            textPaint.typeface = Typeface.DEFAULT
            textPaint.color = Color.rgb(203, 213, 225)
            textPaint.textSize = 14f * scaledDensity
            canvas.drawText(
                getString(R.string.wallpaper_waiting_hint),
                centerX,
                titleBaseline + 26f * density,
                textPaint,
            )
        }

        private fun recycleCoverBitmap() {
            coverBitmap?.recycle()
            coverBitmap = null
            coverBitmapKey = null
        }

        private fun deactivate() {
            active = false
            renderedVersion = -1L
            coverMode = false
            releasePlayer()
            recycleCoverBitmap()
        }
    }

    private companion object {
        const val TAG = "VideoWallpaper"
    }
}
