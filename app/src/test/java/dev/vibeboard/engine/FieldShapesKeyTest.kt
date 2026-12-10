// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.FieldClass
import dev.vibeboard.collect.Keep
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.Cov2
import dev.vibeboard.engine.decode.KeyParams
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.ShadowTouch
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyDetector
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.Assume
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowLooper
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The engine side of "Key shapes by field type": the learned centers of a machinery class follow [KeyPriors.classLearned]; a class without the machinery borrows the
 * ordinary layout's centers with its shapes switch on; the text caches are dropped; a password field leaves no hook line. Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class FieldShapesKeyTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()
    private val ordinary = "ordinary-layout"

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        drainBackground()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); remove(KeyPriors.URL_PREF); remove("vb_shapes_email"); remove("vb_shapes_password"); remove("vb_shift_password") }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.enabled = true
    }

    @AfterTest fun after() {
        Keep.setPrivate(false)
        TestHook.apply(latinIME.prefs().also { it.edit { putBoolean(TestHook.PREF, false) } }, null)
        KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT; KeyViz.resetForTest(); HitEngine.reset()
    }

    private fun drainBackground() { val l = java.util.concurrent.CountDownLatch(1); VbCollect.background { l.countDown() }; assertTrue(l.await(20, java.util.concurrent.TimeUnit.SECONDS), "the collection thread is idle") }

    private val kb: Keyboard get() = ks.keyboard!!
    private val sig get() = VbTouch.geometryFor(kb)!!.profile.signature
    private val kg get() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)
    private fun touch(): TouchModel = TouchModel(kg, kg.keys.map { KeyParams(it.code, 0.0, 0.0, Cov2(0.22 * 0.22, 0.0, 0.286 * 0.286), 50.0) }, 0.04, 3.0, 0.002)
    private fun table(rnd: Random) = OffsetTable(ordinary, kg.keys.map {
        val al = Character.isLetterOrDigit(it.code)
        KeyOffset(it.code, if (al) (rnd.nextInt(7) - 3).toFloat() else 0f, if (al) (rnd.nextInt(7) - 3).toFloat() else 0f, 50, if (Character.isLetter(it.code)) 6f else 0f)
    }, emptyList())

    private fun field(inputType: Int) = EditorInfo().apply { this.inputType = InputType.TYPE_CLASS_TEXT or inputType }

    @Test fun learnedCentersFollowTheClassFlag() {
        HitEngine.install(table(Random(5)))
        KeyPriors.setTouchForTest(sig, touch())
        KeyPriors.setMode(TapMode.PROTECTED)
        // a machinery class: shapes on (the default) and off
        for (shapes in listOf(true, false)) {
            val f = KeyPriors.fieldFlags(FieldClass.NO_LEARNING, shapes, true, false)
            KeyPriors.classLearned = f.classLearned
            if (shapes) assertNotNull(KeyPriors.zeroFor(kb), "switch on: the learned centers, as before") else assertNull(KeyPriors.zeroFor(kb), "switch off: none")
        }
        KeyPriors.classLearned = true
        assertNotNull(KeyPriors.zeroFor(kb))
        KeyPriors.classLearned = false
        assertNull(KeyPriors.zeroFor(kb))
        KeyPriors.classMove = false
        assertFalse(KeyPriors.wanted() || KeyPriors.computeWanted(), "no context prior with the shift switch off")
    }

    @Test fun anEmailClassUsesTheAliasLikeAnAddressField() {
        HitEngine.install(table(Random(5)))
        KeyPriors.setTouchForTest(sig, null)
        KeyPriors.setTouchForTest(ordinary, touch())
        KeyPriors.setMode(TapMode.PROTECTED)
        VbCollect.startField(latinIME, field(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS), Settings.getValues())
        assertFalse(KeyPriors.urlField, "e-mail: the switch is off by default")
        assertNull(KeyPriors.aliasFor(kb))
        latinIME.prefs().edit { putBoolean("vb_shapes_email", true) }
        VbCollect.startField(latinIME, field(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS), Settings.getValues())
        assertTrue(KeyPriors.urlField, "e-mail with the switch on")
        assertNotNull(KeyPriors.aliasFor(kb), "the ordinary layout's centers are borrowed, as for an address field")
        assertTrue(KeyPriors.classLearned && KeyPriors.classMove)
    }

    @Test fun aPrivatePasswordFieldIsTheSameAsAnyPasswordField() {
        fun flags(): List<Boolean> = listOf(KeyPriors.urlField, KeyPriors.urlMove, KeyPriors.classLearned, KeyPriors.classMove)
        latinIME.prefs().edit { putBoolean("vb_shapes_password", true); putBoolean("vb_shift_password", true) }
        VbCollect.startField(latinIME, field(InputType.TYPE_TEXT_VARIATION_PASSWORD), Settings.getValues())
        val plain = flags()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        VbCollect.startField(latinIME, field(InputType.TYPE_TEXT_VARIATION_PASSWORD), Settings.getValues())
        assertEquals(plain, flags(), "PASSWORD wins over private and incognito")
        assertFalse(VbCollect.machinery(), "never the machinery in a password field")
    }

    @Test fun dropTextEmptiesTheTextCaches() {
        KeyPriors.urlMove = true
        KeyPriors.lastAsk = "hunter" to listOf("my")
        KeyPriors.stateChanged("hunter", arrayOf("my", "password"))
        assertTrue(KeyPriors.textHeld(), "a state was announced")
        KeyPriors.dropText()
        assertFalse(KeyPriors.textHeld(), "nothing typed is held")
        assertNull(KeyPriors.lastAsk)
        // leaving a field with the flag on drops them too, and the flags are back to their defaults
        KeyPriors.stateChanged("abc", null)
        VbCollect.fieldEnded()
        assertFalse(KeyPriors.textHeld())
        assertFalse(KeyPriors.urlMove || KeyPriors.urlField)
        assertTrue(KeyPriors.classLearned && KeyPriors.classMove)
    }

    @Test fun aPasswordFieldWritesNoHookLine() {
        latinIME.prefs().edit { putBoolean(TestHook.PREF, true) }
        TestHook.apply(latinIME.prefs(), null)
        assertTrue(TestHook.on)
        val key: Key = assertNotNull(KeyDetector.stockKeyAt(kb, kb.mOccupiedWidth / 2, kb.mOccupiedHeight / 2))
        KeyPriors.urlField = true; KeyPriors.urlMove = true
        ShadowLog.clear()
        Keep.setPrivate(false)
        TestHook.tap(kb, key, true, 0, 0)
        val control = ShadowLog.getLogsForTag(TestHook.TAG).size
        Assume.assumeTrue("the hook line is observable in this setup", control > 0)
        ShadowLog.clear()
        Keep.setPrivate(true, true)
        TestHook.tap(kb, key, true, 0, 0, KeyPriors.hookExtra(null))
        assertEquals(0, ShadowLog.getLogsForTag(TestHook.TAG).size, "no line in a password field")
        assertEquals("", KeyPriors.hookExtra(null))
    }
}
