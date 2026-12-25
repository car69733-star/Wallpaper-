package com.example.wallpaper.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaUrlTest {

    @Test
    fun `HTTPS URLs are accepted and HTTP URLs are rejected`() {
        assertTrue(MediaUrl.isHttps("https://example.com/video.mp4"))
        assertFalse(MediaUrl.isHttps("http://example.com/video.mp4"))
        assertFalse(MediaUrl.isHttps("file:///sdcard/video.mp4"))
        assertFalse(MediaUrl.isHttps("https://"))
        assertFalse(MediaUrl.isHttps(""))
    }

    @Test
    fun `only HTTPS URLs on allowed hosts are accepted`() {
        assertTrue(MediaUrl.isAllowed("https://resources.tidal.com/video.mp4"))
        assertTrue(MediaUrl.isAllowed("https://I.YTIMG.COM./cover.jpg"))
        assertFalse(MediaUrl.isAllowed("http://resources.tidal.com/video.mp4"))
        assertFalse(MediaUrl.isAllowed("https://www.resources.tidal.com/video.mp4"))
        assertFalse(MediaUrl.isAllowed("https://community-canvaz.scdn.co/video.mp4"))
        assertFalse(MediaUrl.isAllowed("https://scdn.co/video.mp4"))
        assertFalse(MediaUrl.isAllowed("https://example.com/video.mp4"))
        assertFalse(MediaUrl.isAllowed("file:///sdcard/video.mp4"))
        assertFalse(MediaUrl.isAllowed(""))
    }

    @Test
    fun `host lookup returns the normalized host`() {
        assertEquals("i.ytimg.com", MediaUrl.hostOf("https://I.YTIMG.COM./abc"))
        assertEquals("example.com", MediaUrl.hostOf("https://example.com/video.mp4"))
        assertEquals(null, MediaUrl.hostOf("not a url"))
    }

    @Test
    fun `HLS playlist URLs are detected`() {
        assertTrue(MediaUrl.isHls("https://example.com/live/track.m3u8"))
        assertTrue(MediaUrl.isHls("https://example.com/live/track.M3U8?token=abc"))
        assertFalse(MediaUrl.isHls("https://example.com/video.mp4"))
        assertFalse(MediaUrl.isHls("not a url"))
    }
}
