// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

/**
 * Fits a suggestion into its slot of the strip: at the normal text size if it fits; otherwise at a smaller size (letters keep
 * their proportions, no horizontal squeezing) down to [MIN_SIZE_RATIO] of the normal size; if it is still too wide at that
 * size it is shown at that size, cut with an ellipsis at the end.
 */
object TextFit {
    /** the smallest size, as a fraction of the normal size */
    const val MIN_SIZE_RATIO = 0.7f

    class Result(val size: Float, val ellipsize: Boolean)

    /**
     * @param normalSize the text size when it fits
     * @param maxWidth the width of the slot
     * @param widthAt the width of the whole text at a given text size
     */
    @JvmStatic
    fun fit(normalSize: Float, maxWidth: Int, widthAt: (Float) -> Float): Result {
        if (maxWidth <= 0 || widthAt(normalSize) <= maxWidth) return Result(normalSize, false)
        val minSize = normalSize * MIN_SIZE_RATIO
        if (widthAt(minSize) > maxWidth) return Result(minSize, true)
        // between: text width is nearly proportional to the size, so scale, then step down until the measured width fits
        var size = (normalSize * maxWidth / widthAt(normalSize)).coerceIn(minSize, normalSize)
        var steps = 0
        while (widthAt(size) > maxWidth && size > minSize && steps++ < 8) size = maxOf(minSize, size * 0.99f)
        return if (widthAt(size) > maxWidth) Result(minSize, true) else Result(size, false)
    }
}
