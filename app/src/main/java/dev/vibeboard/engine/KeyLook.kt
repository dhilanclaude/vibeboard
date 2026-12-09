// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

/**
 * "Light up keys while pressed" (setting vb_light_up_pressed, off by default): a key held down is also drawn as a rounded, translucent highlight over the key as it is
 * PRINTED (its drawn rectangle, never the moved region of the key targets), for as long as the finger is on it. Pure functions of the theme's key text color and the
 * key's size, so that they are unit tested without a device; KeyboardView does the drawing.
 *
 * It only draws. The key that is lit is the key the touch tracker decided for the finger (Key.vbHeld, set by the same call that presses the key's own background), so no
 * key decision and no touch statistic is read or changed here. The space bar is not lit while its background is hidden (setting vb_space_bar_background): hiding the
 * background means no rectangle on the space bar.
 */
object KeyLook {
    /** the highlight's opacity: 40 percent of the key text color (light text on a dark theme lights the key up, dark text on a light theme darkens it) */
    const val LIT_ALPHA = 0x66

    /** WCAG: the lit fill must reach this against the key it lights (graphics) ... */
    const val LIT_MIN_CONTRAST = 3.0
    /** ... and the dimmed label of a covered key this against its background (text) */
    const val DIM_MIN_CONTRAST = 4.5

    /** a dimmed label's paint alpha is two fifths of the label's own (the dark theme's look, unchanged) */
    fun dimmedBase(alpha: Int): Int = alpha * 2 / 5

    private fun lin(v: Int): Double { val c = v / 255.0; return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4) }
    /** WCAG relative luminance of the color's RGB (its alpha is ignored) */
    fun luminance(c: Int): Double = 0.2126 * lin((c shr 16) and 0xFF) + 0.7152 * lin((c shr 8) and 0xFF) + 0.0722 * lin(c and 0xFF)
    /** WCAG contrast ratio of two colors (alpha ignored), 1 to 21 */
    fun contrast(a: Int, b: Int): Double { val x = luminance(a); val y = luminance(b); return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05) }
    /** [fg] at [alpha] (0..255) drawn over the opaque [bg], as an opaque color */
    fun over(fg: Int, alpha: Int, bg: Int): Int {
        fun ch(s: Int) = (((fg shr s) and 0xFF) * alpha + ((bg shr s) and 0xFF) * (255 - alpha) + 127) / 255
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun reaches(text: Int, alpha: Int, bgs: IntArray, min: Double): Boolean = bgs.all { contrast(over(text, alpha, it), it) >= min }
    /** the key text drawn over its own lit fill ([text] at [alpha] over each background) is at least [LIT_MIN_CONTRAST] against it */
    private fun labelReadable(text: Int, alpha: Int, bgs: IntArray): Boolean = bgs.all { contrast(text, over(text, alpha, it)) >= LIT_MIN_CONTRAST }
    private fun textDarker(text: Int, bgs: IntArray): Boolean = bgs.all { luminance(text) < luminance(it) }

    private var litMemo: IntArray? = null; private var litMemoAlpha = 0
    /**
     * The highlight's alpha: [LIT_ALPHA], or the least alpha above it at which the lit fill reaches [LIT_MIN_CONTRAST] against every one of [bgs] (the key's and the
     * keyboard's backgrounds). Light text on a dark theme already reaches it (about 3.7 : 1), so the dark theme keeps [LIT_ALPHA]; dark text on a light theme did not (about 2 : 1).
     */
    fun litAlpha(keyText: Int, bgs: IntArray): Int {
        val key = intArrayOf(keyText and 0xFFFFFF) + bgs.map { it and 0xFFFFFF }
        litMemo?.let { if (it.contentEquals(key)) return litMemoAlpha }
        // the label is drawn over the fill in the same color, so the fill never rises past the point where the label stops being readable on it (3:1; review 3: a theme whose text
        // barely differs from its key, such as chocolate or ocean, got an opaque fill and lost its label); a label unreadable even at LIT_ALPHA keeps the old alpha
        var a = LIT_ALPHA
        while (a < 255 && !reaches(keyText, a, bgs, LIT_MIN_CONTRAST) && labelReadable(keyText, a + 1, bgs)) a++
        litMemo = key; litMemoAlpha = a
        return a
    }

    /** the highlight's color on key and keyboard backgrounds [bgs]: the key text color at [litAlpha] */
    fun litColor(keyText: Int, bgs: IntArray): Int = (keyText and 0x00FFFFFF) or (litAlpha(keyText, bgs) shl 24)

    private var dimMemo: IntArray? = null; private var dimMemoAlpha = 0
    /**
     * The paint alpha of the label of a covered key (dimmed): two fifths of [alpha] as before; on a LIGHT theme (label darker than every background in [bgs]) the least alpha
     * up to [alpha] at which the label reaches [DIM_MIN_CONTRAST] against them (it was about 2 : 1). The dark theme keeps two fifths.
     */
    fun dimmedAlpha(alpha: Int, labelColor: Int, bgs: IntArray): Int {
        val base = dimmedBase(alpha)
        if (!textDarker(labelColor, bgs)) return base
        val key = intArrayOf(alpha, labelColor and 0xFFFFFF) + bgs.map { it and 0xFFFFFF }
        dimMemo?.let { if (it.contentEquals(key)) return dimMemoAlpha }
        var a = base
        while (a < alpha && !reaches(labelColor, a, bgs, DIM_MIN_CONTRAST)) a++
        dimMemo = key; dimMemoAlpha = a
        return a
    }

    /** corner radius in dp (the highlight's radius never exceeds half the key's shorter side) */
    const val LIT_RADIUS_DP = 6f

    /** the highlight's color: the theme's key text color at [LIT_ALPHA] (its own alpha is ignored) */
    fun litColor(keyText: Int): Int = (keyText and 0x00FFFFFF) or (LIT_ALPHA shl 24)

    /** the highlight's corner radius in px for a key of [width] x [height] px at [density] px per dp */
    fun litRadius(density: Float, width: Int, height: Int): Float = minOf(LIT_RADIUS_DP * density, minOf(width, height) / 2f)

    /**
     * Whether a key is drawn lit: the setting is on, a finger holds it, and it is not a spacer or the space bar without its background.
     * [isSpaceBar]: the key has the space bar's background type.
     */
    fun lit(setting: Boolean, held: Boolean, isSpacer: Boolean, isSpaceBar: Boolean, spaceBarBackground: Boolean, lightSpaceBar: Boolean = false): Boolean =
        setting && held && !isSpacer && !(isSpaceBar && !spaceBarBackground && !lightSpaceBar)

    /**
     * Whether a key is also drawn with the theme's ordinary (pressed) key background: always, except when it is lit as the resized area ([resizedArea] and the area
     * [hasRegion] is there to be drawn): the lit shape is then the whole picture of the held key, and the pressed background would show as a lighter rectangle in
     * its middle. With the printed-key choice, or a key that has no region, the background is drawn as before.
     */
    fun drawsPressedBackground(lit: Boolean, resizedArea: Boolean, hasRegion: Boolean): Boolean = !(lit && resizedArea && hasRegion)

    /**
     * How many lit layers a held key shows: its pressed background (when [drawsPressedBackground]) and the lit shape. [hasRegion] is true when the key's region is there OR is being made (the printed key
     * is lit alone meanwhile, [KeyViz.litPending]); with the resized area that is always ONE layer, before and after the region arrives.
     */
    fun litLayers(lit: Boolean, resizedArea: Boolean, hasRegion: Boolean): Int = (if (lit && drawsPressedBackground(lit, resizedArea, hasRegion)) 1 else 0) + (if (lit) 1 else 0)
}
