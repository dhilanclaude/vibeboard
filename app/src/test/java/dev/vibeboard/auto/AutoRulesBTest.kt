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

    @Test fun learnedWeightsNeedEnoughWordsAndAClearWin() {
        assertNull(AutoRulesB.proposeLearned(60, 30))                    // 90 words: too few, even at 67 %
        assertEquals(1, AutoRulesB.proposeLearned(80, 40))               // 120 words, 67 %, lower bound above one half
        assertEquals(0, AutoRulesB.proposeLearned(55, 55))               // enough words, no win: keep the standard
        assertEquals(0, AutoRulesB.proposeLearned(62, 48))               // 56 %: under the share bar
        assertEquals(1, AutoRulesB.proposeLearned(600, 300))
    }

    @Test fun theSpellingChannelIsProposedInTheOtherStateOnlyOnAClearWin() {
        assertNull(AutoRulesB.proposeSpell(false, 20, 40))               // 60 words: too few
        assertEquals(1, AutoRulesB.proposeSpell(false, 30, 90))          // off now, on wins clearly
        assertEquals(0, AutoRulesB.proposeSpell(false, 60, 60))          // no clear win: stays off
        assertEquals(0, AutoRulesB.proposeSpell(true, 30, 90))           // on now, off wins clearly
        assertEquals(1, AutoRulesB.proposeSpell(true, 60, 60))
        assertEquals(0, AutoRulesB.proposeSpell(false, 70, 55))          // the setting in effect is ahead: stays
    }

    @Test fun functionKeyTargetsNeedManyLabeledPressesAndAClearWin() {
        assertNull(AutoRulesB.proposeFn(false, 5, 30))                    // 35 labeled presses: too few
        assertEquals(1, AutoRulesB.proposeFn(false, 4, 56))               // 60, the other setting right in 93 %
        assertEquals(0, AutoRulesB.proposeFn(false, 25, 25))              // no clear win: stays off
        assertEquals(0, AutoRulesB.proposeFn(true, 3, 57))                // on now, off wins clearly
        assertEquals(1, AutoRulesB.proposeFn(true, 40, 40))               // on stays on
        assertEquals(0, AutoRulesB.proposeFn(false, 30, 32))              // a small edge for the other one is not enough (lower bound under 0.6)
    }
}
