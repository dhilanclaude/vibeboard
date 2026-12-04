// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import dev.vibeboard.auto.AutoRules.ChooserState
import dev.vibeboard.auto.AutoRules.Evidence
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Simulations of the evidence rules (the first rules flapped under noise), now on the real rules with their fixes: random draws from the measured distributions through
 * the same pooling, [AutoRules.decide], proposals and rest that the app uses. They assert the flapping is gone: a wait that is right at 80 ms stays at 80, the shadow rate does not swap near its old
 * boundary, and two identical thread arrangements almost never produce a winner while a clearly better one wins.
 */
class AutoRulesSimTest {
    /** four synthetic phones: cumulative in-time shares at 60, 80, 100 and 120 ms (the rest never in time; on some a tenth of the answers never arrive) */
    private val scenarios = mapOf(
        "W1" to doubleArrayOf(.87, .875, .88, .88), "W2" to doubleArrayOf(.89, .90, .90, .90),
        "W3" to doubleArrayOf(.955, .965, .97, .975), "ALL" to doubleArrayOf(.90, .905, .907, .908),
    )
    private val wordsPerWindow = 350L   // 300 asked decisions are about 350 words

    /** 30,000 words (two weeks at the heavy rate): the number of changes of the wait, as the app's evaluation makes them */
    private fun waitChanges(s: DoubleArray, seed: Long, start: Int = 80): Int {
        val r = Random(seed)
        val lag = IntArray(AutoRules.LAG_BOUNDS.size + 1); var never = 0; var asked = 0
        var st = ChooserState(); var words = 0L; var changes = 0
        while (words < 30_000) {
            for (k in 0 until 300) {
                val u = r.nextDouble()
                when { u < s[0] -> lag[if (r.nextDouble() < .85) 0 else 3]++; u < s[1] -> lag[4]++; u < s[2] -> lag[5]++; u < s[3] -> lag[6]++; else -> never++ }
                asked++
            }
            words += wordsPerWindow
            if (asked >= AutoRules.WAIT_MIN_ASKED) {
                val cur = st.effective(start)
                val o = AutoRules.decide(st, Evidence(AutoRules.proposeWait(lag, never, cur)), start, words)
                st = o.state; if (o.changedTo != null) changes++
                AutoRules.halve(lag); never /= 2; asked /= 2
            }
        }
        return changes
    }

    @Test fun theWaitDoesNotFlapOnFourSyntheticPhones() {
        for ((name, s) in scenarios) {
            var twoOrMore = 0; var any = 0; val runs = 400
            for (i in 0 until runs) { val c = waitChanges(s, 1000L + i); if (c >= 2) twoOrMore++; if (c >= 1) any++ }
            println("sim wait $name: runs with a change ${100.0 * any / runs} %, with two or more ${100.0 * twoOrMore / runs} %")
            assertTrue(twoOrMore * 100.0 / runs <= 2.0, "$name: flapping in ${100.0 * twoOrMore / runs} % of the runs")
            assertTrue(any * 100.0 / runs <= 8.0, "$name: a change in ${100.0 * any / runs} % of the runs")
        }
    }

    private fun sampleChanges(share: Double, seed: Long, startSlow: Boolean): Int {
        val r = Random(seed)
        var inTime = 0; var asked = 0; var st = if (startSlow) ChooserState(AutoRules.DECIDED, AutoRules.SAMPLE_SLOW, 0, changes = 1) else ChooserState()
        var words = 0L; var changes = 0
        while (words < 30_000) {
            for (k in 0 until 300) { asked++; if (r.nextDouble() < share) inTime++ }
            words += wordsPerWindow
            if (asked >= AutoRules.WAIT_MIN_ASKED) {
                val cur = st.effective(AutoRules.SAMPLE_DEFAULT)
                val o = AutoRules.decide(st, Evidence(AutoRules.proposeSample(inTime, asked, cur)), AutoRules.SAMPLE_DEFAULT, words)
                st = o.state; if (o.changedTo != null) changes++
                inTime /= 2; asked /= 2
            }
        }
        return changes
    }

    @Test fun theShadowRateDoesNotSwapNearTheOldBoundary() {
        val runs = 300
        // two regimes: about 90 % in time goes to 1 in 8 once; about 98 % stays at 1 in 4
        var multi = 0; for (i in 0 until runs) if (sampleChanges(.90, 50L + i, false) >= 2) multi++
        assertTrue(multi * 100.0 / runs <= 2.0, "90 %: swaps in $multi of $runs runs")
        var any = 0; for (i in 0 until runs) if (sampleChanges(.98, 70L + i, false) >= 1) any++
        assertTrue(any * 100.0 / runs <= 1.0, "98 %: a change in $any of $runs runs")
        // a phone near the old boundary (94-95 %): in the dead band neither direction triggers
        for (share in listOf(.94, .95)) { var c = 0; for (i in 0 until runs) if (sampleChanges(share, 90L + i, false) >= 1) c++; assertTrue(c * 100.0 / runs <= 2.0, "$share: a change in $c of $runs runs") }
        var back = 0; for (i in 0 until runs) if (sampleChanges(.94, 110L + i, true) >= 1) back++
        assertTrue(back * 100.0 / runs <= 2.0, "94 % at 1 in 8 swaps back in $back of $runs runs")
    }

    /** a tournament: three arms with [n] decisions each, answers drawn from the distribution given for each arm; the processor time per word has a noise of 12 % between arms */
    private fun tournament(r: Random, fast: DoubleArray, inTime: DoubleArray): Int? {
        val bounds = intArrayOf(20, 40, 65, 125)   // a few answer-time cells (ms)
        val stats = (0 until 3).map { a ->
            val h = IntArray(AutoRules.ANS_BOUNDS.size + 1); var it = 0
            for (k in 0 until 400) {
                val u = r.nextDouble()
                val ms = if (u < fast[a] * .55) bounds[0] else if (u < fast[a]) bounds[1] else if (u < .985) bounds[2] else bounds[3]
                h[AutoRules.ansBucket(ms.toFloat())]++
                if (r.nextDouble() < inTime[a]) it++
            }
            val cpu = (600_000 * Math.exp(.12 * r.nextGaussian())).toLong()
            AutoRules.ArmStats(600, 400, it, cpu, h)
        }
        return AutoRules.proposeArm(stats)
    }

    @Test fun identicalThreadArmsAlmostNeverProduceAWinner() {
        val r = Random(7); var winners = 0; val runs = 4000
        for (i in 0 until runs) if (tournament(r, doubleArrayOf(.9, .9, .9), doubleArrayOf(.91, .91, .91)) != AutoRules.ARMS[0].id) winners++
        println("sim arms identical: winners in ${100.0 * winners / runs} % of $runs tournaments")
        assertTrue(winners * 100.0 / runs <= 2.0, "winners in ${100.0 * winners / runs} %")
        // and a second, fresh tournament must agree for a change: the false-switch rate is the square
        assertTrue((winners.toDouble() / runs) * (winners.toDouble() / runs) < 0.001)
    }

    @Test fun aClearlyBetterThreadArmWinsMostOfTheTime() {
        val r = Random(9); var wins = 0; val runs = 1000
        for (i in 0 until runs) if (tournament(r, doubleArrayOf(.9, .99, .9), doubleArrayOf(.91, .97, .91)) == AutoRules.ARMS[1].id) wins++
        println("sim arms with a clear gain: the better arm wins in ${100.0 * wins / runs} % of $runs tournaments")
        assertTrue(wins * 100.0 / runs >= 60.0, "the better arm won in only ${100.0 * wins / runs} %")
    }

    /** a duel: one labeled case every [wordsPerCase] words, the other state right with probability [pAlt]; 30,000 words; the changes the chooser makes (the setting changes when it does, which restarts the tally) */
    private fun duelChanges(pAlt: Double, wordsPerCase: Int, seed: Long): Int {
        val r = Random(seed)
        var cur = 0L; var alt = 0L; var on = false; var st = ChooserState(); var changes = 0
        var words = 0L
        while (words < 30_000) {
            words += 50
            if (r.nextInt(wordsPerCase) < 50) { val pOther = if (on) 1.0 - pAlt else pAlt; if (r.nextDouble() < pOther) alt++ else cur++ }   // a case arrives about every wordsPerCase words
            val base = 0
            val o = AutoRules.decide(st, Evidence(AutoRulesB.proposeDuel(on, cur, alt, 60, 0.6)), base, words)
            st = o.state
            if (o.changedTo != null) { changes++; on = o.changedTo == 1; cur = 0; alt = 0 }
        }
        return changes
    }

    @Test fun aDuelDoesNotSwitchWithoutADifference() {
        val runs = 500
        for (p in listOf(0.5, 0.4, 0.3)) {
            var any = 0; for (i in 0 until runs) if (duelChanges(p, 40, 500L + i) >= 1) any++
            println("sim duel p=$p: a switch in ${100.0 * any / runs} % of $runs runs")
            assertTrue(any * 100.0 / runs <= 2.0, "p=$p: a switch in ${100.0 * any / runs} % of the runs")
        }
    }

    @Test fun aDuelSwitchesWhenTheOtherStateIsClearlyBetterAndOnlyOnce() {
        val runs = 300; var switched = 0; var twice = 0
        for (i in 0 until runs) { val c = duelChanges(0.85, 40, 900L + i); if (c >= 1) switched++; if (c >= 2) twice++ }
        println("sim duel p=0.85: a switch in ${100.0 * switched / runs} % of $runs runs, two or more in ${100.0 * twice / runs} %")
        assertTrue(switched * 100.0 / runs >= 80.0, "switched in ${100.0 * switched / runs} %")
        assertTrue(twice * 100.0 / runs <= 2.0, "two or more switches in ${100.0 * twice / runs} %")
    }
}
