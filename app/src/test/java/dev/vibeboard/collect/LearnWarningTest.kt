// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.content.Context
import androidx.core.content.edit
import dev.vibeboard.engine.FieldShapes
import helium314.keyboard.latin.R
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The strong warning of "Key shapes by field type": only turning ON "Learn words here" in the password, private and incognito rows asks; Cancel leaves the switch as it was. */
@RunWith(RobolectricTestRunner::class)
class LearnWarningTest {
    private fun prefs() = RuntimeEnvironment.getApplication().getSharedPreferences("learnwarning", Context.MODE_PRIVATE).also { it.edit(commit = true) { clear() } }
    private val asks = setOf(FieldShapes.Row.PASSWORD, FieldShapes.Row.PRIVATE, FieldShapes.Row.INCOGNITO)

    @Test fun onlyTurningWordsOnInThePasswordPrivateAndIncognitoRowsAsks() {
        for (row in FieldShapes.rows) for (kind in FieldLearn.Kind.values()) for (on in listOf(false, true)) {
            val want = on && kind == FieldLearn.Kind.WORDS && row in asks
            assertEquals(want, FieldLearn.needsWarning(row, kind, on), "$row $kind turningOn=$on")
        }
    }

    @Test fun turningOffNeverAsksAndNoOtherSwitchAsks() {
        for (row in FieldShapes.rows) {
            assertFalse(FieldLearn.needsWarning(row, FieldLearn.Kind.WORDS, false), "$row off")
            assertFalse(FieldLearn.needsWarning(row, FieldLearn.Kind.POSITIONS, true), "$row positions on")
            assertFalse(FieldLearn.needsWarning(row, FieldLearn.Kind.POSITIONS, false), "$row positions off")
        }
        for (row in listOf(FieldShapes.Row.EMAIL, FieldShapes.Row.WEB, FieldShapes.Row.OWN_APP, FieldShapes.Row.UNKNOWN, FieldShapes.Row.LOCKED))
            assertFalse(FieldLearn.needsWarning(row, FieldLearn.Kind.WORDS, true), "$row words on: no dialog")
    }

    @Test fun cancelLeavesTheSwitchAndOnlyTheConfirmButtonChangesIt() {
        for (row in asks) {
            val p = prefs()
            assertFalse(FieldLearn.change(p, row, FieldLearn.Kind.WORDS, true, confirmed = false), "$row: cancel writes nothing")
            assertFalse(p.contains(row.wordsKey), "$row: still the default")
            assertFalse(p.getBoolean(row.wordsKey, row.wordsDefault))
            assertTrue(FieldLearn.change(p, row, FieldLearn.Kind.WORDS, true, confirmed = true), "$row: confirm writes")
            assertTrue(FieldLearn.on(row.cls, FieldLearn.Kind.WORDS, p), "$row: on after confirm")
            assertTrue(FieldLearn.change(p, row, FieldLearn.Kind.WORDS, false, confirmed = false), "$row: turning off never asks")
            assertFalse(FieldLearn.on(row.cls, FieldLearn.Kind.WORDS, p))
        }
    }

    @Test fun otherSwitchesChangeWithoutAConfirmationAndOnlyTheirOwnKey() {
        val p = prefs()
        assertTrue(FieldLearn.change(p, FieldShapes.Row.PASSWORD, FieldLearn.Kind.POSITIONS, true, confirmed = false))
        assertTrue(FieldLearn.on(FieldClass.PASSWORD, FieldLearn.Kind.POSITIONS, p))
        assertFalse(FieldLearn.on(FieldClass.PASSWORD, FieldLearn.Kind.WORDS, p), "the words switch of the same row did not move")
        assertTrue(FieldLearn.change(p, FieldShapes.Row.EMAIL, FieldLearn.Kind.WORDS, false, confirmed = false))
        assertFalse(FieldLearn.on(FieldClass.EMAIL, FieldLearn.Kind.WORDS, p))
        assertTrue(FieldLearn.on(FieldClass.UNKNOWN, FieldLearn.Kind.WORDS, p), "no other row moved (its default stays on)")
    }

    @Test fun theDialogTextIsInTheResources() {
        val ctx = RuntimeEnvironment.getApplication()
        val text = ctx.getString(R.string.vb_fs_warn_text)
        for (needle in listOf("suggestions in other fields", "list of learned words", "backups and exports"))
            assertTrue(needle in text, "the warning says: $needle")
        assertTrue(ctx.getString(R.string.vb_fs_warn_cancel).isNotBlank() && ctx.getString(R.string.vb_fs_warn_confirm).isNotBlank() && ctx.getString(R.string.vb_fs_warn_title).isNotBlank())
        assertTrue(ctx.getString(R.string.vb_fs_learn_pos_password_summary).contains("aggregate statistics"), "the password positions note")
    }
}
