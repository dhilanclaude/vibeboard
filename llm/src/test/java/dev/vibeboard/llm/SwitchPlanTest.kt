// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Turned on, undo, user touched": what an imported model switches on and how it is taken back. */
class SwitchPlanTest {
    private class MemStore : SwitchStore {
        val m = HashMap<String, Any>()
        override fun has(key: String) = key in m
        override fun get(key: String, default: Boolean) = m[key] as? Boolean ?: default
        override fun put(key: String, value: Boolean) { m[key] = value }
        override fun remove(key: String) { m.remove(key) }
        override fun getText(key: String) = m[key] as? String
        override fun putText(key: String, value: String) { m[key] = value }
    }

    private val decoder = TurnOnEntry("dec", true, false)
    private val everyWord = TurnOnEntry("ask", true, true)   // already on by the app's default
    private val keys = TurnOnEntry("keys", true, false)
    private val table = listOf(decoder, everyWord, keys)

    private fun states(r: List<TurnOnResult>) = r.map { it.state }

    @Test fun anImportTurnsOnWhatIsOffAndLeavesWhatIsAlreadyOn() {
        val s = MemStore()
        val r = SwitchPlan.turnOn(s, table)
        assertEquals(listOf(TurnOnState.TURNED_ON, TurnOnState.ALREADY, TurnOnState.TURNED_ON), states(r))
        assertEquals(listOf(true, false, true), r.map { it.newly })
        assertTrue(s.get("dec", false) && s.get("keys", false)); assertFalse(s.has("ask"), "a switch that already has the value is not written")
    }

    @Test fun aSwitchTheUserTouchedIsNeverChanged() {
        val s = MemStore()
        s.put("dec", false)   // the user turned it off explicitly (it is not what this logic wrote)
        s.put("ask", false)
        val r = SwitchPlan.turnOn(s, table)
        assertEquals(listOf(TurnOnState.USER_CHOICE, TurnOnState.USER_CHOICE, TurnOnState.TURNED_ON), states(r))
        assertFalse(s.get("dec", true)); assertFalse(s.get("ask", true)); assertTrue(s.get("keys", false))
        assertTrue(SwitchPlan.userTouched(s, "dec")); assertFalse(SwitchPlan.userTouched(s, "keys"), "what we wrote is not the user's")
    }

    @Test fun aSecondImportChangesNothingAndReportsNothingNew() {
        val s = MemStore()
        SwitchPlan.turnOn(s, table)
        val again = SwitchPlan.turnOn(s, table)
        assertTrue(again.none { it.newly }); assertEquals(TurnOnState.TURNED_ON, again[0].state)
    }

    @Test fun changingAnAppliedSwitchByHandMakesItTheUsers() {
        val s = MemStore()
        SwitchPlan.turnOn(s, table)
        s.put("dec", false)   // the user switches the decoder off in the settings
        assertTrue(SwitchPlan.userTouched(s, "dec"))
        val r = SwitchPlan.turnOn(s, table)
        assertEquals(TurnOnState.USER_CHOICE, r[0].state); assertFalse(s.get("dec", true))
    }

    @Test fun undoReturnsToBeforeAndAnotherImportDoesNotTurnItOnAgain() {
        val s = MemStore()
        SwitchPlan.turnOn(s, table)
        SwitchPlan.undo(s, table)
        assertFalse(s.has("dec") || s.has("keys")); assertNull(s.getText(SwitchPlan.APPLIED))
        val r = SwitchPlan.turnOn(s, table)
        assertEquals(TurnOnState.USER_CHOICE, r[0].state); assertEquals(TurnOnState.USER_CHOICE, r[2].state)
        assertFalse(s.get("dec", false))
    }

    @Test fun undoKeepsAValueTheUserSetAfterwards() {
        val s = MemStore()
        SwitchPlan.turnOn(s, table)
        s.put("keys", false)   // the user turned this one off, then pressed undo on the rest
        SwitchPlan.undo(s, table)
        assertFalse(s.get("keys", true), "the user's value stays"); assertFalse(s.has("dec"))
    }

    @Test fun removingTheModelReturnsWhatWasTurnedOnAndKeepsTheUsersChoices() {
        val s = MemStore()
        s.put("keys", false)   // the user's own earlier choice
        SwitchPlan.turnOn(s, table)
        assertTrue(s.get("dec", false))
        SwitchPlan.onModelRemoved(s, table)
        assertFalse(s.has("dec"), "back to no-model behavior"); assertFalse(s.get("keys", true), "the user's choice stays")
        // a new model turns it on again (removal is not a refusal)
        val r = SwitchPlan.turnOn(s, table)
        assertEquals(TurnOnState.TURNED_ON, r[0].state); assertTrue(r[0].newly); assertEquals(TurnOnState.USER_CHOICE, r[2].state)
    }

    @Test fun aValueTheUserChangedAfterTheImportSurvivesRemovalOfTheModel() {
        val s = MemStore()
        SwitchPlan.turnOn(s, table)
        s.put("dec", false)
        SwitchPlan.onModelRemoved(s, table)
        assertTrue(s.has("dec") && !s.get("dec", true)); assertFalse(s.has("keys"))
    }

    @Test fun damagedStoredTextIsIgnored() {
        val s = MemStore()
        s.putText(SwitchPlan.APPLIED, "garbage;=;x=")
        s.putText(SwitchPlan.DECLINED, ";;")
        assertEquals(TurnOnState.TURNED_ON, SwitchPlan.turnOn(s, table)[0].state)
    }
}
