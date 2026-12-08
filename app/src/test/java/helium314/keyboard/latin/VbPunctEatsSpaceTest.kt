// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

/** . , ! ? typed after a word and exactly one space take that space away, whoever typed it (vb_punct_eats_typed_space). */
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
open class VbPunctEatsSpaceTest : VbInputHarness() {
    /** [before] is the text in the field (not typed, so no state of the keyboard is involved), then [typed] is typed after it */
    private fun after(before: String, typed: String, cursor: Int = before.length): String {
        setText(before)
        if (cursor != before.length) setCursorPosition(cursor)
        type(typed)
        return text
    }

    @Test fun `a typed space before one of the marks goes`() {
        listOf("," to "word, ", "." to "word. ", "!" to "word! ", "?" to "word? ").forEach { (mark, result) ->
            assertEquals(result, after("word ", mark), mark)
        }
        assertEquals("I have 3. ", after("I have 3 ", "."))
    }

    @Test fun `typed in one go, with an autocorrection`() {
        FakeDictionary.typing["monady"] = listOf(word("Monday", 700000), word("Money", 500000))
        setText("")
        typeAt("monady ,")
        assertEquals("monday, ", text)
        setText("")
        type("word ,x")
        assertEquals("word, x", text)
    }

    @Test fun `colon, semicolon and closing brackets and quotes also pull back`() {
        assertEquals("word: ", after("word ", ":"))
        assertEquals("word; ", after("word ", ";"))
        listOf(")", "]", "}").forEach { assertEquals("word$it ", after("word ", it), it) }
        assertEquals("word:) ", after("word ", ":)"))
        assertEquals("word;) ", after("word ", ";)"))
        assertEquals("word (", after("word ", "(")) // opening ones stay
        assertEquals("word \"", after("word ", "\"")) // an opening quote stays
        assertEquals("say \"hi\" ", after("say \"hi ", "\"")) // a closing one pulls back
        assertEquals("say \"hi\" ", after("say \"hi", "\""))
    }
    /** every character after which the live path adds an automatic space (AutoSpace's own set, not a copy): . , ; : ! ? ) ] } and a double quote that closes a pair */
    private val autoSpaceChars = listOf(".", ",", ";", ":", "!", "?", ")", "]", "}", "\"")
    private val swapMarks = listOf(".", ",", ";", ":", "!", "?", ")", "]", "}")

    @Test fun `typing straight through and coming back give the same text for every automatic-space character and every mark`() {
        for (c in autoSpaceChars) for (m in swapMarks) {
            val word = if (c == "\"") "\"xy" else "xy"
            setText("")
            type("$word$c$m")
            val live = text
            val back = after("$word$c ", m)
            assertEquals(live, back, "after '$c' the mark '$m': typed through '$live', after coming back '$back'")
        }
    }

    @Test fun `the characters of the re-entry rule are the ones AutoSpace gives its own swap`() {
        for (c in autoSpaceChars.filter { it != "\"" }) assertEquals(true, dev.vibeboard.typing.AutoSpace.isSwapMark(c[0].code), c)
        for (c in listOf("(", "[", "{", "<", "-", "'")) assertEquals(false, dev.vibeboard.typing.AutoSpace.isSwapMark(c[0].code), c)
    }

    @Test fun `a mark after a bracket, a quote or a mark and one space pulls back like after a word`() {
        assertEquals("word, ", after("word ", ","))
        assertEquals("word), ", after("word) ", ","))
        assertEquals("(see it), ", after("(see it) ", ","))
        assertEquals("a [b], ", after("a [b] ", ","))
        assertEquals("a {b}. ", after("a {b} ", "."))
        assertEquals("say \"hi\", ", after("say \"hi\" ", ","))
        assertEquals("yes!, ", after("yes! ", ","))
        assertEquals("ok;. ", after("ok; ", "."))
        assertEquals("a., ", after("a. ", ","))
        listOf(",", ".", "!", "?", ":", ";").forEach { assertEquals("word)$it ", after("word) ", it), it) }
    }

    @Test fun `an opening bracket or quote and a space are left alone, and the start of the field`() {
        assertEquals("( ,", after("( ", ","))
        assertEquals("a ( ,", after("a ( ", ","))
        assertEquals("say \" ,", after("say \" ", ","))
        assertEquals("say “ ,", after("say “ ", ","))
        assertEquals("a [ ,", after("a [ ", ","))
        assertEquals(") ,", after(") ", ","))   // nothing before the mark: no word, as live
        assertEquals("a ) ,", after("a ) ", ","))   // a mark that follows a space follows no word
        assertEquals("word) ,", after("word)  ", ",")) // two spaces: one, then the mark, as after a word
        assertEquals("word)   ,", after("word)   ", ",")) // three are left alone
        assertEquals("a ' ,", after("a ' ", ","))
    }

    @Test fun `exactly two spaces become one with the mark behind it and no automatic space`() {
        listOf(",", ".", "!", "?", ":", ";", ")").forEach { assertEquals("word $it", after("word  ", it), it) }
        assertEquals("word   ,", after("word   ", ",")) // three or more are left alone
        assertEquals("word     ,", after("word     ", ","))
    }

    @Test fun `not at the start of a line or field, after a mark or an emoji`() {
        assertEquals("a\n ,", after("a\n ", ","))
        assertEquals(" ,", after(" ", ","))
        assertEquals("a.. ", after("a. ", "."))   // after a mark that got an automatic space, as typed straight through
        assertEquals("a,, ", after("a, ", ","))
        assertEquals(". ,", after(". ", ","))   // a mark that follows no word
        assertEquals("a 😀 ,", after("a 😀 ", ","))
    }

    @Test fun `a typed space after the automatic space after a mark is a real second space`() {
        setText("")
        type("word,")
        assertEquals("word, ", text)
        type(" ")
        assertEquals("word,  ", text)
        type("x")
        assertEquals("word,  x", text)
        setText("")
        type("word, ")
        type("x")
        assertEquals("word,  x", text)
    }

    @Test fun `the sequence of a mark, a space and a mark`() {
        setText("")
        type("word. .")
        assertEquals("word. .", text) // two spaces before a mark become one
        setText("")
        type("word.  ")
        assertEquals("word.   ", text)
    }

    @Test fun `with double space period on, never after the automatic space of a mark`() {
        latinIME.prefs().edit { putBoolean(helium314.keyboard.latin.settings.Settings.PREF_KEY_USE_DOUBLE_SPACE_PERIOD, true) }
        setText("")
        type("word,")
        type(" ")
        assertEquals("word,  ", text)
        setText("")
        type("word. ")
        assertEquals("word.  ", text)
        setText("")
        type("word.")
        type(" ")
        type(" ")
        assertEquals("word.   ", text)
    }

    @Test fun `in the middle of existing text`() {
        assertEquals("foo, bar", after("foo bar", ",", 4))
        assertEquals("foo. bar", after("foo bar", ".", 4))
    }

    @Test fun `backspace afterwards is as for any automatic space`() {
        setText("word ")
        type(",")
        assertEquals("word, ", text)
        backspace()
        assertEquals("word,", text)
        backspace()
        assertEquals("word", text)
    }

    @Test fun `the automatic space cases still work`() {
        FakeDictionary.typing["helo"] = listOf(word("hello", 10000), word("hell", 9000))
        typeAt("helo")
        pick("hello")
        type(",")
        assertEquals("hello, ", text)
        setText("")
        type("word,")
        assertEquals("word, ", text)
        type(".")
        assertEquals("word,. ", text)
    }

    @Test fun `not in URL without a space, email and password fields, but in a search`() {
        listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        ).forEach {
            ShadowInputMethodService.text = ""
            setInputType(it)
            assertEquals("word ,", after("word ", ","), "inputType $it")
        }
        ShadowInputMethodService.text = ""
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        assertEquals("word ,", after("word ", ",")) // one space only: without the space it would look like a URL
        assertEquals("go word, ", after("go word ", ",")) // a search
        assertEquals("example.com,", after("example.com", ","))
    }

    @Test fun `switched off the space stays`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_PUNCT_EATS_TYPED_SPACE, false) }
        assertEquals("word ,", after("word ", ","))
        assertEquals("word .", after("word ", "."))
    }
}
