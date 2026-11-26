// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.Context
import helium314.keyboard.settings.SettingsContainer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The "last load of the model did not finish" row is a search result only while the load guard is really set. */
@RunWith(RobolectricTestRunner::class)
class VbSearchStateRowTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @AfterTest fun reset() { VbSearch.showStateRowsForTest = false }

    @Test fun onlyTheStateRowHasAConditionAndItIsFalseWithoutAGuard() {
        val withCondition = VbSearch.entries.filter { it.appliesWhen != null }
        assertEquals(listOf("vb_llm_interrupted"), withCondition.map { it.key })
        assertEquals(false, withCondition.single().appliesWhen!!.invoke(context), "no model, no guard: the row does not apply")
    }

    @Test fun theSearchLeavesTheRowOutUntilItAppliesAndKeepsEveryOtherEntry() {
        val container = SettingsContainer(context)
        assertTrue("vb_llm_interrupted" in container.keys, "the entry exists (the screen test needs it)")
        assertTrue("vb_llm_interrupted" !in container.filter("last load of the model").map { it.key })
        assertTrue("vb_llm_interrupted" !in container.filter("retry load").map { it.key })
        assertTrue("vb_llm_idle" !in container.filter("xyz").map { it.key })
        assertTrue(LlmPrefsKey in container.filter("unload the model when idle").map { it.key }, "the idle-unload setting is found")
        VbSearch.showStateRowsForTest = true
        assertTrue("vb_llm_interrupted" in container.filter("last load of the model").map { it.key }, "when the guard applies it is a result")
    }

    private val LlmPrefsKey = dev.vibeboard.llm.LlmPrefs.IDLE_UNLOAD
}
