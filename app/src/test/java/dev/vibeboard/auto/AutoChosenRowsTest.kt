// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import android.content.Context
import dev.vibeboard.llm.LlmAuto
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** "Your changes", group "Chosen by the keyboard": what AutoSettings.chosenRows lists and what "Keep as my setting" (keepOne) stores. */
@RunWith(RobolectricTestRunner::class)
class AutoChosenRowsTest {
    private lateinit var prefs: android.content.SharedPreferences
    private val ctx: Context get() = RuntimeEnvironment.getApplication()

    @Before fun fresh() {
        prefs = ctx.getSharedPreferences("vb_auto_chosen_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        AutoSettings.resetForTest()
        AutoSettings.refresh(prefs)
        LlmAuto.preset = -1; LlmAuto.wait = -1
    }

    private fun decideWait(value: Int) {
        val f = AutoSettings::class.java.getDeclaredField("states"); f.isAccessible = true
        @Suppress("UNCHECKED_CAST") val st = f.get(AutoSettings) as Array<AutoRules.ChooserState>
        st[AutoSettings.C_WAIT] = AutoRules.ChooserState(AutoRules.DECIDED, value, 100, changes = 1)
    }

    private fun chosenKeys() = AutoSettings.chosenRows(prefs).map { it.key }

    @Test fun nothingChosenMeansNothingListed() = assertEquals(emptyList(), chosenKeys())

    @Test fun aChoiceThatDiffersFromTheDefaultIsListedWithTheValueInEffectAndViewingStoresNothing() {
        decideWait(100)
        assertEquals(listOf(AutoSettings.K_WAIT), chosenKeys())
        assertEquals(100, AutoSettings.chosenRows(prefs).first().value)
        assertTrue(prefs.all.keys.none { it == AutoSettings.K_WAIT }, "the value is not stored by looking")
        val before = prefs.all.keys.toSet()
        chosenKeys(); chosenKeys()
        assertEquals(before, prefs.all.keys.toSet(), "nothing new is stored by viewing")
    }

    @Test fun aChoiceEqualToTheDefaultIsNotListed() { decideWait(80); assertEquals(emptyList(), chosenKeys()) }

    @Test fun aSettingThePersonSetIsNotListedAndNeitherIsAnythingWithTheSwitchOff() {
        decideWait(100)
        prefs.edit().putInt(AutoSettings.K_WAIT, 120).commit()
        assertEquals(emptyList(), chosenKeys(), "stored = the person's own")
        prefs.edit().remove(AutoSettings.K_WAIT).putBoolean(AutoSettings.PREF_ON, false).commit(); AutoSettings.refresh(prefs)
        assertEquals(emptyList(), chosenKeys(), "switch off: nothing the keyboard chose acts")
    }

    @Test fun keepAsMySettingStoresTheValueAsTheirOwnAndTakesItOutOfAutomatic() {
        decideWait(100)
        assertTrue(AutoSettings.keepOne(ctx, prefs, AutoSettings.K_WAIT))
        assertEquals(100, prefs.getInt(AutoSettings.K_WAIT, -1))
        assertEquals(1, AutoSettings.rows(prefs).first { it.key == AutoSettings.K_WAIT }.state, "now manual")
        assertEquals(emptyList(), chosenKeys())
        assertFalse(AutoSettings.keepOne(ctx, prefs, AutoSettings.K_WAIT), "nothing left to keep")
    }
}
