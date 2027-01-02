// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.shadow.SpaceRepair
import dev.vibeboard.shadow.StrayJoin
import dev.vibeboard.typing.IcReadHelper
import dev.vibeboard.typing.IcStats
import dev.vibeboard.typing.LoadPerf
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.inputlogic.InputLogic
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * REPLAY of the space and punctuation path, before and after the load-performance steps 2 (fewer input-connection reads) and 3 (commit first): the same key sequence goes
 * through the real InputLogic twice (LoadPerf steps 2 and 3 switched off = the old code, then on), against a fake editor that records every call on the connection. What gets
 * typed must not change, only the number and the place of the reads:
 *   (1) the final text, the selection, the composing region, the keyboard's belief about the cursor and its text cache, the composing word, the space state and the strip are identical,
 *   (2) the sequence of writes to the editor (every commit, compose, delete, in order) is identical, and so are the learned words,
 *   (3) on every separator key the reads of the editor are not more than before, neither before the commit of the word nor in the event.
 * The counts are printed in lines that start with "LOADPERF READS" (per separator key, averaged: before the first commit / in the event / in the messages the event posted).
 * The editor kinds: a plain field with a full cache, a restart with a short cache (an editor that returns at most a few characters, the cursor in the middle of text), a cursor that is
 * unknown, a selection, text after the cursor, an editor that answers late (first read after an edit is stale; edits applied at the end of a batch), autocorrect on and off.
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
class SpacePathReplayTest : VbInputHarness() {
    private val spaceStateField = InputLogic::class.java.getDeclaredField("mSpaceState").apply { isAccessible = true }
    private val lastComposedField = InputLogic::class.java.getDeclaredField("mLastComposedWord").apply { isAccessible = true }
    private val connection get() = inputLogic.mConnection
    private var t = 100_000L

    /** reads on one separator key: before the first commit of the event, in the event, in the messages it posted */
    class KeyReads(val key: String, val pre: Int, val ev: Int, val post: Int)

    class Snap(
        val text: String, val selection: String, val composing: String, val believed: String, val cache: String?, val typedWord: String, val spaceState: Int, val strip: List<String>,
        val last: String, val writes: List<String>, val committed: List<String>, val learned: List<String>, val restored: List<String>, val extra: String,
    )

    /** [order]: at every write of committed text, how many words the word memory held (the learners of a commit have run when it is one more than before the word) */
    class Result(val snap: Snap, val keys: List<KeyReads>, val order: List<String>, val ic: List<String> = emptyList(), val helperReads: Int = 0)

    private val wordMemoryField = InputLogic::class.java.getDeclaredField("mVbWordMemory").apply { isAccessible = true }
    private fun wordMemorySize() = (wordMemoryField.get(inputLogic) as dev.vibeboard.typing.WordMemory).size
    private var order = ArrayList<String>()

    private var recs = ArrayList<KeyReads>()
    /** the next key follows the last letter at once: the suggestion update of the letter is still pending when the separator is handled (the synchronous update) */
    private var fast = false
    private var trace = false
    private var traceName = ""

    // ---------- the driver: every key is measured against the connection's call log ----------

    private fun isRead(s: String) = s.startsWith("R:")

    private fun send(name: String, measured: Boolean, action: () -> Unit) {
        val log = ShadowInputMethodService.ioLog
        val s = log.size
        action()
        val e = log.size
        if (measured || !fast) handleMessages() // fast typing: the messages of a letter (the suggestion update) wait until the separator, as when the next key comes at once
        val p = log.size
        if (measured) {
            val ev = synchronized(log) { log.subList(s, e).toList() }
            val firstCommit = ev.indexOfFirst { it.startsWith("W:commitText") }
            val pre = (if (firstCommit < 0) ev else ev.subList(0, firstCommit)).count(::isRead)
            val post = synchronized(log) { log.subList(e, p).toList() }.count(::isRead)
            recs.add(KeyReads(name, pre, ev.count(::isRead), post))
            if (trace && recs.size <= 4) println("LOADPERF TRACE $traceName key ${recs.size} $name: event=$ev then=${synchronized(log) { log.subList(e, p).toList() }}")
        }
    }

    private fun sep(code: Int) = !Character.isLetterOrDigit(code)
    private fun k(code: Int) = send("'" + (if (code == '\n'.code) "\\n" else String(Character.toChars(code))) + "'", sep(code)) { latinIME.onEvent(Event.createEventForCodePointFromUnknownSource(code)) }
    private fun ka(code: Int) = send("letter", false) { latinIME.onEvent(Event.createSoftwareKeypressEvent(code, 0, code * 3, 200, false)) }
    private fun bs() = send("bksp", false) {
        latinIME.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, KeyCode.DELETE, 0, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
    }

    /** letters with touch coordinates, everything else as a code point; '<' is Backspace */
    private fun keys(s: String) = s.forEach { if (it == '<') bs() else if (Character.isLetterOrDigit(it)) ka(it.code) else k(it.code) }

    // stray-space scenario: taps with a known geometry (see VbStrayJoinTest)
    private fun tapKey(ch: Char, dxP: Float = 0f, dyP: Float = 0f) {
        t += 180
        VbCollect.onTap(TestKb.tap(Character.toLowerCase(ch).code, t, dxP, dyP))
        k(ch.code)
    }
    private fun tapWord(w: String) = w.forEach { tapKey(it) }
    private fun tapSpace(dyP: Float = 0f) { t += 180; VbCollect.onTap(TestKb.tap(' '.code, t, 0f, dyP)); k(' '.code) }

    // ---------- one run ----------

    private fun snapshot(extra: String): Snap {
        val lc = lastComposedField.get(inputLogic) as LastComposedWord
        return Snap(
            text = text, selection = "$selectionStartS-$selectionEndS",
            composing = "${ShadowInputMethodService.composingStart}-${ShadowInputMethodService.composingEnd}",
            believed = "${connection.expectedSelectionStart}-${connection.expectedSelectionEnd}", cache = connection.vbCachedTextBeforeCursor(),
            typedWord = composer.typedWord, spaceState = spaceStateField.get(inputLogic) as Int, strip = strip,
            last = "${lc.mCommittedWord}|${lc.mSeparatorString}|${lc.mTypedWord}",
            writes = ShadowInputMethodService.ioLog.filter { it.startsWith("W:") }, committed = ShadowInputMethodService.committedTexts.map { it.toString() },
            learned = VbShadowFacilitator.learnedWords.toList(), restored = VbShadowFacilitator.restoredWords.toList(), extra = extra,
        )
    }
    private val selectionStartS get() = ShadowInputMethodService.selectionStart
    private val selectionEndS get() = ShadowInputMethodService.selectionEnd

    private fun freshState() {
        resetHarness()
        FakeDictionary.typing["monady"] = listOf(word("Monday", 700000), word("Money", 500000))
        FakeDictionary.valid["monday"] = 5000; FakeDictionary.valid["the"] = 5000; FakeDictionary.valid["hello"] = 5000
        StrayJoin.resetForTest(); SpaceRepair.resetForTest()
        VbShadowFacilitator.learnedWords.clear(); VbShadowFacilitator.restoredWords.clear()
        t = 100_000L
    }

    /** [setup] puts the editor and the field in the state to test (after the harness reset), [script] types; both run with the steps switched as asked */
    private fun run(newBehavior: Boolean, setup: () -> Unit, extraOf: () -> String, script: () -> Unit, overlap: Boolean = true): Result {
        freshState()
        trace = true; traceName = "$scenario " + (if (newBehavior) "new" else "old")
        ShadowInputMethodService.recordEditorActions = true // Enter as the field's action is recorded, not an error
        ShadowInputMethodService.realisticReads = true // an editor answers with the LAST n characters before the cursor (the fake answered with the first n unless asked)
        val off = if (newBehavior) intArrayOf() else intArrayOf(LoadPerf.STEP_READS, LoadPerf.STEP_ORDER)
        setup()
        handleMessages()
        LoadPerf.setOffForTest(*off) // after the setup: the start of a field reads the switch file again (LoadPerf.apply) and puts everything on
        ShadowInputMethodService.ioLog.clear(); ShadowInputMethodService.committedTexts.clear()
        order = ArrayList()
        ShadowInputMethodService.onCommitText = { s -> order.add("$s:${wordMemorySize()}") }
        recs = ArrayList()
        // the per-event account of the editor round trips (IcStats): what the keyboard reports for every space and mark; it must count a read made on the helper thread too
        val ic = java.util.Collections.synchronizedList(ArrayList<String>())
        val icCalls = java.util.concurrent.ConcurrentHashMap<String, Int>()
        IcStats.collectingTest = true
        IcStats.sink = { stage, _, n -> if (stage in IcStats.EVENT_STAGES) ic.add("$stage:$n") else icCalls.merge(stage, n) { a, b -> a + b } }
        IcReadHelper.offForTest = !overlap
        val helperBefore = IcReadHelper.ranForTest()
        script()
        handleMessages()
        val helperReads = IcReadHelper.ranForTest() - helperBefore
        ic.add("calls:" + icCalls.toSortedMap())
        IcStats.sink = null; IcStats.collectingTest = null; IcReadHelper.offForTest = false
        assertEquals(newBehavior, LoadPerf.on(LoadPerf.STEP_READS) && LoadPerf.on(LoadPerf.STEP_ORDER), "$scenario: the steps were switched as asked for the whole run")
        if (!newBehavior && scenario.startsWith("restart")) println("LOADPERF LOG $scenario: " + synchronized(ShadowInputMethodService.ioLog) { ShadowInputMethodService.ioLog.take(120) })
        return Result(snapshot(extraOf()), recs, order, ic.toList(), helperReads)
    }

    private val asyncBatchOriginal = ShadowInputMethodService.asyncBatch

    @AfterTest fun restoreSwitches() {
        LoadPerf.setOffForTest(); ShadowInputMethodService.asyncBatch = asyncBatchOriginal; IcReadHelper.resetForTest(); IcStats.resetForTest()
        DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset(); SpaceRepair.resetForTest(); StrayJoin.resetForTest()
        ShadowInputMethodService.reset()
    }

    private fun mean(rs: List<KeyReads>, f: (KeyReads) -> Int) = if (rs.isEmpty()) 0.0 else rs.sumOf { f(it) }.toDouble() / rs.size
    private fun fmt(d: Double) = String.format(java.util.Locale.ROOT, "%.2f", d)

    /** runs old, new and old again; checks what the comment of the class says, prints the counts, returns the old and the new result */
    private fun replay(name: String, setup: () -> Unit = {}, extraOf: () -> String = { "" }, script: () -> Unit): Pair<Result, Result> {
        fast = true
        try { replayOne("$name/fast", setup, extraOf, script) } finally { fast = false }
        return replayOne(name, setup, extraOf, script)
    }

    private var scenario = ""
    /** scenario -> reads that ran on the helper thread in the run with step 2 on */
    private val overlapReads = HashMap<String, Int>()

    private fun replayOne(name: String, setup: () -> Unit, extraOf: () -> String, script: () -> Unit): Pair<Result, Result> {
        scenario = name
        val old = run(false, setup, extraOf, script)
        val new = run(true, setup, extraOf, script)
        val old2 = run(false, setup, extraOf, script)
        same("$name: the replay itself is deterministic (old twice)", old, old2)
        same("$name: new against old", old, new)
        // step 2b: the overlapped AFTER read of getTextAtCursor changes nothing but the timing: the same steps with the overlap off give the same result, the same reads per key,
        // and the same per-event account (IcStats: round trips per space and mark, and the number of calls per kind, the helper's read counted)
        val seq = run(true, setup, extraOf, script, overlap = false)
        same("$name: new with and without the overlapped read", seq, new)
        assertEquals(0, seq.helperReads, "$name: the overlap was off")
        assertEquals(seq.ic, new.ic, "$name: the per-event round trip account with and without the overlapped read")
        assertEquals(seq.keys.map { "${it.key}:${it.pre}/${it.ev}/${it.post}" }, new.keys.map { "${it.key}:${it.pre}/${it.ev}/${it.post}" }, "$name: reads per separator key with and without the overlapped read")
        overlapReads[name] = new.helperReads
        val seps = old.keys.size
        assertEquals(old.keys.size, new.keys.size, "$name: same separator keys")
        for (i in old.keys.indices) {
            assertTrue(new.keys[i].pre <= old.keys[i].pre, "$name: key ${i} ${old.keys[i].key}: reads before the commit ${new.keys[i].pre} > ${old.keys[i].pre}")
            assertTrue(new.keys[i].ev <= old.keys[i].ev, "$name: key ${i} ${old.keys[i].key}: reads in the event ${new.keys[i].ev} > ${old.keys[i].ev}")
            assertTrue(new.keys[i].ev + new.keys[i].post <= old.keys[i].ev + old.keys[i].post, "$name: key ${i}: reads in event and messages ${new.keys[i].ev + new.keys[i].post} > ${old.keys[i].ev + old.keys[i].post}")
        }
        println("LOADPERF ORDER $name old=${old.order.take(8)} new=${new.order.take(8)}")
        println("LOADPERF READS $name separators=$seps per-separator before-commit/event/posted: old=${fmt(mean(old.keys) { it.pre })}/${fmt(mean(old.keys) { it.ev })}/${fmt(mean(old.keys) { it.post })}" +
            " new=${fmt(mean(new.keys) { it.pre })}/${fmt(mean(new.keys) { it.ev })}/${fmt(mean(new.keys) { it.post })}  text=[${old.snap.text.replace("\n", "\\n")}]")
        return old to new
    }

    private fun same(what: String, a: Result, b: Result) {
        val x = a.snap; val y = b.snap
        assertEquals(x.text, y.text, "$what: text")
        assertEquals(x.selection, y.selection, "$what: selection")
        assertEquals(x.composing, y.composing, "$what: composing region")
        assertEquals(x.believed, y.believed, "$what: believed cursor")
        assertEquals(x.cache, y.cache, "$what: text cache")
        assertEquals(x.typedWord, y.typedWord, "$what: composing word")
        assertEquals(x.spaceState, y.spaceState, "$what: space state")
        assertEquals(x.strip, y.strip, "$what: strip")
        assertEquals(x.last, y.last, "$what: last composed word")
        assertEquals(x.committed, y.committed, "$what: committed strings")
        assertEquals(x.writes, y.writes, "$what: writes to the editor")
        assertEquals(x.learned, y.learned, "$what: learned words")
        assertEquals(x.restored, y.restored, "$what: restored words")
        assertEquals(x.extra, y.extra, "$what: extra")
    }

    private fun set(text: String) = setText(text)
    private fun counter(name: String) = VbCollect.data()?.stats?.counterTotal(name) ?: -1L

    // ---------- scenarios ----------

    @Test fun `plain field, full cache, words and marks`() {
        val (old, new) = replay("plain") { keys("hello world this is a test, and more. ok! fine? yes; no: (maybe) \"quoted\" end ") }
        assertTrue(old.snap.text.startsWith("hello world"), old.snap.text)
        assertTrue((overlapReads["plain"] ?: 0) > 0, "the overlapped read was used on the space path (step 2b): ${overlapReads["plain"]}")
        assertEquals(0, old.helperReads, "step 2 off: no helper")
        // commit first (step 3): when the word is written to the editor, what learns from it (the word memory is the one the test can see) has not run yet; in the old order it has
        val words = old.order.indices.filter { old.order[it].substringBeforeLast(':').let { w -> w.isNotBlank() && w.all(Char::isLetter) } }
        assertTrue(words.isNotEmpty())
        for (i in words.take(4)) {
            val before = old.order[i].substringAfterLast(':').toInt(); val after = new.order[i].substringAfterLast(':').toInt()
            assertTrue(after < before, "commit $i (${old.order[i]}): the word memory held $after words when the word was written, $before in the old order")
        }
    }

    @Test fun `autocorrect on`() {
        val (old, _) = replay("autocorrect-on") { keys("monady is nice monady, and monady. monady\nmonady ") }
        assertTrue(old.snap.text.contains("monday"), "autocorrect acted: ${old.snap.text}")
    }

    @Test fun `autocorrect off`() {
        val (old, _) = replay("autocorrect-off", setup = {
            latinIME.prefs().edit { putBoolean(Settings.PREF_AUTO_CORRECTION, false); putBoolean(Settings.PREF_MORE_AUTO_CORRECTION, false) }
            setText("")
        }) { keys("monady is nice monady, and monady. monady\nmonady ") }
        assertTrue(old.snap.text.contains("monady"), "no autocorrect: ${old.snap.text}")
    }

    @Test fun `double space and a mark after a space`() {
        replay("double-space") { keys("hello  world  and  ") }
        replay("mark-after-space") { keys("word ,next word . again word , and ! done ?") }
    }

    @Test fun `words followed by enter`() {
        replay("enter-action") { keys("one two\nthree four\nmonady\n\nfive ") }
        replay("enter-line-break", setup = {
            ShadowInputMethodService.currentImeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_NONE
            setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        }) { keys("one two\nthree four\nmonady\n\nfive ") }
    }

    @Test fun `autocorrect then backspace reverts`() {
        replay("revert") { keys("monady <") ; keys("x monady <<") ; keys("y ") }
    }

    @Test fun `a tapped suggestion, then more words`() {
        replay("pick") {
            keys("nice monady"); handleMessages(); pick(strip.first { it.equals("monday", true) })
            keys(", and monady"); handleMessages(); pick(strip.first { it.equals("monday", true) }); keys(". ok fine ")
        }
    }

    @Test fun `restart with a short cache and the cursor in the middle of text`() {
        replay("restart-short-cache-middle", setup = {
            ShadowInputMethodService.realisticReads = true; ShadowInputMethodService.maxBeforeChars = 8
            setText("lorem ipsum dolor sit amet"); setCursorPosition(11)
        }) { keys("new word, more. ") }
    }

    @Test fun `restart with a short cache at the end of long text`() {
        replay("restart-short-cache-end", setup = {
            ShadowInputMethodService.realisticReads = true; ShadowInputMethodService.maxBeforeChars = 60
            setText("the quick brown fox ".repeat(15)); setCursorPosition(300) // the editor reports the cursor at 300: the keyboard believes it, and holds the 60 characters it was given
        }) { keys("jumps over, the lazy dog. monady\nend ") }
    }

    @Test fun `unknown cursor, the editor never answers`() {
        replay("cursor-unknown", setup = { ShadowInputMethodService.readsFail = true; setText("lorem ipsum") }) { keys("one two, three. monady\nfour ") }
    }

    @Test fun `unknown cursor that is learned again after a key`() {
        replay("cursor-unknown-then-read", setup = { ShadowInputMethodService.readsFail = true; setText("lorem ipsum") }) {
            keys("one"); ShadowInputMethodService.readsFail = false; keys(" two, three. monady\nfour ") // the cursor is still unknown at the first Space, but the editor answers now
        }
    }

    @Test fun `a selection`() {
        replay("selection", setup = {
            set("hello world"); val o1 = ShadowInputMethodService.selectionStart
            ShadowInputMethodService.selectionStart = 6; ShadowInputMethodService.selectionEnd = 11
            latinIME.onUpdateSelection(o1, o1, 6, 11, -1, -1)
        }) { keys("x "); keys("y, z. ") }
        replay("selection-space", setup = {
            set("hello world"); val o1 = ShadowInputMethodService.selectionStart
            ShadowInputMethodService.selectionStart = 6; ShadowInputMethodService.selectionEnd = 11
            latinIME.onUpdateSelection(o1, o1, 6, 11, -1, -1)
        }) { keys(" more words, here. ") }
    }

    @Test fun `text after the cursor`() {
        replay("text-after", setup = { set("abc def ghi"); setCursorPosition(3) }) { keys(" new, word. x monady ") }
        replay("text-after-word", setup = { set("abc def ghi"); setCursorPosition(7) }) { keys("d more, things. ") }
    }

    @Test fun `an editor that answers late`() {
        replay("stale-after-write", setup = { ShadowInputMethodService.staleAfterWrite = true; setText("") }) { keys("hello world, this is it. monady\nok  fine ") }
        replay("async-batch", setup = { ShadowInputMethodService.asyncBatch = true; setText("") }) { keys("hello world, this is it. monady\nok  fine ") }
    }

    @Test fun `stray spaces are joined`() {
        val lexicon = Lexicon.of(
            "the" to 100000L, "and" to 90000L, "hello" to 20000L, "world" to 20000L, "cat" to 8000L, "from" to 30000L, "that" to 40000L, "it" to 50000L, "is" to 60000L,
            "see" to 300000L, "you" to 900000L, "good" to 30000L, "night" to 9000L, "a" to 100000L, "keyboard" to 3000L, "every" to 20000L, "day" to 30000L, "way" to 40000L,
        )
        val (old, _) = replay("stray-join", setup = {
            latinIME.prefs().edit {
                putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true); putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)
                putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, false); putBoolean(StrayJoin.PREF, true)
            }
            StrayJoin.resetForTest(); StrayJoin.runner = { it.run() }
            SpaceRepair.resetForTest(); SpaceRepair.runner = { it.run() }
            DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null)
            DecoderShadow.installLexiconForTest(lexicon)
            VbCollect.data()?.clear()
            setText("")
        }, extraOf = { "joined=${counter(StrayJoin.C_JOINED)} notready=${counter(StrayJoin.C_NOT_READY)} checked=${counter(StrayJoin.C_CHECKED)}" }) {
            tapWord("hel"); tapSpace(-0.3f); tapWord("lo"); tapSpace()
            tapWord("keyb"); tapSpace(-0.3f); tapWord("oard"); tapSpace()
            tapWord("every"); tapSpace(); tapWord("day"); tapSpace()
            tapWord("see"); tapSpace(); tapWord("you"); tapKey(','); tapSpace()
        }
        assertTrue(old.snap.text.startsWith("hello keyboard every day"), old.snap.text)
    }

    // ---------- step 2b: the two reads of getTextAtCursor overlap ----------

    private class Timed(val text: String, val cursor: Int, val ms: Double, val threads: List<String>, val helper: Int, val account: String)

    /** one getTextAtCursor against an editor whose every read sleeps [sleepMs] (a busy app), with step 2 on or off; [prepare] may change the editor or the helper first */
    private fun timedRead(step2: Boolean, sleepMs: Long, times: Int = 1, prepare: () -> Unit = {}): Timed {
        freshState()
        setText("hello brave new world"); setCursorPosition(11); handleMessages()
        LoadPerf.setOffForTest(*(if (step2) intArrayOf() else intArrayOf(LoadPerf.STEP_READS)))
        prepare()
        connection.getTextAtCursor() // the first call creates the helper thread: not timed
        var best = Double.MAX_VALUE; var last: TextAtCursorResult? = null
        ShadowInputMethodService.readSleepMs = sleepMs
        ShadowInputMethodService.readThreads.clear()
        var account = ""
        var helper = 0; var threads: List<String> = emptyList()
        repeat(times) {
            ShadowInputMethodService.readThreads.clear()
            val h0 = IcReadHelper.ranForTest()
            IcStats.resetForTest(); IcStats.collectingTest = false; IcStats.begin()
            val t0 = System.nanoTime()
            val r = connection.getTextAtCursor()
            val ms = (System.nanoTime() - t0) / 1e6
            account = "reads=${IcStats.readsForTest()} trips=${IcStats.tripsForTest()}"
            IcStats.resetForTest()
            helper = IcReadHelper.ranForTest() - h0; threads = synchronized(ShadowInputMethodService.readThreads) { ShadowInputMethodService.readThreads.toList() }
            if (ms < best) best = ms
            last = TextAtCursorResult(r?.text?.toString(), r?.cursorPosition ?: -1)
        }
        ShadowInputMethodService.readSleepMs = 0
        return Timed(last!!.text ?: "null", last!!.cursor, best, threads, helper, account)
    }
    private class TextAtCursorResult(val text: String?, val cursor: Int)

    @Test fun `getTextAtCursor overlaps its two reads against a slow editor, same text as sequential`() {
        val seq = timedRead(false, 40, times = 3)
        val par = timedRead(true, 40, times = 5)
        println("LOADPERF OVERLAP sequential ${fmt(seq.ms)} ms, overlapped ${fmt(par.ms)} ms (each read sleeps 40 ms); ${par.account} vs ${seq.account}")
        assertEquals("hello brave new world", seq.text)
        assertEquals(seq.text, par.text, "the same text")
        assertEquals(seq.cursor, par.cursor, "the same cursor position in the text")
        assertTrue(seq.ms >= 79.0, "step 2 off: two sleeps one after the other (${seq.ms} ms)")
        assertTrue(par.ms < 40 * 1.5 + 15, "overlapped: well under two sleeps (${par.ms} ms)")
        // the reads: both happened, the AFTER one on the helper thread, the BEFORE one on the calling thread; sequential: both on the calling thread
        assertEquals(1, par.helper)
        assertEquals(2, par.threads.size, "two reads: ${par.threads}")
        assertTrue("after:vb-ic-read" in par.threads, "the after read ran on the helper: ${par.threads}")
        assertTrue(par.threads.any { it.startsWith("before:") && !it.endsWith("vb-ic-read") }, "the before read ran on the calling thread: ${par.threads}")
        assertEquals(0, seq.helper)
        assertTrue(seq.threads.none { it.endsWith("vb-ic-read") }, "${seq.threads}")
        // the per-event account counts both reads whichever thread made them
        assertEquals("reads=2 trips=2", seq.account)
        assertEquals(seq.account, par.account, "the helper's read is in the event's account")
    }

    @Test fun `getTextAtCursor reads here when the helper is not available or fails`() {
        val seq = timedRead(false, 0)
        // the helper refuses the task
        val refused = timedRead(true, 40, times = 2) { IcReadHelper.failForTest = true }
        IcReadHelper.failForTest = false
        assertEquals(seq.text, refused.text, "no helper: the same text")
        assertEquals(seq.cursor, refused.cursor)
        assertEquals(0, refused.helper, "no task ran on the helper")
        assertEquals(2, refused.threads.size, "still two reads: ${refused.threads}")
        assertTrue(refused.threads.none { it.endsWith("vb-ic-read") }, "both on the calling thread: ${refused.threads}")
        assertTrue(refused.ms >= 79.0, "no overlap without the helper (${refused.ms} ms)")
        assertEquals("reads=2 trips=2", refused.account)
        // the helper fails (the read throws there): the read is done here, nothing is lost
        val threw = timedRead(true, 0) { ShadowInputMethodService.failReadsOnHelper = true }
        assertEquals(seq.text, threw.text, "the helper failed: the same text")
        assertEquals(seq.cursor, threw.cursor)
        assertTrue(threw.threads.count { it.startsWith("after:") } == 2 && threw.threads.any { it == "after:vb-ic-read" }, "one attempt on the helper, one read here: ${threw.threads}")
        assertTrue(threw.threads.any { it.startsWith("after:") && !it.endsWith("vb-ic-read") }, "the fallback read ran on the calling thread: ${threw.threads}")
    }

    @Test fun `getTextAtCursor does not use the helper for an editor in the keyboard's own process or an unknown one`() {
        val seq = timedRead(false, 0)
        val own = timedRead(true, 0) { ShadowInputMethodService.editorPackage = latinIME.packageName }
        assertEquals(seq.text, own.text); assertEquals(seq.cursor, own.cursor)
        assertEquals(0, own.helper, "the keyboard's own text field: sequential")
        assertTrue(own.threads.none { it.endsWith("vb-ic-read") }, "${own.threads}")
        val unknown = timedRead(true, 0) { ShadowInputMethodService.editorPackage = null }
        assertEquals(seq.text, unknown.text); assertEquals(0, unknown.helper, "package unknown: sequential")
        val off = timedRead(true, 0) { IcReadHelper.offForTest = true }
        assertEquals(seq.text, off.text); assertEquals(0, off.helper, "part b switched off: sequential")
    }

    @Test fun `getTextAtCursor gives null when either read gives null, overlapped or not`() {
        for (step2 in listOf(false, true)) {
            freshState(); setText("hello world"); handleMessages()
            LoadPerf.setOffForTest(*(if (step2) intArrayOf() else intArrayOf(LoadPerf.STEP_READS)))
            ShadowInputMethodService.readsFail = true // the BEFORE read answers null (the fake's AFTER read always answers)
            assertEquals(null, connection.getTextAtCursor(), "step 2 on=$step2: a null read gives null")
            ShadowInputMethodService.readsFail = false
        }
    }
}
