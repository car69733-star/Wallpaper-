package com.example.wallpaper.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CenterCropTest {

    @Test
    fun `landscape source fills a portrait target by cropping the sides`() {
        val crop = CenterCrop.sourceRect(
            sourceWidth = 1920,
            sourceHeight = 1080,
            targetWidth = 1080,
            targetHeight = 1920,
        )
        assertEquals(CropRect(left = 656, top = 0, right = 1264, bottom = 1080), crop)
    }

    @Test
    fun `portrait source fills a landscape target by cropping top and bottom`() {
        val crop = CenterCrop.sourceRect(
            sourceWidth = 1080,
            sourceHeight = 2400,
            targetWidth = 1920,
            targetHeight = 1080,
        )
        assertEquals(CropRect(left = 0, top = 896, right = 1080, bottom = 1504), crop)
    }

    @Test
    fun `square source fills a tall target by cropping the sides`() {
        val crop = CenterCrop.sourceRect(
            sourceWidth = 1000,
            sourceHeight = 1000,
            targetWidth = 500,
            targetHeight = 1000,
        )
        assertEquals(CropRect(left = 250, top = 0, right = 750, bottom = 1000), crop)
    }

    @Test
    fun `same aspect ratio keeps the whole image`() {
        val crop = CenterCrop.sourceRect(
            sourceWidth = 1000,
            sourceHeight = 500,
            targetWidth = 2000,
            targetHeight = 1000,
        )
        assertEquals(CropRect(left = 0, top = 0, right = 1000, bottom = 500), crop)
    }

    @Test
    fun `invalid sizes are rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            CenterCrop.sourceRect(0, 100, 100, 100)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CenterCrop.sourceRect(100, 100, 100, 0)
        }
    }

    @Test
    fun `image sampling never decodes below the target size`() {
        assertEquals(1, CoverBitmapLoader.sampleSize(1000, 1000, 1080, 1920))
        assertEquals(2, CoverBitmapLoader.sampleSize(4000, 4000, 1080, 1920))
        assertEquals(4, CoverBitmapLoader.sampleSize(8000, 8000, 1080, 1920))
        assertEquals(1, CoverBitmapLoader.sampleSize(4000, 4000, 0, 1920))
    }
}
