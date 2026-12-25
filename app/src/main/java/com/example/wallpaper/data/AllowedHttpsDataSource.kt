package com.example.wallpaper.data

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * HTTPS data source for Media3 HLS playback.
 *
 * It follows redirects by hand and checks every URL (the playlist, each segment and each
 * redirect target) with [MediaUrl.isAllowed]. Only HTTPS URLs on the allowed domains are
 * opened. Range requests are supported so Media3 can cache and seek segments.
 */
@UnstableApi
class AllowedHttpsDataSource : BaseDataSource(/* isNetwork = */ true) {
    private var connection: HttpURLConnection? = null
    private var inputStream: InputStream? = null
    private var currentUri: Uri? = null
    private var bytesRemaining: Long = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        currentUri = dataSpec.uri

        var currentUrl = dataSpec.uri.toString()
        var redirects = 0
        var activeConnection: HttpURLConnection

        while (true) {
            if (!MediaUrl.isAllowed(currentUrl)) {
                throw IOException("URL is not allowed: ${MediaUrl.hostOf(currentUrl).orEmpty()}")
            }

            activeConnection = try {
                (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    setRequestProperty("Accept", "*/*")
                    setRequestProperty("User-Agent", "MusicVideoWallpaper/1.0")
                    val position = dataSpec.position
                    val length = dataSpec.length
                    if (position > 0L || length != C.LENGTH_UNSET.toLong()) {
                        val end = if (length == C.LENGTH_UNSET.toLong()) {
                            ""
                        } else {
                            (position + length - 1L).toString()
                        }
                        setRequestProperty("Range", "bytes=$position-$end")
                    }
                }
            } catch (e: IOException) {
                throw e
            } catch (e: IllegalArgumentException) {
                throw IOException("Invalid URL", e)
            }

            val code = try {
                activeConnection.responseCode
            } catch (e: IOException) {
                activeConnection.disconnect()
                throw e
            }

            if (code in 300..399) {
                val location = activeConnection.getHeaderField("Location")
                activeConnection.disconnect()
                if (location.isNullOrBlank()) throw IOException("Redirect has no location")
                if (redirects >= MAX_REDIRECTS) throw IOException("Too many redirects")
                currentUrl = try {
                    URI(currentUrl).resolve(location).toString()
                } catch (e: IllegalArgumentException) {
                    throw IOException("Invalid redirect address", e)
                }
                redirects++
                continue
            }

            if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                activeConnection.disconnect()
                throw IOException("HTTP $code")
            }
            break
        }

        connection = activeConnection
        try {
            inputStream = activeConnection.inputStream
            val contentLength = activeConnection.contentLengthLong
            val requested = dataSpec.length
            val position = dataSpec.position

            if (codeIsPartial(activeConnection)) {
                bytesRemaining = if (requested != C.LENGTH_UNSET.toLong()) {
                    requested
                } else if (contentLength >= 0L) {
                    contentLength
                } else {
                    C.LENGTH_UNSET.toLong()
                }
            } else {
                // Server ignored the Range header and sent the whole file. Skip to position.
                if (position > 0L) {
                    skipFully(inputStream!!, position)
                }
                bytesRemaining = if (requested != C.LENGTH_UNSET.toLong()) {
                    requested
                } else if (contentLength >= 0L) {
                    (contentLength - position).coerceAtLeast(0L)
                } else {
                    C.LENGTH_UNSET.toLong()
                }
            }
            opened = true
            transferStarted(dataSpec)
            return bytesRemaining
        } catch (e: IOException) {
            close()
            throw e
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(length.toLong(), bytesRemaining).toInt()
        }
        val read = try {
            inputStream?.read(buffer, offset, toRead) ?: return C.RESULT_END_OF_INPUT
        } catch (e: IOException) {
            throw e
        }
        if (read == C.RESULT_END_OF_INPUT) return C.RESULT_END_OF_INPUT
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) bytesRemaining -= read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = currentUri

    override fun getResponseHeaders(): Map<String, List<String>> {
        val result = LinkedHashMap<String, List<String>>()
        val fields = connection?.headerFields ?: return result
        for ((key, value) in fields) {
            if (key != null && value != null) result[key] = value
        }
        return result
    }

    override fun close() {
        try {
            inputStream?.close()
        } catch (_: IOException) {
            // Ignore close errors.
        } finally {
            inputStream = null
            connection?.disconnect()
            connection = null
            currentUri = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    private fun codeIsPartial(httpConnection: HttpURLConnection): Boolean {
        return try {
            httpConnection.responseCode == HttpURLConnection.HTTP_PARTIAL
        } catch (_: IOException) {
            false
        }
    }

    private fun skipFully(input: InputStream, bytes: Long) {
        var left = bytes
        val buffer = ByteArray(8 * 1024)
        while (left > 0L) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
            if (read < 0) break
            left -= read
        }
    }

    /** Creates this data source for Media3. */
    class Factory : DataSource.Factory {
        override fun createDataSource(): DataSource = AllowedHttpsDataSource()
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 15_000
        const val MAX_REDIRECTS = 5
    }
}
