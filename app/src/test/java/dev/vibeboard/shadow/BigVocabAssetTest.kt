// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.engine.decode.BloomSet
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The shipped second vocabulary of the run-together rule (assets/bigvocab-en.bin, docs section "A second, large dictionary for the run-together rule"): it loads, it is small, it knows the
 * compounds, brands and jargon the rule must not split, it does not know the run-together mistakes the rule must repair, and its notice names its sources.
 */
class BigVocabAssetTest {
    private val set = BloomSet.read(File("src/main/assets/bigvocab-en.bin").readBytes())

    @Test fun itIsSmallAndHoldsAboutTwoHundredThirtyThousandJoinedStrings() {
        assertTrue(set.sizeBytes < 330_000, "${set.sizeBytes} bytes")
        assertTrue(set.count in 150_000..400_000, "${set.count} words")
    }

    @Test fun itKnowsWordsTheLexiconLacks() {
        for (w in listOf("upvote", "downvoted", "dataframe", "bitcoin", "doordash", "playthrough", "offseason", "blockchain")) assertTrue(set.contains(w), w)
    }

    @Test fun itDoesNotKnowTheMistakesTheRuleRepairs() {
        // a Bloom filter may take a stranger for a member (1 %): these particular strings are checked, not a rate
        for (w in listOf("justate", "ranover", "gotup", "wentto", "wasvery", "hopeyou", "areready", "meknow")) assertFalse(set.contains(w), w)
    }

    @Test fun theNoticeNamesTheSources() {
        val notice = File("src/main/assets/bigvocab-en.NOTICE.txt").readText()
        for (s in listOf("Wikipedia", "Wiktionary", "CC BY-SA", "Creative Commons Attribution-ShareAlike 4.0")) assertTrue(s in notice, s)
    }
}
