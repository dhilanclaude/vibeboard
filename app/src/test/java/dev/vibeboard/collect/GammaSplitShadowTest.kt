// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import dev.vibeboard.engine.ContextWeight
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.TapField
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.learn.GammaEstimator
import dev.vibeboard.engine.learn.GammaSplit
import dev.vibeboard.engine.learn.GammaTap
import dev.vibeboard.settings.oldDefaults
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.ByteBuffer
import java.util.Random
import kotlin.math.exp
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The shadow split of the context weight (a weight per position in the word, numbers only): it changes no decision, is stored and exported, and old copies still read. */
@RunWith(RobolectricTestRunner::class)
class GammaSplitShadowTest {
    private val ctx: android.content.Context = ApplicationProvider.getApplicationContext()

    @BeforeTest fun setUp() {
        Keep.resetForTest(); VbLearner.resetForTest(); VbLearner.inlineForTest = true; VbLearner.lockedForTest = false
        ContextWeight.setCustom(null); ctx.prefs().edit { clear(); oldDefaults() }; KeyPriors.mode = TapMode.FREE; VbLearner.learnGamma = false; KeyPriors.touchTail = false
        KeyPriors.numberRowByTouch = KeyPriors.DEFAULT_NUMBER_ROW_TOUCH; KeyPriors.freeRestLimits = KeyPriors.DEFAULT_FREE_REST_LIMITS
        VbLearner.markLoadedForTest()
    }
    @AfterTest fun tearDown() { GammaSplit.enabled = true; ContextWeight.setCustom(null); VbLearner.learnGamma = false; VbLearner.resetForTest(); KeyPriors.mode = TapMode.PROTECTED; Keep.resetForTest() }

    /** labeled taps of a typist who wants 0.8 at first letters and 1.5 after them, through the learner's own entry */
    private fun train(m: TapMode, n: Int = 14_000, seed: Long = 1) {
        val r = Random(seed)
        repeat(n) {
            val first = r.nextDouble() < 0.22; val g = if (first) 0.8 else 1.5
            val u = 3.0 * r.nextGaussian(); val v = 2.0 * r.nextGaussian()
            val a = r.nextDouble() < 1 / (1 + exp(-(u + g * v)))
            VbLearner.observeTap(if (a) GammaTap(u, v, 0.0, first = first) else GammaTap(-u, 0.0, v, first = first), r.nextInt(3), KeyPriors.fieldParams(m).gamma, m)
        }
    }

    /** the keys the key decision picks over a large random sample (the same sample every call) under the weight in effect */
    private fun decisions(): List<Int> {
        val geo = KeyboardGeometry.standard(); val codes = TapField.candidates(geo, true)
        val r = Random(77); val out = ArrayList<Int>()
        repeat(200) {
            val p = DoubleArray(KeyPrior.CODES.size) { exp(3 * r.nextGaussian()) }; val s = p.sum()
            val prior = KeyPrior(DoubleArray(p.size) { p[it] / s }, 0.0, 0)
            val live = TapField(geo, codes, { null }, 0.22, prior, KeyPriors.fieldParams(TapMode.FREE))
            repeat(50) {
                val k = geo.keys[r.nextInt(geo.keys.size)]
                val x = k.cx + k.w * (r.nextDouble() - 0.5) * 1.6; val y = k.cy + k.h * (r.nextDouble() - 0.5) * 1.6
                out.add(live.decide(x, y, geo.printedKey(x, y).code))
            }
        }
        return out
    }

    /** with the shadow on or off the learner of the single weight, the weight in effect and 10,000 key decisions are the same, and the learner's file differs only after the split section */
    @Test fun decisionsAreIdenticalWithTheShadowOn() {
        fun run(on: Boolean): Triple<List<Int>, List<Double>, Double> {
            GammaSplit.enabled = on
            VbLearner.resetForTest(); VbLearner.inlineForTest = true; VbLearner.lockedForTest = false; VbLearner.markLoadedForTest(); VbLearner.learnGamma = true
            train(TapMode.FREE); train(TapMode.PROTECTED, 6000, 2)
            val g = VbLearner.model.gammaFree
            assertTrue(g.inEffect() != null && g.inEffect()!! > 1.0, "in effect ${g.inEffect()}")
            return Triple(decisions(), g.encode().toList(), KeyPriors.gammaInEffect())
        }
        val off = run(false); val on = run(true)
        assertEquals(10_000, on.first.size)
        assertEquals(off.first, on.first, "the key decisions")
        assertEquals(off.second, on.second, "the single weight's numbers")
        assertEquals(off.third, on.third, 0.0)
        assertTrue(VbLearner.model.gammaFree.split.first.taps > 0 && VbLearner.model.gammaFree.split.judged > 0)
    }

    @Test fun storedExportedAndOldCopiesStillRead() {
        train(TapMode.FREE); train(TapMode.PROTECTED, 5000, 3)
        val m = VbLearner.model
        val bytes = m.encode()
        assertEquals(12 + 8 + 6 * (12 + 8 * GammaEstimator.STORED) + 4 + 8 + 6 * (12 + 8 * GammaSplit.STORED), bytes.size)
        val split = m.gammaFree.split.encode().toList(); val taps = m.gammaFree.taps; val prot = m.gammaProtected.split.encode().toList()
        m.clear(); assertTrue(m.mergeOlder(bytes))
        assertEquals(taps, m.gammaFree.taps); assertEquals(split, m.gammaFree.split.encode().toList()); assertEquals(prot, m.gammaProtected.split.encode().toList())
        // a copy merged into a learner that has learned: the sums add
        val ft = m.gammaFree.split.first.taps
        assertTrue(m.mergeOlder(bytes)); assertEquals(2 * taps, m.gammaFree.taps); assertEquals(2 * ft, m.gammaFree.split.first.taps, "sums add")
        // another key-decision version of Free's block: its split goes with it, Protected's stays
        m.clear()
        val other = bytes.copyOf(); ByteBuffer.wrap(other).putInt(28, dev.vibeboard.engine.decode.KeyDecision.version(TapMode.FREE, false) + 1)
        assertTrue(m.mergeOlder(other)); assertEquals(0L, m.gammaFree.split.first.taps); assertEquals(prot, m.gammaProtected.split.encode().toList())
        // a copy of format 5 (what is on the phones now: no split section): the single weight's statistics are read, the split starts empty
        val f5 = bytes.copyOf(bytes.size - (8 + 6 * (12 + 8 * GammaSplit.STORED))); ByteBuffer.wrap(f5).putInt(4, 5)
        m.clear(); assertTrue(m.mergeOlder(f5)); assertEquals(taps, m.gammaFree.taps); assertEquals(0L, m.gammaFree.split.first.taps + m.gammaFree.split.later.taps)
        // export: numbers only, as many as the fields name, under the learner's names
        assertTrue(m.mergeOlder(bytes))
        val meta = LinkedHashMap<String, String>(); VbLearner.exportMeta(meta, false)
        val n = meta["learn_gamma_split_fields"]!!.split(',').size
        for (k in listOf("learn_gamma_split_free", "learn_gamma_split_protected", "learn_gamma_split_balanced", "learn_gamma_split_tail_free", "learn_gamma_split_tail_protected", "learn_gamma_split_tail_balanced")) {
            val v = meta[k]!!; assertEquals(n, v.split(',').size, k); assertTrue(Regex("[-0-9.,]+").matches(v), "$k = $v")
        }
        val f = meta["learn_gamma_split_free"]!!.split(',')
        assertTrue(f[0].toDouble() < f[5].toDouble(), "first ${f[0]} later ${f[5]}")
        assertEquals("1", f.last())
        // the single weight's members keep their shape
        assertEquals(meta["learn_gamma_fields"]!!.split(',').size, meta["learn_gamma_free"]!!.split(',').size)
    }
}
