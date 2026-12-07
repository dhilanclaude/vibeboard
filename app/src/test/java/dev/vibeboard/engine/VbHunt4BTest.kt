// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.VbTouch
import dev.vibeboard.layout.PopupTestKit
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowProximityInfo
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.latin.LatinIME
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Hunt 4, area B: key targets. Synthetic keyboards only. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class VbHunt4BTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)

    private fun kb(layout: String, e: KeyboardElement): Keyboard = PopupTestKit.build(latinIME, layout, e)

    private fun letterKeys(k: Keyboard) = k.sortedKeys.filter { !it.isSpacer && it.code > 0 && Character.isLetter(it.code) }

    /** control for the race test: one thread alone gets the right geometry every time */
    @Test fun geometryForSingleThreadControl() {
        val a = kb("qwerty", KeyboardElement.ALPHABET)
        val b = kb("azerty", KeyboardElement.ALPHABET)
        val sigA = VbTouch.geometryUncached(a)!!.profile.signature
        val sigB = VbTouch.geometryUncached(b)!!.profile.signature
        repeat(1000) {
            assertEquals(sigA, VbTouch.geometryFor(a)!!.profile.signature)
            assertEquals(sigB, VbTouch.geometryFor(b)!!.profile.signature)
        }
    }

    /** geometryFor keeps its one-keyboard cache in two plain fields: two threads asking for two keyboards can pair one keyboard with the other's geometry. */
    @Test fun geometryForNeverReturnsTheGeometryOfAnotherKeyboard() {
        val a = kb("qwerty", KeyboardElement.ALPHABET)
        val b = kb("azerty", KeyboardElement.ALPHABET)
        val sigA = VbTouch.geometryUncached(a)!!.profile.signature
        val sigB = VbTouch.geometryUncached(b)!!.profile.signature
        assertTrue(sigA != sigB, "the two layouts have different signatures")
        val wrong = java.util.concurrent.atomic.AtomicInteger()
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val t = Thread {
            while (!stop.get()) { if (VbTouch.geometryFor(b)?.profile?.signature != sigB) wrong.incrementAndGet() }
        }
        t.start()
        val end = System.currentTimeMillis() + 20000
        while (System.currentTimeMillis() < end && wrong.get() == 0) { if (VbTouch.geometryFor(a)?.profile?.signature != sigA) wrong.incrementAndGet() }
        stop.set(true); t.join()
        assertEquals(0, wrong.get(), "geometryFor returned another keyboard's geometry")
    }
}

/** The erase of the collected data while the key targets are held still (Pause key resizing): the frozen function must go too. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [helium314.keyboard.ShadowInputMethodService::class, org.robolectric.shadows.ShadowLooper::class])
class VbHunt4BPausedEraseTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = helium314.keyboard.keyboard.KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @kotlin.test.BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        helium314.keyboard.ShadowInputMethodService.reset()
        dev.vibeboard.collect.VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest()
        dev.vibeboard.collect.VbCollect.startField(latinIME, android.view.inputmethod.EditorInfo(), helium314.keyboard.latin.settings.Settings.getValues())
        KeyPriors.setMode(dev.vibeboard.engine.decode.TapMode.PROTECTED)
    }

    @kotlin.test.AfterTest fun after() {
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = dev.vibeboard.engine.decode.TapMode.PROTECTED
        KeyViz.resetForTest(); KeyLabels.resetForTest(); HitEngine.reset()
    }

    @Test fun eraseWhileHeldStillDropsTheFrozenFunctionToo() {
        val kb = ks.keyboard!!
        val g = VbTouch.geometryFor(kb)!!
        val sig = g.profile.signature
        val kg = dev.vibeboard.shadow.ShadowTouch.keyboardGeometry(g)
        KeyPriors.setTouchForTest(sig, dev.vibeboard.engine.decode.TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0))
        assertTrue(KeyPriors.zeroFor(kb) != null, "a function exists before the hold")
        KeyPriors.setPauseState(KeyPriors.PauseState.LOCKED)
        assertTrue(KeyPriors.zeroFor(kb) != null, "frozen during the hold")
        KeyPriors.forget()
        assertTrue(!KeyPriors.hasTouchForTest(sig))
        assertEquals(null, KeyPriors.zeroFor(kb), "after the erase no function built from the erased statistics may decide, held or not")
    }
}
