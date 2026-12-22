// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dev.vibeboard.collect.FieldTable.Col
import dev.vibeboard.engine.FieldShapes
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The table of "Key shapes by field type" ([FieldTable]): every row and column, the plain on/off tap, the strong warning, and "Reset to defaults" (the stored keys are removed and the
 * state equals the defaults table: [FieldLegacyDefaultsTest]).
 */
@RunWith(RobolectricTestRunner::class)
class FieldTableTest {
    private fun prefs(): SharedPreferences = RuntimeEnvironment.getApplication().getSharedPreferences("fieldtable", Context.MODE_PRIVATE).also { it.edit(commit = true) { clear() } }

    private val privateClasses = setOf(FieldClass.PASSWORD, FieldClass.NO_LEARNING, FieldClass.INCOGNITO)
    private val noWordsRows = setOf(FieldShapes.Row.WEB, FieldShapes.Row.OWN_APP, FieldShapes.Row.LOCKED)
    private val warned = setOf(FieldShapes.Row.PASSWORD, FieldShapes.Row.PRIVATE, FieldShapes.Row.INCOGNITO)

    @Test fun theTableHasEveryRowOnceAndFourColumns() {
        assertEquals(FieldShapes.rows.toSet(), FieldTable.rows.toSet())
        assertEquals(FieldTable.rows.size, FieldTable.rows.toSet().size)
        assertEquals(4, Col.values().size)
        assertEquals(FieldTable.rows.size * 4, FieldTable.allKeys().toSet().size, "every cell has a key of its own")
    }

    @Test fun anUntouchedTableShowsTheDefaults() {
        val p = prefs()
        for (r in FieldTable.rows) for (c in Col.values()) assertEquals(FieldTable.default(r, c), FieldTable.isOn(r, c, p), "${r.cls} $c")
        assertTrue(FieldTable.isUntouched(p))
    }

    @Test fun everyCellIsAPlainOnOffToggle() {
        for (r in FieldTable.rows) for (c in Col.values()) {
            val p = prefs()
            val start = FieldTable.isOn(r, c, p)
            assertTrue(FieldTable.tap(p, r, c, confirmed = true))
            assertEquals(!start, FieldTable.isOn(r, c, p), "${r.cls} $c")
            assertEquals(setOf(FieldTable.key(r, c)), p.all.keys, "a cell changes only its own key")
            assertTrue(FieldTable.tap(p, r, c, confirmed = false), "turning off (or on without a warning) needs no confirmation")
            assertEquals(start, FieldTable.isOn(r, c, p), "${r.cls} $c back")
        }
    }

    @Test fun theStrongWarningStaysForWordsInPasswordPrivateAndIncognito() {
        val asks = FieldTable.rows.flatMap { r -> Col.values().filter { FieldTable.asksFirst(r, it) }.map { r to it } }.toSet()
        assertEquals(warned.map { it to Col.WORDS }.toSet(), asks, "only Learn words in those three rows asks")
        for (r in warned) {
            val p = prefs()
            assertFalse(FieldTable.tap(p, r, Col.WORDS, confirmed = false), "${r.cls}: asks first, nothing written")
            assertFalse(p.contains(r.wordsKey))
            assertFalse(FieldTable.isOn(r, Col.WORDS, p))
            assertTrue(FieldTable.tap(p, r, Col.WORDS, confirmed = true))
            assertTrue(FieldTable.isOn(r, Col.WORDS, p))
            assertTrue(FieldTable.tap(p, r, Col.WORDS, confirmed = false), "turning it off never asks")
            assertFalse(FieldTable.isOn(r, Col.WORDS, p))
        }
    }

    @Test fun resetRemovesEveryStoredKeyOfTheTableAndNothingElse() {
        val p = prefs()
        for (r in FieldTable.rows) for (c in Col.values()) FieldTable.tap(p, r, c, confirmed = true)   // every cell changed
        p.edit(commit = true) { putBoolean("some_other_setting", true) }
        assertFalse(FieldTable.isUntouched(p))
        FieldTable.resetAll(p)
        assertTrue(FieldTable.isUntouched(p), "the overrides are cleared, not rewritten with the defaults: a later default change applies")
        assertEquals(setOf("some_other_setting"), p.all.keys)
    }

    /** the defaults: words are learned in the e-mail and unlabeled rows only (0.4.0 elsewhere learned them too, but the address, own-app and lock-screen rows are OFF since 0.4.1), no taps teach the touch model */
    @Test fun resetAlsoClearsTheAddressBarSearchSwitchBelowTheTable() {
        val p = prefs()
        assertTrue(p.getBoolean(FieldTable.SEARCH_KEY, dev.vibeboard.engine.KeyPriors.URL_SEARCH_DEFAULT), "on by default")
        p.edit(commit = true) { putBoolean(FieldTable.SEARCH_KEY, false) }
        assertFalse(FieldTable.isUntouched(p))
        FieldTable.resetAll(p)
        assertTrue(FieldTable.isUntouched(p))
        assertFalse(p.contains(FieldTable.SEARCH_KEY), "removed, not rewritten: a later change of the default applies")
        assertTrue(p.getBoolean(FieldTable.SEARCH_KEY, dev.vibeboard.engine.KeyPriors.URL_SEARCH_DEFAULT))
    }

    @Test fun theResetStateEqualsTheDefaultsTable() {
        val p = prefs()
        for (r in FieldTable.rows) for (c in Col.values()) FieldTable.tap(p, r, c, confirmed = true)
        FieldTable.resetAll(p)
        for (r in FieldTable.rows) {
            val c = r.cls
            val learns = c !in privateClasses && r !in noWordsRows
            assertEquals(learns, FieldTable.isOn(r, Col.WORDS, p), "$c words")
            assertEquals(learns, FieldLearn.on(c, FieldLearn.Kind.WORDS, p), "$c learns words by default as FieldLegacyDefaultsTest has it")
            assertFalse(FieldTable.isOn(r, Col.POSITIONS, p), "$c taps do not teach the touch model")
            assertFalse(FieldLearn.explicitOn(c, FieldLearn.Kind.WORDS, p), "$c: no stored ON")
            assertEquals(c == FieldClass.NO_LEARNING || c == FieldClass.INCOGNITO || c == FieldClass.URI, FieldTable.isOn(r, Col.SHAPES, p), "$c shapes: on in the machinery classes and the address row")
            assertEquals(c == FieldClass.NO_LEARNING || c == FieldClass.INCOGNITO, FieldTable.isOn(r, Col.SHIFT, p), "$c shift")
            assertEquals(r.shapesDefault, FieldShapes.shapesOn(c, p))
            assertEquals(r.shiftDefault, FieldShapes.shiftOn(c, p))
        }
        val defaults = FieldShapes.defaults()
        for (r in FieldTable.rows) for (c in Col.values()) assertEquals(defaults[FieldTable.key(r, c)], FieldTable.default(r, c), "${r.cls} $c")
    }

    @Test fun anExplicitChoiceSurvivesAndAnUntouchedCellFollowsTheDefault() {
        val p = prefs()
        FieldTable.tap(p, FieldShapes.Row.WEB, Col.WORDS, confirmed = true)   // the person turns words on in the address row
        assertTrue(FieldLearn.explicitOn(FieldClass.URI, FieldLearn.Kind.WORDS, p))
        assertFalse(FieldTable.isOn(FieldShapes.Row.OWN_APP, Col.WORDS, p), "an untouched row has the new default")
    }
}
