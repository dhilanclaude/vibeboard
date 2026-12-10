// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.content.Context
import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.engine.FieldShapes
import dev.vibeboard.personal.VbPersonal
import dev.vibeboard.typing.LearnedCapitals
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.latin.InputAttributes
import helium314.keyboard.latin.settings.SettingsValues
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * With every switch at its default the keyboard learns exactly what 0.4.0 learned, in every field class and at every learning site. 0.4.0's rule, written out: the old gate
 * ([Keep.allowed]) was open in every class but password, no-learning and incognito; the personal store and the learned corrections additionally refused address (URI) fields,
 * e-mail fields (for words), password fields, the keyboard's own app and the lock screen; whole e-mail addresses are learned where the old gate was open and the field is no
 * password, address, own-app or lock-screen field. The gate is set here by [FieldLearn.applyGate], the one function [VbCollect] sets it with.
 */
@RunWith(RobolectricTestRunner::class)
class FieldLegacyDefaultsTest {
    private val all = FieldClass.values().toList()
    private val privateClasses = setOf(FieldClass.PASSWORD, FieldClass.NO_LEARNING, FieldClass.INCOGNITO)

    // ---- 0.4.0, as a table (class -> answer)
    /** the old general gate, [Keep.allowed]: open unless the class is private */
    private fun oldGate(c: FieldClass) = c !in privateClasses
    /** since 0.4.1 the address, own-app and lock-screen rows learn no words by default (a deliberate small reduction from 0.4.0: URL fragments and settings searches are noise in the history); every other class is as in 0.4.0 */
    private fun learns(c: FieldClass) = oldGate(c) && c !in setOf(FieldClass.URI, FieldClass.OWN_APP, FieldClass.LOCKED)
    /** the old store gate ([VbPersonal.allowed], [dev.vibeboard.typing.LearnedCorrections.allowed]): the old gate, and no password, e-mail or address field, own app or lock screen */
    private fun oldStore(c: FieldClass) = learns(c) && c !in setOf(FieldClass.EMAIL, FieldClass.URI, FieldClass.OWN_APP, FieldClass.LOCKED)
    /** the old whole-address gate ([VbPersonal.emailsAllowed]) for a field of this class typed with the matching input type */
    private fun oldEmails(c: FieldClass) = learns(c) && c !in setOf(FieldClass.URI, FieldClass.OWN_APP, FieldClass.LOCKED)

    private fun app() = RuntimeEnvironment.getApplication()
    private fun prefs() = app().getSharedPreferences("fieldlegacy", Context.MODE_PRIVATE).also { it.edit(commit = true) { clear() } }

    @BeforeTest fun open() { Keep.resetForTest(); VbPersonal.resetForTest(); VbPersonal.inlineForTest = true; VbPersonal.lockedForTest = false; VbPersonal.init(app()); LearnedCapitals.model.clear() }
    @AfterTest fun close() { Keep.resetForTest(); VbPersonal.lockedForTest = null; VbPersonal.inlineForTest = false; VbPersonal.resetForTest(); LearnedCapitals.model.clear() }

    private fun gate(c: FieldClass, p: android.content.SharedPreferences) {
        FieldLearn.applyGate(c, false, c in privateClasses, p)
        VbPersonal.lockedForTest = c == FieldClass.LOCKED
        VbPersonal.startField()
    }

    private fun setFinal(o: Any, name: String, v: Any?) {
        var k: Class<*>? = o.javaClass
        while (k != null) { try { k.getDeclaredField(name).apply { isAccessible = true }.set(o, v); return } catch (_: NoSuchFieldException) { k = k.superclass } }
        error(name)
    }

    /** the settings of a field of class [c], as the editor would give them */
    private fun sv(c: FieldClass): SettingsValues {
        val variation = when (c) {
            FieldClass.EMAIL -> InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            FieldClass.URI -> InputType.TYPE_TEXT_VARIATION_URI
            FieldClass.PASSWORD -> InputType.TYPE_TEXT_VARIATION_PASSWORD
            else -> 0
        }
        val ia = Mockito.mock(InputAttributes::class.java)
        setFinal(ia, "mInputType", InputType.TYPE_CLASS_TEXT or variation)
        setFinal(ia, "mIsPasswordField", c == FieldClass.PASSWORD)
        setFinal(ia, "mNoLearning", c == FieldClass.NO_LEARNING)
        setFinal(ia, "mShouldShowSuggestions", c != FieldClass.PASSWORD)
        setFinal(ia, "mTargetApplicationPackageName", if (c == FieldClass.OWN_APP) app().packageName else "com.example.other")
        val vb = Mockito.mock(VbTypingSettings::class.java)
        Mockito.`when`(vb.learnEmails).thenReturn(true)
        val s = Mockito.mock(SettingsValues::class.java)
        setFinal(s, "mInputAttributes", ia)
        setFinal(s, "mUsePersonalizedDicts", true)
        setFinal(s, "mIncognitoModeEnabled", c == FieldClass.INCOGNITO || c == FieldClass.NO_LEARNING)
        setFinal(s, "mVbTyping", vb)
        return s
    }

    private fun learnsCapital(tag: String): Boolean { val n = LearnedCapitals.entryCount(); LearnedCapitals.swipeKept("McTester$tag"); return LearnedCapitals.entryCount() > n }

    // ---- the defaults

    @Test fun everySiteDecidesAsZeroPointFourDidAtTheDefaultsInEveryClass() {
        for (c in all) {
            val p = prefs()
            gate(c, p)
            val s = sv(c)
            val tag = "[$c]"
            assertEquals(oldGate(c), Keep.allowed(), "$tag the general gate")
            assertEquals(learns(c), Keep.allowedWords(), "$tag Keep.allowedWords")
            assertEquals(learns(c), Keep.wordsFor(null), "$tag Keep.wordsFor(no settings)")
            assertEquals(learns(c), Keep.wordsFor(s), "$tag Keep.wordsFor(settings of the class)")
            assertEquals(oldGate(c), Keep.allowedTouch(), "$tag touch (aggregates)")
            assertEquals(oldGate(c), Keep.allowedSamples(), "$tag samples (individual taps)")
            assertEquals(learns(c), Keep.ticketWords() >= 0, "$tag a words ticket")
            assertEquals(learns(c), Keep.allowedWords(Keep.ticketWords()), "$tag a words ticket holds")
            assertEquals(c == FieldClass.PASSWORD, Keep.passwordRefused(s), "$tag WordMemory's password check")
            assertEquals(learns(c), learnsCapital(c.name), "$tag learned capitals (swipe), history, memory and swipe teaching ask the same gate")
            assertEquals(oldStore(c), VbPersonal.allowed(s), "$tag VbPersonal.allowed")
            assertEquals(oldStore(c), VbPersonal.addressAllowed(s), "$tag VbPersonal.addressAllowed (addresses typed in ordinary fields; none in address fields)")
            assertEquals(oldEmails(c), VbPersonal.emailsAllowed(s), "$tag VbPersonal.emailsAllowed")
        }
    }

    @Test fun theDefaultsTableMatchesTheRowsOfThePage() {
        // words default on exactly where the old gate was open; positions off everywhere (they matter only in the private classes, where the gate was closed)
        for (r in FieldShapes.rows) {
            assertEquals(learns(r.cls), r.wordsDefault, "${r.cls} words default")
            assertFalse(r.posDefault, "${r.cls} positions default")
        }
        for (c in all) assertEquals(learns(c), FieldLearn.defaultOf(c, FieldLearn.Kind.WORDS), "$c")
    }

    @Test fun theEmojiHistoryIsNotWordLearningAndKeepsItsOldCondition() {
        // addToHistoryIfEmoji follows the incognito setting alone, as in 0.4.0: not the words switch
        val src = File("src/main/java/helium314/keyboard/latin/inputlogic/InputLogic.java").readText()
        val body = src.substringAfter("private void addToHistoryIfEmoji").substringBefore("\n    }\n")
        assertTrue(body.contains("settingsValues.mIncognitoModeEnabled"), body.take(400))
        assertFalse(body.contains("Keep."), "the emoji history does not ask the words gate")
    }

    // ---- explicit switches

    @Test fun anExplicitOffStopsWordLearningInThatRowAndOnlyThere() {
        for (row in FieldShapes.rows) {
            val p = prefs()
            p.edit(commit = true) { putBoolean(row.wordsKey, false) }
            for (c in all) {
                gate(c, p)
                val s = sv(c)
                val off = c == row.cls
                val expected = learns(c) && !off
                assertEquals(expected, learnsCapital("${row.name}$c"), "words off in ${row.cls}: capitals in $c")
                assertEquals(expected, Keep.wordsFor(s), "words off in ${row.cls}: wordsFor in $c")
                assertEquals(oldStore(c) && !off, VbPersonal.allowed(s), "words off in ${row.cls}: store in $c")
                assertEquals(oldEmails(c) && !off, VbPersonal.emailsAllowed(s), "words off in ${row.cls}: addresses in $c")
                assertFalse(FieldLearn.wordsExplicit(), "an explicit off is not an explicit on")
                // the touch model is its own switch: unchanged
                assertEquals(oldGate(c), Keep.allowedTouch(), "words off in ${row.cls}: touch in $c")
            }
        }
    }

    @Test fun anExplicitOnLiftsTheOldRefusalsOfTheStoreInOwnAppLockedAndWebOnly() {
        val lifts = mapOf(FieldClass.OWN_APP to FieldShapes.Row.OWN_APP, FieldClass.LOCKED to FieldShapes.Row.LOCKED, FieldClass.URI to FieldShapes.Row.WEB)
        for ((cls, row) in lifts) {
            val p = prefs()
            // stored on: the store learns there now
            p.edit(commit = true) { putBoolean(row.wordsKey, true) }
            gate(cls, p)
            assertTrue(FieldLearn.wordsExplicit(), "$cls: stored on counts as explicit")
            val s = sv(cls)
            assertTrue(VbPersonal.addressAllowed(s), "$cls: a whole address is kept with the switch on")
            if (cls != FieldClass.URI) assertTrue(VbPersonal.allowed(s), "$cls: words are kept with the switch on") else assertFalse(VbPersonal.allowed(s), "address fields never keep words, only whole addresses")
            // no leak: the same switch on changes nothing in any other class
            for (other in all) {
                if (other == cls) continue
                gate(other, p)
                val o = sv(other)
                assertEquals(oldStore(other), VbPersonal.allowed(o), "$cls on: store in $other")
                assertEquals(oldStore(other), VbPersonal.addressAllowed(o), "$cls on: addresses in $other")
                assertEquals(oldEmails(other), VbPersonal.emailsAllowed(o), "$cls on: whole e-mail addresses in $other")
                assertEquals(learns(other), learnsCapital("lift$cls$other"), "$cls on: capitals in $other")
                assertFalse(FieldLearn.wordsExplicit(), "$other: not explicit")
            }
            // and with the switch only at its (on) default, the refusal stands
            val q = prefs()
            gate(cls, q)
            assertFalse(FieldLearn.wordsExplicit())
            val d = sv(cls)
            assertFalse(VbPersonal.allowed(d), "$cls at the default: words refused as in 0.4.0")
            assertFalse(VbPersonal.addressAllowed(d), "$cls at the default: addresses refused as in 0.4.0")
        }
    }

    @Test fun passwordAndPrivateRowsStayClosedUntilTheirSwitchIsOn() {
        for (cls in privateClasses) {
            val row = FieldShapes.rowOf(cls)!!
            val p = prefs()
            gate(cls, p)
            assertFalse(learnsCapital("closed$cls") || Keep.allowedWords() || Keep.allowed())
            p.edit(commit = true) { putBoolean(row.wordsKey, true) }
            gate(cls, p)
            assertTrue(Keep.allowedWords() && FieldLearn.wordsExplicit() && !Keep.allowed(), "$cls: words on, the general gate still closed")
            assertTrue(learnsCapital("open$cls"))
        }
    }
}
