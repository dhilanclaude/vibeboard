// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.CorrLog
import dev.vibeboard.collect.FakeCipher
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.typing.LearnedCorrections
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Learned corrections and the debug correction log together: both see the same user actions the same way (the log's "how" against the pair's
 * counts), and the log entry of a word says when a learned correction acted or was offered (why "learned", state and position). Synthetic pair.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    VbShadowKeyboardSwitcher::class,
    VbShadowHandler::class,
    VbShadowFacilitator::class,
    ShadowBinaryDictionaryUtils::class,
])
class VbLearnedCorrLogTest : VbInputHarness() {
    private var t = 100_000L
    private val store get() = assertNotNull(VbCollect.corrLogStore())

    @BeforeTest fun setUp() {
        VbCollect.corrCipherForTest = FakeCipher()
        store.clear()
        VbCollect.data()?.clear()
        LearnedCorrections.nowHourForTest = 1000L
        FakeDictionary.typing["wont"] = listOf(word("wont", 2_000_000), word("won't", 1_000_000))
        FakeDictionary.valid["wont"] = 100; FakeDictionary.valid["won't"] = 100
        latinIME.prefs().edit { putBoolean(CorrLog.PREF, true) }
        setText("")
    }

    @AfterTest fun tearDown() {
        LearnedCorrections.nowHourForTest = null; DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset(); store.clear()
        latinIME.prefs().edit { putBoolean(CorrLog.PREF, false) }
    }

    private fun tapKey(ch: Char) { t += 180; if (ch == '\'') key(ch.code) else { VbCollect.onTap(TestKb.tap(ch.code, t, 0f)); key(ch.code) } }
    private fun typeTaps(s: String) = s.forEach { if (it == ' ') key(' '.code) else tapKey(it) }

    private fun settle() {
        VbCollect.keyboardHidden()
        val l = CountDownLatch(1)
        VbCollect.corrLogTask { l.countDown() }
        assertTrue(l.await(10, TimeUnit.SECONDS))
    }

    private fun entries(): List<JsonObject> = store.readAll().entries.map { Json.parseToJsonElement(it) as JsonObject }
    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content
    private fun JsonObject.why() = (this["why"] as JsonArray).map { it.jsonPrimitive.content }
    private fun pair() = LearnedCorrections.pairs().singleOrNull()
    /** the log entry of the last "wont" (the field is ended first, so both sides have counted it) */
    private fun lastEntry(): JsonObject { setText(""); settle(); return entries().last { it.s("typed") == "wont" } }

    @Test fun bothSeeTheUsersOwnCorrectionsAndTheRestoreAlike() {
        // a pick instead of the typed string: the log says picked, the memory counts a correction
        typeTaps("so wont"); pick("won't")
        assertEquals("picked", lastEntry().s("how")); assertEquals(1.0, pair()!!.correctedTotal, 1e-9)
        // re-opened with Backspace and picked: picked again / a second correction
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) }
        setText(""); typeTaps("so wont "); backspace(); pick("won't")
        val e2 = lastEntry()
        assertTrue(e2.s("how") in setOf("picked", "retyped"), "${e2.s("how")}"); assertEquals("won't", e2.s("kept")); assertEquals(2.0, pair()!!.correctedTotal, 1e-9)
        // typed and left (the pair is offered): kept / one against
        typeTaps("so wont ")
        val e3 = lastEntry()
        assertEquals("kept", e3.s("how")); assertEquals(1.0, pair()!!.leftTotal, 1e-9)
        // a third and fourth correction make it automatic; the automatic replacement restored with Backspace: restored / three against
        repeat(2) { setText(""); typeTaps("so wont"); pick("won't"); setText("") }
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, true) }
        setText(""); typeTaps("so wont "); assertEquals("so won't ", text)
        backspace(); assertEquals("so wont", text.trimEnd())
        val e4 = lastEntry()
        assertEquals("restored", e4.s("how")); assertEquals(4.0, pair()!!.leftTotal, 1e-9)
    }

    @Test fun theEntrySaysWhatTheLearnedCorrectionDid() {
        // one correction: offered in the middle of a sentence
        typeTaps("so wont"); pick("won't"); setText("")
        typeTaps("so wont ")
        val offered = lastEntry()
        assertTrue("learned" in offered.why(), "${offered.why()}")
        val lo = offered["learned"] as JsonObject
        assertEquals("offered", lo.s("state")); assertEquals("mid", lo.s("pos")); assertEquals("won't", lo.s("word"))
        // made automatic at a message start
        store.clear(); LearnedCorrections.resetForTest(); LearnedCorrections.nowHourForTest = 1000L
        repeat(3) { setText(""); typeTaps("wont"); pick(strip.drop(1).first { it.equals("won't", true) }); setText("") }
        setText(""); typeTaps("wont ")
        assertEquals("won't ", text.lowercase())
        val auto = lastEntry()
        val la = auto["learned"] as JsonObject
        assertEquals("automatic", la.s("state")); assertEquals("start", la.s("pos"))
        assertTrue("learned" in auto.why() && "live" in auto.why(), "${auto.why()}")
        // the viewer's row shows it
        assertTrue(assertNotNull(dev.vibeboard.collect.CorrRow.parse(auto.toString())).details().contains("learned automatic (start)"))
    }
}
