// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.KeyTargetShadow
import dev.vibeboard.shadow.LiveDecoder
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.event.Event
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The key-target shadow on the real keyboard with the real decoder (synthetic lexicon and taps): with context-aware targets off it computes, for the taps of
 * every labeled word, the key the context-aware rule would have given, and counts; the text typed does not depend on it. With them on it only counts.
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
class VbKeyTargetShadowTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of("the" to 100000L, "and" to 90000L, "cat" to 8000L, "hat" to 5000L, "it" to 50000L, "is" to 60000L, "go" to 20000L, "to" to 90000L, "i" to 80000L, "cut" to 3000L)

    @BeforeTest fun setUp() {
        latinIME.prefs().edit { putString(KeyPriors.MODE_PREF, "off"); putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon)
        VbCollect.data()?.clear()
        KeyPriors.resetForTest(); KeyPriors.enabled = false
        setText("")
    }

    @AfterTest fun tearDown() { KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT; DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset() }

    private fun tap(ch: Char, dxP: Float = 0f, prior: Int = KeyPriors.NOT_IN_PLAY, static: Char? = null) {
        t += 150
        val tp = TestKb.tap(ch.code, t, dxP, 0f)
        tp.priorState = prior; if (static != null) tp.staticCode = static.code
        VbCollect.onTap(tp)
        latinIME.onEvent(Event.createEventForCodePointFromUnknownSource(ch.code))
        handleMessages()
    }
    private fun word(w: String) { for (c in w) tap(c); tap(' ') }
    private fun counters(prefix: String): Map<String, Long> =
        VbCollect.data()!!.stats.let { st -> synchronized(st) { st.counters.filterKeys { it.name.startsWith(prefix) }.entries.groupBy({ it.key.name }, { it.value }).mapValues { it.value.sum() } } }   // a save on the collect thread adds the battery counters meanwhile
    private fun sum(c: Map<String, Long>, what: String) = c.filterKeys { it.endsWith(".$what") }.values.sum()

    @Test fun withTheSwitchOffTheShadowComputesTheContextAwareKeyOfEveryLabelledTap() {
        assertTrue(!KeyPriors.enabled && !KeyPriors.wanted())
        val before = KeyTargetShadow.computed
        // "cat" with the a typed far towards s: the context ("c", then a word of the lexicon) asks for a
        tap('c'); tap('s', dxP = -0.45f); tap('t'); tap(' ')
        val typed = text
        word("it"); word("is"); word("go")
        VbCollect.keyboardHidden()
        val c = counters("keyshadow.off.")
        assertTrue(KeyTargetShadow.computed > before, "computed: $c")
        assertTrue((c["keyshadow.off.words"] ?: 0L) >= 2, "$c")
        assertTrue(sum(c, "taps") >= 5, "$c")
        assertTrue(sum(c, "differ") >= 1, "the slipped tap gets another key from the context: $c")
        assertTrue(counters("keyshadow.on.").isEmpty())
        // the text is what the keyboard typed: the shadow came after the words were final
        assertTrue(text.startsWith(typed), "text '$text'")
    }

    @Test fun theShadowTakesNothingFromTheTypingPath() {
        // the same words with and without the shadow give the same text
        tap('c'); tap('s', dxP = -0.45f); tap('t'); tap(' '); word("it")
        val with = text
        setText(""); VbCollect.data()?.clear()
        DecoderShadow.enabled = false                  // the shadow decoder (and with it this shadow) off
        tap('c'); tap('s', dxP = -0.45f); tap('t'); tap(' '); word("it")
        DecoderShadow.enabled = true
        assertEquals(with, text)
    }

    @Test fun withTheSwitchOnOnlyTheTapsAreCounted() {
        latinIME.prefs().edit { putString(KeyPriors.MODE_PREF, "protected") }
        KeyPriors.enabled = true; KeyPriors.compute = { null }; KeyPriors.runner = { it.run() }   // the live prior itself is not what is checked here
        val before = KeyTargetShadow.computed
        // the prior changed the second tap from s (static) to a and left the others
        tap('c', prior = KeyPriors.READY_SAME); tap('a', dxP = 0.45f, prior = KeyPriors.READY_CHANGED, static = 's'); tap('t', prior = KeyPriors.READY_SAME); tap(' ')
        word("it"); word("is"); word("go")
        VbCollect.keyboardHidden()
        assertEquals(before, KeyTargetShadow.computed, "nothing is computed with the switch on")
        val c = counters("keyshadow.on.")
        assertTrue(sum(c, "differ") >= 1, "$c")
        assertTrue(counters("keyshadow.off.").isEmpty(), "${counters("keyshadow.")}")
    }
}
