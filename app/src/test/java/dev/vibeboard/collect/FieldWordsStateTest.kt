// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.content.Context
import android.content.SharedPreferences
import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.collect.FieldLearn.WordsState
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
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The page's third state of "Learn words here": in the rows where 0.4.0 learned only part of the words (web address, own app, lock screen) the untouched switch is PARTIAL
 * (shown off), the first tap turns everything on, the next turns it off, and a stored key never returns to partial. Other rows stay plain on/off. The learning itself does not
 * change: untouched = the 0.4.0 table ([FieldLegacyDefaultsTest]), stored true = full, stored false = none.
 */
@RunWith(RobolectricTestRunner::class)
class FieldWordsStateTest {
    private val partialRows = setOf(FieldShapes.Row.WEB, FieldShapes.Row.OWN_APP, FieldShapes.Row.LOCKED)
    private val privateClasses = setOf(FieldClass.PASSWORD, FieldClass.NO_LEARNING, FieldClass.INCOGNITO)

    private fun app() = RuntimeEnvironment.getApplication()
    private fun prefs(): SharedPreferences = app().getSharedPreferences("fieldwords", Context.MODE_PRIVATE).also { it.edit(commit = true) { clear() } }

    @BeforeTest fun open() { Keep.resetForTest(); VbPersonal.resetForTest(); VbPersonal.inlineForTest = true; VbPersonal.lockedForTest = false; VbPersonal.init(app()); LearnedCapitals.model.clear() }
    @AfterTest fun close() { Keep.resetForTest(); VbPersonal.lockedForTest = null; VbPersonal.inlineForTest = false; VbPersonal.resetForTest(); LearnedCapitals.model.clear() }

    /** what the page does on a tap: the switch is drawn from [FieldLearn.shownOn] and its new value is stored; the new value must be the one [FieldLearn.nextWords] gives */
    private fun tap(row: FieldShapes.Row, p: SharedPreferences): WordsState {
        val before = FieldLearn.wordsState(row, p)
        val newValue = !FieldLearn.shownOn(before)
        assertEquals(FieldLearn.shownOn(FieldLearn.nextWords(before)), newValue, "${row.cls}: the switch's new value is nextWords")
        assertTrue(FieldLearn.change(p, row, FieldLearn.Kind.WORDS, newValue, confirmed = true))
        return FieldLearn.wordsState(row, p)
    }

    @Test fun partialRowsAreExactlyWhereTheStoreRefusedWhatTheOldGateLearned() {
        for (r in FieldShapes.rows) assertEquals(r in partialRows, FieldLearn.partialWordsRow(r), "${r.cls}")
    }

    @Test fun partialRowsShowOffThenOnThenOffAndNeverPartialAgain() {
        for (row in partialRows) {
            val p = prefs()
            val s0 = FieldLearn.wordsState(row, p)
            assertEquals(WordsState.PARTIAL, s0, "${row.cls}: untouched")
            assertFalse(FieldLearn.shownOn(s0), "${row.cls}: partial is not drawn on")
            assertFalse(p.contains(row.wordsKey))
            assertEquals(WordsState.ON, tap(row, p), "${row.cls}: first tap")
            assertTrue(p.getBoolean(row.wordsKey, false))
            assertTrue(FieldLearn.shownOn(FieldLearn.wordsState(row, p)))
            assertEquals(WordsState.OFF, tap(row, p), "${row.cls}: second tap")
            assertTrue(p.contains(row.wordsKey) && !p.getBoolean(row.wordsKey, true))
            assertEquals(WordsState.ON, tap(row, p), "${row.cls}: third tap")
            assertEquals(WordsState.OFF, tap(row, p))
            p.edit(commit = true) { remove(row.wordsKey) }   // a settings reset
            assertEquals(WordsState.PARTIAL, FieldLearn.wordsState(row, p), "${row.cls}: a reset removes the key")
        }
    }

    @Test fun keyAbsentAndStoredFalseAreDifferentStates() {
        for (row in partialRows) {
            val p = prefs()
            assertEquals(WordsState.PARTIAL, FieldLearn.wordsState(row, p))
            p.edit(commit = true) { putBoolean(row.wordsKey, false) }
            assertEquals(WordsState.OFF, FieldLearn.wordsState(row, p))
            p.edit(commit = true) { putBoolean(row.wordsKey, true) }
            assertEquals(WordsState.ON, FieldLearn.wordsState(row, p))
        }
    }

    @Test fun otherRowsStayTwoState() {
        for (row in FieldShapes.rows.filter { it !in partialRows }) {
            val p = prefs()
            val s0 = FieldLearn.wordsState(row, p)
            assertEquals(if (row.wordsDefault) WordsState.ON else WordsState.OFF, s0, "${row.cls}: untouched shows its default")
            assertEquals(row.wordsDefault, FieldLearn.shownOn(s0))
            val a = tap(row, p)
            val b = tap(row, p)
            assertTrue(a != WordsState.PARTIAL && b != WordsState.PARTIAL, "${row.cls}: never partial")
            assertEquals(!row.wordsDefault, FieldLearn.shownOn(a), "${row.cls}: the first tap flips")
            assertEquals(row.wordsDefault, FieldLearn.shownOn(b))
        }
    }

    @Test fun theStrongWarningRulesAreUnchanged() {
        for (row in FieldShapes.rows) {
            val asks = row in setOf(FieldShapes.Row.PASSWORD, FieldShapes.Row.PRIVATE, FieldShapes.Row.INCOGNITO)
            assertEquals(asks, FieldLearn.needsWarning(row, FieldLearn.Kind.WORDS, true), "${row.cls}")
            assertFalse(FieldLearn.needsWarning(row, FieldLearn.Kind.WORDS, false))
        }
    }

    // ---- the learning does not change

    private fun setFinal(o: Any, name: String, v: Any?) {
        var k: Class<*>? = o.javaClass
        while (k != null) { try { k.getDeclaredField(name).apply { isAccessible = true }.set(o, v); return } catch (_: NoSuchFieldException) { k = k.superclass } }
        error(name)
    }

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

    private fun gate(c: FieldClass, p: SharedPreferences) {
        FieldLearn.applyGate(c, false, c in privateClasses, p)
        VbPersonal.lockedForTest = c == FieldClass.LOCKED
        VbPersonal.startField()
    }

    private fun learnsCapital(tag: String): Boolean { val n = LearnedCapitals.entryCount(); LearnedCapitals.swipeKept("McTester$tag"); return LearnedCapitals.entryCount() > n }

    // 0.4.0 table, as in FieldLegacyDefaultsTest
    private fun oldGate(c: FieldClass) = c !in privateClasses
    private fun oldStore(c: FieldClass) = oldGate(c) && c !in setOf(FieldClass.EMAIL, FieldClass.URI, FieldClass.OWN_APP, FieldClass.LOCKED)
    private fun oldEmails(c: FieldClass) = oldGate(c) && c !in setOf(FieldClass.URI, FieldClass.OWN_APP, FieldClass.LOCKED)

    @Test fun theUntouchedStateLearnsExactlyWhatZeroPointFourDid() {
        for (c in FieldClass.values()) {
            val p = prefs()
            gate(c, p)
            val s = sv(c)
            assertEquals(oldGate(c), Keep.allowedWords(), "$c: words gate")
            assertEquals(oldGate(c), learnsCapital("u$c"), "$c: capitals")
            assertEquals(oldStore(c), VbPersonal.allowed(s), "$c: store")
            assertEquals(oldStore(c), VbPersonal.addressAllowed(s), "$c: addresses")
            assertEquals(oldEmails(c), VbPersonal.emailsAllowed(s), "$c: e-mail addresses")
            assertFalse(FieldLearn.wordsExplicit(), "$c: untouched is not explicit")
        }
    }

    @Test fun storedTrueLearnsEverythingAndStoredFalseNothingInThePartialRows() {
        for (row in partialRows) {
            val c = row.cls
            val on = prefs().also { it.edit(commit = true) { putBoolean(row.wordsKey, true) } }
            gate(c, on)
            val s = sv(c)
            assertTrue(FieldLearn.wordsExplicit(), "$c: stored on")
            assertTrue(Keep.allowedWords() && learnsCapital("on$c"), "$c: capitals and history")
            assertTrue(VbPersonal.addressAllowed(s), "$c: whole addresses")
            if (c != FieldClass.URI) assertTrue(VbPersonal.allowed(s), "$c: the dictionary")
            val off = prefs().also { it.edit(commit = true) { putBoolean(row.wordsKey, false) } }
            gate(c, off)
            assertFalse(Keep.allowedWords() || learnsCapital("off$c") || VbPersonal.allowed(s) || VbPersonal.addressAllowed(s), "$c: nothing")
            assertFalse(FieldLearn.wordsExplicit())
        }
    }
}
