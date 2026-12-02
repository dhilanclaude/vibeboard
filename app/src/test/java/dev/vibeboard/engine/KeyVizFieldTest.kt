// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowLooper
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Nothing is drawn where the keyboard's machinery is off, and a picture belongs to the field it was made for (p2-pwshape); the layout of the overlay's text;
 * the hidden test hook ([TestHook]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyVizFieldTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init {
        ks.onCreateInputView(latinIME, true)
        ks.reloadMainKeyboard()
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private fun key(c: Char): Key = kb.getKey(c.code)!!

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); TestHook.set(false)
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        ShadowLog.reset()
    }

    @AfterTest fun after() { KeyPriors.resetForTest(); KeyViz.resetForTest(); HitEngine.reset(); TestHook.set(false); File(latinIME.filesDir, TestHook.OFFSETS_FILE).delete()
        dev.vibeboard.collect.Keep.resetForTest() }   // the last test leaves a private field open: the gate stays closed for the next test class of this JVM

    private fun startPassword() {
        val ei = EditorInfo().also { it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        VbCollect.fieldStarting(latinIME, ei)
        VbCollect.startField(latinIME, ei, Settings.getValues())
    }

    // ---- item 1: a picture of another field, or in a field without the machinery, is never shown

    @Test fun aPictureIsShownOnlyInItsOwnFieldAndOnlyWhereTheMachineryRuns() {
        val g = KeyViz.fieldGen
        assertTrue(KeyViz.mayShow(g, true), "own field, machinery on")
        assertFalse(KeyViz.mayShow(g, false), "own field, machinery off (password, e-mail, address, lock screen)")
        KeyViz.fieldChanged()
        assertFalse(KeyViz.mayShow(g, true), "the field changed since it was asked for")
        assertTrue(KeyViz.mayShow(KeyViz.fieldGen, true))
        assertFalse(KeyViz.mayShow(-1L, true), "a picture nobody stamped is never shown")
    }

    @Test fun everyStepOfOpeningAFieldChangesTheFieldStamp() {
        // an ordinary field is open; a request made now carries this stamp and its picture is published later, on the main thread
        assertTrue(VbCollect.machinery(), "an ordinary field has the machinery")
        val asked = KeyViz.fieldGen
        val ei = EditorInfo().also { it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        VbCollect.fieldStarting(latinIME, ei)               // onStartInput: before the class of the new field is known
        assertTrue(KeyViz.fieldGen != asked, "stamp changes at the start of the start")
        assertFalse(KeyViz.mayShow(KeyViz.fieldGen, true), "between fields nothing is shown, whatever class the last field had")
        val mid = KeyViz.fieldGen
        VbCollect.startField(latinIME, ei, Settings.getValues())
        assertTrue(KeyViz.fieldGen != mid, "and again when the class is set")
        assertFalse(VbCollect.machinery(), "a password field has no machinery")
        assertFalse(KeyViz.mayShow(asked, VbCollect.machinery()), "the picture asked for in the previous field is dropped")
        assertFalse(KeyViz.mayShow(KeyViz.fieldGen, VbCollect.machinery()), "and nothing is drawn in the password field whatever it was made for")
    }

    @Test fun noPictureIsShownBetweenTheEndOfAFieldAndTheNextOnesClass() {
        val g = KeyViz.fieldGen
        assertTrue(KeyViz.mayShow(g, true))
        VbCollect.fieldEnded()
        assertFalse(KeyViz.mayShow(KeyViz.fieldGen, true), "field ended")
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        assertTrue(KeyViz.mayShow(KeyViz.fieldGen, true), "the next field is open")
        VbCollect.keyboardHidden()
        assertFalse(KeyViz.mayShow(KeyViz.fieldGen, true), "keyboard hidden")
    }

    @Test fun repeatedSwitchesNeverLetAnOldPictureThrough() {
        // 60 switches ordinary -> password -> ordinary: a request stamped in the field before the switch is never showable after it
        var shown = 0
        repeat(60) {
            VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
            val asked = KeyViz.fieldGen                       // the render thread was asked for a picture in this ordinary field
            startPassword()
            if (KeyViz.mayShow(asked, VbCollect.machinery())) shown++           // ... and publishes it after the switch
            if (KeyViz.mayShow(KeyViz.fieldGen, VbCollect.machinery())) shown++ // ... or a picture asked for in the password field itself
        }
        assertEquals(0, shown)
    }

    // ---- item 3: the overlay's text line is never cut off

    private val measure = { s: String, size: Float -> s.length * size * 0.5f }

    @Test fun aShortTextIsOneLineAndALongOneWrapsToTwoThatFit() {
        val one = KeyViz.layoutText("Key-target overlay: short", 1000f, measure)
        assertEquals(1, one.lines.size); assertEquals(22f, one.size)
        val long = "Key-target overlay (lines): Key targets FREE, context in effect; dashed: the same function without context | gamma 0.50 (widths 0.30 x 0.30 key) | bold = in effect now: reach 12px (0.11 key), space 20px (0.19 key); dashed: reach 5px"
        val two = KeyViz.layoutText(long, 1000f, measure)
        assertEquals(2, two.lines.size, "two lines: ${two.lines}")
        assertTrue(two.lines.all { measure(it, two.size) <= 1000f }, "each line fits: ${two.lines.map { measure(it, two.size) }}")
        assertEquals(long.replace(" | ", "").replace(" ", ""), two.lines.joinToString("").replace(" | ", "").replace(" ", ""), "nothing is lost")
        assertTrue(two.size >= 12f)
    }

    @Test fun aTextThatEvenTwoLinesCannotHoldEndsInAnEllipsisNotInACutOffGlyph() {
        val huge = "x".repeat(900) + " " + "y".repeat(900)
        val l = KeyViz.layoutText(huge, 300f, measure)
        assertTrue(l.lines.all { measure(it, l.size) <= 300f })
    }

    // ---- item 2: the test hook

    @Test fun theFileOfTheHookIsParsed() {
        val rows = TestHook.parse(listOf("# comment", "f 0 60", "G -3.5 2  # trailing", "101 4 -5", "bad line", "x 1"))
        assertEquals(listOf('f'.code, 'g'.code, 101), rows.map { it.code })
        assertEquals(60f, rows[0].y); assertEquals(-3.5f, rows[1].x); assertEquals(4f, rows[2].x)
    }

    @Test fun theLineHasTheInputsThatAreNotText() {
        val l = TestHook.line(101, false, KeyPriors.WHY_MOVED, 1 shl 14, offsets = true, synthetic = true, gamma = 0.5)
        assertEquals("tap key=101 prior=no why=moved wordstart=0 resumed=1 offsets=yes synthetic=yes gamma=0.50 kdv=${dev.vibeboard.engine.decode.KeyDecision.VERSION}", l)
        assertTrue(TestHook.line(102, true, 0, 0, false, false, 1.0).startsWith("tap key=102 prior=yes why=none "))
    }

    @Test fun withTheHookOffTheFileIsIgnoredAndOnItReplacesTheTable() {
        val f = File(latinIME.filesDir, TestHook.OFFSETS_FILE)
        val hh = key('f').let { it.height + kb.mVerticalGap }
        f.writeText("f 0 ${(hh * 0.9f).toInt()}\n")
        TestHook.apply(latinIME.prefs(), latinIME.filesDir)
        assertFalse(TestHook.on, "off by default")
        val sig = VbTouch.geometryFor(kb)!!.profile.signature
        assertNull(TestHook.tableFor(sig))
        assertNull(HitEngine.keyHitFor(kb), "no table, no personal regions")
        latinIME.prefs().edit { putBoolean(TestHook.PREF, true) }
        TestHook.apply(latinIME.prefs(), latinIME.filesDir)
        assertTrue(TestHook.on)
        assertNotNull(TestHook.tableFor(sig))
        val hit = HitEngine.keyHitFor(kb)
        assertNotNull(hit, "the synthetic table gives the regions")
        // the center of f moved down by 0.9 of a row: a point in the printed cell of the key below f (c) a quarter of a row above its center is now f's
        val f0 = key('f'); val c0 = key('c')
        val x = f0.hitBox.centerX(); val y = c0.hitBox.centerY() - hh / 4
        assertTrue(c0.hitBox.top >= f0.hitBox.bottom - 2, "c is below f")
        assertEquals('f'.code, hit!!.detect(x, y, c0).code, "the decision follows the moved center")
        latinIME.prefs().edit { putBoolean(TestHook.PREF, false) }
        TestHook.apply(latinIME.prefs(), latinIME.filesDir)
        assertNull(HitEngine.keyHitFor(kb), "off again: the synthetic table is gone")
    }

    @Test fun theLogLineIsWrittenOnlyInAFieldWithTheMachineryAndOnlyWithTheHookOn() {
        val e = key('e')
        TestHook.set(false); TestHook.tap(kb, e, true, 0, 0)
        assertEquals(0, ShadowLog.getLogsForTag(TestHook.TAG).size, "hook off: nothing")
        TestHook.set(true)
        TestHook.tap(kb, e, true, 0, 0)
        assertEquals(1, ShadowLog.getLogsForTag(TestHook.TAG).size, "ordinary field: one line")
        ShadowLog.reset()
        startPassword()
        TestHook.tap(kb, e, false, TestHook.NOT_IN_PLAY, 0)
        assertEquals(0, ShadowLog.getLogsForTag(TestHook.TAG).size, "password field: nothing")
        // a private field (incognito) logs nothing either
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        TestHook.tap(kb, e, true, 0, 0)
        assertEquals(0, ShadowLog.getLogsForTag(TestHook.TAG).size, "private field: nothing")
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
    }
}
