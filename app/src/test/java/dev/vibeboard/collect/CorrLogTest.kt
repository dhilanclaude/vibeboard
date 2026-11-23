// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The correction log's entries from the tuning log's word events (fake inputs), the rule for what is logged, the viewer's filters and the store. */
class CorrLogTest {
    private val wall = 1_763_900_123_456L // 2025-11-23T12:15:23Z
    private fun hbCands(words: List<String>, typed: String) = words.map { TuningCandidate(0, 0, 0, it.length, 0, it == typed) }
    private fun dc(touch: Float, uni: Float, literal: Boolean = false) = DecoderCandidate(touch, uni, 5, 1, literal)

    private class Captured : CorrSink { val words = ArrayList<CorrWord>(); override fun word(w: CorrWord) { words.add(w) } }

    /** a tuning log whose sink builds entries the way the logger does */
    private fun log(sink: CorrSink) = TuningLog { 20415L }.also { it.corrSink = sink }

    private fun JsonObject.s(k: String) = (this[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    private fun entry(w: CorrWord) = CorrEntries.build(w, wall, 57)

    /** "teh" typed, the keyboard corrected it to "the"; the decoder would too; the model agrees; context "i", "saw" */
    private fun tehEvent(c: Captured, final: String? = "the", outcome: TuningOutcome = TuningOutcome(1, CommitKind.SPACE, true), how: Int = CorrHow.AUTO,
                         cascade: CascadeLog? = CascadeLog(unsure = 1, setMask = 3), lm: Boolean = true, committed: String = "the", fieldClass: Int = 0) {
        val log = log(c)
        val id = log.begin(fieldClass, 3, hbCands(listOf("teh", "the", "ten"), "teh"), "teh", listOf("teh", "the", "ten"))
        log.attachCorrHb(id, CorrHb(false, "the"))
        val d = DecoderEvent(0.2f, 1000, false, 3, false, listOf(dc(-4f, -6f), dc(-5f, -9f), dc(-7f, -10f), dc(-2f, -14f, literal = true)),
            wouldKind = 1, wouldIndex = 0, cascade = cascade)
        log.attachDecoder(id, d, listOf("the", "tea", "ten", "teh"), CorrDecoderTexts(listOf("i", "saw"), null))
        if (lm) { log.attachDecoderLm(id, 0, -3f); log.attachDecoderLm(id, 1, -6f); log.attachDecoderLm(id, 3, -9f) }
        log.setCommitted(id, committed)
        log.finish(id, outcome, final, how)
    }

    @Test fun anAutocorrectionGivesAnEntryWithEverySide() {
        val c = Captured()
        tehEvent(c)
        val e = assertNotNull(entry(c.words.single()))
        assertEquals("teh", e.s("typed"))
        assertEquals(listOf("i", "saw"), (e["prev"] as JsonArray).map { it.jsonPrimitive.content })
        val hb = e["heliboard"] as JsonObject
        assertEquals("the", hb.s("out")); assertEquals("false", hb.s("typed_valid"))
        val dec = e["decoder"] as JsonObject
        assertEquals("the", dec.s("out")); assertEquals("unigram", dec.s("lm"))
        val cands = dec["cands"] as JsonArray
        assertEquals(listOf("the", "tea", "ten"), cands.map { (it as JsonObject).s("w") }, "the top three, the typed string left out")
        // relative to the typed string (touch -2, unigram -14, model -9), rounded to 0.25
        val first = cands[0] as JsonObject
        assertEquals("-2.0", first.s("touch")); assertEquals("8.0", first.s("lm")); assertEquals("6.0", first.s("model"))
        val m = e["model"] as JsonObject
        assertEquals("true", m.s("asked")); assertEquals("true", m.s("answered"))
        assertEquals("the", e.s("decoder_model"))
        assertEquals("heliboard", e.s("live")); assertEquals("the", e.s("committed")); assertEquals("the", e.s("kept")); assertEquals("kept", e.s("how"))
        assertEquals("2025-11-23T12:15Z", e.s("t")); assertEquals("57", e.s("app"))
        assertEquals(setOf("v", "t", "app", "ref", "typed", "prev", "heliboard", "decoder", "model", "decoder_model", "live", "committed", "kept", "how", "why"), e.keys,
            "nothing else: no app or package name, no field, no sentence")
        val row = assertNotNull(CorrRow.parse(e.toString()))
        assertFalse(row.disagree); assertFalse(row.wrong)
        assertEquals("teh → the / the / the → the (kept)", row.headline())
    }

    @Test fun aMissingSpaceRepairIsMarkedAsASpaceSplit() {
        val c = Captured()
        val log = log(c)
        val id = log.begin(0, 11, hbCands(listOf("hellobworld"), "hellobworld"), "hellobworld", listOf("hellobworld"))
        log.attachCorrHb(id, CorrHb(false, "hellobworld"))
        log.markSpaceSplit(id, 3, "ot")
        log.setCommitted(id, "hello world")
        log.finish(id, TuningOutcome(-1, CommitKind.SPACE, true), "hello world", CorrHow.AUTO)
        val e = assertNotNull(entry(c.words.single()))
        assertEquals("true", e.s("space_split"))
        assertTrue((e["why"] as JsonArray).any { it.jsonPrimitive.content == "space-split" })
        val row = assertNotNull(CorrRow.parse(e.toString()))
        assertTrue(row.spaceSplit)
        assertTrue(row.details().contains("space-split (3 words, ot)"), row.details())
        // the entry carries the reading's word count and boundary kinds
        assertEquals("3", (e["segment"] as kotlinx.serialization.json.JsonObject)["words"].toString()); assertEquals("ot", (e["segment"] as kotlinx.serialization.json.JsonObject)["bounds"]!!.jsonPrimitive.content)
        // an ordinary entry has no marker
        val c2 = Captured(); tehEvent(c2)
        val e2 = assertNotNull(entry(c2.words.single()))
        assertNull(e2["space_split"]); assertFalse(assertNotNull(CorrRow.parse(e2.toString())).spaceSplit)
    }

    @Test fun aWordNobodyTouchedGivesNoEntry() {
        val c = Captured()
        val log = log(c)
        val id = log.begin(0, 5, hbCands(listOf("hello"), "hello"), "hello", listOf("hello"))
        log.attachCorrHb(id, CorrHb(true, "hello"))
        log.attachDecoder(id, DecoderEvent(0.2f, 1000, false, 5, false, listOf(dc(-1f, -5f, literal = true)), wouldKind = 0, wouldIndex = 0, cascade = CascadeLog(unsure = 0, would = 0)), listOf("hello"))
        log.setCommitted(id, "hello")
        log.finish(id, TuningOutcome(-2, CommitKind.SPACE, false), "hello")
        assertNull(entry(c.words.single()))
    }

    @Test fun whatTheUserDidAfterwardsIsNamedAndMakesTheWordWrong() {
        for ((args, how) in listOf(
            Triple(TuningOutcome(1, CommitKind.SPACE, true, undone = true), "teh", CorrHow.AUTO) to "restored",
            Triple(TuningOutcome(1, CommitKind.SPACE, true, fixedLater = true), "tea", CorrHow.RETYPED) to "retyped",
            Triple(TuningOutcome(1, CommitKind.SPACE, true, fixedLater = true), "tea", CorrHow.PICKED) to "picked",
            Triple(TuningOutcome(1, CommitKind.SPACE, true), null, CorrHow.EDITED) to "edited",
            Triple(TuningOutcome(1, CommitKind.SPACE, true), null, CorrHow.DELETED) to "deleted",
            Triple(TuningOutcome(2, CommitKind.PICK, false), "ten", CorrHow.AUTO) to "picked",
        )) {
            val c = Captured()
            tehEvent(c, final = args.second, outcome = args.first, how = args.third, committed = if (args.first.commitKind == CommitKind.PICK) "ten" else "the")
            val e = assertNotNull(entry(c.words.single()))
            assertEquals(how, e.s("how"))
            assertTrue("user" in (e["why"] as JsonArray).map { it.jsonPrimitive.content } || how == "picked")
            val row = CorrRow.parse(e.toString())!!
            assertEquals(args.second != null && args.second != (if (args.first.commitKind == CommitKind.PICK) "ten" else "the"), row.wrong, "wrong for $how")
        }
    }

    @Test fun onlyTheDecoderOrOnlyTheModelWantingAChangeIsEnoughAndIsADisagreement() {
        // the keyboard kept "form", the decoder would keep it, the model would choose "from"
        val c = Captured()
        val log = log(c)
        val id = log.begin(0, 4, hbCands(listOf("form", "from"), "form"), "form", listOf("form", "from"))
        log.attachCorrHb(id, CorrHb(true, "form"))
        val d = DecoderEvent(0.2f, 1000, false, 4, false, listOf(dc(-3f, -5f), dc(-1f, -7f, literal = true)), wouldKind = 0, wouldIndex = 1, cascade = CascadeLog(unsure = 1, setMask = 3))
        log.attachDecoder(id, d, listOf("from", "form"))
        log.attachDecoderLm(id, 0, -2f); log.attachDecoderLm(id, 1, -9f)
        log.setCommitted(id, "form")
        log.finish(id, TuningOutcome(-2, CommitKind.SPACE, false), "form")
        val e = assertNotNull(entry(c.words.single()))
        assertEquals("form", (e["decoder"] as JsonObject).s("out"))
        assertEquals("from", e.s("decoder_model"))
        assertEquals(listOf("model"), (e["why"] as JsonArray).map { it.jsonPrimitive.content })
        val row = CorrRow.parse(e.toString())!!
        assertTrue(row.disagree); assertFalse(row.wrong)
    }

    @Test fun theLiveDecoderAndTheKeyboardsNotedCorrection() {
        val c = Captured()
        val log = log(c)
        val id = log.begin(0, 3, hbCands(listOf("cst", "cat"), "cst"), "cst", listOf("cst", "cat"))
        log.attachCorrHb(id, CorrHb(false, "cst"))
        val d = DecoderEvent(0.2f, 1000, false, 3, false, listOf(dc(-3f, -5f), dc(-1f, -20f, literal = true)), live = true, liveReason = 0, wouldKind = 1, wouldIndex = 0,
            stockAutocorrect = 1, stockIndex = -1, liveIndex = 0, cascade = CascadeLog(status = 0))
        log.attachDecoder(id, d, listOf("cat", "cst"), CorrDecoderTexts(listOf("the"), "cut"))
        log.setCommitted(id, "cat")
        log.finish(id, TuningOutcome(1, CommitKind.SPACE, true), "cat")
        val e = assertNotNull(entry(c.words.single()))
        assertEquals("decoder", e.s("live"))
        assertEquals("cut", (e["heliboard"] as JsonObject).s("out"), "the keyboard's own correction as Suggest noted it")
        assertTrue(CorrRow.parse(e.toString())!!.disagree)
    }

    @Test fun theLoggerIgnoresPrivateFieldsAndSuspendedCollectionAndCountsUntouchedWords() {
        val dir = Files.createTempDirectory("corrlog").toFile()
        val store = CorrLogStore(File(dir, "vibeboard/corrlog.bin"), FakeCipher())
        var active = true
        val jobs = ArrayList<Runnable>()
        val logger = CorrLogger(store, { jobs.add(it) }, { wall }, 57, { active })
        // through the logger: one event per field class, then one with the collection suspended
        for (fc in FieldClass.values()) { val c = Captured(); tehEvent(c, fieldClass = fc.id); logger.word(c.words.single()) }
        active = false
        run { val c = Captured(); tehEvent(c); logger.word(c.words.single()) }
        active = true
        assertEquals(1, jobs.size, "only the normal field while active")
        jobs.forEach { it.run() }
        assertEquals(1, store.size())
        // an untouched word in a normal field is counted only
        val c = Captured()
        val log = log(c)
        val id = log.begin(0, 2, hbCands(listOf("ok"), "ok"), "ok", listOf("ok")); log.setCommitted(id, "ok"); log.finish(id, TuningOutcome(-2, CommitKind.SPACE, false), "ok")
        logger.word(c.words.single())
        assertEquals(1, jobs.size); assertEquals(1L, store.readAll().untouched)
        dir.deleteRecursively()
    }

    @Test fun nothingReachesTheSinkWhenItIsNotSet() {
        val log = TuningLog { 20415L }
        val id = log.begin(0, 3, hbCands(listOf("teh", "the"), "teh"), "teh", listOf("teh", "the"))
        log.attachCorrHb(id, CorrHb(false, "the"))
        log.setCommitted(id, "the")
        log.finish(id, TuningOutcome(1, CommitKind.SPACE, true), "the")
        assertEquals(1, log.ring.size()) // the event itself is logged as before; no strings anywhere in it
        assertNull(log.corrSink)
    }

    @Test fun theExportHeaderNamesTheFormat() {
        val h = Json.parseToJsonElement(CorrLog.exportHeader(3, 10, 0)) as JsonObject
        assertEquals("vibeboard-correction-log", h.s("format")); assertEquals("2", h.s("version")); assertEquals("3", h.s("entries"))
    }
}
