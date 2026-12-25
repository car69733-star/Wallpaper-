package com.example.wallpaper.data

import java.io.File
import java.security.MessageDigest

data class CacheEntry(
    val path: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

/** Chooses old cache entries to delete so the cache stays within its limits. */
object VideoCachePolicy {
    const val MAX_ENTRIES = 5
    const val MAX_BYTES = 200L * 1024L * 1024L

    fun evictionCandidates(
        entries: List<CacheEntry>,
        protectedPath: String?,
        maxEntries: Int = MAX_ENTRIES,
        maxBytes: Long = MAX_BYTES,
    ): List<CacheEntry> {
        val remaining = entries.sortedBy { it.lastModifiedMs }.toMutableList()
        val evicted = mutableListOf<CacheEntry>()
        var totalBytes = remaining.sumOf { it.sizeBytes }

        while ((remaining.size > maxEntries || totalBytes > maxBytes) && remaining.isNotEmpty()) {
            val index = remaining.indexOfFirst { it.path != protectedPath }
            if (index == -1) break
            val removed = remaining.removeAt(index)
            evicted += removed
            totalBytes -= removed.sizeBytes
        }
        return evicted
    }
}

/**
 * Stores downloaded videos by a hash of their URL. The active video is never evicted.
 */
class VideoCache(private val directory: File) {
    fun fileFor(url: String): File = File(directory, "${keyFor(url)}.media")

    fun trim(protectedPath: String?) {
        val files = directory.listFiles { file ->
            file.isFile && file.name.endsWith(EXTENSION)
        } ?: return
        val entries = files.map {
            CacheEntry(
                path = it.absolutePath,
                sizeBytes = it.length(),
                lastModifiedMs = it.lastModified(),
            )
        }
        val protectedAbsolute = protectedPath?.let { File(it).absolutePath }
        VideoCachePolicy.evictionCandidates(entries, protectedAbsolute)
            .forEach { File(it.path).delete() }
    }

    companion object {
        private const val EXTENSION = ".media"

        fun keyFor(url: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
            val hex = CharArray(digest.size * 2)
            val digits = "0123456789abcdef"
            digest.forEachIndexed { index, byte ->
                val value = byte.toInt() and 0xff
                hex[index * 2] = digits[value ushr 4]
                hex[index * 2 + 1] = digits[value and 0x0f]
            }
            return String(hex)
        }
    }
}
