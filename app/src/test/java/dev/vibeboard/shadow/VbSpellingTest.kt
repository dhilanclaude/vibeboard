// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.collect.CommitKind
import dev.vibeboard.collect.DecoderCandidate
import dev.vibeboard.collect.DecoderEvent
import dev.vibeboard.collect.SPELLING_REPAIRED
import dev.vibeboard.collect.SPELLING_REPAIRED_BY
import dev.vibeboard.collect.SPELLING_RESTORED
import dev.vibeboard.collect.SPELLING_RESTORED_BY
import dev.vibeboard.collect.SPELLING_FIXED_LATER
import dev.vibeboard.collect.SPELLING_FIXED_LATER_BY
import dev.vibeboard.collect.TuningOutcome
import dev.vibeboard.collect.spellingCounters
import dev.vibeboard.engine.decode.SpellingChannel
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/** The spelling channel's setting and counters (docs/engine-decoder.md, section "Spelling mistakes as edits of the channel"). */
class VbSpellingTest {
    @AfterTest fun reset() { LiveDecoder.spellingChannel = LiveDecoder.DEFAULT_SPELLING_CHANNEL }

    private fun live(spell: String?) = DecoderEvent(0.2f, 1, false, 8, false, listOf(DecoderCandidate(-3f, -9f, 8, 1, true)), live = true).also { it.spellEdit = spell }
    private val kept = TuningOutcome(0, CommitKind.SPACE, true)
    private val undone = TuningOutcome(0, CommitKind.SPACE, true, undone = true)
    private val fixedLater = TuningOutcome(0, CommitKind.SPACE, true, fixedLater = true)

    @Test fun aCommittedSpellingRepairIsCountedByItsKindAndItsRestore() {
        assertEquals(listOf(SPELLING_REPAIRED, SPELLING_REPAIRED_BY + "s"), spellingCounters("definately", "definitely", live("s"), kept))
        assertEquals(listOf(SPELLING_REPAIRED, SPELLING_REPAIRED_BY + "x", SPELLING_RESTORED, SPELLING_RESTORED_BY + "x"), spellingCounters("tommorow", "tomorrow", live("xo"), undone))
        assertEquals(listOf(SPELLING_REPAIRED, SPELLING_REPAIRED_BY + "w", SPELLING_FIXED_LATER, SPELLING_FIXED_LATER_BY + "w"), spellingCounters("wrold", "world", live("w"), fixedLater))
        assertEquals(emptyList(), spellingCounters("tommorow", "tomorrow", live(null), kept), "no spelling edit: a thumb slip")
        assertEquals(emptyList(), spellingCounters("tommorow", "Tommorow", live("x"), kept), "the typed string committed (case only)")
        assertEquals(emptyList(), spellingCounters("tommorow", "tomorrow",
            DecoderEvent(0.2f, 1, false, 8, false, emptyList()).also { it.spellEdit = "x" }, kept), "the decoder did not decide")
        assertEquals(emptyList(), spellingCounters(null, "tomorrow", live("x"), kept))
    }

    @Test fun theSettingChoosesTheChannelEveryDecoderUses() {
        LiveDecoder.spellingChannel = true
        assertSame(SpellingChannel.DEFAULT, LiveDecoder.channelNow())
        LiveDecoder.spellingChannel = false
        assertNull(LiveDecoder.channelNow(), "off: the flat spelling model as before")
    }
}
