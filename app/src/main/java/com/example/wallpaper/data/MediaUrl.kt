package com.example.wallpaper.data

import java.net.URI

/** Checks media URLs before the app downloads or streams them. */
object MediaUrl {
    /** True when the URL is an absolute HTTPS URL with a host. */
    fun isHttps(url: String): Boolean {
        val uri = parse(url) ?: return false
        return uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
    }

    /** True when the URL path points to an HLS playlist (for example .m3u8). */
    fun isHls(url: String): Boolean {
        val uri = parse(url) ?: return false
        val path = uri.path?.lowercase() ?: return false
        return path.endsWith(".m3u8")
    }

    private fun parse(rawUrl: String): URI? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        return try {
            URI(trimmed)
        } catch (_: Exception) {
            null
        }
    }
}
