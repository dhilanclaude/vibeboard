// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The words gate across a field change: a ticket taken in one field is void in a field of another class or state, and holds when the same kind of field restarts. */
class KeepWordsGateTest {
    @BeforeTest fun open() { Keep.resetForTest() }
    @AfterTest fun close() { Keep.resetForTest() }

    @Test fun aTicketHoldsWhenTheSameKindOfFieldRestartsEvenThroughTheCollectorsMomentaryClose() {
        Keep.setField(false, false, false, true, FieldClass.EMAIL)
        val t = Keep.ticketWords()
        assertTrue(t >= 0)
        // an app restarts its e-mail field: the collector closes the switches of a class without the machinery, then the runtime sets them again with the same state
        FieldLearn.set(false, false)
        Keep.setField(false, false, false, true, FieldClass.EMAIL)
        assertTrue(Keep.allowedWords(t), "the same kind of field again: an address typed before the restart is still kept")
    }

    @Test fun aTicketIsVoidInAFieldOfAnotherClassWithTheSameSwitches() {
        Keep.setField(false, false, false, true, FieldClass.EMAIL)
        val t = Keep.ticketWords()
        Keep.setField(false, false, false, true, FieldClass.NORMAL)
        assertFalse(Keep.allowedWords(t), "another class: void")
    }

    @Test fun aTicketTakenWhereWordsAreNotLearnedIsNeverGood() {
        Keep.setField(true, false, false, false, FieldClass.INCOGNITO)
        val t = Keep.ticketWords()
        assertEquals(-1, t)
        Keep.setField(true, false, false, true, FieldClass.INCOGNITO)
        assertFalse(Keep.allowedWords(t))
        // and one from a field where they are learned dies when the next field turns them off
        val on = Keep.ticketWords()
        assertTrue(Keep.allowedWords(on))
        Keep.setField(true, false, false, false, FieldClass.INCOGNITO)
        assertFalse(Keep.allowedWords(on))
    }

    @Test fun withNoSettingsTheClassDecides() {
        for ((priv, words) in listOf(false to true, true to false, true to true)) {
            Keep.setField(priv, false, false, words)
            assertEquals(words, Keep.wordsFor(null), "private=$priv words=$words")
        }
    }
}
