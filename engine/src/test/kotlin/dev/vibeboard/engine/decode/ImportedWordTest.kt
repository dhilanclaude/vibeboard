// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import dev.vibeboard.engine.personal.PersonalModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Import words: an imported word (a name, a term from a list the user handed over) is a word of the user's own. The decoder keeps it as typed, offers it for a near miss
 * (the user's words are in the decoder's small lexicon of user words) and never splits it ([Decoder.holdWord]); the same string without the import is treated as before.
 */
class ImportedWordTest {
    private val geo = KeyboardGeometry.standard()
    private val model = TouchModel.simple(geo, 0.25, tailWeight = 0.1)
    /** counts on the scale of a real lexicon (the stored frequency of a user word is read against that scale) */
    private fun scaled(vararg p: Pair<String, Long>): Lexicon = Lexicon.of(*p.map { it.first to it.second * 1_000_000_000L }.toTypedArray())
    private val lex = scaled(
        "the" to 5000L, "of" to 3000L, "to" to 2800L, "and" to 2700L, "a" to 2600L, "in" to 2000L, "is" to 1900L, "it" to 1800L, "i" to 1700L,
        "john" to 150L, "son" to 400L, "got" to 500L, "up" to 800L, "see" to 600L, "you" to 1600L, "later" to 300L, "was" to 1100L, "zoo" to 300L, "blast" to 100L)
    private val chars = CharModel(lex.words)
    private val uni = UnigramLm(lex, chars)
    private fun params() = LiveParams.decoderParams(ngram = false).also { it.unknownMargin = 2.0; it.margin = 3.5 }

    private fun importedStore(vararg words: String): PersonalModel = PersonalModel().also { m -> for (w in words) m.importWord(w, 100) }

    private fun decode(s: String, p: DecoderParams, store: PersonalModel?, hold: Boolean): DecodeResult {
        val d = Decoder(lex, model, uni, p)
        var lp: Double? = null
        if (store != null) {
            val entries = ArrayList<Pair<String, Int>>().also { l -> store.forEachWord { w, f -> l.add(w to f) } }
            d.userWords = UserWords.build(lex, entries)
            val f = store.userF(s)
            if (f >= 1 && lex.indexOf(s) < 0) lp = UserWords.lpOf(lex, f)
            if (hold) d.holdWord = { w -> store.isImported(w) }
        }
        val xs = DoubleArray(s.length) { geo.byCode[s[it].code]!!.cx }; val ys = DoubleArray(s.length) { geo.byCode[s[it].code]!!.cy }
        return d.decode(xs, ys, emptyList(), lp, s)
    }

    @Test fun anImportedWordIsKeptAsTyped() {
        val store = importedStore("zorblat", "johnson")
        assertTrue(store.userF("zorblat") >= 100, "an imported word is known at once")
        assertEquals("zorblat", decode("zorblat", params(), store, true).output)
        assertEquals("johnson", decode("johnson", params(), store, true).output)
    }

    @Test fun anImportedWordIsOfferedForANearMiss() {
        val store = importedStore("zorblat")
        // one key off the last letter: the user's word is a candidate
        val r = decode("zorblar", params(), store, true)
        assertTrue(r.ranked.any { it.text == "zorblat" }, "offered as a reading (the strip and the model may take it; the decoder alone keeps an unknown string)")
        assertTrue(r.ranked.indexOfFirst { it.text == "zorblat" } < 3, "among the first readings")
    }

    @Test fun anImportedWordIsNotCorrectedAway() {
        // "hte" is one swap from the commonest word: a word the user typed twice is corrected to it, a word the user imported is the user's own
        val store = importedStore("hte")
        assertEquals("the", decode("hte", params(), null, false).output, "without the import the typo is corrected")
        assertEquals("hte", decode("hte", params(), store, true).output)
        val typed = PersonalModel().also { m -> repeat(3) { m.observe("hte", null, null, 100) } }
        assertEquals("the", decode("hte", params(), typed, true).output, "a word typed three times is not held")
    }

    @Test fun anImportedWordIsNeverSplit() {
        // a permissive rule for readings of several words: without the hold "johnson" (known to the user, but low) is read as "john son"; with it the word stays
        val p = params().also { it.splitMargin = -80.0 }
        val store = importedStore("johnson")
        val open = decode("johnson", p, store, false)
        val held = decode("johnson", p, store, true)
        assertEquals("johnson", held.output, "held")
        assertTrue(!held.output.contains(' '))
        // the hold is only for imported words: a word the user typed (not imported) is not held, so the test above is about the hold and not about the rule
        val typed = PersonalModel().also { m -> repeat(3) { m.observe("johnson", null, null, 100) } }
        val notHeld = decode("johnson", p, typed, true)
        assertEquals(open.output, notHeld.output, "a typed word is not held")
    }
}
