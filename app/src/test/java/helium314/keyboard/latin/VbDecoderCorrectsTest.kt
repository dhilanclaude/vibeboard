// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.Counter
import dev.vibeboard.collect.IsoWeek
import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.Tier
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.shadow.UserDict
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.word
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
 * The word decoder as the autocorrect decision (vb_decoder_corrects) through the real Suggest and InputLogic, with synthetic touch coordinates
 * handed to the collection where PointerTracker hands over a tap, and a small fake lexicon for the decoder and the fake dictionary for the keyboard.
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
class VbDecoderCorrectsTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of(
        "the" to 100000L, "and" to 90000L, "hello" to 20000L, "world" to 20000L, "cat" to 8000L, "hat" to 5000L, "from" to 30000L, "form" to 6000L,
        "which" to 20000L, "blur" to 600L, "that" to 40000L, "it" to 50000L, "is" to 60000L, "go" to 20000L, "wat" to 10L,
        "i'm" to 40000L, "don't" to 40000L, "that's" to 30000L, "its" to 30000L, "it's" to 20000L, "well" to 30000L, "we'll" to 5000L, "ill" to 5000L, "i'll" to 4000L,
        "id" to 3000L, "i'd" to 2500L, "money" to 8000L, "tomorrow" to 9000L, "definitely" to 6000L, "because" to 40000L, "weird" to 4000L, "friend" to 9000L,
        "address" to 7000L, "monday" to 6000L, "receive" to 3000L, "their" to 40000L, "brown" to 4000L, "jumps" to 2000L, "paris" to 3000L, "sure" to 9000L,
        "fine" to 8000L, "worry" to 5000L, "went" to 9000L, "to" to 90000L, "on" to 40000L, "said" to 20000L, "i" to 80000L)
    private val week get() = IsoWeek.of((System.currentTimeMillis() + java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis())) / 86_400_000L)

    @BeforeTest fun decoderOn() {
        FakeDictionary.valid["the"] = 5000; FakeDictionary.valid["what"] = 4000
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)   // the Vibeboard default: the word comes back with its strip
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true)
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null); DecoderShadow.ngramLoadRequests = 0; DecoderShadow.captureNanos = 0; DecoderShadow.captureCount = 0
        DecoderShadow.installLexiconForTest(lexicon)
        VbCollect.data()?.clear()
        setText("")                                                     // the switches are read when a field starts
    }

    @AfterTest fun decoderOff() { DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset() }

    /** a key press with a tap at an offset (in P) from the center of the key that the keyboard registered */
    private fun tapKey(ch: Char, dxP: Float = 0f, dyP: Float = 0f) {
        t += 180
        VbCollect.onTap(TestKb.tap(ch.code, t, dxP, dyP))
        key(ch.code)
    }

    private fun typeTaps(word: String) = word.forEach { tapKey(it) }

    private fun switchTo(on: Boolean) {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, on) }
        setText("")
    }

    /** "cat" with the a tap landing 0.55 key widths to the right of its center: on the s key, nearer to s than to a */
    private fun slippedCat() { tapKey('c'); tapKey('s', dxP = -0.45f); tapKey('t') }

    @Test fun aNeighbouringKeySlipThatTheStockCorrectorLeavesAloneIsCorrected() {
        switchTo(false)
        slippedCat(); type(" ")
        assertEquals("cst ", text, "stock: no dictionary word for cst")
        setText("")
        switchTo(true)
        slippedCat()
        assertTrue(suggestedWords.willAutoCorrect)
        assertEquals(listOf("cst", "cat", "cst"), strip.take(3))          // middle: what Space will do; left: the typed string
        type(" ")
        assertEquals("cat ", text)
    }

    @Test fun aCorrectWordThatTheStockCorrectorWouldChangeIsKept() {
        FakeDictionary.typing["form"] = listOf(word("from", 20000000))
        switchTo(false)
        typeTaps("form"); type(" ")
        assertEquals("from ", text, "stock corrects form to from")
        setText("")
        switchTo(true)
        typeTaps("form")
        assertTrue(!suggestedWords.willAutoCorrect)
        assertEquals("form", strip[1], "the middle slot is the typed string")
        assertTrue("from" in strip, "the keyboard's own correction stays in the strip: $strip")
        type(" ")
        assertEquals("form ", text)
    }

    @Test fun anOutOfLexiconWordTypedCleanlyIsKept() {
        FakeDictionary.typing["blorf"] = listOf(word("blur", 20000000))
        switchTo(false)
        typeTaps("blorf"); type(" ")
        assertEquals("blur ", text, "stock corrects blorf to blur")
        setText("")
        switchTo(true)
        typeTaps("blorf"); type(" ")
        assertEquals("blorf ", text)
    }

    @Test fun aMissedSpaceBecomesTwoWordsAndIsLabelledAsASpace() {
        typeTaps("hello")
        tapKey('b', dyP = 0.46f)                                          // the stray tap: bottom of the b key, just above the space bar
        typeTaps("world")
        assertTrue(suggestedWords.willAutoCorrect)
        assertEquals("hello world", strip[1])
        type(" ")
        assertEquals("hello world ", text)
        VbCollect.keyboardHidden()
        val d = assertNotNull(VbCollect.data())
        assertEquals(1L, d.stats.counter(week, Counter.MISSED_SPACE))     // as for a split the keyboard's own corrector made
        assertEquals(1, d.stats.cells.filter { it.key.target == Keys.SPACE && it.key.tier == Tier.AUTO }.values.sumOf { it.n + it.far }.toInt())
        assertEquals(1, d.stats.confusion.entries.count { it.key.tier == Tier.AUTO && it.key.target == Keys.SPACE && it.key.pressed == 'b'.code })
        assertEquals(10, d.stats.cells.filter { Keys.isLetter(it.key.target) && it.key.tier == Tier.AUTO }.values.sumOf { it.n + it.far }.toInt())
    }

    @Test fun aNumberRowSlipIsCorrectedAndTheDecoderDecidedIt() {
        val before = LiveDecoder.decisions
        tapKey('5', dyP = 0.3f); tapKey('h'); tapKey('e')                 // the 5 key pressed low, towards the t below it
        assertTrue(LiveDecoder.decisions > before)
        assertEquals(listOf("5he", "the", "5he"), strip.take(3))
        type(" ")
        assertEquals("the ", text)
    }

    @Test fun whenTheTokenCannotBeDecodedTheKeyboardsOwnRulesApply() {
        // no taps (a popup key, pasted text): the digit slip rule of the keyboard fixes 5he, and cst is left alone
        val before = LiveDecoder.decisions
        type("5he "); assertEquals("the ", text)
        setText("")
        type("cst "); assertEquals("cst ", text)
        assertEquals(before, LiveDecoder.decisions)
        // a token with an apostrophe has a letter that is not a tap
        setText("")
        tapKey('c'); tapKey('s'); key('\''.code)
        val atApostrophe = LiveDecoder.decisions            // "cs" was decoded while it was only taps
        tapKey('t')
        assertEquals(atApostrophe, LiveDecoder.decisions)
    }

    @Test fun tappingTheTypedStringUndoesTheCorrectionBeforeAndAfterSpace() {
        slippedCat()
        pick("cst")                                                      // before Space: the token on the left
        assertEquals("cst ", text)
        // that was a restore: the word is learned and protected once something is typed after it (VbLearnOnRestoreTest); forget it to test the undo after Space
        type("a ")
        FakeDictionary.user.clear(); FakeDictionary.valid.remove("cst"); FakeDictionary.typing.remove("cst")
        setText("")
        slippedCat(); type(" ")
        assertEquals("cat ", text)
        backspace()
        assertEquals("cat", text)
        assertTrue(composer.isResumedFromMemory)
        assertEquals(listOf("cat", "cst"), strip.take(2))
        pick("cst")
        assertEquals("cst ", text)
    }

    @Test fun backspaceThenSpaceKeepsTheCorrection() {
        slippedCat(); type(" ")
        backspace()
        assertEquals("cat", text)
        type(" ")
        assertEquals("cat ", text)
    }

    @Test fun textReplacementsAndAutomaticIStillWin() {
        tapKey('i'); tapKey('m')
        type(" ")                                                        // not an I form: the decoder decides (im is not a word of the fake lexicon)
        setText("")
        tapKey('i'); tapKey('s')
        type(" ")
        assertEquals("is ", text)
        setText("")
        FakeDictionary.typing["i"] = emptyList()
        key('i'.code); key('\''.code); key('m'.code); type(" ")
        assertEquals("I'm ", text)
    }

    @Test fun capitalsFollowTheUsualRules() {
        type("go ")
        slippedCat(); type(" ")
        assertEquals("go cat ", text, "no capital the user did not ask for")
        setText("")
        FakeKeyboard.element = helium314.keyboard.keyboard.KeyboardElement.ALPHABET_MANUAL_SHIFTED
        t += 180; VbCollect.onTap(TestKb.tap('c'.code, t)); key('C'.code); FakeKeyboard.element = helium314.keyboard.keyboard.KeyboardElement.ALPHABET
        tapKey('s', dxP = -0.45f); tapKey('t')
        type(" ")
        assertEquals("Cat ", text, "a typed capital means the usual behaviour")
    }

    private fun typedWithTaps(input: String): String {
        setText("")
        for (c in input) if (c.isLetter() || c.isDigit()) tapKey(c) else key(c.code)
        return text
    }

    @Test fun theKeyboardsExplicitReplacementsAndApostropheForms() {
        FakeDictionary.typing["ill"] = listOf(FakeDictionary.whitelisted("I'll"))
        FakeDictionary.typing["id"] = listOf(FakeDictionary.whitelisted("I'd"))
        FakeDictionary.typing["im"] = listOf(FakeDictionary.whitelisted("I'm"))
        switchTo(false)
        assertEquals("I'll ", typedWithTaps("ill "), "stock: the whitelist replaces ill")
        assertEquals("I'm ", typedWithTaps("im "), "stock: the whitelist replaces im")
        switchTo(true)
        // the decoder keeps ill and id (words of the lexicon); the keyboard's own explicit replacement still goes through
        assertEquals("I'll ", typedWithTaps("ill "))
        assertEquals("I'd ", typedWithTaps("id "))
        assertEquals("I'm ", typedWithTaps("im "))
        // the decoder's own apostrophe forms
        FakeDictionary.typing.clear()
        assertEquals("don't ", typedWithTaps("dont "))
        assertEquals("that's ", typedWithTaps("thats "))
        assertEquals("I'm ", typedWithTaps("im "))
        // real words that are also contractions without the apostrophe stay
        assertEquals("its ", typedWithTaps("its "))
        assertEquals("well ", typedWithTaps("well "))
    }

    @Test fun misspellingsOfTheEmulatorLinesAreCorrectedWithCleanTaps() {
        latinIME.prefs().edit { putBoolean(LiveDecoder.PREF_SPELLING_CHANNEL, true) }; setText("")   // these are the channel's corrections: it is off by default since 2026-11-28, and the switch is read when a field starts
        val wanted = mapOf("wrold" to "world", "brwon" to "brown", "jumsp" to "jumps", "monady" to "monday", "recieve" to "receive", "thier" to "their",
            "definately" to "definitely", "becuase" to "because", "wierd" to "weird", "freind" to "friend", "adress" to "address")
        val wrong = wanted.filter { (typed, right) -> typedWithTaps("$typed ") != "$right " }
        assertTrue(wrong.isEmpty(), "not corrected: $wrong")
        // two doubled-letter mistakes in one word (a doubled m typed, a doubled r missing): repaired by the spelling channel (docs/engine-decoder.md,
        // "Spelling mistakes as edits of the channel"); the flat model before it kept the typed string
        assertEquals("tomorrow ", typedWithTaps("tommorow "))
    }

    @Test fun theEmulatorLinesThatKeepTheirWordsKeepThem() {
        val kept = listOf("lokey", "heliboard", "gguf", "llama", "brb", "tbh", "idk")
        val changed = kept.filter { typedWithTaps("$it ") != "$it " }
        assertTrue(changed.isEmpty(), "changed: $changed")
        assertEquals("hello ", typedWithTaps("hello "))
        assertEquals("on monday. ", typedWithTaps("on monday."))
    }

    private fun tinyAsset() = dev.vibeboard.engine.decode.NgramAsset.read(dev.vibeboard.engine.decode.NgramAssetFromCounts.build(
        listOf("the", "cat", "hat", "go"),
        mapOf(("<s>" to "the") to 50, ("the" to "cat") to 800, ("the" to "hat") to 10, ("the" to "<unk>") to 20, ("<s>" to "go") to 20)))

    @Test fun contextFlipsADecisionTheUnigramAloneDoesNotMake() {
        // slip the s tap further and further from the a: the unigram stops correcting first, the context carries on a little longer
        val uni = ArrayList<Boolean>(); val ctx = ArrayList<Boolean>()
        for (dx in listOf(-0.1f, 0f, 0.1f, 0.2f, 0.3f, 0.4f, 0.5f)) {
            DecoderShadow.installNgramForTest(null); uni.add(typedWithTapsAt("the cst ", 's', dx) == "the cat ")
            DecoderShadow.installNgramForTest(tinyAsset()); ctx.add(typedWithTapsAt("the cst ", 's', dx) == "the cat ")
        }
        assertTrue(uni.indices.any { ctx[it] && !uni[it] }, "context flips a decision to a correction: unigram , with context ")
        assertTrue(uni.indices.none { uni[it] && !ctx[it] }, "and never takes one away here: unigram , with context ")
        VbCollect.keyboardHidden()
        val d = VbCollect.data()!!.tuning.ring.toList().last { it.decoder != null }.decoder!!
        assertEquals(1, d.lmKind); assertEquals(0, d.ngramStatus); assertTrue(d.candidates.any { it.ngramLp != null })
    }

    @Test fun contextDoesNotOverrideStrongTouchEvidence() {
        DecoderShadow.installNgramForTest(tinyAsset())
        assertEquals("the hat ", typedWithTaps("the hat "), "the h key is far from c: the context cannot turn hat into cat")
    }

    @Test fun withoutTheAssetTheUnigramDecidesAndTheLogSaysWhy() {
        DecoderShadow.installNgramForTest(null)
        assertEquals("cat ", typedWithTaps("cat "))
        slippedCat(); type(" ")
        VbCollect.keyboardHidden()
        val d = VbCollect.data()!!.tuning.ring.toList().last { it.decoder != null }.decoder!!
        assertEquals(0, d.lmKind); assertEquals(dev.vibeboard.shadow.NgramStatus.MISSING, d.ngramStatus); assertTrue(d.live)
        assertEquals("cat ", text.takeLast(4))
    }

    @Test fun theContextIsTakenAsHeliBoardGivesItCutAtSentenceStartsAndNonWords() {
        fun c(vararg w: String) = LiveDecoder.contextFrom(arrayOf(*w))
        assertEquals(emptyList(), c("<S>")); assertEquals(emptyList(), c())
        assertEquals(listOf("the", "cat"), c("the", "cat")); assertEquals(listOf("cat", "sat"), c("the", "cat", "sat"))
        assertEquals(listOf("cat"), c("<S>", "cat")); assertEquals(listOf("cat"), c("12", "cat")); assertEquals(emptyList(), c("cat", "a1"))
        assertEquals(listOf("don't"), c("Don\u2019t")); assertEquals(listOf("hello"), c("x", "<S>", "Hello"))
    }

    private fun typedWithTapsAt(input: String, letter: Char, dxP: Float): String {
        setText("")
        for (c in input) if (c == letter) tapKey(c, dxP = dxP) else if (c.isLetter() || c.isDigit()) tapKey(c) else key(c.code)
        return text
    }

    @Test fun withTheSwitchOffTheDecoderIsNeverAsked() {
        switchTo(false)
        val before = LiveDecoder.decisions
        slippedCat(); typeTaps("form"); tapKey('5')
        type(" ")
        assertEquals(before, LiveDecoder.decisions)
        assertTrue(!suggestedWords.willAutoCorrect)
        assertEquals(0L, VbCollect.data()!!.timing.stages["decoder_live"]?.count ?: 0L)
    }


    // ---- the suggestions of the real keyboard are computed on its handler thread, not on the thread that types

    private val handlerThread = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "test-handler") }

    /** runs the pending messages (suggestion updates, commits) on another thread, as InputLogicHandler does on the device */
    private fun drainOffThread() {
        handlerThread.submit {
            var rounds = 0
            while (rounds++ < 1000) {
                if (deliverEditorUpdates()) continue
                val m = vbNextMessage() ?: break
                latinIME.mHandler.handleMessage(m)
            }
        }.get()
    }

    private fun tapKeyOffThread(ch: Char, dxP: Float = 0f, dyP: Float = 0f) {
        t += 180
        VbCollect.onTap(TestKb.tap(ch.code, t, dxP, dyP))
        latinIME.onEvent(helium314.keyboard.event.Event.createEventForCodePointFromUnknownSource(ch.code))
        drainOffThread()
    }

    @Test fun theDecisionIsMadeWhenTheSuggestionsAreComputedOnAnotherThread() {
        tapKeyOffThread('c'); tapKeyOffThread('s', dxP = -0.45f); tapKeyOffThread('t')
        assertTrue(LiveDecoder.lastThread?.name == "test-handler", "decided on ${LiveDecoder.lastThread?.name}")
        assertTrue(suggestedWords.willAutoCorrect)
        assertEquals(listOf("cst", "cat", "cst"), strip.take(3))
        latinIME.onEvent(helium314.keyboard.event.Event.createEventForCodePointFromUnknownSource(' '.code)); drainOffThread()
        assertEquals("cat ", text)
        VbCollect.keyboardHidden()
        val d = VbCollect.data()!!.tuning.ring.toList().filter { it.decoder != null }.last().decoder!!
        assertTrue(d.live, "live_decision")
        assertEquals(0, d.liveReason)
    }

    @Test fun theReasonWhyTheDecoderDidNotDecideIsKnown() {
        key('c'.code); key('s'.code); key('t'.code)                                    // letters without taps
        assertEquals(dev.vibeboard.shadow.LiveWhy.NON_TAP, LiveDecoder.reasonFor("cst"))
        setText("")
        tapKey('c'); tapKey('s'); key('\''.code)
        assertEquals(dev.vibeboard.shadow.LiveWhy.NON_TAP, LiveDecoder.reasonFor("cs'"))
        setText("")
        tapKey('c'); tapKey('s'); tapKey('t')
        assertEquals(dev.vibeboard.shadow.LiveWhy.DECIDED, LiveDecoder.reasonFor("cst"))
        assertEquals(dev.vibeboard.shadow.LiveWhy.NOT_ASKED, LiveDecoder.reasonFor("other"))
        switchTo(false)
        assertEquals(dev.vibeboard.shadow.LiveWhy.OFF, LiveDecoder.reasonFor("cst"))
    }

    // ---- the user's own words: history, personal and contacts dictionaries, as HeliBoard keeps them

    private fun events() = VbCollect.data()!!.tuning.ring.toList().filter { it.decoder != null }
    private fun zebraSlip() { tapKey('z'); tapKey('r', dxP = -0.45f); tapKey('b'); tapKey('r'); tapKey('a') }   // zebra with the e key missed towards r

    @Test fun aWordTheUserDictionariesKnowIsKeptEvenWhereItLooksLikeASlip() {
        slippedCat(); type(" ")
        assertEquals("cat ", text, "unknown to every dictionary: corrected")
        setText("")
        FakeDictionary.user["cst"] = 111                                  // typed and kept twice: HeliBoard's history shows it with about this frequency
        slippedCat()
        assertTrue(!suggestedWords.willAutoCorrect)
        assertEquals("cst", strip[1])
        type(" ")
        assertEquals("cst ", text)
        VbCollect.keyboardHidden()
        val ev = events()
        assertTrue(!ev.first().decoder!!.knownViaUser && ev.first().decoder!!.live, "the corrected word: no flag")
        assertTrue(ev.last().decoder!!.knownViaUser && ev.last().decoder!!.live, "the kept word: known through a user dictionary")
        assertEquals(1, FakeDictionary.userReads, "one walk, at the field start in between (an idle moment), none inside a decision")
    }

    @Test fun aWordLearnedAMomentAgoCountsAtOnce() {
        typeTaps("go"); type(" ")                                         // the first decision reads the dictionaries, which do not have the word yet
        FakeDictionary.user["cst"] = 111                                  // learned now: the lookup at decision time sees it, whatever the small trie has
        setText("")
        slippedCat(); type(" ")
        assertEquals("cst ", text)
    }

    private val fakeUserDict = object : UserDict {
        override fun frequency(word: String) = FakeDictionary.user[word.lowercase()] ?: -1
        override fun forEach(sink: (String, Int) -> Unit) = FakeDictionary.user.forEach { (w, f) -> sink(w, f) }
    }

    @Test fun aSlipOnAUserWordIsCorrectedToIt() {
        zebraSlip(); type(" ")
        assertEquals("zrbra ", text, "no dictionary knows zebra: the slip stays")
        setText("")
        FakeDictionary.user["zebra"] = 111
        DecoderShadow.requestUserWords(lexicon, fakeUserDict, urgent = false)   // what the periodic refresh does (inline in tests)
        zebraSlip()
        assertTrue(suggestedWords.willAutoCorrect)
        assertEquals(listOf("zrbra", "zebra", "zrbra"), strip.take(3))
        type(" ")
        assertEquals("zebra ", text)
        setText("")
        typeTaps("zebra"); type(" ")
        assertEquals("zebra ", text, "the word typed cleanly stays")
        setText("")
        slippedCat(); type(" ")
        assertEquals("cat ", text, "the lexicon words are corrected as before")
    }

    @Test fun aWordTheUserDictionariesDroppedIsNotProtectedBySomeEarlierRead() {
        FakeDictionary.user["cst"] = 111
        typeTaps("go"); type(" "); setText("")
        slippedCat(); type(" ")
        assertEquals("cst ", text)
        FakeDictionary.user.clear()                                       // removed (or blacklisted) since the small trie was built
        setText("")
        slippedCat(); type(" ")
        assertEquals("cat ", text)
    }

    @Test fun nothingIsAskedOrReadInAPasswordFieldAndTheSwitchOffDecidesNothing() {
        FakeDictionary.user["cst"] = 111
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val before = LiveDecoder.decisions
        slippedCat(); type(" ")
        assertEquals(before, LiveDecoder.decisions)
        assertEquals(0, FakeDictionary.userAsks); assertEquals(0, FakeDictionary.userReads)
        setInputType(android.text.InputType.TYPE_CLASS_TEXT)
        switchTo(false)
        slippedCat(); type(" ")
        assertEquals("cst ", text, "the keyboard's own rules")
        assertEquals(before, LiveDecoder.decisions, "the live decision is not made with the switch off")
    }

    // ---- the shadow element scores as the live rule would, whatever the switch says (schema 9)

    private fun lastDecoder() = run { VbCollect.keyboardHidden(); events().last().decoder!! }

    @Test fun theShadowElementWithTheSwitchOffCarriesTheTrigramFieldsAndTheWouldBeDecision() {
        switchTo(false)
        DecoderShadow.installNgramForTest(tinyAsset())
        typeTaps("the"); type(" ")
        slippedCat(); type(" ")
        assertEquals("the cst ", text, "switch off: the stock behaviour, nothing changed")
        val d = lastDecoder()
        assertTrue(!d.live)
        assertEquals(1, d.lmKind); assertEquals(0, d.ngramStatus)
        assertTrue(d.candidates.all { it.ngramLp != null }, "n-gram probability on every candidate")
        assertEquals(1, d.wouldKind); assertEquals(0, d.wouldIndex, "the live rule would have replaced cst by the best candidate")
        assertTrue(!d.knownViaUser)
        assertEquals(-1, d.stockAutocorrect); assertEquals(-1, d.stockIndex); assertEquals(-1, d.liveIndex)
        // a clean word is kept: the would-be decision is the literal
        typeTaps("go"); type(" ")
        val g = lastDecoder()
        assertEquals(0, g.wouldKind); assertTrue(g.candidates[g.wouldIndex].isLiteral)
    }

    @Test fun aWordAUserDictionaryKnowsIsKeptByTheWouldBeDecisionWithTheSwitchOff() {
        switchTo(false)
        FakeDictionary.user["cst"] = 111
        slippedCat(); type(" ")
        assertEquals("cst ", text)
        val d = lastDecoder()
        assertTrue(d.knownViaUser); assertEquals(0, d.wouldKind); assertTrue(d.candidates[d.wouldIndex].isLiteral)
        assertTrue(FakeDictionary.userAsks > 0, "looked up by the shadow decoder")
    }

    @Test fun theUnigramIsUsedAndSaysWhyWhenTheAssetIsMissingOrNotThereYet() {
        switchTo(false)
        DecoderShadow.installNgramForTest(null)
        slippedCat(); type(" ")
        val d = lastDecoder()
        assertEquals(0, d.lmKind); assertEquals(dev.vibeboard.shadow.NgramStatus.MISSING, d.ngramStatus)
        assertTrue(d.candidates.all { it.ngramLp == null }); assertEquals(1, d.wouldKind)
        setText("")
        DecoderShadow.setNgramStatusForTest(dev.vibeboard.shadow.NgramStatus.LOADING)
        slippedCat(); type(" ")
        val l = lastDecoder()
        assertEquals(0, l.lmKind); assertEquals(dev.vibeboard.shadow.NgramStatus.LOADING, l.ngramStatus); assertEquals(1, l.wouldKind)
    }

    @Test fun theLiveElementCarriesWhatTheKeyboardsOwnRulesWouldHaveDone() {
        // stock would autocorrect form to from; the decoder keeps form
        FakeDictionary.typing["form"] = listOf(word("from", 20000000))
        typeTaps("form"); type(" ")
        assertEquals("form ", text)
        val d = lastDecoder()
        assertTrue(d.live); assertEquals(1, d.stockAutocorrect); assertTrue(d.stockIndex >= 0, "the stock correction is among the logged candidates")
        assertTrue(!d.candidates[d.stockIndex].isLiteral)
        assertTrue(d.liveIndex >= 0 && d.candidates[d.liveIndex].isLiteral, "the decoder output the typed string")
        assertEquals(0, d.wouldKind)
        setText("")
        // stock leaves cst alone, the decoder corrects it
        slippedCat(); type(" ")
        assertEquals("cat ", text)
        val c = lastDecoder()
        assertTrue(c.live); assertEquals(0, c.stockAutocorrect); assertEquals(-1, c.stockIndex)
        assertEquals(0, c.liveIndex); assertEquals(1, c.wouldKind); assertEquals(0, c.wouldIndex)
    }

    @Test fun theAssetIsAskedForOnceTheFirstTimeTheShadowDecoderIsWantedAndNeverWithoutCollection() {
        latinIME.prefs().edit { putBoolean(dev.vibeboard.shadow.SpaceRepair.PREF, false); putBoolean(dev.vibeboard.shadow.StrayJoin.PREF, false) } // the missing-space repair loads the asset at a field start, like the decoder switch
        switchTo(false)
        DecoderShadow.setAppForTest(latinIME.applicationContext)
        DecoderShadow.setNgramStatusForTest(dev.vibeboard.shadow.NgramStatus.NOT_REQUESTED)
        // (the suggestion log is switched on here: its off state is the default since generation 1 and no longer stops the decoder, see the end of this test)
        latinIME.prefs().edit { putBoolean(dev.vibeboard.collect.CollectPrefs.TUNING, true) }
        setText("")
        val atStart = DecoderShadow.ngramLoadRequests   // since section 110 the next-word starters ask for the asset when an ordinary field starts (never in another class of field)
        // a password field: no suggestions, no event
        latinIME.prefs().edit { putBoolean(dev.vibeboard.collect.CollectPrefs.TUNING, true) }
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        slippedCat(); type(" ")
        assertEquals(atStart, DecoderShadow.ngramLoadRequests, "password field")
        // a normal field: asked for once, on the first word
        setInputType(android.text.InputType.TYPE_CLASS_TEXT)
        slippedCat(); type(" ")
        assertEquals(1, DecoderShadow.ngramLoadRequests)
        slippedCat(); type(" ")
        assertEquals(1, DecoderShadow.ngramLoadRequests, "once")
        // the suggestion log off (its default since generation 1) takes no event record but does not stop the decoder: nothing loads again, nothing fails
        latinIME.prefs().edit { putBoolean(dev.vibeboard.collect.CollectPrefs.TUNING, false) }
        slippedCat(); type(" ")
        assertEquals(1, DecoderShadow.ngramLoadRequests, "log off: still once")
        val st = lastDecoder().ngramStatus
        assertTrue(st != dev.vibeboard.shadow.NgramStatus.NOT_REQUESTED && st != dev.vibeboard.shadow.NgramStatus.LOADING, "load finished (inline in the test): status $st")
    }

    @Test fun theShadowRunsOnItsOwnThreadAndTheCommitPathOnlyCopies() {
        switchTo(false)
        DecoderShadow.inlineForTest = false
        DecoderShadow.installNgramForTest(tinyAsset())
        try {
            // an event takes the decoder thread's numbers only while the collection keeps it open (two committed words later it is closed): so the test lets the thread finish each word before it types the next
            // (a thread that fell behind on a loaded machine found the earlier events closed and attached to 9 of 12 once); what is asserted is unchanged
            repeat(12) { slippedCat(); type(" "); DecoderShadow.awaitDecoderForTest() }
            assertTrue(events().size >= 10, "the decoder thread attached its numbers to the events (the open ones are not in the ring yet): ${events().size}")
            val th = DecoderShadow.lastRunThread
            assertEquals("vb-decoder", th?.name); assertTrue(th !== Thread.currentThread())
            assertEquals(12, DecoderShadow.captureCount)
            val perCommitMs = DecoderShadow.captureNanos / 1e6 / DecoderShadow.captureCount
            dev.vibeboard.TestTiming.bound(perCommitMs < 5.0, "the main thread copies the taps: %.3f ms per commit".format(perCommitMs))
            println("VBMEASURE capture on the commit path: %.3f ms per word (main thread)".format(perCommitMs))
        } finally { DecoderShadow.inlineForTest = true }
    }

    // ---- task J: incognito switched on in an open field, notes that must not outlive a field, the hit-region guard

    @Test fun incognitoSwitchedOnInAnOpenFieldStopsCollectionAtOnceAndTheDecoderStillDecides() {
        typeTaps("go"); type(" "); VbCollect.keyboardHidden()
        val d = VbCollect.data()!!
        val chars0 = d.stats.counterTotal(Counter.CHARS); val events0 = events().size; val sample0 = d.stats.sampleSeen
        assertTrue(chars0 >= 2 && events0 >= 1, "collected before the switch")
        val decisions0 = LiveDecoder.decisions; val asks0 = FakeDictionary.userAsks; val reads0 = FakeDictionary.userReads
        FakeDictionary.user["cst"] = 111
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }      // the toolbar's incognito key, field stays open
        slippedCat(); type(" "); VbCollect.keyboardHidden()
        assertTrue(text.endsWith("cst "), "a word of the user dictionaries is kept: $text")
        assertEquals(chars0, d.stats.counterTotal(Counter.CHARS), "no taps counted")
        assertEquals(events0, events().size, "no tuning event")
        assertEquals(sample0, d.stats.sampleSeen, "no sample entry")
        assertTrue(LiveDecoder.decisions > decisions0, "the decoder decided (a private field: the machinery runs, nothing is kept)")
        assertTrue(FakeDictionary.userAsks >= asks0 && FakeDictionary.userReads >= reads0)
        assertNull(LiveDecoder.shadowNoteFor("cst"), "nothing kept of the word")
        assertEquals(chars0, d.stats.counterTotal(Counter.CHARS))
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        typeTaps("go"); type(" "); VbCollect.keyboardHidden()
        assertTrue(d.stats.counterTotal(Counter.CHARS) >= chars0 + 2, "collection resumes when incognito is switched off")
    }

    @Test fun whatTheShadowDecoderRememberedOfAWordDoesNotSurviveTheField() {
        slippedCat()
        assertNotNull(LiveDecoder.shadowNoteFor("cst"))
        VbCollect.fieldEnded()
        assertNull(LiveDecoder.shadowNoteFor("cst"))
        setText(""); slippedCat()
        assertNotNull(LiveDecoder.shadowNoteFor("cst"))
        setText("")                                                    // a new field starts
        assertNull(LiveDecoder.shadowNoteFor("cst"))
    }

    @Test fun anExceptionInThePersonalHitRegionsMeansTheStockKeyAndACount() {
        val stats = VbCollect.data()!!.stats
        val before = stats.counterTotal(Counter.HIT_FAILED)
        assertEquals("stock", dev.vibeboard.engine.HitGuard.safely("stock") { error("boom") })
        assertEquals("fine", dev.vibeboard.engine.HitGuard.safely("stock") { "fine" })
        assertEquals(before + 1, stats.counterTotal(Counter.HIT_FAILED))
        assertEquals(null, dev.vibeboard.engine.HitGuard.keyHitFor(null))
    }

    // ---- task K: the walk of the user dictionaries never overlaps typing

    @Test fun theUserDictionariesAreWalkedOnlyAtAnIdleMomentAndNotMoreOftenThanEverySixtySeconds() {
        var t = 100_000L
        DecoderShadow.nowForTest = { t }
        try {
            FakeDictionary.user["zebra"] = 111
            zebraSlip(); type(" ")                                   // keys now; the decision has no user words, and only marks the trie stale
            assertEquals("zrbra ", text); assertEquals(0, FakeDictionary.userReads)
            t += 1_000; DecoderShadow.idleCheckForTest(t)
            assertEquals(0, FakeDictionary.userReads, "keys were pressed within the last 3 s: no walk")
            t += 2_500; DecoderShadow.idleCheckForTest(t)
            assertEquals(1, FakeDictionary.userReads, "idle for more than 3 s: one walk")
            DecoderShadow.idleCheckForTest(t + 10_000)
            assertEquals(1, FakeDictionary.userReads, "nothing stale: no second walk")
            t += 10_000
            setText(""); zebraSlip(); type(" ")
            assertEquals("zebra ", text, "the walk found the word: the slip is corrected to it")
            // a stale mark (a known word that is not in the trie) waits for the idle moment, and for the 60 s
            DecoderShadow.markUserStale(lexicon)
            t += 20_000; DecoderShadow.idleCheckForTest(t)
            assertEquals(1, FakeDictionary.userReads, "less than 60 s since the last walk")
            t += 45_000; DecoderShadow.idleCheckForTest(t)
            assertEquals(2, FakeDictionary.userReads)
        } finally { DecoderShadow.nowForTest = null }
    }

    @Test fun theFirstWalkAfterStartHappensAtFieldStart() {
        var t = 100_000L
        DecoderShadow.nowForTest = { t }
        try {
            FakeDictionary.user["zebra"] = 111
            zebraSlip(); type(" ")
            assertEquals("zrbra ", text, "a decision before the walk has no user-word candidates"); assertEquals(0, FakeDictionary.userReads)
            t += 100
            setText("")                                              // the next field starts: nobody is typing
            assertEquals(1, FakeDictionary.userReads)
            zebraSlip(); type(" ")
            assertEquals("zebra ", text)
            // the keyboard hidden is an idle moment too
            DecoderShadow.markUserStale(lexicon); t += 61_000
            VbCollect.keyboardHidden()
            assertEquals(2, FakeDictionary.userReads)
        } finally { DecoderShadow.nowForTest = null }
    }

    @Test fun theNgramAssetFollowsTheLexiconsLanguage() {
        val s = dev.vibeboard.shadow.NgramStatus
        DecoderShadow.installNgramForTest(tinyAsset())
        assertTrue(DecoderShadow.hasAssetForTest()); assertEquals(s.LOADED, DecoderShadow.ngramStatusForTest())
        DecoderShadow.rebuildLexiconForTest(lexicon, "en")
        assertTrue(DecoderShadow.hasAssetForTest(), "a rebuild for the same language keeps the asset"); assertEquals(s.LOADED, DecoderShadow.ngramStatusForTest())
        DecoderShadow.rebuildLexiconForTest(lexicon, "de")
        assertTrue(!DecoderShadow.hasAssetForTest(), "a lexicon of another language drops the asset"); assertEquals(s.NOT_ENGLISH, DecoderShadow.ngramStatusForTest())
        DecoderShadow.rebuildLexiconForTest(lexicon, "de")
        assertEquals(s.NOT_ENGLISH, DecoderShadow.ngramStatusForTest())
        DecoderShadow.rebuildLexiconForTest(lexicon, "en")
        assertTrue(!DecoderShadow.hasAssetForTest()); assertEquals(s.NOT_REQUESTED, DecoderShadow.ngramStatusForTest(), "back to English: not carried over from German")
        // the next need loads it again
        switchTo(false)
        DecoderShadow.setAppForTest(latinIME.applicationContext)
        slippedCat(); type(" ")
        assertEquals(1, DecoderShadow.ngramLoadRequests)
        val st = DecoderShadow.ngramStatusForTest()
        assertTrue(st != s.NOT_REQUESTED && st != s.LOADING && st != s.NOT_ENGLISH, "loaded (or found missing) after the return to English: $st")
    }
    @Test fun theLogCarriesTheFlagThatTheDecoderMadeTheLiveDecision() {
        slippedCat(); type(" ")
        typeTaps("go"); type(" ")
        VbCollect.keyboardHidden()
        // the shadow decoder (setting on by default) logs both words; the first was decided live, then the keyboard's own rules were not asked
        val events = VbCollect.data()!!.tuning.ring.toList().filter { it.decoder != null }
        assertTrue(events.isNotEmpty())
        assertTrue(events.any { it.decoder!!.live })
    }

    // ---- round 3: the literal is what the keyboard typed; chat abbreviations and acronym-only entries

    @Test fun aTapTheKeyboardGaveToAnotherKeyThanTheOneUnderItIsNotACorrection() {
        // the middle tap lands on the printed s key (0.6 key widths right of the a key), but the keyboard assigned it to a (a shifted hit region) and typed "cat"
        tapKey('c'); tapKey('a', dxP = 0.6f); tapKey('t')
        assertEquals("cat", composer.typedWord)
        assertTrue(!suggestedWords.willAutoCorrect, "the typed word is a word and nothing beats it: no correction to the very same text")
        type(" ")
        assertEquals("cat ", text)
        val d = lastDecoder()
        assertEquals(0, d.wouldKind, "the logged would-be decision is a keep, not a replacement by the same word")
    }

    private fun phoneLexicon(acronymRule: Boolean, chat: Boolean) = dev.vibeboard.shadow.LexiconBuilder.toLexicon(dev.vibeboard.engine.decode.PhoneLexicon.merge(
        listOf("the" to 222, "it" to 200, "is" to 200, "if" to 190, "id" to 120, "IFK" to 87, "IDL" to 66, "weird" to 96, "wired" to 99, "to" to 210, "i" to 220),
        acronymRule = acronymRule, chat = chat))

    @Test fun chatAbbreviationsAreKeptAndAnAcronymOnlyEntryIsNoTarget() {
        // (the defect itself, idk to ifk through a rare acronym entry, needs the real dictionary's size and frequencies; the measurement is in docs/engine-decoder.md section 14)
        DecoderShadow.installLexiconForTest(phoneLexicon(acronymRule = true, chat = true))
        for (w in listOf("idk", "tbh", "brb", "omg", "lol", "imo", "btw")) { setText(""); typeTaps(w); type(" "); assertEquals("$w ", text, "$w is a word") }
        setText("")
        tapKey('i'); tapKey('f'); tapKey('k'); type(" ")
        assertEquals("ifk ", text, "typed on purpose it stays (kept like any string): the acronym is only no longer a target of other strings")
    }

    // ---------- sentence starts: an automatic capital is no evidence of a name (auto-capitalization on, a field that asks for sentence capitals) ----------

    private fun sentenceCaps() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTO_CAP, true) }
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        setText("")
    }

    /** a tap on [ch] while the keyboard is shifted: automatically (a sentence start) or by the user's Shift */
    private fun shiftedTap(ch: Char, element: helium314.keyboard.keyboard.KeyboardElement = helium314.keyboard.keyboard.KeyboardElement.ALPHABET_AUTOMATIC_SHIFTED, dxP: Float = 0f) {
        FakeKeyboard.element = element
        t += 180; VbCollect.onTap(TestKb.tap(ch.code, t, dxP, 0f)); key(ch.uppercaseChar().code)
        FakeKeyboard.element = helium314.keyboard.keyboard.KeyboardElement.ALPHABET
    }

    @Test fun aSlipInTheFirstWordOfAFieldIsCorrectedAndKeepsItsAutomaticCapital() {
        sentenceCaps()
        shiftedTap('c'); tapKey('s', dxP = -0.45f); tapKey('t'); type(" ")
        assertEquals("Cat ", text)
        setText("")
        shiftedTap('t'); tapKey('e'); tapKey('h'); type(" ")
        assertEquals("The ", text, "a transposed first word: corrected, the capital stays")
    }

    @Test fun aWordTheUserKnowsKeepsItsProtectionWithAnAutomaticCapitalAndWithShift() {
        FakeDictionary.user["cst"] = 111
        sentenceCaps()
        shiftedTap('c'); tapKey('s', dxP = -0.45f); tapKey('t'); type(" ")
        assertEquals("Cst ", text, "known to the user's dictionaries: kept at a sentence start")
        setText("so ")
        shiftedTap('c', helium314.keyboard.keyboard.KeyboardElement.ALPHABET_MANUAL_SHIFTED); tapKey('s', dxP = -0.45f); tapKey('t'); type(" ")
        assertEquals("so Cst ", text, "capitalized with Shift: kept")
    }

    @Test fun aKnownNameAtASentenceStartStays() {
        sentenceCaps()
        shiftedTap('p'); typeTaps("aris"); type(" ")
        assertEquals("Paris ", text)
    }

    @Test fun aSlipKeptInAnAddressFieldIsNotLearnedAndTheFirstWordOfTheNextFieldIsStillCorrected() {
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI)
        repeat(3) { setText(""); slippedCat(); type(" ") }
        assertEquals("cst ", text, "nothing corrects a word in an address field")
        assertTrue(VbShadowFacilitator.learnedWords.none { it.equals("cst", true) }, VbShadowFacilitator.learnedWords.toString())
        sentenceCaps()
        shiftedTap('c'); tapKey('s', dxP = -0.45f); tapKey('t'); type(" ")
        assertEquals("Cat ", text)
    }
}
