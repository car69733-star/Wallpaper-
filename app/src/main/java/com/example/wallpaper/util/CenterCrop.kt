package com.example.wallpaper.util

import kotlin.math.roundToInt

/** A rectangle in source-image pixels. */
data class CropRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

/** Calculates the part of a source image that fills a target box without stretching. */
object CenterCrop {
    fun sourceRect(
        sourceWidth: Int,
        sourceHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): CropRect {
        require(sourceWidth > 0 && sourceHeight > 0) { "Source size must be positive" }
        require(targetWidth > 0 && targetHeight > 0) { "Target size must be positive" }

        val sourceAspect = sourceWidth.toDouble() / sourceHeight.toDouble()
        val targetAspect = targetWidth.toDouble() / targetHeight.toDouble()

        return if (sourceAspect > targetAspect) {
            // The source is wider than the target: keep full height and crop the sides.
            val cropWidth = (sourceHeight * targetAspect).roundToInt()
                .coerceIn(1, sourceWidth)
            val left = (sourceWidth - cropWidth) / 2
            CropRect(left = left, top = 0, right = left + cropWidth, bottom = sourceHeight)
        } else {
            // The source is taller than (or equal to) the target: keep full width and crop top/bottom.
            val cropHeight = (sourceWidth / targetAspect).roundToInt()
                .coerceIn(1, sourceHeight)
            val top = (sourceHeight - cropHeight) / 2
            CropRect(left = 0, top = top, right = sourceWidth, bottom = top + cropHeight)
        }
    }
}
