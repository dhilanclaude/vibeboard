// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.content.Context
import androidx.core.content.edit
import dev.vibeboard.engine.FieldShapes
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The per-field "learn key positions here" / "learn words here" switches ([FieldLearn]): the defaults table, the stored keys, the answer per class, and that no switch leaks into another class. */
@RunWith(RobolectricTestRunner::class)
class FieldLearnTest {
    @BeforeTest fun open() { Keep.resetForTest() }
    @AfterTest fun close() { Keep.resetForTest() }

    private fun prefs() = RuntimeEnvironment.getApplication().getSharedPreferences("fieldlearn", Context.MODE_PRIVATE).also { it.edit(commit = true) { clear() } }

    private val rowClasses = FieldShapes.rows.map { it.cls }
    private val privateClasses = listOf(FieldClass.PASSWORD, FieldClass.NO_LEARNING, FieldClass.INCOGNITO)

    /** class to (positions, words) with nothing stored: today's behavior in every row */
    private val expectedDefaults = mapOf(
        FieldClass.PASSWORD to (false to false), FieldClass.EMAIL to (false to true), FieldClass.URI to (false to false),
        FieldClass.NO_LEARNING to (false to false), FieldClass.INCOGNITO to (false to false), FieldClass.OWN_APP to (false to false),
        FieldClass.UNKNOWN to (false to false), FieldClass.LOCKED to (false to false))

    @Test fun theDefaultsAreTodaysBehaviorInEveryRow() {
        val p = prefs()
        assertEquals(rowClasses.toSet(), expectedDefaults.keys, "a row per class, and every row is in the table")
        for ((cls, d) in expectedDefaults) {
            assertEquals(d.first, FieldLearn.on(cls, FieldLearn.Kind.POSITIONS, p), "$cls positions")
            assertEquals(d.second, FieldLearn.on(cls, FieldLearn.Kind.WORDS, p), "$cls words")
            assertEquals(d.first, FieldLearn.defaultOf(cls, FieldLearn.Kind.POSITIONS)); assertEquals(d.second, FieldLearn.defaultOf(cls, FieldLearn.Kind.WORDS))
        }
        assertTrue(FieldLearn.on(FieldClass.NORMAL, FieldLearn.Kind.POSITIONS, p) && FieldLearn.on(FieldClass.NORMAL, FieldLearn.Kind.WORDS, p), "an ordinary field has no row: both on")
        assertNull(FieldLearn.keyOf(FieldClass.NORMAL, FieldLearn.Kind.WORDS))
    }

    @Test fun theStoredKeysFollowTheRowIdsAndAreInTheDefaultsTable() {
        val ids = mapOf(FieldClass.PASSWORD to "password", FieldClass.EMAIL to "email", FieldClass.URI to "web", FieldClass.NO_LEARNING to "private", FieldClass.INCOGNITO to "incognito",
            FieldClass.OWN_APP to "own_app", FieldClass.UNKNOWN to "unknown", FieldClass.LOCKED to "locked")
        val d = FieldShapes.defaults()
        for ((cls, id) in ids) {
            assertEquals("vb_learn_pos_$id", FieldLearn.keyOf(cls, FieldLearn.Kind.POSITIONS), "$cls")
            assertEquals("vb_learn_words_$id", FieldLearn.keyOf(cls, FieldLearn.Kind.WORDS), "$cls")
            assertEquals(expectedDefaults[cls]!!.first, d["vb_learn_pos_$id"], "$cls in FieldShapes.defaults()")
            assertEquals(expectedDefaults[cls]!!.second, d["vb_learn_words_$id"], "$cls in FieldShapes.defaults()")
        }
        assertEquals(FieldShapes.rows.size * 4, d.size, "four switches per row, every key once")
    }

    @Test fun eachSwitchIsReadFromItsOwnKey() {
        val p = prefs()
        for (cls in rowClasses) for (kind in FieldLearn.Kind.values()) {
            for (on in listOf(true, false)) {
                p.edit(commit = true) { clear(); putBoolean(FieldLearn.keyOf(cls, kind)!!, on) }
                assertEquals(on, FieldLearn.on(cls, kind, p), "$cls $kind stored $on")
                val other = FieldLearn.Kind.values().first { it != kind }
                assertEquals(FieldLearn.defaultOf(cls, other), FieldLearn.on(cls, other, p), "$cls: the other switch of the row is untouched")
            }
        }
    }

    @Test fun noSwitchLeaksIntoAnotherClass() {
        val p = prefs()
        for (cls in rowClasses) for (kind in FieldLearn.Kind.values()) {
            p.edit(commit = true) { clear(); putBoolean(FieldLearn.keyOf(cls, kind)!!, true) }
            for (other in FieldClass.values()) for (k in FieldLearn.Kind.values()) {
                val expected = if (other == cls && k == kind) true else FieldLearn.defaultOf(other, k)
                assertEquals(expected, FieldLearn.on(other, k, p), "switch $cls/$kind on: $other/$k")
            }
        }
    }

    @Test fun theGateFollowsTheSwitchOfTheOpenFieldsClassOnly() {
        // the whole matrix: class x kind x switch, through the state the runtime sets ([Keep.setField]) and what the gate says
        val p = prefs()
        for (cls in privateClasses + FieldClass.EMAIL) for (kind in FieldLearn.Kind.values()) for (on in listOf(true, false)) {
            p.edit(commit = true) { clear(); putBoolean(FieldLearn.keyOf(cls, kind)!!, on) }
            for (open in privateClasses) {
                setGate(open, p)
                val here = open == cls
                val wantTouch = if (here && kind == FieldLearn.Kind.POSITIONS) on else false
                val wantWords = if (here && kind == FieldLearn.Kind.WORDS) on else false
                assertEquals(wantTouch, Keep.allowedTouch(), "$cls/$kind=$on: touch in $open")
                assertEquals(wantTouch && open != FieldClass.PASSWORD, Keep.allowedSamples(), "$cls/$kind=$on: samples in $open")
                assertEquals(wantWords, Keep.allowedWords(), "$cls/$kind=$on: words in $open")
                assertFalse(Keep.allowed(), "$open stays closed for everything general")
            }
            setGate(FieldClass.NORMAL, p)
            assertTrue(Keep.allowed() && Keep.allowedTouch() && Keep.allowedSamples() && Keep.allowedWords(), "an ordinary field is unchanged")
        }
    }

    @Test fun aPasswordFieldIsThePasswordRowEvenUnderTheIncognitoSwitch() {
        assertEquals(FieldClass.PASSWORD, FieldLearn.effectiveClass(FieldClass.PASSWORD, true))
        assertEquals(FieldClass.INCOGNITO, FieldLearn.effectiveClass(FieldClass.NORMAL, true))
        assertEquals(FieldClass.INCOGNITO, FieldLearn.effectiveClass(FieldClass.EMAIL, true), "incognito makes any field an incognito one")
        assertEquals(FieldClass.EMAIL, FieldLearn.effectiveClass(FieldClass.EMAIL, false))
        assertNotNull(FieldShapes.rowOf(FieldLearn.effectiveClass(FieldClass.UNKNOWN, true)))
    }

    private fun setGate(cls: FieldClass, p: android.content.SharedPreferences) {
        val priv = cls in privateClasses
        Keep.setField(priv, cls == FieldClass.PASSWORD, FieldLearn.on(cls, FieldLearn.Kind.POSITIONS, p), FieldLearn.on(cls, FieldLearn.Kind.WORDS, p))
    }
}
