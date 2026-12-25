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
 * URLs must be HTTPS and use an allowed host from [allowedHosts]. A null [allowedHosts]
 * disables the domain check (used by the built-in test video). Redirects are checked again
 * by [MediaDownloader] for every hop.
 *
 * Direct video files are downloaded and cached. HLS playlists (.m3u8) are not downloaded
 * as one file; their HTTPS URL is saved and streamed by ExoPlayer with a segment cache.
 *
 * The previous wallpaper stays active until the new files are complete. If the video is
 * missing or fails, the new cover is committed and the wallpaper shows that cover.
 */
class TrackUpdater(
    private val context: Context,
    private val allowedHosts: Set<String>? = MediaUrl.ALLOWED_HOSTS,
    private val store: TrackStateStore = TrackStateStore(context),
    private val cache: VideoCache = VideoCache(File(context.cacheDir, VIDEO_DIR)),
    private val coverDirectory: File = File(context.filesDir, COVER_DIR),
) {
    private val downloader = MediaDownloader(allowedHosts = allowedHosts)

    suspend fun update(requestId: String, rawUrl: String, rawCover: String) {
        val url = rawUrl.trim()
        val coverUrl = rawCover.trim()

        if (store.read().requestId != requestId) return

        if (coverUrl.isEmpty()) {
            store.markError(requestId, context.getString(R.string.track_missing_cover))
            return
        }

        val rejected = mutableListOf<String>()

        val coverRejection = validateUrl(coverUrl)
        if (coverRejection != null) {
            rejected += rejectedLine("cover", coverUrl, coverRejection)
        }

        val videoRejection = if (url.isEmpty()) null else validateUrl(url)
        if (videoRejection != null) {
            rejected += rejectedLine("video", url, videoRejection)
        }

        if (rejected.isNotEmpty()) {
            store.setRejectedUrls(requestId, rejected.joinToString("\n"))
        }

        if (coverRejection != null) {
            store.markError(requestId, context.getString(R.string.track_cover_rejected, coverRejection))
            return
        }

        var newCoverFile: File? = null
        var committed = false

        try {
            val (coverOutcome, videoOutcome) = coroutineScope {
                val cover = async { downloadCover(requestId, coverUrl) }
                val video = if (url.isEmpty() || videoRejection != null) {
                    null
                } else {
                    async { resolveVideo(requestId, url) }
                }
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
                videoRejection != null -> {
                    activeUrl = ""
                    activeVideoPath = null
                    message = context.getString(R.string.track_video_rejected, videoRejection)
                }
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

    /** Returns a reason when [url] is not an allowed HTTPS URL, or null when it is valid. */
    private fun validateUrl(url: String): String? {
        if (!MediaUrl.isHttps(url)) {
            val scheme = url.substringBefore("://", missingDelimiterValue = "").lowercase()
            return when {
                scheme.isEmpty() -> "invalid URL"
                scheme != "https" -> "only HTTPS is supported"
                else -> "URL has no host"
            }
        }
        if (allowedHosts != null && !MediaUrl.isAllowed(url, allowedHosts)) {
            val host = MediaUrl.hostOf(url).orEmpty()
            return "domain is not allowed: $host"
        }
        return null
    }

    private fun rejectedLine(kind: String, url: String, reason: String): String =
        "$kind $url ($reason)"

    /** True when a download failure came from the HTTPS or domain check. */
    private fun isRejectionReason(reason: String): Boolean =
        reason.startsWith("domain is not allowed") ||
            reason == "only HTTPS is supported" ||
            reason == "URL has no host" ||
            reason == "invalid URL"

    /** Adds a rejected URL (for example a redirect target) to the diagnostics list. */
    private fun recordRejected(requestId: String, kind: String, url: String, reason: String) {
        val line = rejectedLine(kind, url, reason)
        val existing = store.read().rejectedUrls
        if (existing.lines().any { it == line }) return
        val next = if (existing.isBlank()) line else "$existing\n$line"
        store.setRejectedUrls(requestId, next)
    }

    private suspend fun downloadCover(requestId: String, coverUrl: String): CoverOutcome {
        val target = File(coverDirectory, "$requestId.img")
        return when (val result = downloader.download(coverUrl, target, MAX_COVER_BYTES)) {
            is DownloadResult.Failure -> {
                if (isRejectionReason(result.reason)) {
                    recordRejected(requestId, "cover", coverUrl, result.reason)
                }
                CoverOutcome.Failure(result.reason)
            }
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

    private suspend fun resolveVideo(requestId: String, url: String): VideoOutcome {
        // The URL was already checked by validateUrl.
        if (MediaUrl.isHls(url)) return VideoOutcome.Success(file = null)
        return downloadVideo(requestId, url)
    }

    private suspend fun downloadVideo(requestId: String, url: String): VideoOutcome {
        val target = cache.fileFor(url)

        if (target.isFile && target.length() > 0L) {
            val validCached = withContext(Dispatchers.IO) { isPlayableVideo(target) }
            if (validCached) return VideoOutcome.Success(target)
            target.delete()
        }

        return when (val result = downloader.download(url, target, VideoCachePolicy.MAX_BYTES)) {
            is DownloadResult.Failure -> {
                if (isRejectionReason(result.reason)) {
                    recordRejected(requestId, "video", url, result.reason)
                }
                VideoOutcome.Failure(result.reason, invalidFormat = false)
            }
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
