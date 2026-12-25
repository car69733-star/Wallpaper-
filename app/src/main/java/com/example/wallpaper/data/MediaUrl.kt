package com.example.wallpaper.data

import java.net.URI

/** Checks media URLs before the app downloads or streams them. */
object MediaUrl {
    /** Domains that may serve BitChord video and cover URLs. */
    val ALLOWED_HOSTS: Set<String> = setOf(
        "resources.tidal.com",
        "canvaz.scdn.co",
        "mvod.itunes.apple.com",
        "i.ytimg.com",
        "lh3.googleusercontent.com",
        "yt3.googleusercontent.com",
    )

    /** True when the URL is an absolute HTTPS URL with a host. */
    fun isHttps(url: String): Boolean {
        val uri = parse(url) ?: return false
        return uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
    }

    /** True when the URL is HTTPS and its host is in [allowedHosts]. */
    fun isAllowed(url: String, allowedHosts: Set<String> = ALLOWED_HOSTS): Boolean {
        if (!isHttps(url)) return false
        return isHostAllowed(url, allowedHosts)
    }

    /** True when the URL has a host that is in [allowedHosts]. The scheme is not checked. */
    fun isHostAllowed(url: String, allowedHosts: Set<String> = ALLOWED_HOSTS): Boolean {
        val uri = parse(url) ?: return false
        val host = normalizeHost(uri.host) ?: return false
        return allowedHosts.any { normalizeHost(it) == host }
    }

    /** True when the URL path points to an HLS playlist (for example .m3u8). */
    fun isHls(url: String): Boolean {
        val uri = parse(url) ?: return false
        val path = uri.path?.lowercase() ?: return false
        return path.endsWith(".m3u8")
    }

    /** Lowercase host without a trailing dot, or null when the URL has no host. */
    fun hostOf(url: String): String? = normalizeHost(parse(url)?.host)

    private fun normalizeHost(rawHost: String?): String? {
        val host = rawHost?.trim()?.trimEnd('.')?.lowercase().orEmpty()
        return host.ifEmpty { null }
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
