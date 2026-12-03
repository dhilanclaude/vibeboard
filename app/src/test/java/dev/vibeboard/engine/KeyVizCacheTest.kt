// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyPriorParams
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.ShadowTouch
import dev.vibeboard.typing.AcroWord
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.CapsMode
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Pictures cached per state: a field's first picture (an empty field, or a field without context) is traced once; the next field in the same state shows it at once. A picture whose
 * state differs in anything it depends on (touch model, acronym state, size, settings) is never shown for another. The benchmark prints the time from the field start to the
 * correct lines, traced and cached. Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyVizCacheTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest(); KeyViz.cacheClear()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); putString(KeyPriors.MODE_PREF, "free") }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.setMode(TapMode.FREE)
        AcroWord.trust = true; AcroWord.update("hello", CapsMode.OFF)
        KeyViz.traceTap = null
    }

    @AfterTest fun after() {
        KeyViz.traceTap = null
        latinIME.prefs().edit { remove(KeyPriors.MODE_PREF) }
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = TapMode.PROTECTED
        KeyViz.resetForTest(); KeyLabels.resetForTest(); HitEngine.reset(); KeyViz.cacheClear()
        helium314.keyboard.keyboard.KeyboardLayoutSet.onKeyboardThemeChanged()
        AcroWord.trust = AcroWord.DEFAULT; AcroWord.update("", CapsMode.OFF)
        dev.vibeboard.collect.Keep.resetForTest()
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private val w: Int get() = kb.mOccupiedWidth
    private val h: Int get() = kb.mOccupiedHeight
    private fun peaked(code: Int): KeyPrior {
        val flat = KeyPrior.flat(KeyPriorParams())
        return KeyPrior(DoubleArray(KeyPrior.CODES.size) { i -> 0.01 * flat.prob(KeyPrior.CODES[i]) + if (KeyPrior.CODES[i] == code) 0.99 else 0.0 }, 0.01, 1)
    }
    private fun snapshot(prior: KeyPrior, sigma: Double = 0.25): KeyPriors.Snapshot {
        val g = VbTouch.geometryFor(kb)!!
        val kg = ShadowTouch.keyboardGeometry(g)
        return KeyPriors.Snapshot(KeyPriors.currentState(), g.profile.signature, prior, TouchModel.simple(kg, sigma, tailWeight = 0.04, tailScale = 3.0), kg)
    }

    /** the render thread's work and the main thread's publication; the milliseconds it took (retried: the self-check at random places may refuse a picture now and then) */
    private fun enter(s: KeyPriors.Snapshot, view: View, width: Int = w): Double {
        var ms = 0.0
        for (i in 0 until 6) {
            KeyViz.fieldChanged()          // a field starts: nothing made so far belongs to it
            val t0 = System.nanoTime()
            KeyViz.runForTest(view, kb, s, width, h)
            shadowOf(Looper.getMainLooper()).idle()
            ms = (System.nanoTime() - t0) / 1e6
            if (KeyViz.pictureForTest()?.w == width && KeyViz.pictureForTest()?.lines != null && KeyViz.cacheSizeForTest() > 0) return ms
        }
        return ms
    }

    @Test fun theSecondFieldInTheSameStateShowsTheCachedPictureAtOnce() {
        KeyViz.setShapes(true)
        val s = snapshot(peaked('n'.code)); KeyPriors.publishForTest(s)
        val view = View(latinIME)
        KeyViz.cacheClear()
        val traced = enter(s, view)
        val first = KeyViz.pictureForTest()
        // the acceptance step key-shapes (33) counts pictures by this log line: its wording is part of the contract
        assertTrue(org.robolectric.shadows.ShadowLog.getLogs().any { it.tag == "VbKeyViz" && Regex("^picture in \\d+ ms \\(lines").containsMatchIn(it.msg) }, "log line 'picture in N ms (lines'")
        assertNotNull(first); assertEquals(1, KeyViz.cacheSizeForTest(), "the first picture of a field is kept")
        val hits = KeyViz.cacheHits.get()
        var cached = 0.0
        for (i in 0 until 5) { cached = enter(s, view); assertNotNull(KeyViz.frameForTest(kb, w, h), "a frame with a complete picture") }
        assertEquals(hits + 5, KeyViz.cacheHits.get(), "every later field entry in this state is a hit")
        assertSame(first!!.lines, KeyViz.pictureForTest()!!.lines, "the very lines that were traced")
        println("BORDERCACHE field start to correct lines: traced ${"%.1f".format(traced)} ms, cached ${"%.2f".format(cached)} ms")
        assertTrue(cached < traced, "cached $cached ms against traced $traced ms")
    }

    @Test fun aPictureIsNeverShownForAnotherState() {
        KeyViz.setShapes(true)
        val s = snapshot(peaked('n'.code)); KeyPriors.publishForTest(s)
        val view = View(latinIME)
        enter(s, view)
        val first = KeyViz.pictureForTest()!!
        val hits = KeyViz.cacheHits.get()
        // another touch model (an update of the learned one)
        val s2 = snapshot(peaked('n'.code), sigma = 0.35); KeyPriors.publishForTest(s2)
        enter(s2, view)
        assertEquals(hits, KeyViz.cacheHits.get(), "a new touch model: traced again")
        assertNotSame(first.lines, KeyViz.pictureForTest()!!.lines)
        // another prior
        val s3 = snapshot(peaked('e'.code)); KeyPriors.publishForTest(s3)
        enter(s3, view)
        assertEquals(hits, KeyViz.cacheHits.get(), "another prior: traced again")
        // another acronym state
        AcroWord.update("LLM", CapsMode.OFF)
        val s4 = snapshot(peaked('n'.code)); KeyPriors.publishForTest(s4)
        enter(s4, view)
        assertEquals(hits, KeyViz.cacheHits.get(), "another acronym state: traced again")
        AcroWord.update("hello", CapsMode.OFF)
        // another size
        KeyPriors.publishForTest(s)
        enter(s, view, width = w - 1)
        assertEquals(hits, KeyViz.cacheHits.get(), "another size: traced again")
        // a settings change clears the cache
        KeyViz.setExact(true); assertEquals(0, KeyViz.cacheSizeForTest()); KeyViz.setExact(false)
    }
}
