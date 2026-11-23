// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The in-memory previous-message context: what is kept, for how long, and when it is dropped. All text synthetic. */
class MessageMemoryTest {
    private val f = "chat.app|7|1"

    @Test fun aSentMessageIsTheNextMessagesContextEndingInALineBreak() {
        val m = MessageMemory()
        m.startField(f)
        assertEquals("", m.prefix(f, 0))
        m.sent(f, "see you at noon", 1_000)
        assertEquals("see you at noon\n", m.prefix(f, 2_000), "no period added, no joining into one sentence: a line break")
        m.sent(f, "  bring the map ", 3_000)
        assertEquals("see you at noon\nbring the map\n", m.prefix(f, 4_000))
        m.sent(f, "and snacks", 5_000)
        assertEquals("bring the map\nand snacks\n", m.prefix(f, 6_000), "the last two")
        assertEquals("and snacks", m.last(f, 6_000))
        assertEquals("BRING THE MAP\nAND SNACKS\n", m.prefix(f, 6_000) { it.uppercase() }, "each message in the model's form")
    }

    @Test fun nothingWithoutWordsAndLongMessagesKeepTheirEnd() {
        val m = MessageMemory(maxChars = 10)
        m.startField(f)
        m.sent(f, " :) ", 0)
        m.sent(f, null, 0)
        assertEquals("", m.prefix(f, 1))
        m.sent(f, "one two three four", 2)
        assertEquals("three four\n", m.prefix(f, 3))
    }

    @Test fun droppedAfterFiveMinutesWithoutUseAndRenewedByUse() {
        val m = MessageMemory()
        m.startField(f)
        m.sent(f, "see you at noon", 0)
        assertEquals("see you at noon\n", m.prefix(f, 4 * 60_000L))   // typing resumed after four minutes: used, and the clock starts again
        assertEquals("see you at noon\n", m.prefix(f, 8 * 60_000L))
        assertEquals("", m.prefix(f, 13 * 60_000L + 1), "more than five minutes since the last use")
        m.sent(f, "later", 20 * 60_000L)
        assertEquals("later\n", m.prefix(f, 20 * 60_000L + 5), "an expired message is not brought back by a new one")
        assertNull(m.last(f, 26 * 60_000L))
    }

    @Test fun droppedOnAnotherFieldOrAppAPrivateFieldOrAClear() {
        val m = MessageMemory()
        m.startField(f); m.sent(f, "see you at noon", 0)
        m.startField(f)                       // the same field again (a restart): kept
        assertEquals(1, m.size)
        m.startField("chat.app|8|1")          // another field of the same app
        assertEquals(0, m.size)
        assertEquals("", m.prefix(f, 1))
        m.startField(f); m.sent(f, "see you at noon", 0)
        m.startField("other.app|7|1")         // another app
        assertEquals(0, m.size)
        m.startField(f); m.sent(f, "see you at noon", 0)
        m.startField(null)                    // a private field (password, incognito, no learning, ...): nothing is kept, nothing is used
        assertEquals(0, m.size)
        m.sent(null, "secret", 1)
        assertEquals(0, m.size)
        assertEquals("", m.prefix(null, 2))
        m.startField(f); m.sent(f, "see you at noon", 0)
        m.clear()                             // the screen turned off, the switch was turned off
        assertEquals("", m.prefix(f, 1))
        // a send reported for another field than the current one keeps nothing
        m.startField(f); m.sent("chat.app|9|1", "elsewhere", 0)
        assertEquals(0, m.size)
    }
}
