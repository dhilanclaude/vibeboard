// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** the lit fill reaches 3:1 against the key and the dimmed label 4.5:1 against its background in the light theme; the dark theme is unchanged */
class KeyLookContrastTest {
    // the stock light theme: key text, key, functional key; the dark theme's
    private val lightText = 0xFF37474F.toInt(); private val lightKey = 0xFFFFFFFF.toInt(); private val lightFn = 0xFFCCCED5.toInt()
    private val darkText = 0xFFFFFFFF.toInt(); private val darkKey = 0xFF2B2B2B.toInt(); private val darkFn = 0xFF1B1B1B.toInt()
    private val lightKeys = intArrayOf(lightKey, lightFn)
    private val darkKeys = intArrayOf(darkKey, darkFn)

    @Test fun contrastIsTheWcagRatio() {
        assertEquals(21.0, KeyLook.contrast(0xFF000000.toInt(), 0xFFFFFFFF.toInt()), 0.001)
        assertEquals(1.0, KeyLook.contrast(0xFF808080.toInt(), 0xFF808080.toInt()), 0.001)
    }

    @Test fun theOldLightLitFillWasAboutTwoToOne() {
        val old = KeyLook.over(lightText, KeyLook.LIT_ALPHA, lightKey)
        val c = KeyLook.contrast(old, lightKey)
        assertTrue("old ratio $c", c < 2.5)
    }

    @Test fun theLightLitFillReachesThreeToOneAgainstTheKey() {
        val a = KeyLook.litAlpha(lightText, intArrayOf(lightKey))
        assertTrue("raised: $a", a > KeyLook.LIT_ALPHA)
        assertTrue(KeyLook.contrast(KeyLook.over(lightText, a, lightKey), lightKey) >= 3.0)
        assertTrue("not one step more than needed", KeyLook.contrast(KeyLook.over(lightText, a - 1, lightKey), lightKey) < 3.0)
        assertEquals(a, KeyLook.litColor(lightText, intArrayOf(lightKey)) ushr 24)
        assertEquals(lightText and 0xFFFFFF, KeyLook.litColor(lightText, intArrayOf(lightKey)) and 0xFFFFFF)
    }

    @Test fun theDarkLitFillIsUnchanged() {
        assertEquals(KeyLook.LIT_ALPHA, KeyLook.litAlpha(darkText, intArrayOf(darkKey)))
        assertEquals(KeyLook.litColor(darkText), KeyLook.litColor(darkText, intArrayOf(darkKey)))
        assertEquals(0x66FFFFFF, KeyLook.litColor(darkText, intArrayOf(darkKey)))
    }

    @Test fun theDimmedLightLabelReachesFourPointFiveOnKeyAndFunctionalKey() {
        val old = KeyLook.dimmedBase(255)
        assertTrue(KeyLook.contrast(KeyLook.over(lightText, old, lightKey), lightKey) < 4.5)
        val a = KeyLook.dimmedAlpha(255, lightText, lightKeys)
        assertTrue("raised: $a", a > old && a < 255)
        for (bg in lightKeys) assertTrue("label against $bg", KeyLook.contrast(KeyLook.over(lightText, a, bg), bg) >= 4.5)
    }

    @Test fun theDimmedDarkLabelIsUnchanged() {
        assertEquals(102, KeyLook.dimmedAlpha(255, darkText, darkKeys))
        assertEquals(80 * 2 / 5, KeyLook.dimmedAlpha(80, darkText, darkKeys))
    }

    @Test fun aLabelThatCannotReachItStaysAtItsOwnAlpha() {
        assertEquals(255, KeyLook.dimmedAlpha(255, 0xFF9A9A9A.toInt(), lightKeys))
    }

    @Test fun aHalfFadedLabelNeverGetsMoreThanItsOwnAlpha() {
        assertTrue(KeyLook.dimmedAlpha(120, lightText, lightKeys) <= 120)
    }
}
