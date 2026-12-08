// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typingtest

import dev.vibeboard.collect.CollectCodec
import dev.vibeboard.collect.CollectData
import dev.vibeboard.collect.ShareExport
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.collect.TimingLog
import dev.vibeboard.collect.TuningLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TypingTestTest {
    private fun e(t: String, y: String) = TypingTestScore.errors(t, y)

    // ---- scoring

    @Test fun anExactTextHasNoErrors() {
        val x = e("the bus leaves at noon", "the bus leaves at noon")
        assertEquals(0, x.msd); assertEquals(0, x.classSum); assertEquals(0, TypingTestScore.wordsWrong("the bus leaves at noon", "the bus leaves at noon"))
    }

    @Test fun eachErrorClassIsCounted() {
        e("the cat", "the cut").let { assertEquals(1, it.msd); assertEquals(1, it.sub) }
        e("the cat", "the ct").let { assertEquals(1, it.msd); assertEquals(1, it.omit) }
        e("the cat", "the caat").let { assertEquals(1, it.msd); assertEquals(1, it.ins) }
        e("the cat", "the cta").let { assertEquals(1, it.msd); assertEquals(1, it.trans) }
        e("to be", "tobe").let { assertEquals(1, it.msd); assertEquals(1, it.missedSpace); assertEquals(0, it.omit) }
        e("to be", "to  be").let { assertEquals(1, it.msd); assertEquals(1, it.extraSpace); assertEquals(0, it.ins) }
        e("a b", "a bc").let { assertEquals(1, it.ins) }
    }

    @Test fun caseIsNoErrorButIsCounted() {
        val x = e("The cat", "the Cat")
        assertEquals(0, x.msd); assertEquals(2, x.caseDiff)
    }

    @Test fun curlyApostrophesAndOuterSpacesAreNormalized() {
        assertEquals(0, e("it's cold", "  it’s cold \n").msd)
    }

    @Test fun theClassesAlwaysAddUpToTheDistance() {
        val rnd = java.util.Random(7)
        val alphabet = "ab c'"
        repeat(2000) {
            fun s() = String(CharArray(rnd.nextInt(12)) { alphabet[rnd.nextInt(alphabet.length)] })
            val a = s(); val b = s()
            val x = e(a, b)
            assertEquals("$a|$b", x.msd, x.classSum)
            assertTrue(x.msd <= maxOf(TypingTestScore.clean(a).length, TypingTestScore.clean(b).length))
            assertEquals(x.msd, e(b, a).msd) // the distance is symmetric
        }
    }

    @Test fun wordsWrongCountsTargetWordsNotFound() {
        assertEquals(1, TypingTestScore.wordsWrong("we ate lunch in the park", "we ate lunc in the park"))
        assertEquals(2, TypingTestScore.wordsWrong("to be", "tobe"))
        assertEquals(0, TypingTestScore.wordsWrong("we ate lunch", "we ate lunch today"))   // an extra word is no target word
        assertEquals(3, TypingTestScore.wordsWrong("a b c", ""))
        assertEquals(0, TypingTestScore.wordsWrong("It's cold,", "it's cold"))             // case and surrounding punctuation do not make a word wrong
    }

    @Test fun wordsPerMinuteUsesFiveCharactersAndTheFirstIsFree() {
        assertEquals(120, TypingTestScore.wpm10(61, 60_000))   // 60 characters in a minute: 12 words
        assertEquals(0, TypingTestScore.wpm10(61, 0)); assertEquals(0, TypingTestScore.wpm10(1, 1000))
        assertEquals(240, TypingTestScore.wpm10(61, 30_000))
    }

    @Test fun errorRateIsTheDistanceOverTheLongerText() {
        assertEquals(100, TypingTestScore.cer1000(2, 20, 18)); assertEquals(1000, TypingTestScore.cer1000(30, 10, 10)); assertEquals(0, TypingTestScore.cer1000(0, 0, 0))
    }

    // ---- what the keyboard did

    private var clock = 0L
    private fun tr(target: String) = TypingTestTracker(target) { clock }.also { clock = 1000 }

    @Test fun anAutocorrectionToATargetWordIsFixed() {
        val t = tr("the cat sat")
        for (s in listOf("t", "te", "teh")) { clock += 120; t.onSetComposing(s) }
        clock += 150; t.onCommit("the ")
        assertEquals(1, t.corrections); assertEquals(1, t.fixed); assertEquals(0, t.broke); assertEquals(0, t.backspaces); assertEquals(0, t.reverts)
        assertEquals(390, t.activeMs)
    }

    @Test fun aCorrectionAwayFromATargetWordIsWrong() {
        val t = tr("the cat sat")
        t.onSetComposing("cat"); t.onCommit("cart ")
        assertEquals(1, t.corrections); assertEquals(1, t.broke); assertEquals(0, t.fixed)
        val u = tr("the cat sat")
        u.onSetComposing("sta"); u.onCommit("star ")
        assertEquals(1, u.other)
    }

    @Test fun aWordCommittedAsTypedIsNoCorrection() {
        val t = tr("the cat sat")
        t.onSetComposing("cat"); t.onCommit("cat ")
        assertEquals(0, t.corrections)
        t.onCommit("the ")   // a commit with nothing composing (a pick or a mark) is not a correction
        assertEquals(0, t.corrections)
    }

    @Test fun backspacesAreCountedInAllTheirForms() {
        val t = tr("the cat sat")
        t.onSetComposing("cat"); t.onSetComposing("ca")        // the composing word got shorter
        t.onKeyBackspace()                                      // a delete key event
        t.onDelete(1, "")                                       // a one-character delete
        t.onDelete(5, "a cat"); t.onBatchEnd()                  // a word delete that no commit followed
        assertEquals(4, t.backspaces); assertEquals(0, t.corrections)
        val u = tr("the cat sat")
        u.onSetComposing("cat"); u.onSetComposing("cats")       // longer: no backspace
        assertEquals(0, u.backspaces)
    }

    @Test fun aRepairOfAnEarlierWordIsACorrectionAndIsNotABackspace() {
        val t = tr("the cat sat")
        t.onDelete(4, "teh "); t.onCommit("the ")
        assertEquals(1, t.corrections); assertEquals(1, t.fixed); assertEquals(0, t.backspaces)
        t.onBatchEnd(); assertEquals(0, t.backspaces)
    }

    @Test fun anUndoneCorrectionIsARevertNotAnotherCorrection() {
        val t = tr("the cat sat")
        t.onSetComposing("teh"); t.onCommit("the ")
        t.onDelete(4, "the "); t.onCommit("teh ")
        assertEquals(1, t.corrections); assertEquals(1, t.reverts)
    }

    // ---- a session

    private fun run(n: Int = 1, phrases: Int = 3, minutes: Int = 0, now: () -> Long, previous: IntArray? = null) =
        TypingTestRun(n, phrases, minutes, TypingTestRun.Meta(202649, 300, 1, 2, 77, 12345, 3), now)

    @Test fun aSessionScoresItsPhrasesAndTotalsThem() {
        var t = 0L
        val r = run(now = { t })
        val p0 = r.target
        r.tracker().onSetComposing("x"); t += 6000; r.tracker().onSetComposing("xy")
        r.next(p0)                                    // typed exactly
        val p1 = r.target
        t += 1000; r.tracker().onKeyBackspace(); t += 5000; r.tracker().onKeyBackspace()
        r.next(p1.dropLast(1))                        // one letter missing
        r.skip()
        assertTrue(r.isOver); assertEquals(TypingTestRun.ENDED_ALL, r.ended)
        val res = r.result(null)
        assertEquals(3, res.rows.size); assertEquals(2, res.done)
        assertEquals(0, res.rows[0][5]); assertEquals(1, res.rows[1][5]); assertEquals(1, res.rows[2][23])
        assertEquals(1, res.session[TypingTestStore.S_SUMS + 2])   // msd
        assertEquals(1, res.session[13]); assertEquals(2, res.backspaces)
        assertEquals(TypingTestStore.SESSION_FIELDS.size, res.session.size)
        assertEquals(TypingTestStore.PHRASE_FIELDS.size, res.rows[0].size)
        assertEquals(1, res.session[0]); assertEquals(202649, res.session[1]); assertEquals(12345, res.session[6])
        assertTrue(res.wpm10 > 0); assertTrue(res.cer1000 in 1..999)
        assertEquals(TypingTestPhrases.order(1, 3).take(3), res.rows.map { it[2] })
    }

    @Test fun theTimeLimitEndsTheSessionAfterTheCurrentPhrase() {
        var t = 0L
        val r = run(phrases = 60, minutes = 5, now = { t })
        r.start(); t += 299_000
        r.next(r.target); assertFalse(r.isOver)
        t += 2_000
        r.next(r.target); assertTrue(r.isOver); assertEquals(TypingTestRun.ENDED_TIME, r.ended)
        assertEquals(1f, r.progress(), 0.001f)
    }

    @Test fun endingEarlyKeepsWhatIsDoneAndComparesWithTheLastSession() {
        var t = 0L
        val first = run(n = 1, now = { t }); first.next(first.target); first.end()
        val prev = first.result(null)
        assertEquals(TypingTestRun.ENDED_USER, prev.session[11])
        val second = run(n = 2, now = { t })
        second.tracker().onSetComposing("a"); t += 10_000; second.tracker().onSetComposing("ab")
        second.next("zzz"); second.end()
        val res = second.result(prev.session)
        assertNotNull(res.wpmChange10); assertNotNull(res.cerChange1000)
        assertTrue(res.cerChange1000!! > 0)                        // worse than a perfect session
        assertNull(second.result(null).wpmChange10)
        val none = run(n = 3, now = { t }); none.end()
        assertEquals(0, none.result(null).done)
    }

    // ---- what is stored, and that no text leaves

    private fun sampleData(): TypingTestStore.Data {
        var t = 0L
        val r = run(now = { t })
        r.tracker().onSetComposing("zebrafish"); t += 4000; r.tracker().onCommit("zebrafish ")
        r.next("zebrafish crossing ahead")      // text that must never be stored
        r.skip(); r.end()
        val res = r.result(null)
        return TypingTestStore.Data().also { it.add(res.session, res.rows) }
    }

    @Test fun theStoredJsonRoundTripsAndHoldsOnlyNumbersAndFixedNames() {
        val d = sampleData()
        val json = TypingTestStore.toJson(d)
        val back = TypingTestStore.fromJson(json)!!
        assertEquals(1, back.sessions.size); assertEquals(2, back.phrases.size)
        assertEquals(d.sessions[0].toList(), back.sessions[0].toList()); assertEquals(d.phrases[1].toList(), back.phrases[1].toList())
        assertFalse(json.contains("zebra")); assertFalse(json.contains("crossing"))
        var rest = json
        for (name in TypingTestStore.SESSION_FIELDS + TypingTestStore.PHRASE_FIELDS + listOf("version", "set", "session_fields", "sessions", "phrase_fields", "phrases"))
            rest = rest.replace("\"$name\"", "")
        assertTrue("only digits and punctuation are left: $rest", rest.all { it in "0123456789-[]{},:" })
    }

    @Test fun noPhraseTextOrTypedTextIsInTheStoredRowsOfAnyLength() {
        // every cell is a number by type: rows are IntArray, and a text cell in a stored file is dropped when read
        val bad = "{\"sessions\":[[" + (1..TypingTestStore.SESSION_FIELDS.size).joinToString(",") { if (it == 3) "\"abc\"" else "1" } + "]],\"phrases\":[]}"
        assertEquals(0, TypingTestStore.fromJson(bad)!!.sessions.size)
        assertNull(TypingTestStore.fromJson("not json"))
    }

    @Test fun onlyTheNewestSessionsAreKept() {
        val d = TypingTestStore.Data()
        repeat(TypingTestStore.MAX_SESSIONS + 5) { i -> d.add(IntArray(TypingTestStore.SESSION_FIELDS.size).also { it[0] = i + 1 }, listOf(IntArray(TypingTestStore.PHRASE_FIELDS.size).also { it[0] = i + 1 })) }
        assertEquals(TypingTestStore.MAX_SESSIONS, d.sessions.size); assertEquals(TypingTestStore.MAX_SESSIONS, d.phrases.size)
        assertEquals(6, d.sessions[0][0]); assertEquals(6, d.phrases[0][0]); assertEquals(TypingTestStore.MAX_SESSIONS + 6, d.nextNumber())
    }

    private fun env() = ShareExport.Env("0123456789abcdef", 202649, 34, "phone", "0.3.2-dev96", 301, emptyMap())
    private fun normal(typing: String?) = CollectCodec.toText(CollectData(StatsStore(), TimingLog { 20779L }, TuningLog { 20779L }), mapOf("app_version" to "t"), null, typing)

    @Test fun theNormalExportCarriesTheMemberAndReadsBack() {
        val json = TypingTestStore.toJson(sampleData())
        val text = normal(json)
        assertTrue(text.contains("\"typing_test\":{\"version\":2"))
        assertEquals(CollectCodec.toText(CollectCodec.fromText(text, { 20779L })), CollectCodec.toText(CollectCodec.fromText(normal(null), { 20779L })))
        assertFalse(normal(null).contains("typing_test"))
    }

    @Test fun theShareExportPassesTheTablesAndNothingElse() {
        val json = TypingTestStore.toJson(sampleData())
        val res = ShareExport.build(normal(json), env())
        assertTrue(res.ok); assertTrue(res.text.contains("\"typing_test\""))
        assertEquals(0, ShareExport.verify(res.text, emptyMap()))
        val back = CollectCodec.Pull(java.io.StringReader(res.text)).any() as Map<*, *>
        assertEquals(TypingTestStore.fromJson(json)!!.sessions[0].toList(), TypingTestStore.fromMap(back["typing_test"] as Map<*, *>).sessions[0].toList())
        // a member with a text column or an unknown field is left out whole or refused
        val withText = json.replace("\"phrases\":", "\"typed\":\"zebrafish\",\"phrases\":")
        val r2 = ShareExport.build(normal(withText), env())
        assertTrue(r2.ok); assertFalse(r2.text.contains("zebrafish"))
        val renamed = json.replace("\"missed_space\"", "\"typed_text\"")
        val r3 = ShareExport.build(normal(renamed), env())
        assertFalse(r3.text.contains("\"typing_test\":{")); assertTrue(r3.dropped > 0)
        // a finished share document that smuggles text in is refused by the check
        val doc = res.text.replace("\"set\":1", "\"set\":\"zebrafish\"")
        assertTrue(ShareExport.verify(doc, emptyMap()) > 0)
    }

    // ---- the settings fingerprint and the phrases

    @Test fun theFingerprintCoversOnlyChangedVibeboardSettings() {
        fun block(vararg e: Triple<String, Any, Int>) = "{\"version\":1,\"entries\":[" + e.joinToString(",") { "{\"key\":\"${it.first}\",\"type\":\"int\",\"value\":${it.second},\"default\":0,\"changed\":${it.third}}" } + "],\"omitted\":[],\"unlisted\":0}"
        val a = TypingTestMeta.fingerprint(block(Triple("vb_x", 1, 1), Triple("vb_y", 5, 0), Triple("other", 3, 1)))
        val b = TypingTestMeta.fingerprint(block(Triple("vb_y", 9, 0), Triple("vb_x", 1, 1)))
        val c = TypingTestMeta.fingerprint(block(Triple("vb_x", 2, 1)))
        assertEquals(1, a.second); assertEquals(a, b); assertTrue(a.first != c.first)
        assertEquals(0 to 0, TypingTestMeta.fingerprint(block(Triple("vb_y", 1, 0)))); assertEquals(0 to 0, TypingTestMeta.fingerprint("nonsense"))
    }

    @Test fun thePhraseSetIsCleanAndTheOrderIsDeterministic() {
        val p = TypingTestPhrases.EN
        assertEquals(p.size, p.toSet().size)
        assertTrue(p.size >= 100)
        for (s in p) { assertTrue(s, s.length in 12..45); assertEquals(s, TypingTestScore.clean(s)); assertTrue(s, s.all { it.code in 32..126 || it == 'é' }) }
        assertEquals(TypingTestPhrases.order(5, 20), TypingTestPhrases.order(5, 20))
        assertTrue(TypingTestPhrases.order(5, 20) != TypingTestPhrases.order(6, 20))
        assertEquals(20, TypingTestPhrases.order(5, 20).toSet().size)
    }

    // ---- what stood at commit, and how things were fixed by hand

    private fun word(t: TypingTestTracker, w: String, commit: String = "$w ") { for (i in 1..w.length) t.onSetComposing(w.substring(0, i)); t.onCommit(commit) }

    @Test fun aTypoFixedRightAfterTheCommitIsWrongAtCommitAndFixedInline() {
        val target = "the cat sat"
        val t = tr(target)
        word(t, "teh")                                   // committed as typed: the keyboard left it
        t.onKeyBackspace()                               // the person backspaces into it (the space goes)
        t.onSetComposingRegion(0, 3); t.onSetComposing("te"); t.onSetComposing("the"); t.onCommit("the ")   // and types it again
        word(t, "cat"); for (c in listOf("s", "sa", "sat")) t.onSetComposing(c)
        t.finish()
        assertEquals("teh cat sat", t.committedText())
        val e = TypingTestScore.errors(target, t.committedText())
        assertEquals(1, e.msd); assertEquals(1, e.trans); assertEquals(1, TypingTestScore.wordsWrong(target, t.committedText()))
        assertEquals(0, TypingTestScore.errors(target, "the cat sat").msd)
        assertEquals(0, t.cursorMoves); assertEquals(0, t.cursorWords)
        assertEquals(2, t.backspaces); assertEquals(2, t.bksTypo); assertEquals(0, t.bksRevert); assertEquals(0, t.bksWord)
    }

    @Test fun aTypoFixedLaterWithTheCursorMovedBackCountsTheMoveAndTheWord() {
        val target = "the cat sat"
        val t = tr(target)
        word(t, "teh"); word(t, "cat"); for (c in listOf("s", "sa", "sat")) t.onSetComposing(c)
        t.onCursor(3, 11, 0)                             // the cursor goes back into the first word
        t.onKeyBackspace(); t.onCommit("e")              // edits there
        t.onCursor(11, 11, 2)                            // and returns to the end
        t.finish()
        assertEquals("teh cat sat", t.committedText())   // the edit while the cursor was back is not what stood at commit
        assertEquals(1, t.cursorMoves); assertEquals(1, t.cursorWords)
    }

    @Test fun aRevertedKeyboardCorrectionIsRightAtCommitAndCountedAsARevertBackspace() {
        val t = tr("the cat sat")
        t.onSetComposing("t"); t.onSetComposing("te"); t.onSetComposing("teh")
        t.onCommit("the ")                               // the keyboard corrects it
        t.onKeyBackspace()                               // the person undoes it at once
        t.onSetComposing("teh"); t.onCommit("teh ")      // the word comes back as typed
        word(t, "cat"); t.onSetComposing("sat")
        t.finish()
        assertEquals("the cat sat", t.committedText())   // what the keyboard committed stands
        assertEquals(1, t.corrections); assertEquals(1, t.fixed)
        assertEquals(1, t.bksRevert); assertEquals(0, t.bksTypo); assertEquals(1, t.backspaces)
        assertEquals("teh cat sat", "teh cat sat")
    }

    @Test fun aWholeWordDeletedIsOneWordDelete() {
        val t = tr("the cat sat")
        word(t, "the"); word(t, "cat")
        t.onDelete(4, "cat "); t.onBatchEnd()
        assertEquals(1, t.bksWord); assertEquals(0, t.bksTypo); assertEquals(1, t.backspaces)
        val u = tr("the cat sat")
        u.onSetComposing("cats"); u.onSetComposing("")   // the whole composing word deleted in one step
        assertEquals(1, u.bksWord)
    }

    @Test fun theRunPutsTheCommitColumnsInTheRowAndTheHandFixesInTheSession() {
        var t = 0L
        val r = run(now = { t })
        val words = r.target.split(" ")
        val tr = r.tracker()
        word(tr, words[0] + "x")                         // wrong at commit
        tr.onKeyBackspace(); tr.onKeyBackspace(); tr.onSetComposingRegion(0, 1); tr.onCommit(words[0] + " ")   // fixed at once, by hand
        for ((i, w) in words.withIndex().drop(1)) word(tr, w, if (i == words.size - 1) w else "$w ")
        r.next(r.target)
        r.end()
        val row = r.result(null).rows[0]
        fun col(n: String) = row[TypingTestStore.PHRASE_FIELDS.indexOf(n)]
        assertEquals("row " + row.toList() + " [" + tr.committedText() + "]", 1, col("c_words_wrong")); assertTrue(col("c_msd") >= 1)
        assertEquals(0, col("words_wrong")); assertEquals(0, col("msd"))
        assertEquals(1, col("hand_fixed")); assertEquals(1, col("fixed_inline")); assertEquals(0, col("fixed_cursor")); assertEquals(0, col("broke_later"))
        assertEquals(2, col("bksp_typo")); assertEquals(col("backspaces"), col("bksp_revert") + col("bksp_typo") + col("bksp_word"))
        val s = r.result(null).session
        fun sc(n: String) = s[TypingTestStore.SESSION_FIELDS.indexOf(n)]
        assertEquals(1, sc("c_words_wrong")); assertEquals(1, sc("hand_fixed")); assertTrue(sc("c_cer1000") > 0)
        assertEquals(TypingTestStore.S_C_CER, TypingTestStore.SESSION_FIELDS.indexOf("c_cer1000"))
        assertEquals(TypingTestStore.S_C, TypingTestStore.SESSION_FIELDS.indexOf("c_msd"))
        assertEquals(TypingTestStore.P_NEW, TypingTestStore.PHRASE_FIELDS.indexOf("c_msd"))
    }

    @Test fun aSessionWithNoCallOnTheInputConnectionKnowsNothingAboutCommit() {
        var t = 0L
        val r = run(now = { t })
        r.next("zzz zzz")                                // text put in without the keyboard: commit-time is read as the final text
        val row = r.result(null).rows[0]
        assertEquals(row[TypingTestStore.PHRASE_FIELDS.indexOf("msd")], row[TypingTestStore.PHRASE_FIELDS.indexOf("c_msd")])
        assertEquals(0, row[TypingTestStore.PHRASE_FIELDS.indexOf("hand_fixed")])
    }

    @Test fun aMemberOfVersionOneStillParsesAndTheNewColumnsReadMinusOne() {
        val old = "{\"version\":1,\"set\":1,\"session_fields\":" + TypingTestStore.SESSION_FIELDS_V1.joinToString(",", "[", "]") { "\"$it\"" } +
            ",\"sessions\":[[" + TypingTestStore.SESSION_FIELDS_V1.indices.joinToString(",") { (it + 1).toString() } + "]],\"phrase_fields\":" +
            TypingTestStore.PHRASE_FIELDS_V1.joinToString(",", "[", "]") { "\"$it\"" } + ",\"phrases\":[[" + TypingTestStore.PHRASE_FIELDS_V1.indices.joinToString(",") { "7" } + "]]}"
        val d = TypingTestStore.fromJson(old)!!
        assertEquals(1, d.sessions.size); assertEquals(1, d.phrases.size)
        assertEquals(TypingTestStore.SESSION_FIELDS.size, d.sessions[0].size)
        assertEquals(1, d.sessions[0][0]); assertEquals(35, d.sessions[0][TypingTestStore.S_CER]); assertEquals(-1, d.sessions[0][TypingTestStore.S_C])
        assertEquals(7, d.phrases[0][5]); assertEquals(-1, d.phrases[0][TypingTestStore.P_NEW])
        // the share export accepts a version-1 member and writes it in the current version
        val m = CollectCodec.Pull(java.io.StringReader(old)).any() as Map<*, *>
        assertEquals(0, TypingTestShare.violations(m))
        val shared = TypingTestShare.build(m)!!
        assertTrue(shared.startsWith("{\"version\":2,"))
        assertEquals(d.sessions[0].toList(), TypingTestStore.fromJson(shared)!!.sessions[0].toList())
        // a version this code does not know is refused
        assertNull(TypingTestShare.build(CollectCodec.Pull(java.io.StringReader(old.replace("\"version\":1", "\"version\":9"))).any()))
    }

    // ---- the calls of the real keyboard on a device (typing test field, logged call by call on an emulator, 2026-12-08)

    @Test fun aBackspaceThatRevertsACorrectionIsOneRevertBackspaceAndTheNextOnesAreTypos() {
        val t = tr("the cat sat")
        t.onSetComposing("T"); t.onSetComposing("Te"); t.onSetComposing("Teh")
        t.onCommit("The"); t.onCommit(" ")                       // the space: the keyboard corrects the word
        t.onDelete(4, "The "); t.onCommit("Teh"); t.onBatchEnd() // Backspace 1: the word without its space is put back as typed (one batch)
        t.onSetComposingRegion(0, 3)                             // and it is the composing word again
        t.onSetComposing("Te")                                   // Backspace 2
        t.onSetComposing("T")                                    // Backspace 3
        t.finish()
        assertEquals(1, t.corrections); assertEquals(1, t.reverts)
        assertEquals(1, t.bksRevert); assertEquals(2, t.bksTypo); assertEquals(0, t.bksWord); assertEquals(3, t.backspaces)
    }

    @Test fun aBackspaceOverACorrectedCapitalIsARevertBackspaceAndTheLastLetterOfAWordIsABackspace() {
        val t = tr("an cd")
        t.onSetComposing("A"); t.onSetComposing("Ab"); t.onCommit("An"); t.onCommit(" ")
        t.onSetComposing("c"); t.onSetComposing("cd"); t.onCommit("CD"); t.onCommit(" ")
        t.onDelete(3, "CD "); t.onCommit("cd"); t.onBatchEnd()   // Backspace 1: "CD " becomes "cd", re-opened
        t.onSetComposingRegion(3, 5)
        t.onSetComposing("c")                                    // Backspace 2
        t.onCommit("")                                           // Backspace 3: the last composing letter goes (an empty commit)
        t.onDelete(1, "")                                        // Backspace 4: the space before it
        t.finish()
        assertEquals(1, t.bksRevert); assertEquals(3, t.bksTypo); assertEquals(0, t.bksWord); assertEquals(4, t.backspaces)
        assertEquals(1, t.corrections)   // the "ab" to "an" only: a capital is no correction
    }

    @Test fun aWordDeleteThatEmptiesTheComposingWordIsOneWordDelete() {
        val t = tr("the cat sat")
        t.onSetComposing("c"); t.onSetComposing("ca"); t.onSetComposing("cat")
        t.onCommit("")
        assertEquals(1, t.bksWord); assertEquals(0, t.bksTypo)
    }

    @Test fun aKeyboardRepairOfAnEarlierWordWithItsSpaceIsStillNoBackspace() {
        val t = tr("the cat sat")
        t.onDelete(4, "teh "); t.onCommit("the "); t.onBatchEnd()
        assertEquals(0, t.backspaces); assertEquals(1, t.corrections)
    }

    @Test fun aFieldMadeAgainAfterATurnOfThePhoneEndsTheWordThatWasBeingComposed() {
        val t = tr("the cat sat")
        word(t, "the"); t.onSetComposing("c"); t.onSetComposing("ca")
        t.onFieldRestarted()
        t.onSetComposing("t"); t.onCommit("t "); t.onSetComposing("sat")   // the person goes on with the letters that come next
        t.finish()
        assertEquals("the cat sat", t.committedText()); assertEquals(0, t.corrections)
    }
}
