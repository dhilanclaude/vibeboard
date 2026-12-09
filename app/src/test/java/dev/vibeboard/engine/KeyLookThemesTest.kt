// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import androidx.core.content.edit
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.KeyboardTheme
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * The lit fill in EVERY stock color theme, with and without key borders, in the three styles (the real colors, through the same functions the key view calls). The label is drawn over the
 * fill in the text color: where the fill is a stronger tint of that color the label disappears. Review 3: chocolate, ocean, violette, cloudy and holo white got an opaque fill (alpha 255,
 * label 1:1 on it) from the contrast raise made for the light theme.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyLookThemesTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val themes = listOf("swiftkey", "light", "dark", "dynamic", "holo_white", "darker", "black", "blue_gray", "brown", "chocolate", "cloudy", "forest", "indigo", "ocean", "pink", "sand", "violette")

    @Test fun aLitKeyKeepsItsLabelReadableInEveryTheme() {
        var raised = 0
        for (style in listOf("material", "holo", "rounded")) for (borders in listOf(true, false)) for (t in themes) {
            latinIME.prefs().edit { putString(Settings.PREF_THEME_COLORS, t); putString(Settings.PREF_THEME_STYLE, style); putBoolean(Settings.PREF_THEME_KEY_BORDERS, borders); putBoolean(Settings.PREF_THEME_DAY_NIGHT, false) }
            val c = KeyboardTheme.getColorsForCurrentTheme(latinIME)
            val text = c.get(ColorType.KEY_TEXT) or 0xFF000000.toInt()
            val key = c.get(ColorType.KEY_BACKGROUND) or 0xFF000000.toInt()
            val name = "$t/$style/borders=$borders"
            val a = KeyLook.litAlpha(text, intArrayOf(key))
            assertTrue("$name: alpha $a", a in KeyLook.LIT_ALPHA..255)
            val labelOld = KeyLook.contrast(text, KeyLook.over(text, KeyLook.LIT_ALPHA, key))
            val label = KeyLook.contrast(text, KeyLook.over(text, a, key))
            if (labelOld >= KeyLook.LIT_MIN_CONTRAST) assertTrue("$name: the label on the lit fill is $label : 1 (alpha $a)", label >= KeyLook.LIT_MIN_CONTRAST)
            else assertEquals("$name: a label that was unreadable before keeps the old alpha", KeyLook.LIT_ALPHA, a)
            if (a > KeyLook.LIT_ALPHA) raised++
            if (t in listOf("swiftkey", "dark", "black")) assertEquals("$name: the dark themes are unchanged", KeyLook.LIT_ALPHA, a)
        }
        assertTrue("the light themes are still raised", raised > 0)
    }

    @Test fun theLightThemeStillReachesThreeToOne() {
        latinIME.prefs().edit { putString(Settings.PREF_THEME_COLORS, "light"); putString(Settings.PREF_THEME_STYLE, "material"); putBoolean(Settings.PREF_THEME_KEY_BORDERS, true); putBoolean(Settings.PREF_THEME_DAY_NIGHT, false) }
        val c = KeyboardTheme.getColorsForCurrentTheme(latinIME)
        val text = c.get(ColorType.KEY_TEXT) or 0xFF000000.toInt(); val key = c.get(ColorType.KEY_BACKGROUND) or 0xFF000000.toInt()
        val a = KeyLook.litAlpha(text, intArrayOf(key))
        assertTrue(a > KeyLook.LIT_ALPHA)
        assertTrue(KeyLook.contrast(KeyLook.over(text, a, key), key) >= 3.0)
    }
}
