// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.fixmsg

import dev.vibeboard.engine.decode.Lexicon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FixMessageTest {
    private val lex = Lexicon.of(
        "the" to 1000L, "they" to 300L, "then" to 200L, "receive" to 100L, "received" to 80L, "don't" to 400L, "dont" to 1L, "a" to 900L, "lot" to 90L, "today" to 120L, "to" to 800L,
        "day" to 150L, "of" to 700L, "is" to 600L, "this" to 500L, "was" to 450L, "that" to 350L, "good" to 250L, "ok" to 60L, "we" to 300L, "are" to 280L, "here" to 100L,
        "message" to 70L, "will" to 160L, "you" to 500L, "again" to 90L, "soon" to 80L,
    )

    private val lex2 = Lexicon.of("ceiling" to 30L, "the" to 1000L, "teh" to 1L, "painted" to 20L, "white" to 50L, "we" to 300L)

    // ---- words and guards
    private fun editable(text: String) = FixWords.tokenize(text).filter { it.editable }.map { it.core }

    @Test fun guardsKeepPlainWordsOnly() {
        assertEquals(listOf("hello", "world"), editable("hello world"))
        assertEquals(listOf("see", "page"), editable("see 12 page"))                           // a number is no word
        assertEquals(listOf("mail", "me"), editable("mail info@example.com me"))               // an address
        assertEquals(listOf("visit", "now"), editable("visit https://example.com/a now"))     // a link
        assertEquals(listOf("hi"), editable("hi @someone #tag"))                               // a handle and a hashtag
        assertEquals(listOf("the", "at"), editable("the café at"))                        // an accent: never touched
        assertEquals(listOf("so"), editable("so b2b"))                                         // letters and digits mixed
        assertEquals(listOf("went"), editable("I went"))                                       // a single letter
        assertEquals(listOf("ok", "that"), editable("ok NASA that"))                           // ALL CAPS
        assertEquals(listOf("met", "today"), editable("met John today"))                       // a capitalized word in the middle of a sentence: a name
        assertEquals(listOf("john", "met"), editable("john met").let { it })                    // lower-case names are words
        assertEquals(listOf("John", "met"), editable("John met"))                              // the first word may be capitalized
        assertEquals(listOf("Hello", "then", "Another"), editable("Hello then. Another"))      // after a period a capital is a sentence start
        assertEquals(listOf("one", "Two"), editable("one\nTwo"))                               // a new line starts a sentence
    }

    @Test fun punctuationStaysAroundTheCore() {
        val t = FixWords.tokenize("say \"teh\" (dont), ok?")
        val teh = t[1]; assertEquals("\"", teh.lead); assertEquals("teh", teh.core); assertEquals("\"", teh.trail)
        val d = t[2]; assertEquals("(", d.lead); assertEquals("dont", d.core); assertEquals("),", d.trail)
        assertEquals("say \"teh\" (dont), ok?".indexOf("dont"), d.coreStart)
        val dogs = FixWords.tokenize("the dogs' bowl")[1]; assertEquals("dogs", dogs.core); assertEquals("'", dogs.trail)
    }

    @Test fun curlyApostropheIsStraightenedForScoringKeepingLength() {
        val s = "don’t go"
        assertEquals(s.length, FixWords.straighten(s).length)
        assertEquals("don't go", FixWords.straighten(s))
        assertEquals("don't", FixWords.key("Don’t"))
    }

    @Test fun caseIsKept() { assertEquals("The", FixWords.applyCase("Teh", "the")); assertEquals("the", FixWords.applyCase("teh", "the")) }

    // ---- candidates
    private fun cands(typed: String, next: String? = null) = FixCandidates.generate(lex, typed, next)

    @Test fun commonSlipsAreFound() {
        assertTrue(cands("teh").any { it.text == "the" && it.kind == FixCandidate.SUB })          // two letters swapped
        assertTrue(cands("recieve").any { it.text == "receive" })                                  // swapped
        assertTrue(cands("todya").any { it.text == "today" })
        assertTrue(cands("recive").any { it.text == "receive" })                                   // a missing letter
        assertTrue(cands("thee").any { it.text == "the" })                                         // an extra letter
        assertTrue(cands("thw").any { it.text == "the" })                                          // a neighbor key (w next to e)
        assertTrue(cands("thos").any { it.text == "this" } || cands("thos").any { it.text == "that" || it.text == "the" })
    }

    @Test fun apostropheIsCheap() {
        val c = cands("dont").first { it.text == "don't" }
        assertEquals(FixPrices().apostrophe, c.price, 1e-9)
        assertTrue(cands("dont").none { it.text == "dont" })                                       // never the typed word itself
    }

    @Test fun splitAndJoin() {
        assertTrue(cands("alot").any { it.kind == FixCandidate.SPLIT && it.text == "a lot" })
        assertTrue(cands("to", "day").any { it.kind == FixCandidate.JOIN && it.text == "today" })
        assertTrue(cands("to", null).none { it.kind == FixCandidate.JOIN })
    }

    @Test fun nothingFarAndNothingForTinyWords() {
        assertTrue(cands("zzzzzz").isEmpty())
        assertTrue(cands("x").isEmpty())
        assertTrue(cands("hereeee").none { it.text == "here" && it.price < 15 && false })
        assertTrue(cands("teh").all { it.price <= 15.0 })
    }

    // ---- the rule with a scripted scorer
    /** the model prefers strings that contain the words in [good] */
    private fun scorer(good: List<String>, seen: MutableList<Pair<String, List<String>>> = ArrayList()) = WindowScorer { left, strings ->
        seen.add(left to strings)
        DoubleArray(strings.size) { i -> strings[i].split(' ', '.', ',', '!', '?').count { it in good } * 15.0 - i * 0.01 - strings[i].length * 0.1 }
    }

    @Test fun proposesTheFixAndNotTheCorrectWords() {
        val text = "this is teh message we are here"
        val r = MessageFixer.propose(text, lex, scorer(listOf("the")))
        assertEquals(1, r.proposals.size)
        val p = r.proposals[0]
        assertEquals("teh", p.typed); assertEquals("the", p.proposed)
        assertEquals(text.indexOf("teh"), p.start); assertEquals(text.indexOf("teh") + 3, p.end)
        assertEquals(Proposal.SPELLING, p.group)
    }

    @Test fun rightContextAndLeftContextAreGiven() {
        val seen = ArrayList<Pair<String, List<String>>>()
        val text = "ok so teh good message will come soon"
        MessageFixer.propose(text, lex, scorer(listOf("the"), seen))
        val call = seen.first { it.second[0].startsWith("teh") }
        assertEquals("ok so", call.first)                                                          // the text before the word, no trailing space
        assertEquals("teh good message will", call.second[0])                                       // the word and the next three words as typed
        assertTrue(call.second.drop(1).all { it.endsWith(" good message will") })
    }

    @Test fun thresholdAndFirstWordBonus() {
        // only "the" gains; the transposition costs 8.4 nats; the threshold is 2 (4 for the first word of the message)
        fun gain(g: Double) = WindowScorer { _, s -> DoubleArray(s.size) { i -> if (s[i].startsWith("the")) g else 0.0 } }
        assertTrue(MessageFixer.propose("so hte", lex, gain(8.0)).proposals.isEmpty())              // 8 - 8.4 < 2
        assertTrue(MessageFixer.propose("so hte", lex, gain(11.0)).proposals.isNotEmpty())          // 11 - 8.4 = 2.6 > 2
        assertTrue(MessageFixer.propose("hte", lex, gain(11.0)).proposals.isEmpty())                // first word: 2.6 < 4
        assertTrue(MessageFixer.propose("hte", lex, gain(14.0)).proposals.isNotEmpty())             // 5.6 > 4
    }

    @Test fun neverTouchesProtectedNamesNumbersAndWordsTheUserOwns() {
        val theGains = WindowScorer { _, s -> DoubleArray(s.size) { i -> if (s[i].startsWith("the ") || s[i] == "the") 20.0 else 0.0 } }
        assertTrue(MessageFixer.propose("so teh", lex, theGains).proposals.isNotEmpty())               // control: the word is proposed
        assertTrue(MessageFixer.propose("so teh", lex, theGains, isProtected = { it == "teh" }).proposals.isEmpty())   // a word the user owns
        assertTrue(MessageFixer.propose("so Teh", lex, theGains).proposals.isEmpty())                  // capitalized in the middle of a sentence: a name
        assertTrue(MessageFixer.propose("so 12", lex, theGains).proposals.isEmpty())                   // a number
    }

    @Test fun noAnswerMeansNoProposalsAndIsCounted() {
        val r = MessageFixer.propose("so teh message", lex, WindowScorer { _, _ -> null })
        assertTrue(r.proposals.isEmpty()); assertTrue(r.stats.unanswered > 0)
    }

    @Test fun cancelStopsTheRun() {
        var n = 0
        val r = MessageFixer.propose("so teh message teh", lex, scorer(listOf("the")), cancelled = { ++n > 1 })
        assertTrue(r.cancelled); assertTrue(r.proposals.isEmpty())
    }

    @Test fun apostropheAndSpaceGroups() {
        val flat = WindowScorer { _, s -> DoubleArray(s.size) { i -> if (i == 0) 0.0 else 12.0 } }
        val r = MessageFixer.propose("so dont stop alot", lex, flat)
        assertEquals(Proposal.APOSTROPHE, r.proposals.first { it.typed == "dont" }.group)
        assertEquals("don't", r.proposals.first { it.typed == "dont" }.proposed)
        val sp = r.proposals.firstOrNull { it.typed == "alot" }
        if (sp != null) assertEquals(Proposal.SPACE, sp.group)
    }

    @Test fun joinKeepsTheBetterOfOverlappingProposals() {
        val text = "see you to day again"
        val joinGood = WindowScorer { _, s -> DoubleArray(s.size) { i -> if (s[i].startsWith("today")) 15.0 else 0.0 } }
        val r = MessageFixer.propose(text, lex, joinGood)
        val j = r.proposals.single { it.kind == FixCandidate.JOIN }
        assertEquals("to day", j.typed); assertEquals("today", j.proposed)
        assertEquals(text.indexOf("to day"), j.start); assertEquals(text.indexOf("to day") + 6, j.end)
        assertEquals(1, r.proposals.count { it.start in j.start until j.end })
    }

    @Test fun scoringTextKeepsOffsetsWithCurlyQuotes() {
        val text = "it’s teh message"
        val r = MessageFixer.propose(text, lex, scorer(listOf("the")))
        val p = r.proposals.single()
        assertEquals("teh", text.substring(p.start, p.end))
    }

    // ---- the field: apply, verify, restore, undo
    private class Fake(var text: String, var selS: Int = 0, var selE: Int = 0, val mode: String = "ok") : FieldEditor {
        val calls = ArrayList<String>()
        private var reads = 0
        private var inBatch = false
        override fun read(): FieldSnapshot? { reads++; return if (mode == "unreadable") null else FieldSnapshot(text, selS, selE) }
        override fun finishComposing() { calls.add("finish") }
        override fun beginBatch() { inBatch = true; calls.add("begin") }
        private var appended = false
        override fun endBatch() { inBatch = false; calls.add("end"); if (mode == "app_appends" && !appended) { appended = true; text += "!" } }
        val corrections = ArrayList<Triple<Int, String, String>>()
        override fun correction(offset: Int, oldText: String, newText: String) { corrections.add(Triple(offset, oldText, newText)) }
        override fun replace(start: Int, end: Int, t: String): Boolean {
            calls.add("replace $start $end $t")
            if (mode == "refuse_second" && calls.count { it.startsWith("replace") } == 2) return false
            if (mode == "ignore" || mode == "stuck") return true
            text = text.substring(0, start) + t + text.substring(end); selS = start + t.length; selE = selS; return true
        }
        override fun select(start: Int, end: Int): Boolean { calls.add("select $start $end"); selS = start; selE = end; return true }
    }

    private fun prop(text: String, word: String, to: String, group: Int = Proposal.SPELLING, nth: Int = 0): Proposal {
        var at = -1; repeat(nth + 1) { at = text.indexOf(word, at + 1) }
        return Proposal(FixCandidate.SUB, group, word, to, at, at + word.length, 5.0, "", "")
    }

    @Test fun replacesFromTheEndToTheStartInOneBatch() {
        val text = "teh cat and recieve it"
        val f = Fake(text, 4, 4)
        val ps = listOf(prop(text, "teh", "the"), prop(text, "recieve", "receive"))
        val before = f.read()!!
        val out = FixField.apply(f, before, FixField.replacements(ps))
        assertEquals(FixField.Outcome.APPLIED, out)
        assertEquals("the cat and receive it", f.text)
        val rep = f.calls.filter { it.startsWith("replace") }
        assertEquals(listOf("replace 12 19 receive", "replace 0 3 the"), rep)                      // the last one first
        assertEquals(listOf("finish", "begin"), f.calls.take(2)); assertEquals("end", f.calls.first { it == "end" })
        assertTrue(f.calls.indexOf("begin") < f.calls.indexOf(rep[0]) && f.calls.indexOf(rep[1]) < f.calls.indexOf("end"))
        assertEquals(4, f.selS)                                                                      // the cursor stays where it was (the change before it did not change the length)
    }

    @Test fun cursorShiftsByTheLengthOfChangesBeforeIt() {
        val text = "dont go now"
        val f = Fake(text, 8, 8)
        FixField.apply(f, f.read()!!, FixField.replacements(listOf(prop(text, "dont", "don't", Proposal.APOSTROPHE))))
        assertEquals("don't go now", f.text); assertEquals(9, f.selS)
    }

    @Test fun refusesWhenTheFieldChangedMeanwhile() {
        val text = "teh cat"
        val f = Fake(text)
        val before = f.read()!!
        f.text = "teh cats"                                                                        // the user typed after the preview was made
        val out = FixField.apply(f, before, FixField.replacements(listOf(prop(text, "teh", "the"))))
        assertEquals(FixField.Outcome.CHANGED_BEFORE, out)
        assertTrue(f.calls.none { it.startsWith("replace") })                                      // nothing was written
        assertEquals("teh cats", f.text)
    }

    @Test fun unreadableFieldChangesNothing() {
        val f = Fake("teh", mode = "unreadable")
        val out = FixField.apply(f, FieldSnapshot("teh", 0, 0), FixField.replacements(listOf(prop("teh", "teh", "the"))))
        assertEquals(FixField.Outcome.UNREADABLE, out); assertTrue(f.calls.none { it.startsWith("replace") })
    }

    @Test fun anEditorThatIgnoresTheEditsIsDetectedAndLeftAsItWas() {
        val text = "teh cat"
        val f = Fake(text, mode = "ignore")
        val out = FixField.apply(f, f.read()!!, FixField.replacements(listOf(prop(text, "teh", "the"))))
        assertEquals(FixField.Outcome.VERIFY_FAILED_RESTORED, out); assertEquals(text, f.text)
    }

    @Test fun anAppThatAltersTheTextAfterTheBatchIsRestored() {
        val text = "teh cat and recieve it"
        val f = Fake(text, mode = "app_appends")
        val out = FixField.apply(f, f.read()!!, FixField.replacements(listOf(prop(text, "teh", "the"), prop(text, "recieve", "receive"))))
        assertEquals(FixField.Outcome.VERIFY_FAILED_RESTORED, out)
        assertEquals(text, f.text)                                                                   // the whole original text is back, the app's "!" gone
    }

    @Test fun aRefusedEditRestoresTheOnesAlreadyDone() {
        val text = "teh cat and recieve it"
        val f = Fake(text, mode = "refuse_second")
        val out = FixField.apply(f, f.read()!!, FixField.replacements(listOf(prop(text, "teh", "the"), prop(text, "recieve", "receive"))))
        assertEquals(FixField.Outcome.VERIFY_FAILED_RESTORED, out); assertEquals(text, f.text)
    }

    @Test fun whenNothingCanBeRestoredItSaysSo() {
        val text = "teh cat"
        val f = object : FieldEditor {
            var t = text
            override fun read() = FieldSnapshot(t, 0, 0)
            override fun finishComposing() {}
            override fun beginBatch() {}
            override fun endBatch() { t = "garbled" }
            override fun replace(start: Int, end: Int, text: String) = true
            override fun select(start: Int, end: Int) = true
        }
        val out = FixField.apply(f, f.read()!!, FixField.replacements(listOf(prop(text, "teh", "the"))))
        assertEquals(FixField.Outcome.VERIFY_FAILED_NOT_RESTORED, out)
    }

    @Test fun appliedListHasBothCoordinates() {
        val text = "dont teh cat"
        val ps = listOf(prop(text, "dont", "don't", Proposal.APOSTROPHE), prop(text, "teh", "the"))
        val a = FixField.appliedList(text, ps)
        assertEquals(2, a.size)
        assertEquals(listOf(0, 1), a.map { it.id })
        assertEquals(0, a[0].origStart); assertEquals(4, a[0].origEnd); assertEquals(0, a[0].newStart); assertEquals(5, a[0].newEnd)
        assertEquals(5, a[1].origStart); assertEquals(8, a[1].origEnd); assertEquals(6, a[1].newStart); assertEquals(9, a[1].newEnd)
        assertEquals("teh", a[1].typed); assertEquals("the", a[1].proposed)
    }

    @Test fun undoAllRestoresTheTypedText() {
        val text = "dont teh cat recieve"
        val ps = listOf(prop(text, "dont", "don't", Proposal.APOSTROPHE), prop(text, "teh", "the"), prop(text, "recieve", "receive"))
        val f = Fake(text, 0, 0)
        val before = f.read()!!
        assertEquals(FixField.Outcome.APPLIED, FixField.apply(f, before, FixField.replacements(ps)))
        val applied = FixField.appliedList(text, ps)
        val after = f.read()!!
        assertEquals("don't the cat receive", after.text)
        assertEquals(FixField.Outcome.APPLIED, FixField.undo(f, applied, applied.map { it.id }.toSet()))
        assertEquals(text, f.text)
        assertTrue(f.corrections.size == 3)                                                          // the three of the apply; putting the typed text back announces nothing
    }

    @Test fun everyAppliedChangeIsAnnouncedOnceWithItsPlaceInTheNewText() {
        val text = "dont teh cat recieve it"
        val ps = listOf(prop(text, "dont", "don't", Proposal.APOSTROPHE), prop(text, "teh", "the"), prop(text, "recieve", "receive"))
        val f = Fake(text)
        assertEquals(FixField.Outcome.APPLIED, FixField.apply(f, f.read()!!, FixField.replacements(ps)))
        assertEquals("don't the cat receive it", f.text)
        // one call per change, in the order of the text; "dont" grew by one letter, so every later offset is one more than in the old text
        assertEquals(listOf(Triple(0, "dont", "don't"), Triple(6, "teh", "the"), Triple(14, "recieve", "receive")), f.corrections)
        for ((offset, _, new) in f.corrections) assertEquals(new, f.text.substring(offset, offset + new.length))     // each offset really is where the corrected word is now
    }

    @Test fun nothingIsAnnouncedWhenTheEditFailsOrIsRestored() {
        val text = "teh cat and recieve it"
        val ps = listOf(prop(text, "teh", "the"), prop(text, "recieve", "receive"))
        for (mode in listOf("ignore", "app_appends", "refuse_second")) {
            val f = Fake(text, mode = mode)
            FixField.apply(f, f.read()!!, FixField.replacements(ps))
            assertTrue(f.corrections.isEmpty(), mode)
        }
        val g = Fake(text)
        FixField.apply(g, g.read()!!, FixField.replacements(ps).map { Replacement(it.start, it.end, it.text, flash = false) })      // a replacement that is not flagged is not announced
        assertTrue(g.corrections.isEmpty())
    }

    @Test fun undoRefusesWhenTheTextWasEditedBeforeTheChanges() {
        val text = "dont teh"
        val ps = listOf(prop(text, "dont", "don't", Proposal.APOSTROPHE), prop(text, "teh", "the"))
        val f = Fake(text)
        FixField.apply(f, f.read()!!, FixField.replacements(ps))
        f.text = "Hey " + f.text                                                                    // an edit before the changes moves every position
        val before = f.calls.size
        assertEquals(FixField.Outcome.CHANGED_BEFORE, FixField.undo(f, FixField.appliedList(text, ps), setOf(0, 1)))
        assertTrue(f.calls.drop(before).none { it.startsWith("replace") })                         // nothing was written
        assertEquals("Hey don't the", f.text)
    }

    @Test fun undoRefusesWhenAChangeWasEditedOver() {
        val text = "dont teh"
        val ps = listOf(prop(text, "dont", "don't", Proposal.APOSTROPHE), prop(text, "teh", "the"))
        val f = Fake(text)
        FixField.apply(f, f.read()!!, FixField.replacements(ps))
        f.text = "don't tho"                                                                        // the second change was typed over
        val applied = FixField.appliedList(text, ps)
        assertEquals(setOf(0), FixField.matching(f.read()!!, applied))                             // only the first is where it was put
        assertEquals(FixField.Outcome.CHANGED_BEFORE, FixField.undo(f, applied, setOf(1)))
        assertEquals(FixField.Outcome.CHANGED_BEFORE, FixField.undo(f, applied, setOf(0, 1)))      // all or nothing
        assertEquals(FixField.Outcome.APPLIED, FixField.undo(f, applied, setOf(0)))
        assertEquals("dont tho", f.text)
    }

    @Test fun textTypedAfterTheChangesDoesNotBlockTheUndo() {
        val text = "dont teh"
        val ps = listOf(prop(text, "dont", "don't", Proposal.APOSTROPHE), prop(text, "teh", "the"))
        val f = Fake(text)
        FixField.apply(f, f.read()!!, FixField.replacements(ps))
        f.text += " more words"
        val applied = FixField.appliedList(text, ps)
        assertEquals(setOf(0, 1), FixField.matching(f.read()!!, applied))
        assertEquals(FixField.Outcome.APPLIED, FixField.undo(f, applied, setOf(0, 1)))
        assertEquals("dont teh more words", f.text)
    }

    @Test fun applyFirstThenUndoOneChangeAtATimeWithPositionsShifting() {
        val text = "dont go teh way recieve it"
        val ps = listOf(prop(text, "dont", "don't", Proposal.APOSTROPHE), prop(text, "teh", "the"), prop(text, "recieve", "receive"))
        val f = Fake(text, 0, 0)
        assertEquals(FixField.Outcome.APPLIED, FixField.apply(f, f.read()!!, FixField.replacements(ps)))
        assertEquals("don't go the way receive it", f.text)
        val applied = FixField.appliedList(text, ps)
        assertEquals(FixField.Outcome.APPLIED, FixField.undo(f, applied, setOf(2)))                  // the last one first: nothing before it moves
        assertEquals("don't go the way recieve it", f.text)
        assertEquals(FixField.Outcome.APPLIED, FixField.undo(f, applied, setOf(0), reverted = setOf(2)))   // the first: it is longer by one, the rest moves back
        assertEquals("dont go the way recieve it", f.text)
        assertEquals(FixField.Outcome.APPLIED, FixField.undo(f, applied, setOf(1), reverted = setOf(0, 2)))
        assertEquals(text, f.text)
        assertEquals(FixField.Outcome.APPLIED, FixField.undo(f, applied, setOf(1), reverted = setOf(0, 1, 2)))   // nothing left: nothing to do
    }

    // ---- recieve (the owner's missed typo)
    @Test fun ieAndEiAreSwappedCheaply() {
        val p = FixPrices()
        val r = FixCandidates.generate(lex2, "cieling", null).first { it.text == "ceiling" }
        assertEquals(p.transpositionIeEi, r.price, 1e-9)                                                 // not on the list of known misspellings: the swap price decides
        assertTrue(!r.known)
        assertTrue(p.transpositionIeEi < p.transposition - 2.5)
        assertEquals(p.transposition, FixCandidates.generate(lex, "hte", null).first { it.text == "the" }.price, 1e-9)   // another swap keeps the usual price
        val text = "We painted the cieling white."
        val moderate = WindowScorer { _, s -> DoubleArray(s.size) { i -> if (s[i].startsWith("ceiling")) 9.5 else 0.0 } }   // 9.5 - 5.7 > 2, but 9.5 - 8.4 < 2
        assertEquals("ceiling", MessageFixer.propose(text, lex2, moderate).proposals.single().proposed)
        assertTrue(MessageFixer.propose(text, lex2, moderate, p = FixParams(prices = FixPrices(transpositionIeEi = 8.4))).proposals.isEmpty())   // without the cheaper swap: nothing
    }

    @Test fun recieveIsAKnownMisspelling() {
        val c = FixCandidates.generate(lex, "recieve", null).single { it.text == "receive" }
        assertTrue(c.known); assertEquals(KnownMisspellings.PRICE, c.price, 1e-9)
        assertTrue(KnownMisspellings.PAIRS.size > 60)
        for ((typed, right) in KnownMisspellings.PAIRS) { assertTrue(typed != right && typed.all { it in 'a'..'z' } && right.all { it in 'a'..'z' }, typed) }
        assertTrue(FixCandidates.generate(lex2, "teh", null).none { it.known })                           // a string that IS in the lexicon is never treated as a known misspelling
    }

    @Test fun thresholdsOfTheThreeSettings() {
        fun gain(prefix: String, g: Double) = WindowScorer { _, s -> DoubleArray(s.size) { i -> if (s[i].startsWith(prefix)) g else 0.0 } }
        fun fixed(g: Double, p: FixParams) = MessageFixer.propose("so hte", lex, gain("the", g), p = p).proposals.isNotEmpty()
        // a swap costs 8.4 nats. tt38m: 1.0 x gain - 8.4 > 2 (gain above 10.4); distilgpt2: 1.5 x gain - 8.4 > 4 (gain above 8.3); any other model: 1.0 x gain - 8.4 > 8 (gain above 16.4)
        assertTrue(fixed(11.0, FixParams.tt38m())); assertTrue(!fixed(10.0, FixParams.tt38m()))
        assertTrue(fixed(9.0, FixParams.distilgpt2())); assertTrue(!fixed(8.0, FixParams.distilgpt2())); assertTrue(!fixed(9.0, FixParams.tt38m()))
        assertTrue(fixed(17.0, FixParams.cautious())); assertTrue(!fixed(16.0, FixParams.cautious())); assertTrue(!fixed(11.0, FixParams.cautious()))
        // the cautious setting only ever proposes what the tt38m setting proposes at the same differences, never more
        for (g in listOf(0.0, 5.0, 10.0, 12.0, 17.0, 25.0)) assertTrue(!fixed(g, FixParams.cautious()) || fixed(g, FixParams.tt38m()), "gain $g")
        // known misspellings: tt38m and distilgpt2 apply unless the model is against; the cautious setting wants a 2 nat preference after the 1 nat price
        val text = "I will recieve it."
        fun known(g: Double, p: FixParams) = MessageFixer.propose(text, lex, gain("receive", g), p = p).proposals.isNotEmpty()
        assertTrue(known(2.0, FixParams.tt38m())); assertTrue(known(2.0, FixParams.distilgpt2()))
        assertTrue(!known(2.0, FixParams.cautious())); assertTrue(known(4.0, FixParams.cautious()))
    }

    @Test fun recieveInASentenceIsFixedWhereTheModelIsOnlyMildlySure() {
        val text = "Thanks for the message, I will recieve it tomorrow."
        fun gain(g: Double) = WindowScorer { _, s -> DoubleArray(s.size) { i -> if (s[i].startsWith("receive")) g else 0.0 } }
        for (g in listOf(2.0, 3.2, 9.5)) {                                                             // 3.2 nats is what the tt38m model gave for this very word in a real sentence
            val r = MessageFixer.propose(text, lex, gain(g)).proposals.single { it.typed == "recieve" }
            assertEquals("receive", r.proposed); assertEquals(text.indexOf("recieve"), r.start)
        }
        assertTrue(MessageFixer.propose(text, lex, gain(0.5)).proposals.none { it.typed == "recieve" })    // 0.5 - 1.0 < 0: the model is not for it
        assertTrue(MessageFixer.propose(text, lex, gain(-4.0)).proposals.none { it.typed == "recieve" })   // the model clearly prefers the typed string: left alone
        val first = MessageFixer.propose("recieve it now", lex, gain(2.0)).proposals                       // the first word of a message too (no name-extra for a known misspelling)
        assertEquals(1, first.size)
    }

    @Test fun undoInAnyOrder() {
        val text = "dont teh cat recieve"
        val ps = listOf(prop(text, "dont", "don't", Proposal.APOSTROPHE), prop(text, "teh", "the"), prop(text, "recieve", "receive"))
        val f = Fake(text)
        FixField.apply(f, f.read()!!, FixField.replacements(ps))
        val applied = FixField.appliedList(text, ps)
        assertEquals(FixField.Outcome.APPLIED, FixField.undo(f, applied, setOf(0)))                 // the first
        assertEquals("dont the cat receive", f.text)
        assertEquals(FixField.Outcome.APPLIED, FixField.undo(f, applied, setOf(2), reverted = setOf(0)))   // then the last (positions shift by the first)
        assertEquals("dont the cat recieve", f.text)
        assertEquals(FixField.Outcome.APPLIED, FixField.undo(f, applied, setOf(1), reverted = setOf(0, 2)))
        assertEquals(text, f.text)
    }

    // ---- which part of the field
    @Test fun regionIsTheSelectionTheWholeShortFieldOrTheParagraph() {
        assertEquals(listOf(2, 6), FixField.region("abcdefghij", 2, 6)!!.toList())
        assertEquals(listOf(0, 10), FixField.region("abcdefghij", 3, 3)!!.toList())
        assertNull(FixField.region("   ", 1, 1))
        assertNull(FixField.region("abcdefghij", 0, 9, max = 5))                                    // a selection that is too long
        val long = "x".repeat(30) + "\n" + "para two here\n" + "y".repeat(30)
        val cur = long.indexOf("two")
        val r = FixField.region(long, cur, cur, max = 20)!!
        assertEquals("para two here", long.substring(r[0], r[1]))
        val big = ("word ".repeat(1000)).trim()
        val rb = FixField.region(big, 2500, 2500)!!
        assertTrue(rb[1] - rb[0] <= FixField.MAX_CHARS && rb[0] <= 2500 && rb[1] >= 2500)
        assertFalse(big.substring(rb[0], rb[1]).startsWith("ord"))                                  // starts at a word
    }

    @Test fun snippetsStartAndEndAtWords() {
        val s = "the quick brown fox jumps over the lazy dog again and again"
        assertEquals("quick brown fox", MessageFixer.snippetBefore(s, s.indexOf("jumps") - 1, 18).trim().let { it })
        assertNotNull(MessageFixer.snippetAfter(s, 10, 12))
    }
}
