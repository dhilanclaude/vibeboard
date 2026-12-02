// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.Keep
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.swipe.SwipeKeys
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.swipe.SwipeModel
import dev.vibeboard.swipe.SwipeTyping
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.latin.common.InputPointers
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** A swiped word, Backspace, then a dash or a letter (p3-dashrevert2), with "Backspace reverts autocorrect" off and on. Harness of VbSwipeModelTest. */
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
class VbDashRevertSwipeTest : VbInputHarness() {
    private val lexicon = Lexicon.of("the" to 100000L, "hello" to 20000L, "world" to 20000L, "help" to 9000L, "to" to 90000L)
    private val geo = KeyboardGeometry.standard()
    private val rnd = java.util.Random(7)

    @BeforeTest fun swipeOn() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_SWIPE_TYPING, true) }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon)
        SwipeTyping.reset(); SwipeTyping.geometryForTest = geo; SwipeTyping.outcomesForTest.clear(); SwipeTyping.decodesForTest = 0
        SwipeModel.reset(); SwipeModel.readyForTest = false
        setText("")
    }

    @AfterTest fun swipeOff() {
        SwipeTyping.geometryForTest = null; SwipeTyping.reset(); SwipeModel.reset(); Keep.resetForTest()
        DecoderShadow.inlineForTest = false; DecoderShadow.reset()
        FakeKeyboard.element = KeyboardElement.ALPHABET
    }

    private fun trace(word: String): InputPointers {
        val ks = SwipeKeys.pathKeys(word)!!
        val p = InputPointers(256)
        var t = 0
        fun add(x: Double, y: Double) { p.addPointer(Math.round(x + 3 * rnd.nextGaussian()).toInt(), Math.round(y + 3 * rnd.nextGaussian()).toInt(), 0, t); t += 8 }
        for (i in 0 until ks.size - 1) {
            val a = geo.byCode['a'.code + ks[i]]!!; val b = geo.byCode['a'.code + ks[i + 1]]!!
            val steps = maxOf(2, (Math.hypot(b.cx - a.cx, b.cy - a.cy) / 12).toInt())
            for (s in 0 until steps) { val f = s.toDouble() / steps; add(a.cx + f * (b.cx - a.cx), a.cy + f * (b.cy - a.cy)) }
        }
        val e = geo.byCode['a'.code + ks.last()]!!
        add(e.cx, e.cy)
        return p
    }

    private fun swipe(word: String) {
        latinIME.onStartBatchInput(); handleMessages()
        latinIME.onEndBatchInput(trace(word)); handleMessages()
    }

    private fun after(reverts: Boolean, ch: Char): String {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, reverts) }
        swipe("hello")
        assertEquals("hello ", text)
        backspace()
        assertEquals("", text, "Backspace right after a swipe undoes the swipe (the whole word), whatever the revert setting says")
        key(ch.code)
        return text
    }

    // the swipe's own undo (Backspace removes the swiped word) is not touched by the dash fix; nothing of the word comes back
    @Test fun aDashAfterBackspaceOverASwipedWordIsTypedAlone() { assertEquals("-", after(false, '-')) }
    @Test fun aLetterAfterBackspaceOverASwipedWordIsTypedAlone() { assertEquals("s", after(false, 's')) }
    @Test fun withTheRevertSettingOnASwipedWordBehavesTheSame() { assertEquals("-", after(true, '-')) }
}
