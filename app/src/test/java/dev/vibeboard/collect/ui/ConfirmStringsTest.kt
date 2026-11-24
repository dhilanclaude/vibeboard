// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect.ui

import helium314.keyboard.latin.R
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertTrue

/** The sentences of the confirmation dialogs of the destructive buttons (learned capitals, last hour / day, learned corrections): they say what is lost and carry the counts. */
@RunWith(RobolectricTestRunner::class)
class ConfirmStringsTest {
    private val ctx = RuntimeEnvironment.getApplication()

    @Test fun everyDestructiveDialogSaysWhatIsLostAndThatItCannotBeUndone() {
        val all = listOf(
            ctx.getString(R.string.vb_data_caps_forget_confirm, 17),
            ctx.getString(R.string.vb_personal_forget_hour_confirm),
            ctx.getString(R.string.vb_personal_forget_day_confirm),
            ctx.getString(R.string.vb_learned_corrections_forget_all_confirm, 4, 2, 1),
            ctx.getString(R.string.vb_learned_corrections_forget_one_confirm, "teh → the"),
        )
        for (s in all) assertTrue("cannot be undone" in s, s)
        assertTrue("17" in all[0]); assertTrue("4" in all[3] && "2" in all[3] && "1" in all[3]); assertTrue("teh → the" in all[4])
        assertTrue("without asking" in ctx.getString(R.string.vb_debug_editor_trace_clear_summary))
    }
}
