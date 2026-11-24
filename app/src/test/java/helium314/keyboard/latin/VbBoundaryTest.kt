// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Intent
import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.engine.personal.Boundary
import dev.vibeboard.personal.VbPersonal
import dev.vibeboard.predict.VbPredict
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Sentence, line and message starts through the real input path: the personal store's start counts and the in-memory previous message. All text here is
 * synthetic; the name is made up.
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
class VbBoundaryTest : VbInputHarness() {
    private val m get() = VbPersonal.model
    private var clock = 1_000_000L

    @BeforeTest fun on() {
        VbPersonal.resetForTest()
        VbPersonal.lockedForTest = false
        VbPersonal.inlineForTest = true
        VbPersonal.init(latinIME)
        VbPredict.init(latinIME)
        VbPredict.fieldClassForTest = { 0 }
        VbPredict.lockedForTest = false
        VbPredict.nowForTest = { clock }
        VbPredict.messages.clear(); VbPredict.messages.startField(null)
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTO_CORRECTION, false); putBoolean(VbTypingSettings.PREF_PREV_MESSAGE_CONTEXT, true) }
        ShadowInputMethodService.currentImeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_ENTER_ACTION   // Enter types a line break
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
    }

    @AfterTest fun off() {
        VbPersonal.lockedForTest = null; VbPersonal.inlineForTest = false; VbPersonal.resetForTest()
        VbPredict.fieldClassForTest = null; VbPredict.lockedForTest = null; VbPredict.nowForTest = null
        VbPredict.messages.clear(); VbPredict.messages.startField(null)
    }

    /** the app empties the field (a send): the editor's text goes and the cursor moves to 0 without the keyboard doing it */
    private fun appEmptiesField() {
        ShadowInputMethodService.text = ""
        setCursorPosition(0)
    }

    @Test fun theStoreCountsTheNameAfterThanksAndALineBreak() {
        repeat(2) {
            type("see you there.\nthanks,\nzorvan ")
            setText("")
        }
        assertEquals(2.0, m.startCountOf("zorvan", Boundary.LINE, "thanks"), 1e-3, "after \"thanks,\" and a line break")
        assertEquals(2.0, m.startCountOf("thanks", Boundary.LINE, "there"), 1e-3)
        assertEquals(2.0, m.startCountOf("see", Boundary.FIELD), 1e-3)
        assertTrue(m.continuations(listOf("thanks", Boundary.marker(Boundary.LINE)), 3, knownOnly = true).contains("zorvan"))
        // a sentence end inside a line
        type("ok. sure ")
        setText("")
        assertEquals(1.0, m.startCountOf("sure", Boundary.SENTENCE, "ok"), 1e-3)
        assertEquals(0.0, m.countOf("sure", "ok"), 1e-9, "no pair across a sentence end")
    }

    @Test fun nothingAboutStartsIsCountedInPrivateFields() {
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        type("see you there.\nthanks,\nzorvan ")
        setText("")
        assertEquals(0, m.counts().starts)
    }

    @Test fun aSentMessageIsKeptInMemoryAndTheNextMessageStartsWithIt() {
        type("see you at noon ")   // the space makes "noon" a kept word, so the store has the word before the next message's start
        appEmptiesField()
        assertEquals(1, VbPredict.messages.size)
        assertEquals("see you at noon\n", VbPredict.messages.prefix(VbPredict.messages.currentField, clock))
        // the store learns the next message's first word as a message start after the previous message's last word
        type("ok great ")
        appEmptiesField()
        assertEquals(1.0, m.startCountOf("ok", Boundary.FIELD, "noon"), 1e-3)
        assertEquals("see you at noon\nok great\n", VbPredict.messages.prefix(VbPredict.messages.currentField, clock))
    }

    @Test fun anAppThatRestartsTheFieldAtASendCountsToo() {
        type("see you at noon")
        setText("")   // the same field starts again, empty
        assertEquals("see you at noon\n", VbPredict.messages.prefix(VbPredict.messages.currentField, clock))
    }

    /** an empty field gets sentence-start suggestions, not the start suggestions' hint (the hint stays where the user set their own or switched the feature off) */
    private fun starts() = (0..1023).sumOf { VbCollect.data()!!.stats.counterTotal("sc.$it.pred.start_field") }   // a scorecard counter: the arm is in its name

    @Test fun anEmptyFieldAsksForSentenceStartSuggestions() {
        val n = starts()
        setText("")                                                          // a field starts, empty: the strip is asked for start suggestions, not left at the hint
        assertEquals(n + 1, starts())
    }

    @Test fun theFirstWordOfANewMessageAfterAFieldRestartIsAskedForToo() {
        type("see you at noon")
        val n = starts()
        setText("")                                                          // the chat app restarts its text field when a message is sent
        assertEquals(n + 1, starts())
        type(" ")                                                            // the first typed space is one space, not two (the regression of the first attempt)
        assertEquals(" ", text)
    }

    @Test fun theUsersOwnStartSuggestionsStayInAnEmptyField() {
        latinIME.prefs().edit { putString(Settings.PREF_VB_START_SUGGESTION_PREFIX + 2, "on my way") }
        val n = starts()
        setText("")
        handleMessages()
        assertTrue("on my way" in strip, "$strip")
        assertEquals(n, starts(), "nothing replaces them")
    }

    @Test fun droppedAfterFiveMinutesOnAnotherFieldOrWhenTheScreenGoesOff() {
        type("see you at noon"); appEmptiesField()
        clock += 5 * 60_000L + 1
        assertEquals("", VbPredict.messages.prefix(VbPredict.messages.currentField, clock))
        type("see you at noon"); appEmptiesField()
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE)   // another field
        assertEquals(0, VbPredict.messages.size)
        type("see you at noon"); appEmptiesField()
        assertEquals(1, VbPredict.messages.size)
        // the screen-off receiver is registered on the application and drops the memory
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val receivers = shadowOf(app).registeredReceivers.filter { it.intentFilter.hasAction(Intent.ACTION_SCREEN_OFF) }
        assertEquals(1, receivers.size, "one screen-off receiver")
        receivers.single().broadcastReceiver.onReceive(app, Intent(Intent.ACTION_SCREEN_OFF))
        assertEquals(0, VbPredict.messages.size)
    }

    @Test fun neverInPrivateFieldsWhileLockedOrWithTheSwitchOff() {
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        type("secret words"); appEmptiesField()
        assertEquals(0, VbPredict.messages.size)
        setInputType(InputType.TYPE_CLASS_TEXT)
        VbPredict.fieldClassForTest = { 3 }   // a field class the logs exclude (incognito)
        type("secret words"); appEmptiesField()
        assertEquals(0, VbPredict.messages.size)
        VbPredict.fieldClassForTest = { 0 }
        VbPredict.lockedForTest = true
        type("secret words"); appEmptiesField()
        assertEquals(0, VbPredict.messages.size)
        VbPredict.lockedForTest = false
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_PREV_MESSAGE_CONTEXT, false) }
        type("secret words"); appEmptiesField()
        assertEquals(0, VbPredict.messages.size)
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_PREV_MESSAGE_CONTEXT, true) }
        setText("")
        type("open words"); appEmptiesField()
        assertEquals(1, VbPredict.messages.size)
    }
}
