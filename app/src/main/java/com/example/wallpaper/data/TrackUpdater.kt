package com.example.wallpaper.data

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import com.example.wallpaper.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Downloads a cover and (when present) a video, validates them, and commits both at once.
 *
 * Direct video files are downloaded and cached. HLS playlists (.m3u8) are not downloaded
 * as one file; their HTTPS URL is saved and streamed by ExoPlayer with a segment cache.
 *
 * The previous wallpaper stays active until the new files are complete. If the video is
 * missing or fails, the new cover is committed and the wallpaper shows that cover.
 */
class TrackUpdater(
    private val context: Context,
    private val downloader: MediaDownloader = MediaDownloader(),
    private val store: TrackStateStore = TrackStateStore(context),
    private val cache: VideoCache = VideoCache(File(context.cacheDir, VIDEO_DIR)),
    private val coverDirectory: File = File(context.filesDir, COVER_DIR),
) {
    suspend fun update(requestId: String, rawUrl: String, rawCover: String) {
        val url = rawUrl.trim()
        val coverUrl = rawCover.trim()

        if (store.read().requestId != requestId) return

        if (coverUrl.isEmpty()) {
            store.markError(requestId, context.getString(R.string.track_missing_cover))
            return
        }

        var newCoverFile: File? = null
        var committed = false

        try {
            val (coverOutcome, videoOutcome) = coroutineScope {
                val cover = async { downloadCover(requestId, coverUrl) }
                val video = if (url.isEmpty()) null else async { resolveVideo(url) }
                cover.await() to video?.await()
            }

            if (coverOutcome is CoverOutcome.Failure) {
                // A video may already be cached by this attempt. Keep the cache within its limits.
                cache.trim(protectedPath = store.read().videoPath)
                store.markError(
                    requestId,
                    context.getString(R.string.track_download_failed, coverOutcome.reason),
                )
                return
            }

            val coverFile = (coverOutcome as CoverOutcome.Success).file
            newCoverFile = coverFile
            val previousCoverPath = store.read().coverPath

            val activeUrl: String
            val activeVideoPath: String?
            val message: String

            when {
                url.isEmpty() -> {
                    activeUrl = ""
                    activeVideoPath = null
                    message = context.getString(R.string.track_ready_cover)
                }
                videoOutcome is VideoOutcome.Failure && videoOutcome.invalidFormat -> {
                    activeUrl = ""
                    activeVideoPath = null
                    message = context.getString(R.string.track_video_invalid)
                }
                videoOutcome is VideoOutcome.Failure -> {
                    activeUrl = ""
                    activeVideoPath = null
                    message = context.getString(R.string.track_video_failed, videoOutcome.reason)
                }
                videoOutcome is VideoOutcome.Success && videoOutcome.file == null -> {
                    // HLS stream: keep the HTTPS URL and let ExoPlayer stream and cache segments.
                    activeUrl = url
                    activeVideoPath = null
                    message = context.getString(R.string.track_ready_hls)
                }
                videoOutcome is VideoOutcome.Success -> {
                    activeUrl = url
                    activeVideoPath = videoOutcome.file?.absolutePath
                    message = context.getString(R.string.track_ready_video)
                }
                else -> {
                    activeUrl = ""
                    activeVideoPath = null
                    message = context.getString(R.string.track_ready_cover)
                }
            }

            committed = store.commitTrack(
                requestId = requestId,
                coverPath = coverFile.absolutePath,
                coverUrl = coverUrl,
                videoUrl = activeUrl,
                videoPath = activeVideoPath,
                message = message,
            )

            if (committed) {
                if (!previousCoverPath.isNullOrBlank() &&
                    File(previousCoverPath).absolutePath != coverFile.absolutePath
                ) {
                    File(previousCoverPath).delete()
                }
                cache.trim(protectedPath = activeVideoPath)
            } else {
                // A newer broadcast replaced this work. Trim while protecting the active video.
                cache.trim(protectedPath = store.read().videoPath)
            }
        } finally {
            if (!committed) {
                newCoverFile?.delete()
            }
        }
    }

    private suspend fun downloadCover(requestId: String, coverUrl: String): CoverOutcome {
        val target = File(coverDirectory, "$requestId.img")
        return when (val result = downloader.download(coverUrl, target, MAX_COVER_BYTES)) {
            is DownloadResult.Failure -> CoverOutcome.Failure(result.reason)
            is DownloadResult.Success -> {
                val valid = withContext(Dispatchers.IO) { isValidImage(result.file) }
                if (valid) {
                    CoverOutcome.Success(result.file)
                } else {
                    result.file.delete()
                    CoverOutcome.Failure("the file is not a supported image")
                }
            }
        }
    }

    private suspend fun resolveVideo(url: String): VideoOutcome {
        if (MediaUrl.isHls(url)) {
            return if (MediaUrl.isHttps(url)) {
                VideoOutcome.Success(file = null)
            } else {
                VideoOutcome.Failure(reason = "only HTTPS is supported")
            }
        }
        return downloadVideo(url)
    }

    private suspend fun downloadVideo(url: String): VideoOutcome {
        val target = cache.fileFor(url)

        if (target.isFile && target.length() > 0L) {
            val validCached = withContext(Dispatchers.IO) { isPlayableVideo(target) }
            if (validCached) return VideoOutcome.Success(target)
            target.delete()
        }

        return when (val result = downloader.download(url, target, VideoCachePolicy.MAX_BYTES)) {
            is DownloadResult.Failure -> VideoOutcome.Failure(result.reason, invalidFormat = false)
            is DownloadResult.Success -> {
                val valid = withContext(Dispatchers.IO) { isPlayableVideo(result.file) }
                if (valid) {
                    VideoOutcome.Success(result.file)
                } else {
                    result.file.delete()
                    VideoOutcome.Failure(reason = "", invalidFormat = true)
                }
            }
        }
    }

    private fun isValidImage(file: File): Boolean {
        if (!file.isFile || file.length() == 0L) return false
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            bounds.outWidth > 0 && bounds.outHeight > 0
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun isPlayableVideo(file: File): Boolean {
        if (!file.isFile || file.length() == 0L) return false
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            extractor.trackCount > 0
        } catch (_: Exception) {
            false
        } finally {
            runCatching { extractor.release() }
        }
    }

    private sealed interface CoverOutcome {
        data class Success(val file: File) : CoverOutcome
        data class Failure(val reason: String) : CoverOutcome
    }

    private sealed interface VideoOutcome {
        /** A null [file] means an HLS stream URL, not a downloaded file. */
        data class Success(val file: File?) : VideoOutcome
        data class Failure(val reason: String, val invalidFormat: Boolean = false) : VideoOutcome
    }

    private companion object {
        const val COVER_DIR = "covers"
        const val VIDEO_DIR = "videos"
        const val MAX_COVER_BYTES = 20L * 1024L * 1024L
    }
}
