package com.example.wallpaper

import android.app.WallpaperManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.example.wallpaper.data.SyncState
import com.example.wallpaper.data.TrackStateStore
import com.example.wallpaper.databinding.ActivityMainBinding
import com.example.wallpaper.track.TrackContract
import com.example.wallpaper.track.TrackUpdateScheduler
import com.example.wallpaper.util.CoverBitmapLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

class MainActivity : ComponentActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var store: TrackStateStore

    private var previewJob: Job? = null
    private var previewReady = false
    private var shownCoverPath: String? = null

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        refreshUi()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        store = TrackStateStore(this)

        val baseInset = (8f * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.updatePadding(
                left = bars.left,
                top = bars.top + baseInset,
                right = bars.right,
                bottom = bars.bottom + baseInset,
            )
            insets
        }

        binding.openPickerButton.setOnClickListener { openWallpaperPicker() }
        binding.testVideoButton.setOnClickListener { queueTestVideo() }
    }

    override fun onStart() {
        super.onStart()
        store.addListener(prefsListener)
        refreshPermission()
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        refreshPermission()
    }

    override fun onStop() {
        store.removeListener(prefsListener)
        previewJob?.cancel()
        previewJob = null
        previewReady = false
        super.onStop()
    }

    private fun refreshPermission() {
        val granted = checkSelfPermission(TrackContract.PERMISSION_TRACK) ==
            PackageManager.PERMISSION_GRANTED

        if (granted) {
            binding.permissionText.setText(R.string.permission_granted)
            binding.permissionText.setTextColor(ContextCompat.getColor(this, R.color.success))
            binding.permissionDetail.setText(R.string.permission_granted_detail)
        } else {
            binding.permissionText.setText(R.string.permission_denied)
            binding.permissionText.setTextColor(ContextCompat.getColor(this, R.color.error))
            binding.permissionDetail.setText(R.string.permission_denied_detail)
        }
    }

    private fun refreshUi() {
        val state = store.read()

        binding.statusTitle.setText(
            when (state.syncState) {
                SyncState.IDLE -> R.string.status_idle_title
                SyncState.PENDING -> R.string.status_pending_title
                SyncState.DOWNLOADING -> R.string.status_downloading_title
                SyncState.READY -> if (state.hasVideo) {
                    R.string.status_ready_video_title
                } else {
                    R.string.status_ready_cover_title
                }
                SyncState.ERROR -> R.string.status_error_title
            },
        )

        val message = state.syncMessage.ifBlank { defaultMessage(state.syncState) }
        binding.statusDetail.text = if (state.updatedAt > 0L) {
            val time = DateUtils.getRelativeTimeSpanString(
                state.updatedAt,
                System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS,
            ).toString()
            getString(R.string.status_time, time).let { "$message\n$it" }
        } else {
            message
        }

        when {
            state.hasVideo -> {
                binding.previewBadge.setText(R.string.badge_video)
                binding.previewBadge.setBackgroundResource(R.drawable.bg_badge_video)
                binding.previewBadge.setTextColor(ContextCompat.getColor(this, R.color.card_background))
            }
            !state.coverPath.isNullOrBlank() -> {
                binding.previewBadge.setText(R.string.badge_cover)
                binding.previewBadge.setBackgroundResource(R.drawable.bg_badge_cover)
                binding.previewBadge.setTextColor(ContextCompat.getColor(this, R.color.badge_cover_text))
            }
            else -> {
                binding.previewBadge.setText(R.string.badge_waiting)
                binding.previewBadge.setBackgroundResource(R.drawable.bg_badge_waiting)
                binding.previewBadge.setTextColor(ContextCompat.getColor(this, R.color.badge_waiting_text))
            }
        }

        refreshDiagnostics(state)
        loadPreview(state.coverPath)
    }

    private fun refreshDiagnostics(state: com.example.wallpaper.data.TrackState) {
        val none = getString(R.string.none)

        val videoUrl = state.broadcastVideoUrl.ifBlank { state.videoUrl }.ifBlank { none }
        val coverUrl = state.broadcastCoverUrl.ifBlank { state.coverUrl }.ifBlank { none }
        val playerState = state.playerState.ifBlank { getString(R.string.player_waiting) }
        val lastError = state.playerError.ifBlank {
            if (state.syncState == SyncState.ERROR) state.syncMessage else ""
        }.ifBlank { none }

        binding.diagnosticsText.text = listOf(
            getString(R.string.diag_last_broadcast, formatTime(state.lastBroadcastAt)),
            getString(R.string.diag_video_url, videoUrl),
            getString(R.string.diag_cover_url, coverUrl),
            getString(R.string.diag_player_state, playerState),
            getString(R.string.diag_last_error, lastError),
        ).joinToString("\n")
    }

    private fun formatTime(timeMs: Long): String {
        if (timeMs <= 0L) return getString(R.string.never)
        val relative = DateUtils.getRelativeTimeSpanString(
            timeMs,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS,
        ).toString()
        val exact = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM)
            .format(Date(timeMs))
        return "$relative ($exact)"
    }

    private fun defaultMessage(state: SyncState): String = getString(
        when (state) {
            SyncState.IDLE -> R.string.status_idle_message
            SyncState.PENDING -> R.string.status_pending_message
            SyncState.DOWNLOADING -> R.string.status_downloading_message
            SyncState.READY -> R.string.track_ready_cover
            SyncState.ERROR -> R.string.status_error_default
        },
    )

    private fun loadPreview(path: String?) {
        if (previewReady && path == shownCoverPath) return
        previewReady = true
        shownCoverPath = path

        previewJob?.cancel()
        previewJob = null
        binding.previewImage.setImageDrawable(null)

        if (path.isNullOrBlank()) {
            binding.previewPlaceholder.setText(R.string.preview_waiting)
            binding.previewPlaceholder.visibility = View.VISIBLE
            return
        }

        binding.previewPlaceholder.setText(R.string.preview_loading)
        binding.previewPlaceholder.visibility = View.VISIBLE

        previewJob = lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                CoverBitmapLoader.load(path, PREVIEW_WIDTH, PREVIEW_HEIGHT)
            }
            if (!isActive) {
                bitmap?.recycle()
                return@launch
            }

            if (bitmap != null) {
                binding.previewImage.setImageBitmap(bitmap)
                binding.previewPlaceholder.visibility = View.GONE
            } else {
                binding.previewImage.setImageDrawable(null)
                binding.previewPlaceholder.setText(R.string.preview_unavailable)
                binding.previewPlaceholder.visibility = View.VISIBLE
            }
        }
    }

    private fun queueTestVideo() {
        val queued = TrackUpdateScheduler.enqueue(
            context = this,
            url = TEST_VIDEO_URL,
            cover = TEST_COVER_URL,
            isBroadcast = false,
        )
        val message = if (queued) R.string.test_video_queued else R.string.status_enqueue_failed
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun openWallpaperPicker() {
        // Opens the system list of live wallpapers.
        val chooser = Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER)
        if (tryStart(chooser)) return

        // Some phones do not expose the chooser. Open this wallpaper's preview directly.
        val preview = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).apply {
            putExtra(
                WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                ComponentName(this@MainActivity, WALLPAPER_SERVICE_CLASS),
            )
        }
        if (tryStart(preview)) return

        Toast.makeText(this, R.string.no_wallpaper_picker, Toast.LENGTH_LONG).show()
    }

    private fun tryStart(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private companion object {
        const val PREVIEW_WIDTH = 1080
        const val PREVIEW_HEIGHT = 660
        const val WALLPAPER_SERVICE_CLASS = "com.example.wallpaper.wallpaper.VideoWallpaperService"

        // Public HTTPS sample video (H.264 MP4) and cover image. Checked on 2026-12-25.
        const val TEST_VIDEO_URL =
            "https://test-videos.co.uk/vids/bigbuckbunny/mp4/h264/360/Big_Buck_Bunny_360_10s_1MB.mp4"
        const val TEST_COVER_URL =
            "https://upload.wikimedia.org/wikipedia/commons/thumb/c/c5/Big_buck_bunny_poster_big.jpg/1280px-Big_buck_bunny_poster_big.jpg"
    }
}
