// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard

import android.text.InputType
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.ShadowTouch
import dev.vibeboard.engine.HitEngine
import dev.vibeboard.engine.KeyLabels
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.KeyViz
import dev.vibeboard.engine.decode.AcronymLike
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.settings.oldDefaults
import dev.vibeboard.typing.AcroWord
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A one-shot Shift capitalizes exactly ONE letter however quickly the next letter follows, also when the two touches overlap (the second finger goes
 * down before the first is lifted, as in fast two-thumb typing), with every key-target mode. Caps Lock, Shift held while tapping (chording), the
 * Shift double tap and the automatic capital behave as before, and the acronym detection sees one capital. Real keyboard view, injected
 * multi-touch events (ACTION_POINTER_DOWN / ACTION_POINTER_UP), synthetic text only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class VbShiftRolloverTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()
    private val element get() = ks.keyboard?.mId?.element

    init {
        // a device with distinct multitouch (every phone): without it the view folds several pointers into one (NonDistinctMultitouchHelper)
        org.robolectric.Shadows.shadowOf(latinIME.packageManager).setSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN_MULTITOUCH_DISTINCT, true)
        ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard()
    }

    @BeforeTest fun reset() {
        releaseAll()
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        latinIME.prefs().edit { clear(); oldDefaults() }
        VbCollect.data()?.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest()
        AcroWord.trust = AcroWord.DEFAULT; AcroWord.update("", null)
    }

    @AfterTest fun after() {
        releaseAll()
        latinIME.prefs().edit { remove(KeyPriors.MODE_PREF) }
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = TapMode.PROTECTED
        KeyViz.resetForTest(); KeyLabels.resetForTest(); HitEngine.reset()
        AcroWord.trust = AcroWord.DEFAULT; AcroWord.update("", null)
    }

    // ---- the cases ----

    private val modes = listOf(TapMode.OFF, TapMode.PROTECTED, TapMode.BALANCED, TapMode.FREE)

    @Test fun `one Shift tap then two overlapping letters gives one capital in every key-target mode`() {
        for (mode in modes) for (autoCap in listOf(false, true)) for (trust in listOf(true, false)) {
            setUp(mode, autoCap, trust)
            tapShift()
            assertEquals(KeyboardElement.ALPHABET_MANUAL_SHIFTED, element, "$mode")
            overlap('t', 'h', firstUpFirst = true)
            assertEquals("Th", text(), "mode=$mode autoCap=$autoCap trust=$trust")
            assertEquals(KeyboardElement.ALPHABET, element, "$mode")
            // the acronym detection sees ONE capital typed with Shift: the word is not acronym-like
            assertEquals(AcronymLike.Kind.NONE, AcroWord.kindAt(ks.keyboard!!), "mode=$mode")
            // and the next letter is lowercase too
            tap('e')
            assertEquals("The", text(), "mode=$mode autoCap=$autoCap trust=$trust")
        }
    }

    @Test fun `overlapping letters lifted in the other order also give one capital`() {
        // every mode is typed before anything is judged, so that a failure names all the modes it happens in
        val got = modes.associateWith { mode -> setUp(mode, autoCap = false); tapShift(); overlap('t', 'h', firstUpFirst = false); text() }
        assertEquals(modes.associateWith { "Th" }, got)
    }

    @Test fun `quick letters that do not overlap give one capital at any gap`() {
        for (mode in modes) for (gap in listOf(0L, 20L, 34L, 60L, 100L)) {
            setUp(mode, autoCap = false)
            tapShift()
            fingerDown(1, 't'); elapse(50); fingerUp(1)
            elapse(gap)
            fingerDown(2, 'h'); elapse(50); fingerUp(2)
            settle()
            assertEquals("Th", text(), "mode=$mode gap=$gap")
        }
    }

    @Test fun `the automatic capital at a sentence start is one letter with overlapping touches`() {
        for (mode in modes) {
            setUp(mode, autoCap = true, before = "")
            assertEquals(KeyboardElement.ALPHABET_AUTOMATIC_SHIFTED, element, "$mode")
            overlap('t', 'h', firstUpFirst = true)
            assertEquals("Th", text(), "mode=$mode")
        }
    }

    @Test fun `Shift held while tapping letters capitalizes all of them, also overlapping`() {
        for (mode in modes) {
            setUp(mode, autoCap = false)
            fingerDown(0, KeyCode.SHIFT); elapse(40)
            fingerDown(1, 't'); elapse(50); fingerUp(1); elapse(60)
            fingerDown(2, 'h'); elapse(30); fingerDown(3, 'e'); elapse(30); fingerUp(2); elapse(20); fingerUp(3); elapse(40)
            fingerUp(0)
            settle()
            assertEquals("THE", text(), "mode=$mode")
            assertEquals(KeyboardElement.ALPHABET, element, "$mode")
            tap('n')
            assertEquals("THEn", text(), "mode=$mode")
        }
    }

    @Test fun `Caps Lock keeps capitals for overlapping letters and a double tap is Caps Lock`() {
        for (mode in modes) {
            setUp(mode, autoCap = false)
            tapShift(); elapse(60); tapShift()
            assertEquals(KeyboardElement.ALPHABET_SHIFT_LOCKED, element, "$mode")
            overlap('t', 'h', firstUpFirst = true)
            elapse(80); overlap('e', 'n', firstUpFirst = false)
            assertEquals("THEN", text(), "mode=$mode")
            assertEquals(KeyboardElement.ALPHABET_SHIFT_LOCKED, element, "$mode")
            tapShift(); settle()   // Caps Lock off again: every iteration starts from the same state
            assertEquals(KeyboardElement.ALPHABET, element, "$mode")
        }
    }

    @Test fun `Shift before each letter still gives capitals and the acronym detection counts them`() {
        for (mode in modes) {
            setUp(mode, autoCap = false)
            tapShift(); elapse(80); tap('g'); elapse(80)
            assertEquals(AcronymLike.Kind.NONE, AcroWord.kindAt(ks.keyboard!!), "one capital: $mode")
            tapShift(); elapse(80); tap('p'); elapse(80)
            // two capitals typed with Shift: acronym-like at the next tap
            assertEquals(AcronymLike.Kind.CAPITALS, AcroWord.kindAt(ks.keyboard!!), "two capitals: $mode")
            overlap('u', 's', firstUpFirst = true)
            assertEquals("GPus", text(), "mode=$mode")
        }
    }

    // ---- the rig ----

    /** a field holding [before] (not a sentence start when it is "ok "), the cursor at its end, with these settings */
    private fun setUp(mode: TapMode, autoCap: Boolean, trust: Boolean = true, before: String = "ok ") {
        releaseAll()
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_AUTO_CAP, autoCap)
            putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false)
            putString(KeyPriors.MODE_PREF, mode.name.lowercase())
            putBoolean(AcroWord.PREF, trust)
        }
        KeyPriors.resetForTest(); KeyPriors.setMode(mode)
        AcroWord.trust = trust; AcroWord.update("", null)
        ShadowInputMethodService.reset()
        prefix = before
        ShadowInputMethodService.text = before; ShadowInputMethodService.selectionStart = before.length; ShadowInputMethodService.selectionEnd = before.length
        val inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        ShadowInputMethodService.currentInputType = inputType
        val ei = EditorInfo().also { it.inputType = inputType }
        latinIME.mHandler.onStartInput(ei, false)
        latinIME.mHandler.onStartInputView(ei, false)
        VbCollect.startField(latinIME, ei, Settings.getValues())
        ks.updateShiftState(latinIME.currentAutoCapsState, null)
        settle()
        assertEquals(autoCap, Settings.getValues().mAutoCap, "the auto-capitalization setting is in effect")
        assertEquals(mode != TapMode.OFF, KeyPriors.enabled, "key targets on or off as asked")
        if (mode != TapMode.OFF) {
            assertEquals(mode, KeyPriors.mode, "the key-target mode is in effect")
            // the touch model of this layout (on a phone it comes from the stored statistics once the decoder is built): without one no key-target decision is in play
            val kb = ks.keyboard!!
            val g = kotlin.test.assertNotNull(VbTouch.geometryFor(kb), "geometry of ${kb.mId.element}")
            KeyPriors.setTouchForTest(g.profile.signature, TouchModel.simple(ShadowTouch.keyboardGeometry(g), 0.25, tailWeight = 0.04, tailScale = 3.0))
            kotlin.test.assertNotNull(KeyPriors.zeroFor(kb), "the key-target decision is in play for a touch (enabled=${KeyPriors.enabled} oldRule=${KeyPriors.oldRule} mode=${KeyPriors.mode} element=${kb.mId.element})")
        }
    }

    private var prefix = ""
    /** what was typed after the text the field started with */
    private fun text(): String { val t = ShadowInputMethodService.text.toString(); return if (t.startsWith(prefix)) t.substring(prefix.length) else "<field: $t>" }

    private val down = LinkedHashMap<Int, Pair<Float, Float>>()   // pointer id -> where it is (view coordinates)
    private var clock = 100_000L
    private var downTime = 0L

    private fun pointOf(code: Int): Pair<Float, Float> {
        val kb = ks.keyboard!!
        val key = (kb.getKey(code) ?: kb.getKey(Character.toUpperCase(code)))!!
        val view = ks.mainKeyboardView!!
        return (key.x + key.width / 2f + view.paddingLeft) to (key.y + key.height / 2f + view.paddingTop)
    }

    private fun event(action: Int, id: Int): MotionEvent {
        val ids = down.keys.toList()
        val props = ids.map { p -> MotionEvent.PointerProperties().apply { this.id = p; toolType = MotionEvent.TOOL_TYPE_FINGER } }.toTypedArray()
        val coords = ids.map { p -> MotionEvent.PointerCoords().apply { x = down[p]!!.first; y = down[p]!!.second; pressure = 0.4f } }.toTypedArray()
        val index = ids.indexOf(id)
        val a = when {
            ids.size == 1 -> action
            action == MotionEvent.ACTION_DOWN -> MotionEvent.ACTION_POINTER_DOWN or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            else -> MotionEvent.ACTION_POINTER_UP or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        }
        return MotionEvent.obtain(downTime, clock, a, ids.size, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
    }

    private fun fingerDown(id: Int, c: Char) = fingerDown(id, c.code)
    private fun fingerDown(id: Int, code: Int) {
        if (down.isEmpty()) downTime = clock
        down[id] = pointOf(code)
        ks.mainKeyboardView!!.onTouchEvent(event(MotionEvent.ACTION_DOWN, id))
    }

    private fun fingerUp(id: Int) {
        ks.mainKeyboardView!!.onTouchEvent(event(MotionEvent.ACTION_UP, id))
        down.remove(id)
    }

    /** time passes: the clock of the events and the main looper (posted work due in that time runs, nothing later) */
    private fun elapse(ms: Long) {
        clock += ms
        ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
    }

    private fun settle() { elapse(400); ShadowLooper.runUiThreadTasksIncludingDelayedTasks() }

    private fun tap(c: Char) { fingerDown(0, c); elapse(60); fingerUp(0); settle() }

    private fun tapShift() { fingerDown(0, KeyCode.SHIFT); elapse(60); fingerUp(0); elapse(10) }

    /** two thumbs: [a] goes down, [b] goes down 30 ms later while [a] is still down, then both are lifted 15 ms apart */
    private fun overlap(a: Char, b: Char, firstUpFirst: Boolean) {
        fingerDown(1, a); elapse(30)
        fingerDown(2, b); elapse(25)
        if (firstUpFirst) { fingerUp(1); elapse(15); fingerUp(2) } else { fingerUp(2); elapse(15); fingerUp(1) }
        settle()
    }

    private fun releaseAll() {
        down.clear()
        ks.mainKeyboardView?.onTouchEvent(MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_CANCEL, 0f, 0f, 0))
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
    }
}
