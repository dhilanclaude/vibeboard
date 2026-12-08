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
