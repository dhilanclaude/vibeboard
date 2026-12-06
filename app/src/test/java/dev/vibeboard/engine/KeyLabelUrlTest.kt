// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.os.Looper
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.Cov2
import dev.vibeboard.engine.decode.KeyParams
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.ShadowTouch
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The moving labels in a web-address field ("Use my key centers in address fields" on, "Move keys in address fields" off, both defaults): the taps and the shapes use the
 * ordinary layout's learned centers there with no context ([KeyPriors.aliasFor]), so the labels follow them too, instead of staying printed. Synthetic numbers only: the
 * ordinary layout is played by a second signature with the same geometry, as in KeyUrlFieldTest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyLabelUrlTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()
    private val ordinary = "ordinary-layout"

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        val l = java.util.concurrent.CountDownLatch(1); VbCollect.background { l.countDown() }; l.await(20, java.util.concurrent.TimeUnit.SECONDS)
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); remove(KeyPriors.URL_PREF); remove(KeyPriors.URL_MOVE_PREF) }
    }

    @AfterTest fun after() {
        KeyPriors.urlField = false; KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT; KeyViz.resetForTest(); KeyLabels.resetForTest(); HitEngine.reset()
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private val sig get() = VbTouch.geometryFor(kb)!!.profile.signature
    private val kg get() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)
    private val view get() = ks.mainKeyboardView!!
    private fun touch(): TouchModel = TouchModel(kg, kg.keys.map { KeyParams(it.code, 0.0, 0.0, Cov2(0.22 * 0.22, 0.0, 0.286 * 0.286), 50.0) }, 0.04, 3.0, 0.002)
    private fun table(rnd: Random) = OffsetTable(ordinary, kg.keys.map {
        val al = Character.isLetterOrDigit(it.code)
        KeyOffset(it.code, if (al) (rnd.nextInt(13) - 6).toFloat() else 0f, if (al) (rnd.nextInt(13) - 6).toFloat() else 0f, 50, 0f)
    }, emptyList())

    /** an address field as a browser opens it (inputType 0x11), the layout without data of its own, learned centers under the ordinary layout's signature, free targets, moving labels */
    private fun addressField() {
        VbCollect.startField(latinIME, EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }, Settings.getValues())
        HitEngine.install(table(Random(5)))
        KeyPriors.setTouchForTest(sig, null); KeyPriors.setTouchForTest(ordinary, touch())
        KeyPriors.setMode(TapMode.FREE)
        KeyLabels.setEnabled(true); KeyLabels.attach(view)
    }

    private fun idle() { shadowOf(Looper.getMainLooper()).idle() }
    private fun settle(until: () -> Boolean) {
        val end = System.currentTimeMillis() + 4000
        idle()
        while (System.currentTimeMillis() < end) { Thread.sleep(15); idle(); if (until()) { Thread.sleep(60); idle(); return } }
    }
    private fun shown() = KeyLabels.currentForTest().filter { (_, v) -> Math.abs(v[0]) >= 0.25f || Math.abs(v[1]) >= 0.25f }

    @Test fun inAnAddressFieldTheLabelsFollowTheLearnedCentersLikeTheTaps() {
        addressField()
        assertTrue(KeyPriors.urlWanted() && !KeyPriors.wanted(), "the defaults: centers in address fields on, moving keys there off")
        assertTrue(KeyLabels.wanted(kb), "labels are wanted in an address field (they were not: they stayed printed)")
        val al = assertNotNull(KeyPriors.aliasFor(kb))
        val expected = KeyLabels.centroidsAlias(kb, al, view.keyDetectorCorrectionX(), view.keyDetectorCorrectionY()).filter { (_, v) -> Math.abs(v[0]) >= 0.25f || Math.abs(v[1]) >= 0.25f }
        assertTrue(expected.size >= 10, "the learned centers move many labels (${expected.size})")
        KeyLabels.changed()
        settle { KeyLabels.currentForTest().isNotEmpty() }
        val got = shown()
        assertEquals(expected.keys, got.keys, "the same labels move as the taps move")
        for ((c, v) in expected) for (i in 0..1) assertTrue(Math.abs(v[i] - got[c]!![i]) < 0.05f, "label ${c.toChar()}: ${v.toList()} against ${got[c]!!.toList()}")
    }

    @Test fun theAddressFieldLabelsAreTheNoContextFunctionOfTheTapsKeyByKey() {
        addressField()
        val al = assertNotNull(KeyPriors.aliasFor(kb))
        val z = assertNotNull(KeyPriors.zeroField(ordinary))
        // for the letters (all in the alias) the alias function is the ordinary layout's no-context function: the same offsets as the labels of an ordinary field without context
        val viaAlias = KeyLabels.centroidsAlias(kb, al, 0, 0)
        val viaField = KeyLabels.centroids(kb, z, 0, 0)
        for (c in 'a'.code..'z'.code) {
            val a = viaAlias[c]; val b = viaField[c]
            assertEquals(b == null, a == null, "label ${c.toChar()} present alike")
            if (a != null && b != null) for (i in 0..1) assertTrue(Math.abs(a[i] - b[i]) < 0.01f, "label ${c.toChar()}")
        }
    }

    @Test fun otherFieldsAndTheSwitchKeepTheLabelsAsBefore() {
        addressField()
        latinIME.prefs().edit { putBoolean(KeyPriors.URL_PREF, false) }
        VbCollect.startField(latinIME, EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }, Settings.getValues())
        assertFalse(KeyPriors.urlWanted()); assertFalse(KeyLabels.wanted(kb), "the switch off: the address field keeps printed labels")
        latinIME.prefs().edit { putBoolean(KeyPriors.URL_PREF, true) }
        VbCollect.startField(latinIME, EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }, Settings.getValues())
        assertFalse(KeyLabels.wanted(kb), "a password field: printed")
    }
}
