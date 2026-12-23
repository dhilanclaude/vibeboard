// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.personal.VbPersonal
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.typing.LearnedCorrections
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.word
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
 * An autocorrection undone by Backspace, then the restored word deleted too (all of it or its end) and something typed in its place: the restored word is not
 * learned (history, personal store), and a replacement that is a small edit of the typed string is the user's own correction (learned corrections).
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
class VbRevertThenReplaceTest : VbInputHarness() {
    private val m get() = VbPersonal.model

    @BeforeTest fun setUp() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, true); putBoolean(VbTypingSettings.PREF_LEARN_ON_RESTORE, true) }
        FakeDictionary.typing["monady"] = listOf(word("Monday", 700000), word("Money", 500000), word("Mondays", 400000))
        LearnedCorrections.model.clear()
        LearnedCorrections.nowHourForTest = 1000L
        VbPersonal.resetForTest()
        VbPersonal.lockedForTest = false
        VbPersonal.inlineForTest = true
        VbPersonal.init(latinIME)
        setText("")
    }

    @AfterTest fun tearDown() {
        LearnedCorrections.nowHourForTest = null
        VbPersonal.lockedForTest = null; VbPersonal.inlineForTest = false; VbPersonal.resetForTest()
        DecoderShadow.reset(); LiveDecoder.reset()
    }

    private fun assertNotLearned(w: String) {
        assertTrue(VbShadowFacilitator.restoredWords.isEmpty(), "not learned as a restored word: ${VbShadowFacilitator.restoredWords}")
        assertEquals(-1, m.userF(w), "not known to the personal store")
        assertEquals(0.0, m.countOf(w), 1e-9, "not kept by the personal store")
        assertTrue(w !in VbShadowFacilitator.learnedWords, "not learned the usual way either: ${VbShadowFacilitator.learnedWords}")
    }

    private fun pair(typed: String) = LearnedCorrections.pairs().singleOrNull { it.typed == typed }

    @Test fun `the whole restored word deleted and the correction typed again`() {
        type("so "); typeAt("monady ")
        assertEquals("so monday ", text)
        backspace()
        assertEquals("so monady", text, "the undo")
        repeat(6) { backspace() }
        assertEquals("so ", text)
        type("monday ")
        assertEquals("so monday ", text)
        setText("")
        assertNotLearned("monady")
        val p = pair("monady")
        assertTrue(p != null && p.word.equals("monday", true) && p.correctedTotal > 0.0, "the user's correction: ${LearnedCorrections.pairs().map { "${it.typed}->${it.word} ${it.correctedTotal}" }}")
    }

    @Test fun `the end of the restored word deleted and typed again`() {
        type("so "); typeAt("monady ")
        backspace()
        assertEquals("so monady", text)
        repeat(3) { backspace() }
        assertEquals("so mon", text)
        type("day ")
        assertEquals("so monday ", text)
        setText("")
        assertNotLearned("monady")
        val p = pair("monady")
        assertTrue(p != null && p.word.equals("monday", true) && p.correctedTotal > 0.0, "the user's correction: ${LearnedCorrections.pairs().map { "${it.typed}->${it.word} ${it.correctedTotal}" }}")
    }

    @Test fun `replaced by another small edit of the typed string`() {
        FakeDictionary.typing["monads"] = listOf(word("monads", 700000)); FakeDictionary.valid["monads"] = 100
        type("so "); typeAt("monady ")
        backspace()
        backspace()
        assertEquals("so monad", text)
        type("s ")
        assertEquals("so monads ", text)
        setText("")
        assertNotLearned("monady")
        val p = pair("monady")
        assertTrue(p != null && p.word == "monads" && p.correctedTotal > 0.0, "the user's correction: ${LearnedCorrections.pairs().map { "${it.typed}->${it.word} ${it.correctedTotal}" }}")
    }

    @Test fun `replaced by something unlike it, nothing learned either way`() {
        type("so "); typeAt("monady ")
        backspace()
        repeat(6) { backspace() }
        type("yes ")
        setText("")
        assertNotLearned("monady")
        assertEquals(null, pair("monady"))
    }

    /** Backspace taps faster than the keyboard re-opens the word: no message runs between them */
    private fun fastBackspaces(n: Int) {
        repeat(n) {
            latinIME.onEvent(helium314.keyboard.event.Event.createSoftwareKeypressEvent(helium314.keyboard.event.Event.NOT_A_CODE_POINT,
                helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.DELETE, 0, helium314.keyboard.latin.common.Constants.NOT_A_COORDINATE,
                helium314.keyboard.latin.common.Constants.NOT_A_COORDINATE, false))
        }
        handleMessages()
    }

    @Test fun `fast Backspaces, the undo and the deletion in one go`() {
        for (n in listOf(4, 7)) {
            LearnedCorrections.model.clear()
            setText(""); type("so "); typeAt("monady ")
            fastBackspaces(n)
            assertEquals("so monady".dropLast(n - 1), text)
            type("monday".takeLast(n - 1) + " ")
            assertEquals("so monday ", text)
            setText("")
            assertNotLearned("monady")
            assertEquals("monday", pair("monady")?.word?.lowercase(), "$n Backspaces")
        }
    }

    @Test fun `the typed string tapped back, then deleted and the correction typed`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) }
        setText(""); type("so "); typeAt("monady ")
        backspace()
        pick("monady")
        assertEquals("so monady ", text)
        repeat(4) { backspace() }
        type("day ")
        assertEquals("so monday ", text)
        setText("")
        assertNotLearned("monady")
        assertEquals("monday", pair("monady")?.word?.lowercase())
    }

    @Test fun `the undone word kept is learned and makes no correction`() {
        type("so "); typeAt("monady ")
        backspace()
        type(" yes ")
        setText("")
        assertEquals(listOf("monady"), VbShadowFacilitator.restoredWords)
        assertTrue(m.userF("monady") >= 0, "known to the personal store")
        assertEquals(1.0, m.countOf("monady"), 1e-3, "once")
        assertEquals(1.0, m.countOf("monady", "so"), 1e-3, "with the word before it")
        assertEquals(null, pair("monady"))
    }
}
