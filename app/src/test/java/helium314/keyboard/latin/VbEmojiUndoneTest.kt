// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.FnKeys
import dev.vibeboard.engine.FnWatch
import dev.vibeboard.engine.decode.FunctionKeys.Kind
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Emoji typed after a press of the emoji key and deleted again, through the real key listener and InputLogic: the press was a slip (docs section 225). */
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
class VbEmojiUndoneTest : VbInputHarness() {
    private val watch = FnKeys::class.java.getDeclaredField("watch").apply { isAccessible = true }.get(FnKeys) as FnWatch
    private val listener get() = latinIME.mKeyboardActionListener

    @BeforeTest fun on() { latinIME.prefs().edit { putBoolean(FnKeys.PREF, true) }; VbCollect.data()!!.clear(); setText("") }
    @AfterTest fun off() { FnKeys.resetForTest(); latinIME.prefs().edit { remove(FnKeys.PREF) } }

    private fun send(code: Int, repeat: Boolean = false) { listener.onCodeInput(code, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, repeat); handleMessages() }
    private fun put(s: String) { listener.onTextInput(s); handleMessages() }
    /** the emoji key on the letters: what a press there is followed by (the panel itself is no part of these tests) */
    private fun openPanel() { watch.down(FnWatch.Press(Kind.EMOJI, true, 0.25, setOf('x'.code), FnWatch.NONE, prefix = FnKeys.PREFIX)); FnKeys.onCode(KeyCode.EMOJI, false) { 0 } }
    private fun closePanel() = FnKeys.onCode(KeyCode.ALPHA, false) { 0 }
    private fun count(what: String) = VbCollect.data()!!.stats.counterSums(FnKeys.PREFIX)["${FnKeys.PREFIX}emojikey.start.$what"] ?: 0L

    @Test fun deletedOneByOne() {
        type("hi ")
        openPanel(); send(0x1F600); put("\uD83D\uDC4D\uD83C\uDFFD"); assertEquals("hi \uD83D\uDE00\uD83D\uDC4D\uD83C\uDFFD", text)
        send(KeyCode.DELETE); send(KeyCode.DELETE); assertEquals("hi ", text)
        closePanel(); send('p'.code)
        assertEquals(1L, count(FnKeys.SLIP)); assertEquals(0L, count(FnKeys.INTENDED))
    }

    @Test fun deletedWithTheHeldKey() {
        type("hi ")
        openPanel(); send(0x1F600); send(0x1F600); send(0x1F600)
        send(KeyCode.DELETE)
        repeat(2) { org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(150)); send(KeyCode.DELETE, repeat = true) }   // paced: HeldBackspace.WORD_INTERVAL_MS
        assertEquals("hi ", text)
        closePanel(); send('x'.code)
        assertEquals(1L, count(FnKeys.SLIP)); assertEquals(0L, count(FnKeys.INTENDED))
    }

    @Test fun deletedWithASlide() {
        type("hi ")
        openPanel(); send(0x1F600); send(0x1F600)
        listener.onMoveDeletePointer(-1); listener.onMoveDeletePointer(-1); listener.onUpWithDeletePointerActive(); handleMessages()
        assertEquals("hi ", text)
        closePanel(); send('x'.code)
        assertEquals(1L, count(FnKeys.SLIP)); assertEquals(0L, count(FnKeys.INTENDED))
    }

    @Test fun anEmojiLookedForAndDeletedIsStillAUseOfTheKey() {
        type("hi ")
        openPanel(); org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(FnWatch.QUICK_MS + 1)); send(0x1F600); send(KeyCode.DELETE); assertEquals("hi ", text)
        closePanel(); send('x'.code)
        assertEquals(0L, count(FnKeys.SLIP)); assertEquals(1L, count(FnKeys.INTENDED))
    }

    @Test fun oneThatStays() {
        type("hi ")
        openPanel(); send(0x1F600); send(0x1F600); send(KeyCode.DELETE)
        closePanel(); send('x'.code)
        assertEquals(0L, count(FnKeys.SLIP)); assertEquals(1L, count(FnKeys.INTENDED))
    }
}
