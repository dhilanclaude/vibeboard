// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A clip first seen in a private field is not recorded when the keyboard restarts and reads the clipboard (nothing is kept from private fields). Synthetic stamps only. */
class PrivateClipMarkTest {

    @Test fun aClipSeenInAPrivateFieldLeavesItsStampAndNothingElse() {
        assertEquals(1234L, PrivateClipMark.toKeep(mayRecord = false, stamp = 1234L))
        assertNull(PrivateClipMark.toKeep(mayRecord = true, stamp = 1234L))
        assertNull(PrivateClipMark.toKeep(mayRecord = false, stamp = 0L), "a clip without a stamp leaves no mark")
    }

    @Test fun thatClipIsNotRecordedAtTheNextStart() {
        val kept = PrivateClipMark.toKeep(false, 1234L)!!
        assertFalse(PrivateClipMark.mayRecord(1234L, kept, atStart = true))
    }

    @Test fun anotherClipIsRecordedAtStartAsToday() {
        assertTrue(PrivateClipMark.mayRecord(5678L, 1234L, atStart = true))
        assertTrue(PrivateClipMark.mayRecord(5678L, 0L, atStart = true), "no mark at all")
    }

    @Test fun aNewCopyIsRecordedWheneverItIsSeen() {
        assertTrue(PrivateClipMark.mayRecord(5678L, 1234L, atStart = false))
        assertTrue(PrivateClipMark.mayRecord(0L, 1234L, atStart = false), "a system without clip stamps: a change event is a new copy")
    }

    @Test fun withoutAStampTheClipAtStartIsNotRecordedBecauseItsFieldCannotBeTold() {
        assertFalse(PrivateClipMark.mayRecord(0L, 0L, atStart = true))
    }

    @Test fun theSameStampIsNeverRecordedWhereverItIsSeen() {
        assertFalse(PrivateClipMark.mayRecord(1234L, 1234L, atStart = false))
    }

    @Test fun theSequencePrivateCopyThenRestartThenOrdinaryCopyThenRestart() {
        var kept = 0L
        fun see(mayRecord: Boolean, stamp: Long) { PrivateClipMark.toKeep(mayRecord, stamp)?.let { kept = it } }
        see(false, 100L)                                                       // copied in a private field
        assertFalse(PrivateClipMark.mayRecord(100L, kept, atStart = true))     // restart: skipped
        assertTrue(PrivateClipMark.mayRecord(200L, kept, atStart = false))     // an ordinary copy is recorded
        see(true, 200L)
        assertTrue(PrivateClipMark.mayRecord(200L, kept, atStart = true))      // and after another restart it is still recorded (as today)
    }
}
