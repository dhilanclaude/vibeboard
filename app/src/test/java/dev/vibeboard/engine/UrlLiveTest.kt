// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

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
import dev.vibeboard.typing.UrlWord
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyDetector
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.CapsMode
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * "Recognize web addresses while typing" through the live path (key detector -> PriorTouch -> KeyPriors.decide), as the acronym setting is tested ([AcroLiveTest]): with the setting
 * off a web address is decided exactly as an ordinary word (every sampled point, the same key); with it on the context weight is reduced there and only there (the same reduced
 * weight as in an acronym: one flag of one pipeline, so the key shapes follow); ordinary writing that has periods, slashes and digits in it is decided as before. A prior that is
 * sure of one letter makes the difference visible. Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class UrlLiveTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); putString(KeyPriors.MODE_PREF, "free") }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.setMode(TapMode.FREE)
        UrlWord.trust = true; UrlWord.reset(); AcroWord.trust = true; AcroWord.update("", CapsMode.OFF)
        KeyPriors.setTouchForTest(sig, touch())
        KeyPriors.publishForTest(KeyPriors.Snapshot(KeyPriors.currentState(), sig, peaked('n'.code), touch(), kg))
    }

    @AfterTest fun after() {
        latinIME.prefs().edit { remove(KeyPriors.MODE_PREF) }
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = TapMode.PROTECTED
        KeyViz.resetForTest(); KeyLabels.resetForTest(); HitEngine.reset()
        UrlWord.trust = UrlWord.DEFAULT; UrlWord.reset(); AcroWord.trust = AcroWord.DEFAULT; AcroWord.update("", CapsMode.OFF)
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private val sig get() = VbTouch.geometryFor(kb)!!.profile.signature
    private val kg get() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)
    private fun touch() = TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0)
    private fun peaked(code: Int): KeyPrior {
        val flat = KeyPrior.flat(KeyPriorParams())
        return KeyPrior(DoubleArray(KeyPrior.CODES.size) { i -> 0.01 * flat.prob(KeyPrior.CODES[i]) + if (KeyPrior.CODES[i] == code) 0.99 else 0.0 }, 0.01, 1)
    }

    /** the key every sampled point gets through a new touch of the key detector */
    private fun tapMap(): List<Key?> {
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val out = ArrayList<Key?>()
        for (y in 0 until kb.mOccupiedHeight step 3) for (x in 0 until kb.mOccupiedWidth step 3) { d.vbRefresh(); out.add(d.detectHitKey(x, y)) }
        return out
    }

    private fun zeroMap(): List<Key?> {
        val z = KeyPriors.zeroFor(kb)!!
        val out = ArrayList<Key?>()
        for (y in 0 until kb.mOccupiedHeight step 3) for (x in 0 until kb.mOccupiedWidth step 3) {
            val stock = KeyDetector.stockKeyAt(kb, x, y)
            out.add(if (stock == null) null else KeyPriors.decideZero(z, kb, x, y, stock, stock, null))
        }
        return out
    }

    private fun differ(a: List<Key?>, b: List<Key?>) = a.indices.count { a[it] !== b[it] }
    private fun token(t: String, field: Boolean = false) { UrlWord.update(t, field) }
    private fun count(name: String): Long = VbCollect.data()!!.stats.counterTotal(name)

    @Test fun withTheSettingOffAWebAddressIsDecidedExactlyLikeAnyOtherWord() {
        UrlWord.trust = false
        token("hello"); val ordinary = tapMap()
        for (t in listOf("https://exa", "www.exa", "github.com/tor", "sam@ex")) { token(t); assertEquals(0, differ(tapMap(), ordinary), "off: $t decided like a word") }
        assertTrue(differ(ordinary, zeroMap()) > 0, "the prior changes keys (else the test proves nothing)")
    }

    @Test fun withTheSettingOnTheContextIsReducedInAWebAddressOnly() {
        token("hello"); val ordinary = tapMap()
        val zero = zeroMap()
        token("https://exa"); val url = tapMap()
        assertTrue(differ(url, ordinary) > 0, "a web address is decided with less context")
        assertTrue(differ(url, zero) < differ(ordinary, zero), "closer to the decision without context")
        // every cue is the same mode
        for (t in listOf("www.exa", "github.com/tor", "bbc.co.uk", "sam.jones@ex", "example.xyzq/pa")) { token(t); assertEquals(0, differ(tapMap(), url), "$t: the same reduced weight") }
        token("hello")
        // the flag is the acronym's (one pipeline: the shapes, the labels and the hit regions follow it), the factor is the address's own: milder than the acronym's
        token("hello"); AcroWord.update("LLM", CapsMode.OFF)
        val acro = tapMap()
        assertTrue(differ(acro, zero) < differ(url, zero), "an acronym is reduced further than an address")
        assertTrue(differ(acro, url) > 0)
        AcroWord.update("", CapsMode.OFF)
        token("https://exa"); assertEquals(0, differ(tapMap(), url), "back in the address: the address's factor again (the caches keep one function per factor)")
        // ordinary writing is decided as before
        for (t in listOf("e.g.", "e.g.the", "U.S.", "3.14", "10.30", "wait...ok", "end.Next", "and/or", "km/h", "so.what?", "github.c", "github.community", "@name", "hello")) {
            token(t); assertEquals(0, differ(tapMap(), ordinary), "$t is no web address")
        }
    }

    @Test fun theModeEndsAtASpaceAndAtABackspaceIntoTheCue() {
        token("https://exa"); assertTrue(UrlWord.reduces()); assertTrue(KeyPriors.acroNow(kb))
        token(""); assertFalse(UrlWord.reduces()); assertFalse(KeyPriors.acroNow(kb))
        token("github.com"); assertTrue(KeyPriors.acroNow(kb))
        token("github.c"); assertFalse(KeyPriors.acroNow(kb), "a Backspace into the cue: the word is an ordinary word again")
        UrlWord.trust = false; token("github.com"); assertFalse(KeyPriors.acroNow(kb), "off: the picture stays the full-context one"); assertTrue(UrlWord.inAddress(), "but the shadow counters still see it")
    }

    @Test fun anAddressFieldWithMovingKeysIsAnAddressFromTheFirstCharacter() {
        token("", true); assertTrue(UrlWord.reduces())
        token("wik", true); assertTrue(UrlWord.reduces())
        UrlWord.reset(); assertFalse(UrlWord.reduces(), "a field ends")
    }

    @Test fun theCountersSeparateEntriesEndsFalseTriggersAndWhatActed() {
        val e0 = count("url.entries"); val s0 = count("url.entries.scheme"); val d0 = count("url.entries.domain"); val w0 = count("url.entries.www")
        val n0 = count("url.ended"); val sus0 = count("url.ended.suspect"); val dom0 = count("url.ended.domain_only"); val l0 = count("url.left")
        token("see"); token("https://"); token("https://e"); token("https://ex.org/a"); token("")
        assertEquals(1L, count("url.entries") - e0); assertEquals(1L, count("url.entries.scheme") - s0)
        assertEquals(1L, count("url.ended") - n0); assertEquals(0L, count("url.ended.suspect") - sus0, "a whole address")
        token("www."); token("")                                    // only the cue was typed
        assertEquals(1L, count("url.entries.www") - w0); assertEquals(1L, count("url.ended.suspect") - sus0)
        token("github.com"); token("")                              // a bare domain that never grew a path
        assertEquals(1L, count("url.entries.domain") - d0); assertEquals(1L, count("url.ended.domain_only") - dom0)
        token("sam@"); token("sam"); assertEquals(1L, count("url.left") - l0, "a Backspace into the cue")
        assertEquals(e0 + 4, count("url.entries"))
        val f0 = count("url.flicker")
        token("self.co"); token("self.col"); token("self.column_1"); token("")   // on for one key only: no entry, no end
        assertEquals(1L, count("url.flicker") - f0); assertEquals(e0 + 4, count("url.entries")); assertEquals(n0 + 3, count("url.ended"))
        // what acted: the touches of a web address, counted with the setting on, then the shadow with it off
        token("https://exa"); val t0 = count("url.taps"); val c0 = count("url.changed.on")
        tapMap()
        assertTrue(count("url.taps") > t0, "the touches in the mode are counted"); assertTrue(count("url.changed.on") > c0, "and those the reduced weight changed")
        UrlWord.trust = false; val c1 = count("url.changed.off"); val t1 = count("url.taps"); tapMap()
        assertTrue(count("url.changed.off") > c1, "the shadow counts them with the setting off"); assertTrue(count("url.taps") > t1)
        assertEquals(0L, count("url.skipped_learn")); UrlWord.trust = true
        assertTrue(UrlWord.skipsLearning("torvalds")); assertEquals(1L, count("url.skipped_learn"))
        UrlWord.trust = false; assertFalse(UrlWord.skipsLearning("torvalds")); assertEquals(1L, count("url.would_skip_learn"))
        UrlWord.trust = true; token("hello")
        assertFalse(UrlWord.skipsLearning("torvalds"), "an ordinary word is learned")
        assertTrue(UrlWord.skipsLearning("https")); assertTrue(UrlWord.skipsLearning("WWW"), "the words that start an address are never learned")
    }

    @Test fun anOrdinaryWordCountsNothing() {
        val before = listOf("url.entries", "url.taps", "url.ended", "url.letters").map { count(it) }
        token("hello"); token("e.g."); token("3.14"); token(""); tapMap()
        assertEquals(before, listOf("url.entries", "url.taps", "url.ended", "url.letters").map { count(it) })
    }
}
