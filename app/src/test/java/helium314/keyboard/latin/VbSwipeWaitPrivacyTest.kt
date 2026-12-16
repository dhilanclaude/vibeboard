// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.CollectPrefs
import dev.vibeboard.collect.Keep
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.swipe.SwipeKeys
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.swipe.SwipeTyping
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.common.InputPointers
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.JniUtils
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A swipe may wait up to 3 s for the decoder's lexicon (input handler thread), longer than the 2 s window ([Keep.lateMs]) in which a late timing entry is refused after a private
 * field. What the wait records (the swipe.waited / wait_timeout counters and the swipe_wait timing) must belong to the field the swipe ended in: made in a private field, it leaves
 * nothing even when an ordinary field has replaced it by the time the wait is over. Synthetic words only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    VbShadowKeyboardSwitcher::class,
    VbShadowHandler::class,
    VbShadowFacilitator::class,
    ShadowBinaryDictionaryUtils::class,
])
class VbSwipeWaitPrivacyTest : VbInputHarness() {
    private val lexicon = Lexicon.of("the" to 100000L, "hello" to 20000L, "hells" to 3000L, "world" to 20000L, "help" to 9000L, "to" to 90000L)
    private val geo = KeyboardGeometry.standard()

    @BeforeTest fun on() {
        dev.vibeboard.collect.SaveHub.resetForTest()
        Keep.resetForTest(); Keep.lateMs = 0L   // 0: "more than the late window has passed", which a wait of up to 3 s against a window of 2 s allows
        latinIME.prefs().edit {
            putBoolean(VbTypingSettings.PREF_SWIPE_TYPING, true)
            putBoolean(Settings.PREF_AUTO_CAP, true)
            putBoolean(CollectPrefs.TIMING, true)
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; DecoderShadow.setAppForTest(null)
        SwipeTyping.reset(); SwipeTyping.geometryForTest = geo; SwipeTyping.waitMsForTest = 3000L
        dev.vibeboard.swipe.TailHold.clear()
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        setText("")
        VbCollect.data()?.clear()
    }

    @AfterTest fun off() {
        JniUtils.sHaveGestureLib = false
        SwipeTyping.geometryForTest = null; SwipeTyping.waitMsForTest = -1L; SwipeTyping.reset()
        DecoderShadow.inlineForTest = false; DecoderShadow.reset()
        Keep.resetForTest(); Keep.lateMs = 2_000L
    }

    private fun trace(word: String): InputPointers {
        val ks = SwipeKeys.pathKeys(word)!!
        val p = InputPointers(256)
        var t = 0
        for (i in 0 until ks.size - 1) {
            val a = geo.byCode['a'.code + ks[i]]!!; val b = geo.byCode['a'.code + ks[i + 1]]!!
            val steps = maxOf(2, (Math.hypot(b.cx - a.cx, b.cy - a.cy) / 12).toInt())
            for (s in 0 until steps) { val f = s.toDouble() / steps; p.addPointer(Math.round(a.cx + f * (b.cx - a.cx)).toInt(), Math.round(a.cy + f * (b.cy - a.cy)).toInt(), 0, t); t += 8 }
        }
        val e = geo.byCode['a'.code + ks.last()]!!
        p.addPointer(Math.round(e.cx).toInt(), Math.round(e.cy).toInt(), 0, t)
        return p
    }

    private fun swipe(word: String) {
        latinIME.onStartBatchInput(); handleMessages()
        latinIME.onEndBatchInput(trace(word)); handleMessages()
    }

    /** the lexicon arrives after [ms]; [during] runs on that thread just before (the field changes while the swipe waits) */
    private fun lexiconAfter(ms: Long, during: () -> Unit) = Thread { Thread.sleep(ms / 2); during(); Thread.sleep(ms / 2); DecoderShadow.installLexiconForTest(lexicon) }.also { it.start() }

    private fun waitCounters(): Long = VbCollect.data()!!.stats.counterSumWhere { it.name.startsWith("swipe.wait") }
    private fun waitTimings(): Long = VbCollect.data()!!.timing.stages["swipe_wait"]?.count ?: 0L

    @Test fun controlAWaitInAnOrdinaryFieldIsRecorded() {
        DecoderShadow.reset()
        val b = lexiconAfter(300) {}
        swipe("hello"); b.join()
        assertEquals("hello ", text)
        assertEquals(1L, waitCounters(), "the wait is counted in an ordinary field")
        assertEquals(1L, waitTimings(), "and timed")
    }

    @Test fun aWaitThatBeganInAPrivateFieldLeavesNothingEvenWhenAnOrdinaryFieldHasReplacedIt() {
        DecoderShadow.reset()
        Keep.setPrivate(true)   // the swipe ends in a private field
        val b = lexiconAfter(300) { Keep.setPrivate(false) }   // an ordinary field starts during the wait; the gate is open when the wait is over
        swipe("hello"); b.join()
        assertEquals(0L, waitCounters(), "no counter from the private field's swipe")
        assertEquals(0L, waitTimings(), "no timing entry from it")
    }

    @Test fun aWaitThatTimedOutInAPrivateFieldLeavesNothingEither() {
        DecoderShadow.reset()
        SwipeTyping.waitMsForTest = 300L
        Keep.setPrivate(true)
        val b = Thread { Thread.sleep(100); Keep.setPrivate(false) }.also { it.start() }
        swipe("hello"); b.join()
        assertEquals(0L, waitCounters(), "no wait_timeout counter either")
        assertEquals(0L, waitTimings())
    }

    @Test fun aFieldThatBecomesPrivateDuringTheWaitLeavesNothingToo() {
        DecoderShadow.reset()
        val b = lexiconAfter(300) { Keep.setPrivate(true) }
        swipe("hello"); b.join()
        assertEquals(0L, waitCounters())
        assertEquals(0L, waitTimings())
    }
}
