package com.example.wallpaper.data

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
    fun `HLS playlist URLs are detected`() {
        assertTrue(MediaUrl.isHls("https://example.com/live/track.m3u8"))
        assertTrue(MediaUrl.isHls("https://example.com/live/track.M3U8?token=abc"))
        assertFalse(MediaUrl.isHls("https://example.com/video.mp4"))
        assertFalse(MediaUrl.isHls("not a url"))
    }
}
