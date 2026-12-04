// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The evidence rules of the typing-based settings (phase B): conservative thresholds, no proposal on thin evidence. */
class AutoRulesBTest {
    @Test fun wilsonLowerBoundIsBelowTheShareAndGrowsWithEvidence() {
        assertEquals(0.0, AutoRulesB.wilsonLower(0, 0))
        val small = AutoRulesB.wilsonLower(7, 10); val big = AutoRulesB.wilsonLower(700, 1000)
        assertTrue(small < 0.7 && big < 0.7 && small < big)
        assertTrue(AutoRulesB.wilsonLower(500, 1000) < 0.5)
    }

    @Test fun wilsonUpperBoundIsAboveTheShare() {
        assertEquals(1.0, AutoRulesB.wilsonUpper(0, 0))
        assertTrue(AutoRulesB.wilsonUpper(7, 10) > 0.7 && AutoRulesB.wilsonUpper(700, 1000) > 0.7 && AutoRulesB.wilsonUpper(30, 130) < 0.5)
    }

    @Test fun learnedWeightsNeedEnoughWordsAndAClearAnswer() {
        assertNull(AutoRulesB.proposeLearned(60, 30))                    // 90 words: too few, even at 67 %
        assertEquals(1, AutoRulesB.proposeLearned(80, 40))               // 120 words, 67 %, lower bound above one half
        assertNull(AutoRulesB.proposeLearned(55, 55), "enough words, no clear answer either way: keep looking")
        assertNull(AutoRulesB.proposeLearned(62, 48), "56 %: under the share bar, and not clearly worse either")
        assertEquals(0, AutoRulesB.proposeLearned(20, 130), "the learned weights are clearly not better: keep the standard")
        assertEquals(1, AutoRulesB.proposeLearned(600, 300))
    }

    @Test fun theSpellingChannelIsProposedInTheOtherStateOnlyOnAClearWinAndKeptOnlyOnAClearLoss() {
        assertNull(AutoRulesB.proposeSpell(false, 20, 40))               // 60 words: too few
        assertEquals(1, AutoRulesB.proposeSpell(false, 30, 90))          // off now, on wins clearly
        assertNull(AutoRulesB.proposeSpell(false, 60, 60), "enough labels but no clear win: no decision, keep counting")
        assertEquals(0, AutoRulesB.proposeSpell(false, 100, 30), "the other state is clearly worse: keep off")
        assertEquals(0, AutoRulesB.proposeSpell(true, 30, 90))           // on now, off wins clearly
        assertNull(AutoRulesB.proposeSpell(true, 60, 60))
        assertNull(AutoRulesB.proposeSpell(false, 70, 55), "the setting in effect is a little ahead: not enough to close the window")
        assertEquals(1, AutoRulesB.proposeSpell(true, 100, 30), "on stays on when off is clearly worse")
    }

    @Test fun functionKeyTargetsNeedManyLabeledPressesAClearWinOrAClearLoss() {
        assertNull(AutoRulesB.proposeFn(false, 5, 30))                    // 35 labeled presses: too few
        assertEquals(1, AutoRulesB.proposeFn(false, 4, 56))               // 60, the other setting right in 93 %
        assertNull(AutoRulesB.proposeFn(false, 25, 25), "no clear win and not clearly worse: keep counting")
        assertEquals(0, AutoRulesB.proposeFn(false, 60, 8), "the other setting is clearly worse")
        assertEquals(0, AutoRulesB.proposeFn(true, 3, 57))                // on now, off wins clearly
        assertNull(AutoRulesB.proposeFn(true, 40, 40))
        assertNull(AutoRulesB.proposeFn(false, 30, 32), "a small edge for the other one is not enough")
        assertNull(AutoRulesB.proposeFn(false, 22, 18), "a split on thin labels: no decision")
    }

    @Test fun aDuelNeedsTheMinimumAndAClearAnswer() {
        assertNull(AutoRulesB.proposeDuel(false, 5, 40, 60, 0.6))
        assertEquals(1, AutoRulesB.proposeDuel(false, 6, 74, 60, 0.6))
        assertNull(AutoRulesB.proposeDuel(false, 35, 33, 60, 0.6))
        assertEquals(0, AutoRulesB.proposeDuel(false, 90, 20, 60, 0.6))
        assertEquals(0, AutoRulesB.proposeDuel(true, 6, 74, 60, 0.6))
    }
}
