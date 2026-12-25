package com.example.wallpaper.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

sealed interface DownloadResult {
    data class Success(val file: File, val bytes: Long) : DownloadResult
    data class Failure(val reason: String) : DownloadResult
}

/**
 * Downloads an HTTPS URL to a file. The file only appears at [target] after the whole
 * response is received, so a partial download never replaces a valid file.
 *
 * [requireHttps] is true in the app. Tests set it to false to use a local HTTP server.
 *
 * [allowedHosts] limits the host of the URL and of every redirect target. A null value
 * disables the domain check (used by the built-in test video and by local tests).
 */
class MediaDownloader(
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 15_000,
    private val maxRedirects: Int = 5,
    private val requireHttps: Boolean = true,
    private val allowedHosts: Set<String>? = MediaUrl.ALLOWED_HOSTS,
) {
    suspend fun download(rawUrl: String, target: File, maxBytes: Long): DownloadResult =
        withContext(Dispatchers.IO) {
            var currentUrl = rawUrl.trim()
            if (currentUrl.isEmpty()) return@withContext DownloadResult.Failure("URL is empty")

            var redirects = 0
            while (true) {
                coroutineContext.ensureActive()
                val checked = validateUrl(currentUrl)
                if (checked != null) return@withContext DownloadResult.Failure(checked)

                val connection = try {
                    (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = false
                        requestMethod = "GET"
                        connectTimeout = connectTimeoutMs
                        readTimeout = readTimeoutMs
                        setRequestProperty("Accept", "*/*")
                        setRequestProperty("User-Agent", "MusicVideoWallpaper/1.0")
                    }
                } catch (e: IOException) {
                    return@withContext DownloadResult.Failure(shortReason(e))
                } catch (e: IllegalArgumentException) {
                    return@withContext DownloadResult.Failure(shortReason(e))
                }

                try {
                    val code = try {
                        connection.responseCode
                    } catch (e: IOException) {
                        return@withContext DownloadResult.Failure(shortReason(e))
                    }

                    if (code in 300..399) {
                        val location = connection.getHeaderField("Location")
                            ?: return@withContext DownloadResult.Failure("redirect has no location")
                        if (redirects >= maxRedirects) {
                            return@withContext DownloadResult.Failure("too many redirects")
                        }
                        currentUrl = try {
                            URI(currentUrl).resolve(location).toString()
                        } catch (e: IllegalArgumentException) {
                            return@withContext DownloadResult.Failure("invalid redirect address")
                        }
                        redirects++
                        continue
                    }

                    if (code !in 200..299) {
                        return@withContext DownloadResult.Failure("HTTP $code")
                    }

                    val declaredLength = connection.contentLengthLong
                    if (declaredLength > maxBytes) {
                        return@withContext DownloadResult.Failure("file is too large")
                    }

                    val parent = target.absoluteFile.parentFile
                        ?: return@withContext DownloadResult.Failure("target has no folder")
                    parent.mkdirs()
                    // Use a counter instead of a random temp name. This is unique per download
                    // and does not depend on the platform's random number generator.
                    val part = File(
                        parent,
                        "${target.name}.${System.nanoTime()}.${partCounter.incrementAndGet()}.part",
                    )
                    try {
                        var total = 0L
                        connection.inputStream.use { input ->
                            FileOutputStream(part).use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    total += read
                                    if (total > maxBytes) {
                                        return@withContext DownloadResult.Failure("file is too large")
                                    }
                                    output.write(buffer, 0, read)
                                }
                                output.fd.sync()
                            }
                        }
                        if (total == 0L) {
                            return@withContext DownloadResult.Failure("file is empty")
                        }
                        Files.move(
                            part.toPath(),
                            target.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                        )
                        return@withContext DownloadResult.Success(target, total)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IOException) {
                        return@withContext DownloadResult.Failure(shortReason(e))
                    } finally {
                        part.delete()
                    }
                } finally {
                    connection.disconnect()
                }
            }
            @Suppress("UNREACHABLE_CODE")
            DownloadResult.Failure("download failed")
        }

    private fun validateUrl(url: String): String? {
        val uri = try {
            URI(url)
        } catch (e: Exception) {
            return "invalid URL"
        }
        val scheme = uri.scheme?.lowercase()
        if (requireHttps) {
            if (scheme != "https") return "only HTTPS is supported"
        } else {
            if (scheme != "http" && scheme != "https") return "only HTTP and HTTPS are supported"
        }
        if (uri.host.isNullOrBlank()) return "URL has no host"
        if (allowedHosts != null && !MediaUrl.isHostAllowed(url, allowedHosts)) {
            val host = MediaUrl.hostOf(url).orEmpty()
            return "domain is not allowed: $host"
        }
        return null
    }

    private fun shortReason(error: Exception): String {
        val text = error.message?.trim().orEmpty()
        return if (text.isEmpty()) error.javaClass.simpleName else text.take(140)
    }

    private companion object {
        val partCounter = AtomicLong(0L)
    }
}
