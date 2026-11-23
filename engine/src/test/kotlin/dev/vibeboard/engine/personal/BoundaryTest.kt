// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.personal

import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.NgramAsset
import dev.vibeboard.engine.decode.NgramAssetFromCounts
import dev.vibeboard.engine.predict.AssetFollowers
import dev.vibeboard.engine.predict.ContextWords
import dev.vibeboard.engine.predict.PersonalPredict
import dev.vibeboard.engine.predict.PersonalPredictParams
import kotlin.math.abs
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Boundaries before a word and the store's start counts. All text here is synthetic; the name is made up. */
class BoundaryTest {
    private val hour = 500_000L

    private fun at(text: String, whole: Boolean = true) = Boundary.at(text, whole)?.let { it.type to it.before }

    @Test fun boundaryTypesAndTheWordBefore() {
        assertEquals(Boundary.SENTENCE to "today", at("see you today. "))
        assertEquals(Boundary.SENTENCE to "now", at("really now?  "))
        assertEquals(Boundary.SENTENCE to "great", at("that was great!! "))
        assertEquals(Boundary.SENTENCE to "no", at("he said \"no.\" "))
        assertEquals(Boundary.LINE to "thanks", at("see you there\n\nThanks,\n"))
        assertEquals(Boundary.LINE to "thanks", at("Thanks,\n "))
        assertEquals(Boundary.LINE to "hi", at("hi\n"))
        assertEquals(Boundary.LINE to null, at("--\n"))
        assertEquals(Boundary.LINE to null, at("\n"))
        assertEquals(Boundary.FIELD to null, at(""))
        assertEquals(Boundary.FIELD to null, at("  "))
        // not boundaries: mid-sentence, an abbreviation, a number, a period with no space after it yet, the start of a text that is not the field's start
        assertNull(at("see you, "))
        assertNull(at("see e.g. "))
        assertNull(at("pi is 3.14 "))
        assertNull(at("version 2. "))
        assertNull(at("go to example."))
        assertNull(at("", whole = false))
        assertNull(at("ok :) "))
    }

    @Test fun theBoundaryBeforeACommittedWord() {
        assertEquals(Boundary.LINE, Boundary.beforeWord("Best,\nThanks,\nZorvan", "Zorvan", true)?.type)
        assertEquals("thanks", Boundary.beforeWord("Best,\nThanks,\nZorvan", "Zorvan", true)?.before)
        assertEquals(Boundary.SENTENCE, Boundary.beforeWord("ok. sure ", "sure", true)?.type)
        assertEquals(Boundary.FIELD, Boundary.beforeWord("hey", "hey", true)?.type)
        assertNull(Boundary.beforeWord("ok sure ", "sure", true))
        assertNull(Boundary.beforeWord("ok. unsure", "sure", true), "part of a longer word")
        assertNull(Boundary.beforeWord("ok. sure", "other", true))
    }

    @Test fun markersAreNoWords() {
        for (t in 0 until Boundary.COUNT) {
            assertEquals(t, Boundary.typeOf(Boundary.marker(t)))
            assertNull(PersonalFilter.accept(Boundary.marker(t)))
        }
        assertEquals(-1, Boundary.typeOf("hi"))
        assertEquals(emptyList(), Boundary.forNgram(listOf("thanks", Boundary.marker(Boundary.LINE))))
        assertEquals(listOf("thanks"), Boundary.forNgram(listOf("thanks")))
        assertEquals(listOf("thanks", Boundary.marker(Boundary.LINE)), ContextWords.withBoundary("Thanks,\n", true))
        assertEquals(listOf("see", "you"), ContextWords.withBoundary("well. see you ", true))
    }

    /** types [lines] into one field per entry: words separated by spaces, line breaks as \n; each word is learned with the boundary before it */
    private fun type(m: PersonalModel, vararg fields: String, h: Long = hour) {
        val r = PersonalRecorder(sinkAt = { w, c1, c2, _, b, before -> m.observe(w, c1, c2, h, b, before) }) { w, c1, c2, _ -> m.observe(w, c1, c2, h) }
        for (f in fields) {
            val sb = StringBuilder()
            var prev: String? = null
            for ((li, line) in f.split('\n').withIndex()) {
                if (li > 0) { sb.append('\n'); prev = null }
                for (raw in line.split(' ').filter { it.isNotEmpty() }) {
                    val word = raw.trimEnd(',', '.', '!', '?')
                    val start = sb.toString()
                    val b = Boundary.at(start, true)
                    r.onLearn(word, if (b != null) null else prev, false, b?.type ?: -1, b?.before)
                    sb.append(raw).append(' ')
                    prev = if (raw != word && raw.last() in ".!?") null else word
                }
            }
            r.endOfField()
        }
    }

    @Test fun theStoreLearnsTheFirstWordAfterEachBoundary() {
        val m = PersonalModel()
        type(m, "see you there.\nThanks,\nZorvan", "ok. sure", "hello there")
        assertEquals(1.0, m.startCountOf("zorvan", Boundary.LINE, "thanks"), 1e-3)
        assertEquals(1.0, m.startCountOf("zorvan", Boundary.LINE), 1e-3)
        assertEquals(1.0, m.startCountOf("thanks", Boundary.LINE, "there"), 1e-3)
        assertEquals(1.0, m.startCountOf("sure", Boundary.SENTENCE, "ok"), 1e-3)
        assertEquals(1.0, m.startCountOf("see", Boundary.FIELD), 1e-3)
        assertEquals(1.0, m.startCountOf("hello", Boundary.FIELD), 1e-3)
        assertEquals(0.0, m.startCountOf("there", Boundary.FIELD), 1e-3)
        // boundary types are no words: the word counts are those of the words alone, no pair crosses a boundary
        assertEquals(8, m.counts().words, "see you there thanks zorvan ok sure hello")
        assertEquals(0.0, m.countOf("zorvan", "thanks"), 1e-9)
        assertEquals(0.0, m.countOf("sure", "ok"), 1e-9)
        assertTrue(m.topWords(50).none { Boundary.typeOf(it) >= 0 })
        var trie = 0; m.forEachWord { w, _ -> assertTrue(Boundary.typeOf(w) < 0); trie++ }
        // starts: (LINE, thanks), (LINE, zorvan) + (thanks, LINE, zorvan), (there, LINE, thanks), (SENTENCE, sure) + (ok, ...), (FIELD, see), (FIELD, ok), (FIELD, hello)
        assertEquals(9, m.counts().starts)
    }

    @Test fun theMadeUpNameAfterThanksIsOfferedFromItsSecondUse() {
        val lex = Lexicon.of("the" to 50_000_000L, "i" to 40_000_000L, "thanks" to 2_000_000L, "best" to 1_000_000L, "see" to 3_000_000L, "you" to 30_000_000L)
        val bi = NgramAssetFromCounts.build(listOf("the", "i", "thanks", "best", "see", "you"),
            mapOf(Pair("<s>", "i") to 30, Pair("<s>", "the") to 20, Pair("<s>", "thanks") to 5, Pair("see", "you") to 9))
        val followers = AssetFollowers(NgramAsset.read(bi))
        val table = object : LanguageModel { override val name = "t"; override fun score(context: List<String>, candidates: List<String>) =
            DoubleArray(candidates.size) { if (context.isEmpty()) when (candidates[it]) { "i" -> ln(0.3); "the" -> ln(0.2); "thanks" -> ln(0.05); else -> ln(0.0001) } else ln(0.001) } }
        val pp = PersonalPredict.WITHOUT_MODEL
        val ctx = ContextWords.withBoundary("see you there.\nThanks,\n", true)
        // nothing learned: the n-gram's sentence-start distribution (the marker is not read as a word)
        val plain = PersonalPredict.rankTable(ctx, emptyList(), followers, table, lex, PersonalModel(), pp)
        assertEquals(listOf("i", "the", "thanks"), plain.map { it.key })
        val m = PersonalModel()
        type(m, "see you there.\nThanks,\nZorvan")
        val once = PersonalPredict.rankTable(ctx, emptyList(), followers, table, lex, m, pp)
        assertTrue(once.none { it.key == "zorvan" }, "a word kept once is never offered")
        type(m, "ok.\nThanks,\nZorvan")
        val twice = PersonalPredict.rankTable(ctx, emptyList(), followers, table, lex, m, pp)
        val z = twice.firstOrNull { it.key == "zorvan" }
        assertNotNull(z, "offered from the second use: ${twice.map { it.key }}")
        assertTrue(z.lifted && PersonalPredict.replacesStrip(twice))
        type(m, "hm.\nThanks,\nZorvan", "so.\nThanks,\nZorvan")
        assertEquals("zorvan", PersonalPredict.rankTable(ctx, emptyList(), followers, table, lex, m, pp).first().key, "first after four uses")
        // after another line start (not after "thanks") the name is still a line start of this user, but less likely than after "thanks,"
        val after = PersonalPredict.rankTable(ctx, emptyList(), followers, table, lex, m, pp, n = 10).first { it.key == "zorvan" }.score
        val other = PersonalPredict.rankTable(ContextWords.withBoundary("see you there.\n", true), emptyList(), followers, table, lex, m, pp, n = 10)
        assertTrue(other.first { it.key == "zorvan" }.score < after - 0.5, "${other.first { it.key == "zorvan" }.score} vs $after")
        // after a sentence end inside a line the store has nothing yet: the n-gram's starts
        assertEquals(plain.map { it.key }, PersonalPredict.rankTable(ContextWords.withBoundary("see you there. ", true), emptyList(), followers, table, lex, m, pp).map { it.key })
        // the continuations the pipeline takes from the store at that point
        assertEquals("zorvan", m.continuations(ctx, 4, knownOnly = true).first())
    }

    @Test fun startCountsFadeAreForgottenRemovedWithTheirWordsAndSurviveTheFile() {
        val m = PersonalModel(PersonalParams(halfLifeWords = 4.0))
        type(m, "Thanks,\nZorvan", "Thanks,\nZorvan")
        val c0 = m.startCountOf("zorvan", Boundary.LINE, "thanks")
        assertEquals(1.0 + Math.pow(2.0, -2.0 / 4.0), c0, 1e-9)   // kept at clock 2 and 4 (thanks, zorvan, thanks, zorvan)
        type(m, "one two three four")   // four kept words: one half-life
        assertTrue(abs(m.startCountOf("zorvan", Boundary.LINE, "thanks") - c0 / 2) < 1e-9, "faded by half")
        // the file keeps them (version 2), a store without starts is still written as version 1
        val back = PersonalModel(PersonalParams(halfLifeWords = 4.0)).also { assertTrue(it.mergeOlder(m.encode(withBuckets = true))) }
        assertEquals(c0 / 2, back.startCountOf("zorvan", Boundary.LINE, "thanks"), 1e-6)
        assertEquals(m.counts().starts, back.counts().starts)
        assertEquals("zorvan", back.continuations(listOf("thanks", Boundary.marker(Boundary.LINE)), 3, knownOnly = true).first())
        val noStarts = PersonalModel().also { it.observe("hi", null, null, hour) }.encode(false)
        assertEquals(1, java.util.zip.GZIPInputStream(noStarts.inputStream()).readNBytes(5)[4].toInt())
        // removing the word removes its start entries; forgetting the hour removes what was added in it
        assertTrue(back.removeWord("zorvan"))
        assertEquals(0.0, back.startCountOf("zorvan", Boundary.LINE), 1e-3)
        assertTrue(back.continuations(listOf("thanks", Boundary.marker(Boundary.LINE)), 3).none { it == "zorvan" })
        val f = PersonalModel()
        type(f, "Thanks,\nZorvan", h = hour)
        type(f, "Thanks,\nQuell", h = hour + 2)
        f.forgetSince(hour + 1)
        assertEquals(0.0, f.startCountOf("quell", Boundary.LINE, "thanks"), 1e-3)
        assertEquals(1.0, f.startCountOf("zorvan", Boundary.LINE, "thanks"), 1e-3)
        // one-offs go at compaction after a week, like pairs
        f.compact(hour + 24 * 8)
        assertEquals(0, f.counts().starts)
        f.clear(); assertEquals(0, f.counts().starts)
    }

    @Test fun aDroppedWordTakesItsBoundaryWithIt() {
        val m = PersonalModel()
        val r = PersonalRecorder(sinkAt = { w, c1, c2, _, b, before -> m.observe(w, c1, c2, hour, b, before) }) { w, c1, c2, _ -> m.observe(w, c1, c2, hour) }
        r.onLearn("Zorvn", null, false, Boundary.LINE, "thanks")
        r.onUnlearn("Zorvn")   // deleted right away
        r.onLearn("Zorvan", null, false, Boundary.LINE, "thanks")
        r.endOfField()
        assertEquals(0.0, m.startCountOf("zorvn", Boundary.LINE), 1e-3)
        assertEquals(1.0, m.startCountOf("zorvan", Boundary.LINE), 1e-3)
        // a word with a previous word is no start, whatever the caller says
        r.onLearn("there", "see", false, Boundary.SENTENCE, "x"); r.endOfField()
        assertEquals(0.0, m.startCountOf("there", Boundary.SENTENCE), 1e-9)
        assertNotNull(m.counts())
        assertFalse(m.isEmpty())
    }
}
