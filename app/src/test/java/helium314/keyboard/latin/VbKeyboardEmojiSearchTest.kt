// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.strip.EmojiSearch
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.emoji.KeyboardEmojiSearch
import helium314.keyboard.keyboard.emoji.RecentEmojis
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Emoji search inside the keyboard (KeyboardEmojiSearch): what is typed goes into the search, never into the field, and only a picked emoji reaches the field. */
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
class VbKeyboardEmojiSearchTest : VbInputHarness() {
    private fun asset() = listOf("src/main/assets/", "app/src/main/assets/").map { File(it + EmojiSearch.ASSET) }.first { it.exists() }

    @BeforeTest fun index() {
        EmojiSearch.setForTest(EmojiSearch.parse(asset().readLines().asSequence()))
        KeyboardEmojiSearch.closeDictionaryFacilitator()
        KeyboardEmojiSearch.resetForTest()
        RecentEmojis.clear()
    }

    @AfterTest fun forget() {
        KeyboardEmojiSearch.resetForTest()
        KeyboardEmojiSearch.closeDictionaryFacilitator()
        EmojiSearch.setForTest(null)
    }

    /** the search key of the emoji palette */
    private fun openSearch() {
        latinIME.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, KeyCode.EMOJI_SEARCH, 0, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
        handleMessages()
        assertTrue(KeyboardEmojiSearch.isActive(), "the search is open")
    }

    @Test fun `typing goes into the search, not into the field`() {
        setText("lunch ")
        openSearch()
        type("pizza")
        assertEquals("lunch ", text, "the field is unchanged")
        assertEquals("pizza", KeyboardEmojiSearch.query())
        assertEquals("🍕", KeyboardEmojiSearch.results.first())
        backspace()
        assertEquals("pizz", KeyboardEmojiSearch.query(), "Backspace edits the search")
        assertEquals("lunch ", text)
        type(" ")
        assertEquals("pizz ", KeyboardEmojiSearch.query(), "Space too")
        latinIME.onTextInput(".com")
        assertEquals("pizz .com", KeyboardEmojiSearch.query(), "a key with a text")
        assertEquals("lunch ", text)
        assertFalse(VbShadowFacilitator.learnedWords.any { it.contains("pizz") }, "nothing typed into the search is learned")
    }

    @Test fun `Backspace on an empty search does not reach the field`() {
        setText("lunch ")
        openSearch()
        backspace(); backspace()
        assertEquals("lunch ", text)
        assertTrue(KeyboardEmojiSearch.isActive())
    }

    @Test fun `lower case whatever the field's capitalization`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTO_CAP, true) }
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES); setText("")
        assertTrue(latinIME.currentAutoCapsState != Constants.TextUtils.CAP_MODE_OFF, "the empty field starts a sentence")
        openSearch()
        assertEquals(Constants.TextUtils.CAP_MODE_OFF, latinIME.currentAutoCapsState, "the search is typed in lower case")
    }

    @Test fun `Enter types the first emoji found and closes the search`() {
        setText("lunch ")
        openSearch()
        type("pizza")
        key(Constants.CODE_ENTER)
        assertEquals("lunch 🍕", text)
        assertFalse(KeyboardEmojiSearch.isActive())
        assertEquals("🍕", RecentEmojis.get().first(), "a recent emoji now")
    }

    @Test fun `Enter with autocorrect off closes the search without an emoji`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTO_CORRECTION, false) }
        setText("lunch ")
        openSearch()
        type("pizza")
        key(Constants.CODE_ENTER)
        assertEquals("lunch ", text)
        assertFalse(KeyboardEmojiSearch.isActive())
    }

    @Test fun `a tapped emoji is typed and the search stays open for more`() {
        setText("ok ")
        openSearch()
        type("heart")
        val row = KeyboardEmojiSearch.results
        KeyboardEmojiSearch.pick(row[1])
        handleMessages()
        assertEquals("ok ${row[1]}", text)
        assertTrue(KeyboardEmojiSearch.isActive(), "still searching")
        assertEquals("heart", KeyboardEmojiSearch.query(), "with the same query")
        assertEquals(row, KeyboardEmojiSearch.results, "and the same row")
        KeyboardEmojiSearch.pick(row[0]); KeyboardEmojiSearch.pick(row[0])
        handleMessages()
        assertEquals("ok ${row[1]}${row[0]}${row[0]}", text, "several from one search")
        assertEquals(listOf(row[0], row[1]), RecentEmojis.get().take(2))
        type("s")
        assertEquals("hearts", KeyboardEmojiSearch.query(), "the keys still type into the search")
        assertEquals("ok ${row[1]}${row[0]}${row[0]}", text)
        assertEquals(Constants.TextUtils.CAP_MODE_OFF, latinIME.currentAutoCapsState)
        KeyboardEmojiSearch.back()
        type(" yes")
        assertEquals("ok ${row[1]}${row[0]}${row[0]} yes", text, "after the search the keys type into the field again")
    }

    @Test fun `a picked emoji after a sentence end does not capitalize the search`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTO_CAP, true) }
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES); setText("Done. ")
        openSearch()
        type("cat")
        KeyboardEmojiSearch.pick(KeyboardEmojiSearch.results[0])
        handleMessages()
        assertTrue(KeyboardEmojiSearch.isActive())
        assertEquals(Constants.TextUtils.CAP_MODE_OFF, latinIME.currentAutoCapsState)
    }

    @Test fun `back closes the search without typing anything`() {
        setText("ok ")
        openSearch()
        type("cat")
        KeyboardEmojiSearch.back()
        assertFalse(KeyboardEmojiSearch.isActive())
        assertEquals("ok ", text)
    }

    @Test fun `hiding the keyboard or another field closes it`() {
        setText("ok ")
        openSearch()
        type("cat")
        latinIME.onWindowHidden()
        assertFalse(KeyboardEmojiSearch.isActive(), "hidden")
        assertEquals("", KeyboardEmojiSearch.query())
        type("a")
        assertEquals("ok a", text, "typed into the field again")

        openSearch()
        setText("other field ")
        assertFalse(KeyboardEmojiSearch.isActive(), "a new field")
    }

    @Test fun `an empty search shows the recent emoji`() {
        RecentEmojis.add("🎉"); RecentEmojis.add("😀")
        setText("")
        openSearch()
        assertTrue(KeyboardEmojiSearch.showingRecents)
        assertEquals(listOf("😀", "🎉"), KeyboardEmojiSearch.results.take(2))
        type("x"); backspace()
        assertTrue(KeyboardEmojiSearch.showingRecents, "and again when the query is emptied")
        key(Constants.CODE_ENTER)
        assertEquals("", text, "Enter on the recent emoji types none")
    }

    @Test fun `the language key is not typed into the search`() {
        setText("ok ")
        openSearch()
        latinIME.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, KeyCode.LANGUAGE_SWITCH, 0, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
        handleMessages()
        assertEquals("ok ", text)
        assertTrue(KeyboardEmojiSearch.isActive(), "still searching")
        assertEquals("", KeyboardEmojiSearch.query(), "the language key typed nothing into the search")
    }

    @Test fun `no gesture input and no suggestion pick into the field while it is open`() {
        setText("ok ")
        openSearch()
        latinIME.onStartBatchInput(); latinIME.onEndBatchInput(helium314.keyboard.latin.common.InputPointers(48)); handleMessages()
        assertEquals("ok ", text)
        assertTrue(KeyboardEmojiSearch.isActive())
    }
}
