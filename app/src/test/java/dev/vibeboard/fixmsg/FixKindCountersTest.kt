// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.fixmsg

import dev.vibeboard.collect.ShareAllowlist
import dev.vibeboard.engine.fixmsg.FixKinds
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The counters of applied and undone changes by kind: every kind has both names, on the share allowlist, and a count writes a number only. */
class FixKindCountersTest {
    @AfterTest fun tearDown() { FixCounters.sink = { n, by -> try { dev.vibeboard.collect.VbCollect.countOnly(n, by) } catch (_: Throwable) {} } }

    @Test fun everyKindHasAnAppliedAndAnUndoneCounterOnTheAllowlist() {
        for (k in FixKinds.ALL) for (p in listOf("fixmsg.applied.", "fixmsg.undone.")) {
            assertTrue(p + k in FixCounters.COUNTER_NAMES, "missing $p$k")
            assertTrue(ShareAllowlist.counterAllowed(p + k), "not on the allowlist: $p$k")
        }
        assertTrue(!ShareAllowlist.counterAllowed("fixmsg.applied.recieve"), "a counter named after a word is refused")
    }

    @Test fun applyingAndUndoingAreCountedByKindInTheSource() {
        val f = listOf("src/main/java", "app/src/main/java").map { java.io.File(it, "dev/vibeboard/fixmsg/FixMessage.kt") }.first { it.isFile }.readText()
        assertTrue(f.contains("countKind(\"fixmsg.applied.\", k)"), "applied changes are counted by kind")
        assertTrue(f.contains("countKind(\"fixmsg.undone.\", kinds[id]"), "undone changes are counted by kind")
    }

    @Test fun aCountWritesTheKindNameAndTheNumberOnly() {
        val seen = ArrayList<Pair<String, Long>>()
        FixCounters.sink = { n, by -> seen.add(n to by) }
        FixCounters.countKind("fixmsg.applied.", FixKinds.CAPS)
        FixCounters.countKind("fixmsg.undone.", FixKinds.TAUGHT)
        assertEquals(listOf("fixmsg.applied.caps" to 1L, "fixmsg.undone.taught" to 1L), seen)
    }
}
