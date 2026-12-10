// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The variants of the gate ([Keep.allowedTouch], [Keep.allowedSamples], [Keep.allowedWords] and their tickets) per state of the open field, and the epoch rule. */
class KeepFieldGateTest {
    @BeforeTest fun open() { Keep.resetForTest() }
    @AfterTest fun close() { Keep.resetForTest() }

    private data class S(val priv: Boolean, val pw: Boolean, val pos: Boolean, val words: Boolean)

    @Test fun everyStateGivesTheDocumentedAnswers() {
        for (priv in listOf(false, true)) for (pw in listOf(false, true)) for (pos in listOf(false, true)) for (words in listOf(false, true)) {
            if (pw && !priv) continue // a password field is always a closed one
            Keep.setField(priv, pw, pos, words)
            val s = S(priv, pw, pos, words)
            assertEquals(!priv, Keep.allowed(), "general $s")
            assertEquals(!priv || pos, Keep.allowedTouch(), "touch $s")
            assertEquals(!priv || (pos && !pw), Keep.allowedSamples(), "samples $s")
            assertEquals(words, Keep.allowedWords(), "words $s")
            assertEquals(priv, Keep.isPrivate()); assertEquals(pw, Keep.isPassword())
        }
    }

    @Test fun setPrivateStillClosesEverythingAndAnOpenGateHasBothOn() {
        Keep.setPrivate(true)
        assertFalse(Keep.allowed()); assertFalse(Keep.allowedTouch()); assertFalse(Keep.allowedSamples()); assertFalse(Keep.allowedWords())
        Keep.setPrivate(true, true)
        assertTrue(Keep.isPassword()); assertFalse(Keep.allowedTouch()); assertFalse(Keep.allowedWords())
        Keep.setPrivate(false)
        assertTrue(Keep.allowed() && Keep.allowedTouch() && Keep.allowedSamples() && Keep.allowedWords())
    }

    @Test fun theEarlyCloseIsFullyClosedEvenIfTheLastFieldHadSwitchesOn() {
        Keep.setField(true, false, true, true)
        assertTrue(Keep.allowedTouch() && Keep.allowedWords())
        Keep.setPrivate(true, true) // the early close of a field that will be private
        assertFalse(Keep.allowedTouch()); assertFalse(Keep.allowedSamples()); assertFalse(Keep.allowedWords())
    }

    @Test fun wordTicketsAreVoidWhenTheStateTupleChanges() {
        Keep.setField(true, false, false, true) // a private class whose words switch is on
        val t = Keep.ticketWords()
        assertTrue(t >= 0 && Keep.allowedWords(t))
        Keep.setField(true, false, false, true)
        assertTrue(Keep.allowedWords(t), "the same state again: the ticket holds")
        Keep.setField(true, false, true, true) // another field: positions changed
        assertFalse(Keep.allowedWords(t), "positions changed: void")
        val t2 = Keep.ticketWords()
        Keep.setField(true, true, true, true) // password changed
        assertFalse(Keep.allowedWords(t2), "password changed: void")
        val t3 = Keep.ticketWords()
        Keep.setField(false, false, true, true) // private changed
        assertFalse(Keep.allowedWords(t3), "private changed: void")
        val t4 = Keep.ticketWords()
        Keep.setField(false, false, true, false) // words changed
        assertFalse(Keep.allowedWords(t4), "words changed: void")
        assertEquals(-1, Keep.ticketWords(), "a ticket taken where words are not learned is -1")
        assertFalse(Keep.allowedWords(-1))
    }

    @Test fun aWordTicketNeverKeepsWhereTheWordsSwitchIsOff() {
        Keep.setField(true, false, false, true)
        val t = Keep.ticketWords()
        Keep.setField(true, false, false, false)
        assertFalse(Keep.allowedWords(t))
    }

    @Test fun theGeneralTicketStillBehavesAsBefore() {
        val before = Keep.ticket()
        assertTrue(Keep.allowed(before))
        Keep.setField(false, false, true, true) // the same open state: nothing changed
        assertTrue(Keep.allowed(before), "an unchanged state keeps the general ticket")
        Keep.setField(true, false, true, true)
        val inside = Keep.ticket()
        assertEquals(-1, inside)
        Keep.setField(false, false, true, true)
        assertFalse(Keep.allowed(inside)); assertFalse(Keep.allowed(before), "a closed field started since")
    }

    @Test fun refusalsAreCounted() {
        Keep.setField(true, true, false, false)
        val n = Keep.refusedCount()
        Keep.allowedTouch(); Keep.allowedSamples(); Keep.allowedWords(); Keep.allowedWords(0)
        assertEquals(n + 4, Keep.refusedCount())
    }
}
