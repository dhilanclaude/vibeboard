// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.look

import android.content.Context
import android.graphics.Color
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.keyboard.KeyboardTheme
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.DefaultColors
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class ActionKeyColorsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val accent = Color.rgb(61, 139, 255)

    private fun colors(plain: Boolean, borders: Boolean = false, style: String = KeyboardTheme.STYLE_MATERIAL) = DefaultColors(
        style, borders, accent, Color.BLACK, Color.rgb(26, 26, 26), Color.rgb(26, 26, 26), Color.rgb(26, 26, 26),
        Color.WHITE, Color.argb(0xB3, 255, 255, 255), plainActionKey = plain
    )

    @Test fun plainActionKeyUsesKeyTextAndNoAccent() {
        for (borders in listOf(false, true)) {
            val c = colors(true, borders)
            assertEquals(Color.WHITE, c.get(ColorType.ACTION_KEY_ICON))
            assertNotEquals(accent, c.get(ColorType.ACTION_KEY_POPUP_KEYS_BACKGROUND)) // emoji popup of Enter
            assertEquals(c.get(ColorType.POPUP_KEYS_BACKGROUND), c.get(ColorType.ACTION_KEY_POPUP_KEYS_BACKGROUND))
        }
    }

    @Test fun otherThemesKeepTheAccentActionKey() {
        val c = colors(false)
        assertEquals(accent, c.get(ColorType.ACTION_KEY_POPUP_KEYS_BACKGROUND))
        assertEquals(accent, c.get(ColorType.ACTION_KEY_BACKGROUND))
        assertFalse(c.plainActionKey)
        // a dark key text would show: icon color of an accent key does not follow the key text
        val dark = DefaultColors(KeyboardTheme.STYLE_MATERIAL, false, accent, Color.WHITE, Color.WHITE, Color.WHITE, Color.WHITE, Color.BLACK, Color.BLACK)
        assertEquals(Color.WHITE, dark.get(ColorType.ACTION_KEY_ICON))
    }

    @Test fun onlyTheSwiftKeyThemeIsPlain() {
        val prefs = context.prefs()
        assertEquals("light", Defaults.PREF_THEME_COLORS)
        prefs.edit { remove(Settings.PREF_THEME_COLORS); remove(Settings.PREF_THEME_COLORS_NIGHT) }
        helium314.keyboard.settings.SettingsActivity.forceNight = false
        try { assertFalse(KeyboardTheme.getColorsForCurrentTheme(context).plainActionKey) } finally { helium314.keyboard.settings.SettingsActivity.forceNight = null } // fresh install by day since generation 2: the light theme, with its colored action key
        prefs.edit { putString(Settings.PREF_THEME_COLORS, KeyboardTheme.THEME_SWIFTKEY) }   // the project's black theme: an install made before keeps it by day, and it is the night theme
        assertTrue(KeyboardTheme.getColorsForCurrentTheme(context).plainActionKey)
        for (theme in listOf(KeyboardTheme.THEME_BLACK, KeyboardTheme.THEME_DARK, KeyboardTheme.THEME_LIGHT, KeyboardTheme.THEME_DARKER)) {
            prefs.edit { putString(Settings.PREF_THEME_COLORS, theme); putString(Settings.PREF_THEME_COLORS_NIGHT, theme) }
            val c = KeyboardTheme.getColorsForCurrentTheme(context)
            assertFalse(c.plainActionKey, theme)
            assertEquals(Color.WHITE, c.get(ColorType.ACTION_KEY_ICON), theme) // unchanged
        }
    }
}
