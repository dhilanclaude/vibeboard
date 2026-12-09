// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import dev.vibeboard.settings.oldDefaults
import android.os.Handler
import android.os.Message
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.typing.TextReplacements
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowInputMethodService.Companion.composingEnd
import helium314.keyboard.ShadowInputMethodService.Companion.composingStart
import helium314.keyboard.ShadowInputMethodService.Companion.selectionEnd
import helium314.keyboard.ShadowInputMethodService.Companion.selectionStart
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.MainKeyboardView
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.FakeDictionary.shortcut
import helium314.keyboard.latin.FakeDictionary.whitelisted
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.common.StringUtils
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.inputlogic.InputLogic
import helium314.keyboard.latin.suggestions.SuggestedWords
import helium314.keyboard.latin.utils.ScriptUtils
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowLog
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
/** Shared helpers for the Vibeboard InputLogic-level tests. */
abstract class VbInputHarness {
    protected val latinIME = Robolectric.setupService(LatinIME::class.java)
    protected val inputLogic get() = latinIME.mInputLogic
    protected val text get() = ShadowInputMethodService.text
    protected val suggestedWords: SuggestedWords get() = inputLogic.mSuggestedWords
    protected val strip get() = suggestedWords.suggestedWordInfoList.map { it.word }
    protected val composerReader = InputLogic::class.java.getDeclaredField("mWordComposer").apply { isAccessible = true }
    protected val composer get() = composerReader.get(inputLogic) as WordComposer

    init {
        ShadowLog.setupLogging()
        ShadowLog.stream = System.out
    }

    @BeforeTest fun resetHarness() {
        dev.vibeboard.collect.SaveHub.resetForTest()   // no round of an earlier test is left waiting for this one (the hub's timer is off in unit tests: SaveHub)
        dev.vibeboard.collect.Keep.resetForTest(); dev.vibeboard.collect.Keep.lateMs = 0L   // the gate open; timing right after a private field kept in these tests
        // the double space period countdown starts at 0, which counts as running while the clock is young
        android.os.SystemClock.setCurrentTimeMillis(3_600_000L)
        vbCurrentScript = ScriptUtils.SCRIPT_LATIN
        ShadowInputMethodService.reset()
        FakeDictionary.reset()
        VbShadowFacilitator.learnedWords.clear(); VbShadowFacilitator.restoredWords.clear(); VbShadowFacilitator.takenBackWords.clear()
        TextReplacements.clear()
        dev.vibeboard.typing.LearnedCorrections.resetForTest() // learned corrections start empty in every test (the model is global)
        dev.vibeboard.personal.VbPersonal.resetForTest() // the personal store is not in use in these tests (VbPersonalStoreTest switches it on): a word typed once would be known at once
        FakeKeyboard.element = KeyboardElement.ALPHABET
        latinIME.prefs().edit {
            clear(); oldDefaults()   // the tests of this harness were written for the defaults of the builds before generation 1
            putBoolean(Settings.PREF_MORE_AUTO_CORRECTION, true) // autocorrection on in every field, unless a test says otherwise
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, true) // HeliBoard behavior; VbBackspaceAutocorrectTest and VbHeldBackspaceTest use Vibeboard's default (off)
        }
        if (urlDetection) latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        setText("")
    }

    /** a subclass that sets this runs the same tests with "URL detection" on (see VbUrlDetectionRunTest) */
    protected open val urlDetection: Boolean get() = false

    // ---------- helpers ----------

    protected fun type(text: String) = text.forEach { key(it.code) }

    /** types the text with Shift pressed for the first letter, like the keyboard does */
    protected fun typeShifted(text: String) {
        FakeKeyboard.element = KeyboardElement.ALPHABET_MANUAL_SHIFTED
        key(text.first().uppercaseChar().code)
        FakeKeyboard.element = KeyboardElement.ALPHABET
        type(text.drop(1))
    }

    protected fun key(codePoint: Int) {
        latinIME.onEvent(Event.createEventForCodePointFromUnknownSource(codePoint))
        handleMessages()
    }

    /** a key press with touch coordinates, the way the keyboard view reports it */
    protected fun keyAt(codePoint: Int, x: Int, y: Int) {
        latinIME.onEvent(Event.createSoftwareKeypressEvent(codePoint, 0, x, y, false))
        handleMessages()
    }

    /** types the letters with touch coordinates that depend on the letter: x = 3 * code point */
    protected fun typeAt(text: String) = text.forEach { if (it == ' ') key(it.code) else keyAt(it.code, it.code * 3, 200) }

    protected fun backspace() {
        latinIME.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, KeyCode.DELETE, 0, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
        handleMessages()
    }

    /** one key repeat of the held Backspace key, [afterMs] after the previous event */
    protected fun backspaceRepeat(afterMs: Long = 50) {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(afterMs))
        latinIME.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, KeyCode.DELETE, 0, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, true))
        handleMessages()
    }

    /** the Backspace key goes up, as KeyboardActionListenerImpl.onReleaseKey reports it */
    protected fun releaseBackspace() {
        latinIME.vbOnBackspaceReleased()
        handleMessages()
    }

    /** like tapping the suggestion in the strip */
    protected fun pick(word: String) {
        val info = suggestedWords.suggestedWordInfoList.first { it.word == word }
        latinIME.pickSuggestionManually(info)
        handleMessages()
    }

    protected fun setInputType(inputType: Int) {
        ShadowInputMethodService.currentInputType = inputType
        setText(text)
    }

    protected fun setText(newText: String) {
        ShadowInputMethodService.text = newText
        selectionStart = newText.length
        selectionEnd = selectionStart
        composingStart = -1
        composingEnd = -1
        val ei = EditorInfo()
        ei.inputType = ShadowInputMethodService.currentInputType
        ei.imeOptions = ShadowInputMethodService.currentImeOptions
        latinIME.mHandler.onStartInput(ei, false)
        latinIME.mHandler.onStartInputView(ei, false)
        handleMessages()
    }

    protected fun setCursorPosition(position: Int) {
        val oldStart = selectionStart
        val oldEnd = selectionEnd
        selectionStart = position
        selectionEnd = position
        latinIME.onUpdateSelection(oldStart, oldEnd, position, position, composingStart, composingEnd)
        handleMessages()
    }

    /** an editor that applies batches late tells about the changes afterwards; delivers one pending onUpdateSelection, true if there was one */
    protected fun deliverEditorUpdates(): Boolean {
        val u = ShadowInputMethodService.pendingUpdates.firstOrNull() ?: return false
        ShadowInputMethodService.pendingUpdates.removeAt(0)
        latinIME.onUpdateSelection(u[0], u[1], u[2], u[3], u[4], u[5])
        return true
    }

    protected fun handleMessages() {
        var rounds = 0
        while (rounds++ < 1000) {
            if (deliverEditorUpdates()) continue
            val msg = vbNextMessage() ?: break
            latinIME.mHandler.handleMessage(msg)
        }
    }
}


internal var vbCurrentScript = ScriptUtils.SCRIPT_LATIN
/** The fake handler's queues. Any thread may post to a real Handler (the collection's, the decoder's and the model's threads do), so these are copy-on-write lists and every take or removal goes through [vbNextMessage] or the list's own lock: a plain ArrayList lost an element under a concurrent add and the test thread read a null message ("msg is null"). */
internal val vbMessages = java.util.concurrent.CopyOnWriteArrayList<Message>()
internal val vbDelayedMessages = java.util.concurrent.CopyOnWriteArrayList<Message>()

/** the next message to handle (immediate ones first), or null when none waits; atomic against posts and removals from other threads */
internal fun vbNextMessage(): Message? = synchronized(vbMessages) {
    if (vbMessages.isNotEmpty()) vbMessages.removeAt(0) else if (vbDelayedMessages.isNotEmpty()) vbDelayedMessages.removeAt(0) else null
}

/** the keyboard element the fake keyboard reports, i.e. the shift state */
internal object FakeKeyboard {
    var element = KeyboardElement.ALPHABET

    fun keyboard(): Keyboard {
        val params = KeyboardParams()
        params.GRID_HEIGHT = 1
        params.GRID_WIDTH = 1
        params.mId = KeyboardLayoutSet.getFakeKeyboardId(element)
        return Keyboard(params)
    }
}

private val fakeMainKeyboardView: MainKeyboardView by lazy {
    Mockito.mock(MainKeyboardView::class.java).also { view -> Mockito.`when`(view.keyboard).thenAnswer { FakeKeyboard.keyboard() } }
}

@Implements(Handler::class)
class VbShadowHandler {
    @Implementation
    fun sendMessage(message: Message): Boolean {
        // the suggestion lookup of InputLogicHandler runs on its own thread: run it right here
        if (message.obj is Runnable) (message.obj as Runnable).run() else vbMessages.add(message)
        return true
    }
    @Implementation
    fun sendMessageDelayed(message: Message, delay: Long): Boolean {
        vbDelayedMessages.add(message)
        return true
    }
    /** what the real handler answers about its queue: the keyboard asks whether a suggestion update is still pending (hasPendingUpdateSuggestions) before it commits a word */
    @Implementation
    fun hasMessages(what: Int): Boolean = vbMessages.any { it.what == what } || vbDelayedMessages.any { it.what == what }
    @Implementation
    fun removeMessages(what: Int) { synchronized(vbMessages) { vbMessages.removeAll { it.what == what }; vbDelayedMessages.removeAll { it.what == what } } }
}

@Implements(KeyboardSwitcher::class)
class VbShadowKeyboardSwitcher {
    @Implementation
    fun getMainKeyboardView(): MainKeyboardView = fakeMainKeyboardView
    @Implementation
    fun setKeyboard(keyboardId: Int, toggleState: KeyboardSwitcher.KeyboardSwitchState) = Unit
    @Implementation
    fun setOneHandedModeEnabled(enabled: Boolean, force: Boolean) = Unit
    @Implementation
    fun getCurrentKeyboardScript() = vbCurrentScript
}
