// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.core.content.edit
import dev.vibeboard.settings.oldDefaults
import dev.vibeboard.strip.EmojiWords
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.suggestions.SuggestionStripView
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** "Suggest emojis" with the real keyboard view, touch events and suggestion strip: typed, shown in the right slot, tapped. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class, VbShadowFacilitator::class, ShadowBinaryDictionaryUtils::class])
class VbEmojiStripTouchTest {
    private val ime = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()
    private val view: SuggestionStripView
    private var now = 10_000L

    init {
        val input = ks.onCreateInputView(ime, true)
        ime.updateSuggestionStripView(input)
        ks.reloadMainKeyboard()
        view = LatinIME::class.java.getDeclaredField("mSuggestionStripView").apply { isAccessible = true }.get(ime) as SuggestionStripView
    }

    private fun cancelTouches() { ks.mainKeyboardView?.onTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)) }

    @BeforeTest fun start() {
        cancelTouches()
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        FakeDictionary.reset()
        FakeDictionary.typing["pizza"] = listOf(word("pizza"), word("pizzas", 900000), word("piazza", 800000))
        FakeDictionary.defaultTyping = listOf(word("so"), word("song", 900000))
        FakeDictionary.nextWord = listOf(word("the"), word("and", 900000), word("is", 800000))
        EmojiWords.setForTest(mapOf("pizza" to EmojiWords.Entry("🍕", 4.0)))
        field()
    }

    private fun field(on: Boolean = true) {
        ime.prefs().edit { clear(); oldDefaults(); putBoolean(Settings.PREF_SUGGEST_EMOJIS, on) }
        ShadowInputMethodService.text = ""; ShadowInputMethodService.selectionStart = 0; ShadowInputMethodService.selectionEnd = 0
        ShadowInputMethodService.currentInputType = InputType.TYPE_CLASS_TEXT
        val ei = EditorInfo(); ei.inputType = InputType.TYPE_CLASS_TEXT
        ime.mHandler.onStartInput(ei, false); ime.mHandler.onStartInputView(ei, false)
        ks.updateShiftState(ime.currentAutoCapsState, null)
        settle()
    }

    @AfterTest fun end() { cancelTouches(); FakeDictionary.reset(); EmojiWords.setForTest(null) }

    private fun settle() { repeat(4) { ShadowLooper.idleMainLooper(300, java.util.concurrent.TimeUnit.MILLISECONDS) } }

    private fun tap(code: Int) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(600)); now += 600
        val key = ks.keyboard!!.let { it.getKey(code) ?: it.getKey(Character.toUpperCase(code)) }!!
        fun touch(action: Int) = ks.mainKeyboardView!!.onTouchEvent(MotionEvent.obtain(now, now, action, key.x + key.width / 2f, key.y + key.height / 2f, 0))
        touch(MotionEvent.ACTION_DOWN); now += 40; touch(MotionEvent.ACTION_UP)
    }

    private fun type(s: String) = s.forEach { tap(it.code); settle() }

    private val words get() = (SuggestionStripView::class.java.getDeclaredField("suggestionsStrip").apply { isAccessible = true }.get(view) as ViewGroup)
        .let { g -> (0 until g.childCount).map { g.getChildAt(it) }.filterIsInstance<TextView>() }
    private val slots get() = words.map { it.text?.toString()?.lowercase() ?: "" }

    @Test fun `typed and tapped`() {
        type("pizza")
        assertEquals(listOf("pizzas", "pizza", "🍕"), slots)
        words.last().performClick(); settle()
        assertEquals("🍕", ShadowInputMethodService.text)
        type("so")
        assertEquals("🍕 so", ShadowInputMethodService.text)
        assertNotEquals("🍕", slots.last())
    }

    @Test fun `after a space`() {
        type("pizza ")
        assertEquals(listOf("and", "the", "🍕"), slots)
        words.last().performClick(); settle()
        assertEquals("pizza 🍕", ShadowInputMethodService.text.lowercase())
    }

    @Test fun `after a space without predictions`() {
        FakeDictionary.nextWord = emptyList()
        type("pizza ")
        assertEquals("🍕", slots.lastOrNull(), "$slots")
    }

    @Test fun `with the switch off`() {
        field(on = false)
        type("pizza")
        assertEquals(listOf("pizzas", "pizza", "piazza"), slots)
    }
}
