// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The compact word set of the run-together rule's second vocabulary: no false negatives, a small share of false positives, a stable file format. */
class BloomSetTest {
    private fun randomWord(r: Random): String = String(CharArray(5 + r.nextInt(9)) { 'a' + r.nextInt(26) })

    @Test fun everyMemberIsFoundAndFewStrangersAre() {
        val r = Random(7)
        val members = HashSet<String>(); while (members.size < 30_000) members += randomWord(r)
        val set = BloomSet.build(members)
        assertTrue(members.all { set.contains(it) }, "no false negatives")
        var fp = 0; var n = 0
        while (n < 50_000) { val w = randomWord(r); if (w in members) continue; n++; if (set.contains(w)) fp++ }
        assertTrue(fp / n.toDouble() < 0.02, "false positives ${fp.toDouble() / n}")
        assertTrue(set.sizeBytes < 45_000, "30,000 words take ${set.sizeBytes} bytes")
    }

    @Test fun theFileRoundTripsAndIgnoresCase() {
        val set = BloomSet.build(listOf("upvote", "dataframe", "Bitcoin"))
        val back = BloomSet.read(set.toBytes())
        assertEquals(3, back.count)
        assertEquals(set.sizeBytes, back.sizeBytes)
        for (w in listOf("upvote", "DATAFRAME", "bitcoin")) assertTrue(back.contains(w), w)
        assertFalse(back.contains("justate"))
    }

    @Test fun nothingLoadedMeansNothingBlocked() {
        SplitVocab.set = null
        assertFalse(SplitVocab.contains("upvote"))
    }
}
