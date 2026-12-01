// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.shadow.SpaceRepair
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The missing-space repair (vb_repair_missing_spaces, dev.vibeboard.shadow.SpaceRepair) through the real Suggest and InputLogic, with the keyboard's own
 * corrector acting (decoder switch off), synthetic touch coordinates and a small fake lexicon. The repair's decode runs at once ([SpaceRepair.runner]) or never.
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
class VbSpaceRepairTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of(
        "the" to 100000L, "and" to 90000L, "hello" to 20000L, "world" to 20000L, "cat" to 8000L, "hat" to 5000L, "from" to 30000L, "form" to 6000L,
        "that" to 40000L, "it" to 50000L, "is" to 60000L, "go" to 20000L, "to" to 90000L, "on" to 40000L, "said" to 20000L, "i" to 80000L,
        "see" to 300000L, "you" to 900000L, "later" to 9000L, "good" to 30000L, "night" to 9000L, "nice" to 9000L, "work" to 20000L, "a" to 100000L)

    @BeforeTest fun setUp() {
        FakeDictionary.valid["the"] = 5000
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)   // the Vibeboard default
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, false)
            putBoolean(SpaceRepair.PREF, true)
        }
        SpaceRepair.resetForTest(); SpaceRepair.runner = { it.run() }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon)
        VbCollect.data()?.clear()
        setText("")                                                     // the switches are read when a field starts
    }

    @AfterTest fun tearDown() { DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset(); SpaceRepair.resetForTest() }

    private fun tapKey(ch: Char, dxP: Float = 0f, dyP: Float = 0f, registered: Char = ch) {
        t += 180
        VbCollect.onTap(TestKb.tap(registered.code, t, dxP, dyP))
        key(registered.code)
    }

    private fun typeTaps(word: String) = word.forEach { tapKey(it) }
    /** [a], a stray tap at the bottom of the b key (just above the space bar) where the space was meant, [b] */
    private fun glued(a: String, b: String) { typeTaps(a); tapKey('b', dyP = 0.46f); typeTaps(b) }
    private fun counter(name: String) = VbCollect.data()!!.stats.counterTotal(name)
    /** the scorecard's counter [metric] over every arm (the arm depends on the switches in force) */
    private fun scorecard(metric: String) = (0..1023).sumOf { counter("sc.$it.$metric") }
    private fun switch(pref: String, on: Boolean) { latinIME.prefs().edit { putBoolean(pref, on) }; setText("") }

    @Test fun aGluedPairIsSplitWithTheKeyboardsOwnCorrectorActing() {
        glued("hello", "world")
        type(" ")
        assertEquals("hello world ", text)
        assertEquals(1L, counter(SpaceRepair.C_SPLIT))
        assertEquals(0L, counter(SpaceRepair.C_NOT_READY))
        assertEquals(1L, scorecard("corr.spacefix")); assertEquals(0L, scorecard("corr.hb"))
        assertEquals(0L, counter(SpaceRepair.C_DECODER_SPLIT), "not the decoder's split")
    }

    @Test fun withTheSettingOffNothingIsSplit() {
        switch(SpaceRepair.PREF, false)
        glued("hello", "world")
        type(" ")
        assertEquals("hellobworld ", text)
        assertEquals(0L, counter(SpaceRepair.C_SPLIT))
    }

    @Test fun withTheDecoderSwitchOnTheRepairStandsAside() {
        switch(VbTypingSettings.PREF_DECODER_CORRECTS, true)
        glued("hello", "world")
        type(" ")
        assertEquals("hello world ", text)                               // the decoder's own decision splits it
        assertEquals(0L, counter(SpaceRepair.C_SPLIT))
        // ... and it is counted: by the acting decoder, by kind, and as a split in the scorecard (it was once counted as an ordinary decoder correction)
        assertEquals(1L, counter(SpaceRepair.C_DECODER_SPLIT)); assertEquals(1L, counter(SpaceRepair.C_DECODER_SPLIT_BY + "tap"))
        assertEquals(1L, scorecard("corr.spacefix")); assertEquals(0L, scorecard("corr.decoder"), "not also an ordinary decoder correction")
    }

    @Test fun aSplitTheDecoderMadeIsRestoredAndCountedLikeAnyOther() {
        switch(VbTypingSettings.PREF_DECODER_CORRECTS, true)
        glued("hello", "world"); type(" ")
        assertEquals("hello world ", text)
        backspace()
        pick("hellobworld")
        assertTrue(text.startsWith("hellobworld"), text)
        assertEquals(1L, counter(SpaceRepair.C_RESTORED)); assertEquals(1L, counter(SpaceRepair.C_RESTORED_BY + "tap"))
        assertEquals(1L, scorecard("restored.spacefix"), "the restore counts against the split in the scorecard")
    }

    @Test fun aRestoredStringBecomesAUserWordAndIsNotSplitAgain() {
        glued("hello", "world"); type(" ")
        assertEquals("hello world ", text)
        backspace()                                                       // back into the split: the strip offers the typed string, like after any autocorrection
        pick("hellobworld")                                               // restore; "learn restored words" (default on) makes it a user word
        assertTrue(text.startsWith("hellobworld"), text)
        assertEquals(1L, counter(SpaceRepair.C_RESTORED))
        glued("hello", "world"); type(" ")
        assertTrue(text.endsWith("hellobworld "), text)
        assertEquals(1L, counter(SpaceRepair.C_SPLIT))
    }

    @Test fun backspaceDoesNotUndoASplitTheStripDoes() {
        switch(VbTypingSettings.PREF_LEARN_ON_RESTORE, false)            // the session's own memory, without the user dictionary
        glued("hello", "world")
        type(" ")
        assertEquals("hello world ", text)
        backspace()                                                       // Backspace deletes the space, as after any autocorrection
        assertEquals("hello world", text)
        assertEquals(0L, counter(SpaceRepair.C_RESTORED))
        assertTrue("hellobworld" in strip, strip.toString())              // the typed string is offered in the strip
        assertTrue(suggestedWords.wordCountToShow >= 2 && suggestedWords.getInfo(1).word == "hellobworld", strip.toString()) // and shown: the strip shows size - 1 items, the typed string second
        pick("hellobworld")
        assertTrue(text.startsWith("hellobworld"), text)
        assertTrue(!text.contains("hello world"), text)
        assertEquals(1L, counter(SpaceRepair.C_RESTORED))
        assertEquals(1L, counter(SpaceRepair.C_RESTORED_BY + "tap")); assertEquals(1L, counter(SpaceRepair.C_SPLIT_BY + "tap"))
        assertEquals(1L, scorecard("restored.spacefix"), "the scorecard counts the restore of a split")
        // the same slip later in the session is left alone: the restore counts against it
        glued("hello", "world")
        type(" ")
        assertTrue(text.endsWith("hellobworld "), text)
        assertEquals(1L, counter(SpaceRepair.C_SPLIT))
        assertEquals(1L, counter(SpaceRepair.C_BLOCKED))
    }

    @Test fun threeWordsWithASpaceTapOnALetterAndASpaceNeverTapped() {
        typeTaps("seeyou"); tapKey('b', dyP = 0.46f); typeTaps("later")
        type(" ")
        assertEquals("see you later ", text)
        assertEquals(1L, counter(SpaceRepair.C_SPLIT))
        assertEquals(1L, counter(SpaceRepair.C_SPLIT3))
        assertEquals(1L, counter(SpaceRepair.C_SPLIT_OMIT))
        assertEquals(1L, counter(SpaceRepair.C_SPLIT_BY + "mixed")); assertEquals(0L, counter(SpaceRepair.C_SPLIT_BY + "tap"))
    }

    @Test fun nothingInPasswordEmailOrAddressFields() {
        for (variation in listOf(android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD, android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, android.text.InputType.TYPE_TEXT_VARIATION_URI)) {
            setInputType(android.text.InputType.TYPE_CLASS_TEXT or variation)
            glued("hello", "world")
            type(" ")
            assertTrue(!text.contains("hello world"), "$variation: $text")
        }
        setInputType(android.text.InputType.TYPE_CLASS_TEXT)
        assertEquals(0L, counter(SpaceRepair.C_SPLIT))
    }

    @Test fun repairedInAnIncognitoFieldToo() {   // a private field: the repair runs, nothing is kept
        switch(Settings.PREF_ALWAYS_INCOGNITO_MODE, true)
        glued("hello", "world")
        type(" ")
        assertEquals("hello world ", text)
        switch(Settings.PREF_ALWAYS_INCOGNITO_MODE, false)
    }

    @Test fun ifTheDecodeIsNotReadyAtTheCommitNothingHappens() {
        SpaceRepair.runner = { }                                          // the job never runs: the commit must not wait for it or compute it
        glued("hello", "world")
        type(" ")
        assertEquals("hellobworld ", text)
        assertTrue(counter(SpaceRepair.C_NOT_READY) >= 1L)
    }

    @Test fun capitalsFollowTheTypedString() {
        FakeKeyboard.element = helium314.keyboard.keyboard.KeyboardElement.ALPHABET_MANUAL_SHIFTED
        t += 180; VbCollect.onTap(TestKb.tap('h'.code, t)); key('H'.code); FakeKeyboard.element = helium314.keyboard.keyboard.KeyboardElement.ALPHABET
        typeTaps("ello"); tapKey('b', dyP = 0.46f); typeTaps("world")
        type(" ")
        assertEquals("Hello world ", text)
    }

    @Test fun punctuationAfterTheTokenStays() {
        glued("hello", "world")
        type(".")
        assertTrue(text.startsWith("hello world."), text)
    }

    @Test fun theHiddenSpaceMayBeATapTheKeyTargetsGaveToAnotherLetter() {
        // the tap lands at the bottom of b (one key right of v's center) but the keyboard registered v: the decoder works from where it landed
        typeTaps("hello"); tapKey('v', dxP = 1.0f, dyP = 0.46f); typeTaps("world")
        type(" ")
        assertEquals("hello world ", text)
    }

    @Test fun cleanTypingIsUnchanged() {
        for (w in listOf("hello", "world", "the", "cat", "said", "that", "it", "is", "good", "work")) { typeTaps(w); type(" ") }
        assertEquals("hello world the cat said that it is good work ", text)
        assertEquals(0L, counter(SpaceRepair.C_SPLIT))
    }

    @Test fun theRuleIsTheDecodersOwnDecisionAndAPlausibleSplitIsOffered() {
        glued("hello", "world")
        val r = assertNotNull(SpaceRepair.latest()).result
        assertEquals("hello world", SpaceRepair.choose(r, null))
        assertNull(SpaceRepair.offer(r))                                  // taken, so not offered as well
        // a reading the decision does not take: offered while it is among the decoder's best three readings
        fun h(text: String, score: Double, lit: Boolean = false) = dev.vibeboard.engine.decode.Hypothesis(text, 0.0, 0.0, score, lit, text.count { it == ' ' } + 1)
        val kept = dev.vibeboard.engine.decode.DecodeResult("hellobworld", listOf(h("hellobworld", -10.0, true), h("hello world", -11.0), h("hello", -20.0)), "hellobworld")
        assertNull(SpaceRepair.choose(kept, null)); assertEquals("hello world", SpaceRepair.offer(kept))
        val far = dev.vibeboard.engine.decode.DecodeResult("hellobworld", listOf(h("hellobworld", -10.0, true), h("a", -11.0), h("b", -12.0), h("c", -13.0), h("hello world", -14.0)), "hellobworld")
        assertNull(SpaceRepair.offer(far))
        assertNull(SpaceRepair.choose(r, "hello world"))                // the keyboard already splits it: nothing to repair
        assertEquals("Hello world", SpaceRepair.cased("Hellobworld", "hello world", true))
        assertEquals("HELLO WORLD", SpaceRepair.cased("HELLOBWORLD", "hello world", true))
        assertEquals("I see", SpaceRepair.cased("ibsee", "i see", true))
        assertTrue(!SpaceRepair.eligibleString("hELlobworld") && SpaceRepair.eligibleString("hellobworld") && !SpaceRepair.eligibleString("ab"))
    }

    // ---- handles: a word right after "@" belongs to the "@" (dev.vibeboard.typing.Handles)

    @Test fun aHandleIsNeverSplit() {
        type("@"); glued("hello", "world"); type(" ")
        assertEquals("@hellobworld ", text)
        type("@"); typeTaps("helloworld"); type(" ")
        assertEquals("@hellobworld @helloworld ", text)
        assertEquals(0L, counter(SpaceRepair.C_SPLIT))
    }

    @Test fun aHandleInASentenceAndWithAnUnderscoreStays() {
        type("hey "); type("@"); typeTaps("johnsmith"); type(" "); typeTaps("how"); type(" ")
        assertEquals("hey @johnsmith how ", text)
        type("@"); typeTaps("john"); type("_"); typeTaps("smith"); type(" ")
        assertEquals("hey @johnsmith how @john_smith ", text)
    }

    @Test fun theWordAfterTheAtOfAnAddressStays() {
        typeTaps("name"); type("@"); typeTaps("helloworld"); type(" ")
        assertEquals("name@helloworld ", text)
    }

    @Test fun withTheDecoderActingAHandleStaysToo() {
        switch(VbTypingSettings.PREF_DECODER_CORRECTS, true)
        type("@"); glued("hello", "world"); type(" ")
        assertEquals("@hellobworld ", text)
        glued("hello", "world"); type(" ")
        assertEquals("@hellobworld hello world ", text)                  // the same taps without the @ are split by the decoder
    }

    @Test fun typingTheAtInsertsNoSpaceAndStartsNothing() {
        type("hey @")
        assertEquals("hey @", text)
        typeTaps("i"); type(" ")
        assertEquals("hey @i ", text)                                     // no automatic "I" for a handle
    }

    @Test fun theHandleRuleLooksBackOnlyToTheLastWhitespace() {
        assertTrue(dev.vibeboard.typing.Handles.follows("hey @"))
        assertTrue(dev.vibeboard.typing.Handles.follows("@john_"))
        assertTrue(dev.vibeboard.typing.Handles.follows("name@"))
        assertTrue(!dev.vibeboard.typing.Handles.follows("@john "))
        assertTrue(!dev.vibeboard.typing.Handles.follows("hey "))
        assertTrue(!dev.vibeboard.typing.Handles.follows(""))
        assertTrue(!dev.vibeboard.typing.Handles.follows(null))
        assertTrue(dev.vibeboard.typing.Handles.follows("x = \\")); assertTrue(dev.vibeboard.typing.Handles.follows("\\"))   // a backslash directly before the word
        assertTrue(!dev.vibeboard.typing.Handles.follows("\\iff ")); assertTrue(!dev.vibeboard.typing.Handles.follows("a\\b"))
    }

    @Test fun shiftOnASplitSetsTheCaseOfItsLastWordOnly() {
        fun shifted(act: () -> Unit) {
            setText("")
            glued("hello", "world"); type(" ")
            backspace()
            assertEquals("hello world", text)
            FakeKeyboard.element = helium314.keyboard.keyboard.KeyboardElement.ALPHABET_MANUAL_SHIFTED
            latinIME.onEvent(helium314.keyboard.event.Event.createSoftwareKeypressEvent(helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.SHIFT, 0, -1, -1, false))
            handleMessages()
            assertEquals(listOf("world", "World", "hellobworld", "hello world"), strip, "the typed string and the split are restored in exactly this form")
            act()
            FakeKeyboard.element = helium314.keyboard.keyboard.KeyboardElement.ALPHABET
        }
        shifted { pick("World"); assertEquals("hello World", text.trimEnd()) }
        shifted { type(" "); assertEquals("hello World ", text) }
        shifted { pick("hello world"); assertEquals("hello world", text.trimEnd()) }
        shifted { pick("hellobworld"); assertEquals("hellobworld", text.trimEnd()) }
    }

    @Test fun pickingTheSplitItselfAfterBackspaceChangesNothing() {
        glued("hello", "world"); type(" ")
        backspace()
        pick("hello world")
        assertTrue(text.startsWith("hello world") && !text.contains("hello hello"), text)
        assertEquals(0L, counter(SpaceRepair.C_RESTORED))
    }
}
