// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.fixmsg

import dev.vibeboard.typing.LearnedCorrections
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** "Fix this message" honors the pairs the user blocked on the review screen. */
class FixBlockedPairsAppTest {
    @AfterTest fun tearDown() { LearnedCorrections.resetForTest() }

    @Test fun blockedPairsOfTheReviewScreenAreHonored() {
        LearnedCorrections.resetForTest()
        assertFalse(FixMessage.isBlocked("recieve", "receive"))
        LearnedCorrections.model.block("recieve", "receive")
        assertTrue(FixMessage.isBlocked("recieve", "receive"))
        assertTrue(FixMessage.isBlocked("Recieve", "Receive"))     // capitals do not matter
        assertFalse(FixMessage.isBlocked("recieve", "relieve"))    // another word for the same typed one is still allowed
        assertFalse(FixMessage.isBlocked("teh", "receive"))
    }
}
