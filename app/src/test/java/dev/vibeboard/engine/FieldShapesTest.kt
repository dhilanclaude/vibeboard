// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.content.Context
import androidx.core.content.edit
import dev.vibeboard.collect.FieldClass
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Key shapes by field type": the defaults reproduce what the keyboard did before the page existed; the switches and the flags derived from them. */
@RunWith(RobolectricTestRunner::class)
class FieldShapesTest {
    private fun prefs() = RuntimeEnvironment.getApplication().getSharedPreferences("fieldshapes", Context.MODE_PRIVATE).also { it.edit(commit = true) { clear() } }

    // class to (shapes, shift) with nothing stored
    private val expectedDefaults = mapOf(
        FieldClass.NORMAL to (true to true),
        FieldClass.NO_LEARNING to (true to true),
        FieldClass.INCOGNITO to (true to true),
        FieldClass.URI to (true to false),
        FieldClass.PASSWORD to (false to false),
        FieldClass.EMAIL to (false to false),
        FieldClass.OWN_APP to (false to false),
        FieldClass.LOCKED to (false to false),
        FieldClass.UNKNOWN to (false to false))

    @Test fun theTableCoversEveryClass() { assertEquals(FieldClass.values().toSet(), expectedDefaults.keys) }

    @Test fun defaultsReproduceThePreviousBehavior() {
        val p = prefs()
        for (cls in FieldClass.values()) {
            val (s, m) = expectedDefaults.getValue(cls)
            assertEquals(s, FieldShapes.shapesOn(cls, p), "$cls shapes")
            assertEquals(m, FieldShapes.shiftOn(cls, p), "$cls shift")
            // with all defaults the flags are those of before: only the address class reads the centers, nothing moves without the machinery
            val f = KeyPriors.fieldFlags(cls, s, m, false)
            assertEquals(cls == FieldClass.URI, f.urlField, "$cls urlField")
            assertFalse(f.urlMove, "$cls urlMove")
            assertTrue(f.classLearned && f.classMove, "$cls class flags stay on by default")
        }
    }

    @Test fun theAddressRowKeepsTheOldStoredKeys() {
        val r = assertNotNull(FieldShapes.rowOf(FieldClass.URI))
        assertEquals(KeyPriors.URL_PREF, r.shapesKey); assertEquals(KeyPriors.URL_MOVE_PREF, r.shiftKey)
        assertEquals("vb_offsets_in_url_fields", r.shapesKey); assertEquals("vb_move_keys_in_url_fields", r.shiftKey)
        assertEquals(KeyPriors.URL_DEFAULT, r.shapesDefault); assertEquals(KeyPriors.URL_MOVE_DEFAULT, r.shiftDefault)
        assertNull(FieldShapes.rowOf(FieldClass.NORMAL), "an ordinary field has no switch")
        val stable = mapOf(
            FieldClass.PASSWORD to ("vb_shapes_password" to "vb_shift_password"), FieldClass.EMAIL to ("vb_shapes_email" to "vb_shift_email"),
            FieldClass.NO_LEARNING to ("vb_shapes_private" to "vb_shift_private"), FieldClass.INCOGNITO to ("vb_shapes_incognito" to "vb_shift_incognito"),
            FieldClass.OWN_APP to ("vb_shapes_own_app" to "vb_shift_own_app"), FieldClass.UNKNOWN to ("vb_shapes_unknown" to "vb_shift_unknown"),
            FieldClass.LOCKED to ("vb_shapes_locked" to "vb_shift_locked"))
        for ((cls, k) in stable) { val row = assertNotNull(FieldShapes.rowOf(cls), "$cls"); assertEquals(k, row.shapesKey to row.shiftKey, "$cls") }
    }

    @Test fun keysAreUniqueAndWellFormed() {
        val keys = FieldShapes.rows.flatMap { listOf(it.shapesKey, it.shiftKey, it.posKey, it.wordsKey) }
        assertEquals(keys.size, keys.toSet().size, "every key is used once")
        assertEquals(FieldShapes.rows.size, FieldShapes.rows.map { it.cls }.toSet().size, "one row per class")
        for (k in keys) assertTrue(Regex("vb_[a-z0-9_]+").matches(k), k)
        val d = FieldShapes.defaults()
        assertEquals(keys.toSet(), d.keys)
        for (r in FieldShapes.rows) {
            assertEquals(r.shapesDefault, d[r.shapesKey]); assertEquals(r.shiftDefault, d[r.shiftKey])
            assertEquals(r.posDefault, d[r.posKey]); assertEquals(r.wordsDefault, d[r.wordsKey])
            assertFalse(r.posDefault, "no row learns key positions by default"); assertEquals(r.cls !in setOf(FieldClass.PASSWORD, FieldClass.NO_LEARNING, FieldClass.INCOGNITO, FieldClass.URI, FieldClass.OWN_APP, FieldClass.LOCKED), r.wordsDefault, "words are learned by default exactly where the old gate was open")
        }
    }

    @Test fun theSwitchesAreReadFromThePreferences() {
        val p = prefs()
        for (cls in FieldShapes.rows.map { it.cls }) {
            val r = assertNotNull(FieldShapes.rowOf(cls))
            for (on in listOf(true, false)) {
                p.edit(commit = true) { putBoolean(r.shapesKey, on); putBoolean(r.shiftKey, !on) }
                assertEquals(on, FieldShapes.shapesOn(cls, p), "$cls shapes stored $on")
                assertEquals(!on, FieldShapes.shiftOn(cls, p), "$cls shift stored ${!on}")
            }
        }
        p.edit(commit = true) { putBoolean("vb_shapes_password", true); remove("vb_shift_password") }
        assertTrue(FieldShapes.shapesOn(FieldClass.PASSWORD, p)); assertFalse(FieldShapes.shiftOn(FieldClass.PASSWORD, p), "the other switch and other classes are untouched")
        assertFalse(FieldShapes.shapesOn(FieldClass.EMAIL, p))
        assertTrue(FieldShapes.shapesOn(FieldClass.NORMAL, p) && FieldShapes.shiftOn(FieldClass.NORMAL, p), "an ordinary field always reads on")
    }

    @Test fun flagsForEveryClassAndSwitchCombination() {
        for (cls in FieldClass.values()) for (shapes in listOf(false, true)) for (shift in listOf(false, true)) for (off in listOf(false, true)) {
            val f = KeyPriors.fieldFlags(cls, shapes, shift, off)
            val row = FieldShapes.rowOf(cls) != null
            val m = cls.machinery
            val tag = "$cls shapes=$shapes shift=$shift modeOff=$off"
            assertEquals(!m && row && shapes, f.urlField, "urlField $tag")
            assertEquals(!m && row && shift && !off, f.urlMove, "urlMove $tag")
            assertEquals(!m || shapes, f.classLearned, "classLearned $tag")
            assertEquals(!m || shift, f.classMove, "classMove $tag")
            if (m) { assertFalse(f.urlField || f.urlMove, "the machinery classes never use the address path: $tag") }
        }
        // a password field never gets the machinery, whatever its switches say
        assertFalse(FieldClass.PASSWORD.machinery)
        val f = KeyPriors.fieldFlags(FieldClass.PASSWORD, true, true, false)
        assertTrue(f.urlField && f.urlMove && f.classLearned && f.classMove)
        val g = KeyPriors.fieldFlags(FieldClass.PASSWORD, false, false, false)
        assertFalse(g.urlField || g.urlMove)
        assertTrue(g.classLearned && g.classMove, "off in a class without the machinery needs no class flag: nothing runs there")
    }
}
