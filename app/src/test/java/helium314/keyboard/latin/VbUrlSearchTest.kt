// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.typing.TextReplacements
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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
/** A URL field is a search as soon as its text contains a space (vb_url_field_search_mode). */
open class VbUrlSearchTest : VbInputHarness() {
    private val uri = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI

    private fun field(inputType: Int) {
        ShadowInputMethodService.text = ""
        setInputType(inputType)
    }

    private fun typed(input: String): String {
        setText("")
        type(input)
        return text
    }

    private fun dictionary() {
        FakeDictionary.typing["monady"] = listOf(word("Monday", 700000), word("Money", 500000))
        FakeDictionary.typing["helo"] = listOf(word("hello", 10000), word("hell", 9000))
        FakeDictionary.typing["paris"] = listOf(word("Paris", 1500000), word("Parish", 600000))
        TextReplacements.publish("en", mapOf("omw" to "On my way"))
    }

    @Test fun `without a space it is a URL exactly as before`() {
        dictionary()
        field(uri)
        listOf("monady," to "monady,", "i," to "i,", "cats.com" to "cats.com", "e.g.x" to "e.g.x", "omw." to "omw.", "hello.world" to "hello.world").forEach { (input, result) ->
            assertEquals(result, typed(input), input)
        }
    }

    @Test fun `with a space it is a search with autocorrection, automatic I, rule 3 and text replacements`() {
        dictionary()
        field(uri)
        listOf(
            "go monady " to "go monday ", "go i " to "go I ", "go paris " to "go paris ", "go omw " to "go On my way ",
            "go monady," to "go monday, ", "go i'm " to "go I'm ",
        ).forEach { (input, result) -> assertEquals(result, typed(input), input) }
    }

    @Test fun `with a space the automatic spaces work`() {
        dictionary()
        field(uri)
        listOf(
            "go word," to "go word, ", "go word.x" to "go word. x", "go word..." to "go word... ", "go e.g. x" to "go e.g. x",
            "go google.com " to "go google.com ", "go word)x" to "go word) x",
        ).forEach { (input, result) -> assertEquals(result, typed(input), input) }
        // the pick space
        setText("")
        typeAt("go helo")
        pick("hello")
        assertEquals("go hello ", text)
        backspace()
        assertEquals("go hello", text)
    }

    @Test fun `the first word is still a URL, a search starts with the space`() {
        dictionary()
        field(uri)
        // "monady" has no space before it: not corrected, the space commits it as typed
        assertEquals("monady monday ", typed("monady monady "))
    }

    @Test fun `without the spaces it is a URL again`() {
        dictionary()
        field(uri)
        setText("")
        type("ab cd")
        backspace()
        backspace()
        backspace()
        assertEquals("ab", text)
        type(".x")
        assertEquals("ab.x", text)
        setText("")
        type("ab cd")
        type(".x")
        assertEquals("ab cd. x", text)
    }

    @Test fun `email and password fields are untouched`() {
        dictionary()
        listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        ).forEach {
            field(it)
            listOf("go monady, " to "go monady, ", "go i " to "go i ", "go word.x" to "go word.x").forEach { (input, result) ->
                assertEquals(result, typed(input), "inputType $it $input")
            }
        }
    }

    @Test fun `switched off a URL field is a URL whatever it contains`() {
        dictionary()
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_URL_FIELD_SEARCH_MODE, false) }
        field(uri)
        // HeliBoard's own URL field heuristic still inserts the deferred space after text that has a space
        listOf("go monady, " to "go monady,  ", "go i " to "go i ", "go word.x" to "go word. x").forEach { (input, result) ->
            assertEquals(result, typed(input), input)
        }
    }

    @Test fun `learning is the same as in any URL field`() {
        // plain words are learned in a URL field; the search mode does not change what is learned for words that are not corrected
        fun learned(on: Boolean): List<String> {
            latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_URL_FIELD_SEARCH_MODE, on) }
            field(uri)
            VbShadowFacilitator.learnedWords.clear()
            setText("")
            type("go cat dog ")
            return VbShadowFacilitator.learnedWords.toList()
        }
        assertEquals(learned(false), learned(true))
    }

    @Test fun `with Move keys in address-bar searches off the keys stay still as before the pull request, with it on they move`() {
        val prefs = latinIME.prefs()
        try {
            prefs.edit { putString(KeyPriors.MODE_PREF, TapMode.BALANCED.pref); remove(KeyPriors.URL_MOVE_PREF); putBoolean(KeyPriors.URL_SEARCH_PREF, false) }
            field(uri)
            assertFalse(KeyPriors.urlSearch, "switched off: no search flag")
            setText("")
            type("go monday ")
            assertFalse(KeyPriors.urlMoveNow(), "a search, but the keys stay still")
            assertFalse(KeyPriors.wanted() || KeyPriors.computeWanted(), "no prior is computed in the address field")
            assertFalse(KeyPriors.textHeld(), "no typed text is read for the prior")
            // the search mode itself (autocorrection and the rest) does not depend on the switch
            dictionary()
            assertEquals("go monday ", typed("go monady "))
            VbCollect.fieldEnded()
            // the field's own switch still moves the keys with the search switch off
            prefs.edit { putBoolean(KeyPriors.URL_MOVE_PREF, true) }
            field(uri)
            setText("")
            type("cats")
            assertTrue(KeyPriors.urlMove && KeyPriors.wanted(), "the web-address row's Shift with typing")
            VbCollect.fieldEnded()
            // on: the rule of the pull request
            prefs.edit { remove(KeyPriors.URL_MOVE_PREF); putBoolean(KeyPriors.URL_SEARCH_PREF, true) }
            field(uri)
            setText("")
            type("go monday")
            assertTrue(KeyPriors.urlSearch && KeyPriors.wanted(), "switched on: a search moves the keys")
            // never set: on
            VbCollect.fieldEnded()
            prefs.edit { remove(KeyPriors.URL_SEARCH_PREF) }
            field(uri)
            assertTrue(KeyPriors.urlSearch, "the default is on")
        } finally {
            prefs.edit { remove(KeyPriors.MODE_PREF); remove(KeyPriors.URL_MOVE_PREF); remove(KeyPriors.URL_SEARCH_PREF) }
            VbCollect.fieldEnded()
            KeyPriors.setMode(KeyPriors.modeFrom(prefs))
        }
    }

    @Test fun `the keys move with what is typed once it is a search, never with key targets off`() {
        val prefs = latinIME.prefs()
        fun mode(m: TapMode?) = prefs.edit { if (m == null) remove(KeyPriors.MODE_PREF) else putString(KeyPriors.MODE_PREF, m.pref) }
        try {
            prefs.edit { remove(KeyPriors.URL_MOVE_PREF) }
            mode(TapMode.BALANCED)
            field(uri)
            assertTrue(KeyPriors.urlSearch, "an address field with searches on and key targets on")
            assertFalse(KeyPriors.urlMove, "the field's own switch is off by default")
            setText("")
            type("cats.com")
            assertFalse(KeyPriors.urlSearching)
            assertFalse(KeyPriors.wanted() || KeyPriors.computeWanted(), "a web address: the keys stay still")
            type(" go")
            assertTrue(KeyPriors.urlSearching)
            assertTrue(KeyPriors.wanted() && KeyPriors.computeWanted(), "a search: the keys move")
            var n = 0
            while (text.contains(' ') && n++ < 10) backspace()
            assertEquals("cats.com", text)
            assertFalse(KeyPriors.urlSearching)
            assertFalse(KeyPriors.wanted(), "a web address again: still")
            type(" go")
            assertTrue(KeyPriors.wanted())
            VbCollect.fieldEnded()
            assertFalse(KeyPriors.urlSearch || KeyPriors.urlSearching || KeyPriors.wanted(), "nothing stays in play after the field")
            assertFalse(KeyPriors.textHeld(), "the text read for the prior is dropped with the field")

            // key targets off: never
            mode(TapMode.OFF)
            field(uri)
            setText("")
            type("go monday")
            assertFalse(KeyPriors.urlSearch || KeyPriors.wanted(), "key targets off")

            // searches in address bars off: the text with a space is no search, the keys stay still
            mode(TapMode.BALANCED)
            prefs.edit { putBoolean(VbTypingSettings.PREF_URL_FIELD_SEARCH_MODE, false) }
            field(uri)
            setText("")
            type("go monday")
            assertFalse(KeyPriors.urlSearch || KeyPriors.wanted(), "searches off")
            prefs.edit { remove(VbTypingSettings.PREF_URL_FIELD_SEARCH_MODE) }

            // an e-mail field is no address bar
            field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
            setText("")
            type("go monday")
            assertFalse(KeyPriors.urlSearch || KeyPriors.wanted(), "e-mail")
        } finally {
            mode(null); prefs.edit { remove(VbTypingSettings.PREF_URL_FIELD_SEARCH_MODE) }
            VbCollect.fieldEnded()
            KeyPriors.setMode(KeyPriors.modeFrom(prefs))
        }
    }
}
