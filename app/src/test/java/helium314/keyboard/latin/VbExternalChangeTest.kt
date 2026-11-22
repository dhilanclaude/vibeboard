// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An editor that empties itself behind the keyboard's back (a message box that clears when a message is sent), told to the keyboard
 * by onUpdateSelection afterwards, with variants: reads that still answer with the old text, and the update coming before the change.
 * Nothing of the earlier message may come back in the next one.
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
class VbExternalChangeTest : VbInputHarness() {
    private enum class Variant { CLEAN, STALE_READS, STALE_EARLIER, UPDATE_FIRST }

    /** the app empties the field (or replaces its text), the keyboard hears about it through onUpdateSelection */
    private fun externalReplace(newText: String, variant: Variant) {
        val oldStart = ShadowInputMethodService.selectionStart
        val oldEnd = ShadowInputMethodService.selectionEnd
        val oldText = ShadowInputMethodService.text
        val composingStart = ShadowInputMethodService.composingStart
        val composingEnd = ShadowInputMethodService.composingEnd
        when (variant) {
            Variant.CLEAN, Variant.STALE_READS, Variant.STALE_EARLIER -> {
                if (variant == Variant.STALE_READS) {
                    ShadowInputMethodService.staleText = oldText.substring(0, oldStart)
                    ShadowInputMethodService.staleReadsLeft = 3
                }
                if (variant == Variant.STALE_EARLIER) { // reads answer with what the field held before the last mark and space
                    ShadowInputMethodService.staleText = oldText.substring(0, oldStart).dropLastWhile { !it.isLetterOrDigit() }
                    ShadowInputMethodService.staleReadsLeft = 1000
                }
                ShadowInputMethodService.text = newText
                ShadowInputMethodService.selectionStart = newText.length
                ShadowInputMethodService.selectionEnd = newText.length
                ShadowInputMethodService.composingStart = -1
                ShadowInputMethodService.composingEnd = -1
                latinIME.onUpdateSelection(oldStart, oldEnd, newText.length, newText.length, composingStart, composingEnd)
            }
            Variant.UPDATE_FIRST -> {
                // the update is delivered while the editor still answers with the old text
                ShadowInputMethodService.staleText = oldText.substring(0, oldStart)
                ShadowInputMethodService.staleReadsLeft = 3
                latinIME.onUpdateSelection(oldStart, oldEnd, newText.length, newText.length, -1, -1)
                ShadowInputMethodService.text = newText
                ShadowInputMethodService.selectionStart = newText.length
                ShadowInputMethodService.selectionEnd = newText.length
                ShadowInputMethodService.composingStart = -1
                ShadowInputMethodService.composingEnd = -1
            }
        }
        handleMessages()
    }

    private fun typedLetters(letters: String): List<String> = letters.map { ch -> key(ch.code); text }

    private fun check(variant: Variant) {
        // "ah," and its automatic space, sent: the field empties
        type("ah,")
        assertEquals("ah, ", text)
        externalReplace("", variant)
        assertEquals(listOf("a", "ah", "aha"), typedLetters("aha"), "$variant after the first message")
        // comma, space, sent
        type(", ")
        externalReplace("", variant)
        assertEquals(listOf("t", "te", "tes", "test"), typedLetters("test"), "$variant after the second message")
        // sent while composing
        externalReplace("", variant)
        assertEquals(listOf("t", "te", "tes", "test"), typedLetters("test"), "$variant after the third message")
        // no composing text of an earlier message is in the editor's composing region
        assertEquals("test", ShadowInputMethodService.composingText)
    }

    @Test fun `the field empties, the editor tells at once`() = check(Variant.CLEAN)
    @Test fun `the field empties, reads still answer with the old text`() = check(Variant.STALE_READS)
    @Test fun `the field empties, reads answer with the text from before the last mark`() = check(Variant.STALE_EARLIER)
    @Test fun `the field empties, the update comes before the change`() = check(Variant.UPDATE_FIRST)
}
