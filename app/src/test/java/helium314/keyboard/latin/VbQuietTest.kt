// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.Cpu
import dev.vibeboard.collect.Quiet
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * "Only what typing needs" (setting vb_quiet; docs/engine-decoder.md, "Battery"): through the real Suggest and InputLogic, a large random sample of words typed with
 * noisy taps gives exactly the same strips, decisions and text with the switch on as with it off, and with it on nothing is recorded that the switch says it turns off.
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
class VbQuietTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of(
        "the" to 100000L, "and" to 90000L, "hello" to 20000L, "world" to 20000L, "cat" to 8000L, "hat" to 5000L, "from" to 30000L, "form" to 6000L,
        "which" to 20000L, "blur" to 600L, "that" to 40000L, "it" to 50000L, "is" to 60000L, "go" to 20000L, "wat" to 10L,
        "i'm" to 40000L, "don't" to 40000L, "that's" to 30000L, "its" to 30000L, "it's" to 20000L, "well" to 30000L, "we'll" to 5000L, "ill" to 5000L, "i'll" to 4000L,
        "money" to 8000L, "tomorrow" to 9000L, "definitely" to 6000L, "because" to 40000L, "weird" to 4000L, "friend" to 9000L,
        "address" to 7000L, "monday" to 6000L, "receive" to 3000L, "their" to 40000L, "brown" to 4000L, "jumps" to 2000L, "sure" to 9000L,
        "fine" to 8000L, "worry" to 5000L, "went" to 9000L, "to" to 90000L, "on" to 40000L, "said" to 20000L, "i" to 80000L)
    private val words = lexicon.let { listOf("the", "and", "hello", "world", "cat", "hat", "from", "form", "which", "that", "it", "is", "go", "its", "well", "money", "tomorrow",
        "definitely", "because", "weird", "friend", "address", "monday", "receive", "their", "brown", "jumps", "sure", "fine", "worry", "went", "to", "on", "said", "i") }
    private val letters = "abcdefghijklmnopqrstuvwxyz"

    @BeforeTest fun setUp() {
        FakeDictionary.valid["the"] = 5000; FakeDictionary.valid["what"] = 4000
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true)
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null); DecoderShadow.ngramLoadRequests = 0; DecoderShadow.captureNanos = 0; DecoderShadow.captureCount = 0
        DecoderShadow.installLexiconForTest(lexicon)
    }

    @AfterTest fun tearDown() {
        latinIME.prefs().edit { putBoolean(Quiet.PREF, false) }
        Quiet.on = false; DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset()
    }

    private fun tapKey(ch: Char, dxP: Float, dyP: Float) {
        t += 180
        VbCollect.onTap(TestKb.tap(ch.code, t, dxP, dyP))
        key(ch.code)
    }

    /** one run of [sentences] sentences of random words (some misspelt by a letter, some not words at all) with taps at random offsets; what the keyboard decided, word by word */
    private fun run(quiet: Boolean, seed: Long, sentences: Int): List<String> {
        latinIME.prefs().edit { putBoolean(Quiet.PREF, quiet) }
        VbCollect.data()?.clear()
        DecoderShadow.captureCount = 0
        setText("")   // the switches are read when a field starts
        assertEquals(quiet, Quiet.on, "the switch is applied at the field start")
        val rnd = Random(seed)
        val out = ArrayList<String>()
        repeat(sentences) {
            repeat(6) {
                val w = when (rnd.nextInt(10)) {
                    0, 1 -> (0 until 3 + rnd.nextInt(5)).map { letters[rnd.nextInt(26)] }.joinToString("")   // not a word
                    2, 3 -> words[rnd.nextInt(words.size)].let { s -> val i = rnd.nextInt(s.length); s.substring(0, i) + letters[rnd.nextInt(26)] + s.substring(i + 1) }   // a slip
                    else -> words[rnd.nextInt(words.size)]
                }
                for (c in w) tapKey(c, (rnd.nextFloat() - 0.5f) * 1.3f, (rnd.nextFloat() - 0.5f) * 1.3f)
                out.add(strip.take(3).joinToString("|") + " auto=" + suggestedWords.willAutoCorrect)
                type(" ")
            }
            out.add("TEXT " + text)
            setText("")
        }
        return out
    }

    @Test fun decisionsAreIdenticalWithTheSwitchOnAndNothingOffIsRecorded() {
        val sentences = 60   // 360 words, a third of them not in the lexicon or misspelt
        val off = run(false, 7L, sentences)
        val statsOff = VbCollect.data()!!.stats
        val tuningOff = VbCollect.data()!!.tuning.ring.size()
        assertTrue(DecoderShadow.captureCount > 0, "without the switch the shadow decoder works")
        assertTrue(tuningOff > 0, "without the switch the words are recorded")
        assertTrue(synchronized(statsOff) { statsOff.counters.keys.toList() }.any { !Quiet.countsAnyway(it.name) }, "without the switch the counters are kept")
        assertTrue(statsOff.hists.isNotEmpty())
        assertTrue(off.any { "auto=true" in it }, "the sample has words that are corrected")

        val on = run(true, 7L, sentences)
        assertEquals(off.size, on.size)
        for (i in off.indices) assertEquals(off[i], on[i], "item $i")

        val d = VbCollect.data()!!
        assertEquals(0, DecoderShadow.captureCount, "no shadow decoder")
        assertEquals(0, d.tuning.ring.size(), "no word records")
        assertEquals(0, d.timing.ring.size(), "no timing log")
        assertTrue(d.timing.stages.isEmpty())
        assertEquals(0, d.stats.sample.size + d.stats.sampleSpace.size, "no sampled tap records")
        assertTrue(d.stats.confusion.isEmpty() && d.stats.race.isEmpty() && d.stats.hists.isEmpty() && d.stats.edge.isEmpty())
        val other = synchronized(d.stats) { d.stats.counters.keys.toList() }.map { it.name }.filter { !Quiet.countsAnyway(it) }
        assertTrue(other.isEmpty(), "counters kept with the switch on: $other")
        // what the touch model is built from is still collected
        assertTrue(d.stats.cells.isNotEmpty(), "the touch statistics go on")
        // the battery account still runs
        assertTrue(Cpu.wordsNow() > 0)
    }

    @Test fun theSwitchCanBeTurnedOffAgain() {
        run(true, 3L, 3)
        val back = run(false, 3L, 3)
        assertTrue(back.isNotEmpty())
        assertTrue(VbCollect.data()!!.tuning.ring.size() > 0 && DecoderShadow.captureCount > 0)
    }
}
