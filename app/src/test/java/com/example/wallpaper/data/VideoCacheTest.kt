package com.example.wallpaper.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoCacheTest {

    @Test
    fun `key is a stable SHA-256 hex string`() {
        val key = VideoCache.keyFor("https://example.com/a.mp4")
        assertEquals("0e06dca0234da29358bb3b0f700b1473b459642abac60b6542eacee7feb1521f", key)
        assertEquals(64, key.length)
    }

    @Test
    fun `different URLs get different keys`() {
        assertTrue(
            VideoCache.keyFor("https://example.com/a.mp4") !=
                VideoCache.keyFor("https://example.com/b.mp4"),
        )
    }

    @Test
    fun `nothing is evicted under the limits`() {
        val entries = listOf(
            CacheEntry("/cache/a", 10, 1),
            CacheEntry("/cache/b", 10, 2),
        )
        assertTrue(
            VideoCachePolicy.evictionCandidates(entries, null, maxEntries = 5, maxBytes = 100).isEmpty(),
        )
    }

    @Test
    fun `oldest entry is evicted when the entry limit is exceeded`() {
        val entries = listOf(
            CacheEntry("/cache/e2", 10, 3),
            CacheEntry("/cache/e0", 10, 1),
            CacheEntry("/cache/e1", 10, 2),
        )
        val evicted = VideoCachePolicy.evictionCandidates(entries, null, maxEntries = 2, maxBytes = 1000)
        assertEquals(listOf("/cache/e0"), evicted.map { it.path })
    }

    @Test
    fun `active video is kept even when it is the oldest`() {
        val entries = listOf(
            CacheEntry("/cache/active", 10, 1),
            CacheEntry("/cache/old", 10, 2),
            CacheEntry("/cache/new", 10, 3),
        )
        val evicted = VideoCachePolicy.evictionCandidates(
            entries,
            protectedPath = "/cache/active",
            maxEntries = 1,
            maxBytes = 1000,
        )
        assertEquals(listOf("/cache/old", "/cache/new"), evicted.map { it.path })
    }

    @Test
    fun `entries are evicted until the byte limit is met`() {
        val entries = listOf(
            CacheEntry("/cache/e0", 60, 1),
            CacheEntry("/cache/e1", 30, 2),
            CacheEntry("/cache/e2", 30, 3),
        )
        val evicted = VideoCachePolicy.evictionCandidates(
            entries,
            protectedPath = "/cache/e2",
            maxEntries = 10,
            maxBytes = 60,
        )
        assertEquals(listOf("/cache/e0"), evicted.map { it.path })
    }

    @Test
    fun `protected entry larger than the limit is not evicted and eviction stops`() {
        val entries = listOf(
            CacheEntry("/cache/active", 100, 1),
            CacheEntry("/cache/small", 10, 2),
        )
        val evicted = VideoCachePolicy.evictionCandidates(
            entries,
            protectedPath = "/cache/active",
            maxEntries = 10,
            maxBytes = 60,
        )
        assertEquals(listOf("/cache/small"), evicted.map { it.path })
    }
}
