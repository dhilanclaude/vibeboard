// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import androidx.test.core.app.ApplicationProvider
import dev.vibeboard.engine.learn.WordWeights
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** "Only what typing needs": the learner takes no update, and what it learned stays as it is and stays in use. */
@RunWith(RobolectricTestRunner::class)
class VbQuietLearnerTest {
    private val ctx: android.content.Context = ApplicationProvider.getApplicationContext()
    private val strings = listOf("helo", "hello", "help")

    @BeforeTest fun setUp() {
        Keep.resetForTest(); VbLearner.resetForTest(); VbLearner.inlineForTest = true; VbLearner.lockedForTest = false
        LearnedBackup::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        VbLearner.init(ctx); VbLearner.markLoadedForTest()
    }
    @AfterTest fun tearDown() { Quiet.on = false; VbLearner.resetForTest(); VbLearner.inlineForTest = false; VbLearner.lockedForTest = null; Keep.resetForTest() }

    private fun event(): DecoderEvent {
        val c = listOf(
            DecoderCandidate(-2.0f, -9f, 4, 1, true, lmWholeWordLogprob = -12f, ngramLp = -11f, userLp = 0f),
            DecoderCandidate(-3.0f, -6f, 5, 1, false, lmWholeWordLogprob = -7f, ngramLp = -6f, userLp = 0f),
            DecoderCandidate(-4.5f, -7f, 4, 1, false, lmWholeWordLogprob = -9f, ngramLp = -7f, userLp = 0f))
        c[0].equalsCommitted = true; c[0].equalsTyped = true
        return DecoderEvent(1f, 1000, false, 4, false, c, finalIndex = 1, committedIsFinal = 0, finalIsTyped = 0, cascade = CascadeLog(setMask = 0b111))
    }
    private val restored = TuningOutcome(-1, CommitKind.SPACE, true, undone = true)

    @Test fun noUpdateWithTheSwitchOnAndLearnedValuesStay() {
        VbLearner.onWord(FieldClass.NORMAL.id, event(), strings, restored, CorrHow.AUTO)
        assertEquals(1, VbLearner.model.wordCount(), "learns without the switch")
        val before = VbLearner.summary(); val gBefore = VbLearner.model.gammaFree.taps
        Quiet.on = true
        repeat(50) { VbLearner.onWord(FieldClass.NORMAL.id, event(), strings, restored, CorrHow.AUTO) }
        repeat(50) { VbLearner.onTap(TapTerms.GammaObs(dev.vibeboard.engine.learn.GammaTap(1.0, -0.5, 0.0), 0.5, dev.vibeboard.engine.decode.TapMode.FREE), 2) }
        VbLearner.onTaught(event(), IntArray(TaughtOutcome.SIZE))
        val after = VbLearner.summary(); val gAfter = VbLearner.model.gammaFree.taps
        assertEquals(1, VbLearner.model.wordCount())
        assertEquals(gBefore, gAfter)
        assertEquals(before.kept, after.kept)
        assertEquals(before.changed, after.changed)
        assertEquals(before.live, after.live, "the setting that puts the learned values to use is untouched")
        Quiet.on = false
        VbLearner.onTap(TapTerms.GammaObs(dev.vibeboard.engine.learn.GammaTap(1.0, -0.5, 0.0), 0.5, dev.vibeboard.engine.decode.TapMode.FREE), 2)
        assertTrue(VbLearner.model.gammaFree.taps > gAfter, "learns again with the switch off")
    }
}
