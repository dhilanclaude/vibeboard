// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/*
 * Correction log (debug, default off, switch [CorrLog.PREF]): unlike everything else the app keeps, it stores TEXT: for every word that one of the
 * correctors changed or wanted to change, or that the user changed afterwards, the typed string, up to two previous words, what each corrector
 * would have made of it and what the user finally kept. It exists so that the user can look the cases over on the device.
 *
 * Where it comes from: [TuningLog.finish], the moment the collector knows what finally stands in the text for a word (see Collector.endTuning).
 * Where it goes: its own encrypted file ([CorrLogStore]), and out of the device only through the viewer's "Export to file" (a file the user picks).
 * It is NOT part of the numbers-only export, the Android backup or the learned-data backup, and nothing is logged outside normal text fields.
 */

/** What the user did to a word after it was committed (correction log only). */
object CorrHow {
    /** not given: derived from the event's flags ([CorrEntries.howOf]) */
    const val AUTO = -1
    const val KEPT = 0
    /** an autocorrection was undone: the typed string came back */
    const val RESTORED = 1
    /** a suggestion was picked from the strip (when the word was committed, or after re-opening it) */
    const val PICKED = 2
    /** the word was re-opened and committed as something else */
    const val RETYPED = 3
    /** the word was changed and is not known as a whole any more */
    const val EDITED = 4
    /** the word was deleted */
    const val DELETED = 5
    fun name(h: Int) = when (h) { KEPT -> "kept"; RESTORED -> "restored"; PICKED -> "picked"; RETYPED -> "retyped"; EDITED -> "edited"; DELETED -> "deleted"; else -> "unknown" }
}

/** The keyboard's own corrector for an open event: [typedValid] the typed string is one of its dictionary words; [would] what its autocorrection would commit. */
class CorrHb(val typedValid: Boolean, val would: String?,
             /** a learned correction (dev.vibeboard.typing.LearnedCorrections) for the typed string: "automatic|start|word" or "offered|mid|word"; null none */
             val learned: String? = null,
             /** "start" (first word of a sentence or message) or "mid": the position bucket of learned corrections; null unknown */
             val pos: String? = null)

/** From the decoder thread: the previous words the decoder was given ([context], at most two) and the keyboard's own correction it noted (switch on). */
class CorrDecoderTexts(val context: List<String>, val stockWord: String?)

/** One finished word event as the tuning log hands it over: references, read at once and never kept. */
class CorrWord(
    val fieldClass: Int, val typed: String?, val committed: String?, val hb: CorrHb?, val decoder: DecoderEvent?, val decoderStrings: List<String>,
    val texts: CorrDecoderTexts?, val outcome: TuningOutcome, val finalWord: String?, val how: Int,
    /** the missing-space repair (dev.vibeboard.shadow.SpaceRepair) committed the typed string as two words */
    val spaceSplit: Boolean = false,
    /** the committed reading's word count and boundary kinds ("t" a space tap on a letter, "o" a space never tapped, one per boundary; empty: not known) */
    val splitWords: Int = 0, val splitBounds: String = "",
    /** the number shared with the word event of the numbers-only export (TuningEvent.ref), 0 none */
    val ref: Int = 0,
)

fun interface CorrSink { fun word(w: CorrWord) }

/** Turns a finished word into one log entry (a JSON object), or null if nobody changed or wanted to change it. Pure: no Android, no I/O. */
object CorrEntries {
    /** 2: ref, pos, lit and up to five candidates with their index i (the review screen) */
    const val FORMAT = 2
    const val MAX_CANDS = 5

    fun norm(s: String) = s.lowercase().replace('’', '\'')
    private fun same(a: String?, b: String?) = a != null && b != null && norm(a) == norm(b)
    private fun differs(a: String?, typed: String) = a != null && norm(a) != norm(typed)

    /** the literal (typed) candidate and the decoder's would-be output; null when the decoder would not decide (the keyboard's rules would) */
    fun decoderOut(d: DecoderEvent, strings: List<String>, typed: String): String? = when (d.wouldKind) {
        0 -> typed
        1, 2 -> strings.getOrNull(d.wouldIndex)
        else -> null
    }

    /** what the model (the cascade's second opinion) would choose; null if it was not asked or has not answered */
    fun modelOut(d: DecoderEvent, strings: List<String>, typed: String): String? {
        val c = d.cascade ?: return null
        return when (c.would) {
            1 -> decoderOut(d, strings, typed)
            2 -> strings.getOrNull(c.wouldIndex)
            3 -> typed
            else -> null
        }
    }

    fun liveSystem(d: DecoderEvent?): String = when {
        d == null || !d.live -> "heliboard"
        d.cascade?.status == 1 || d.cascade?.status == 2 -> "decoder+model"
        else -> "decoder"
    }

    /** the keyboard's own decision: what it committed when it acted, else what it would have done */
    fun heliboardOut(w: CorrWord, typed: String): String? {
        val d = w.decoder
        if ((d == null || !d.live) && w.outcome.commitKind != CommitKind.PICK && w.committed != null) return w.committed
        if (d != null && d.live) when (d.stockAutocorrect) {
            1 -> return w.texts?.stockWord ?: w.decoderStrings.getOrNull(d.stockIndex)
            0 -> return typed
        }
        return w.hb?.would ?: if (w.outcome.commitKind == CommitKind.PICK) null else typed
    }

    fun howOf(w: CorrWord): Int = when {
        w.how != CorrHow.AUTO -> w.how
        w.outcome.undone -> CorrHow.RESTORED
        w.finalWord == null -> CorrHow.EDITED
        w.outcome.commitKind == CommitKind.PICK -> CorrHow.PICKED
        w.outcome.fixedLater || (w.committed != null && !same(w.finalWord, w.committed)) -> CorrHow.RETYPED
        else -> CorrHow.KEPT
    }

    private fun num(x: Float?): JsonElement = if (x == null || !x.isFinite()) JsonNull else JsonPrimitive(x)

    /** The entry for [w], or null if it is only counted. [wallMs]: now (rounded to the minute here). */
    fun build(w: CorrWord, wallMs: Long, versionCode: Int): JsonObject? {
        val typed = w.typed?.takeIf { it.isNotEmpty() } ?: return null
        val d = w.decoder
        val strings = w.decoderStrings
        val hbOut = heliboardOut(w, typed)
        val decOut = d?.let { decoderOut(it, strings, typed) }
        val modelOut = d?.let { modelOut(it, strings, typed) }
        val decModelOut = modelOut ?: decOut
        val how = howOf(w)
        val why = ArrayList<String>(5)
        if (differs(hbOut, typed)) why.add("heliboard")
        if (differs(decOut, typed)) why.add("decoder")
        if (differs(modelOut, typed)) why.add("model")
        if (differs(w.committed, typed)) why.add("live")
        if (how == CorrHow.RESTORED || how == CorrHow.RETYPED || how == CorrHow.EDITED || how == CorrHow.DELETED ||
            (how == CorrHow.PICKED && differs(w.finalWord, typed))) why.add("user")
        val learned = w.hb?.learned?.split('|')?.takeIf { it.size == 3 }
        if (learned != null) why.add("learned")
        if (w.spaceSplit) why.add("space-split")
        // the right-context check of the previous word would propose a revision (shadow): the alternative, for the user to review
        val prevCheck = d?.prev?.takeIf { it.would == 1 && it.best != null }
        if (prevCheck != null) why.add("prev-check")
        if (why.isEmpty()) return null
        return buildJsonObject {
            put("v", FORMAT)
            put("t", minute(wallMs))
            put("app", versionCode)
            if (w.ref != 0) put("ref", w.ref)
            put("typed", typed)
            w.hb?.pos?.let { put("pos", it) }
            put("prev", JsonArray(w.texts?.context?.takeLast(2)?.map { JsonPrimitive(it) } ?: emptyList()))
            put("heliboard", buildJsonObject {
                put("out", hbOut)
                put("typed_valid", w.hb?.typedValid)
                put("typed_user_only", d?.knownViaUser)
            })
            if (d == null) put("decoder", JsonNull) else put("decoder", buildJsonObject {
                put("out", decOut)
                put("decided", d.wouldKind in 0..2)
                put("rule", d.ruleVersion)   // version of the decoder's decision rule (0: not recorded)
                put("lm", if (d.lmKind == 1) "ngram" else "unigram")
                put("lit", d.candidates.indexOfFirst { it.isLiteral })   // index of the typed (literal) string among the decoder's candidates (format 2)
                // the top three candidates other than the typed string; scores relative to the typed string (which reads 0), rounded to 0.25
                put("cands", buildJsonArray {
                    var n = 0
                    for ((j, c) in d.candidates.withIndex()) {
                        if (c.isLiteral) continue
                        if (n++ >= MAX_CANDS) break
                        add(buildJsonObject {
                            put("w", strings.getOrNull(j))
                            put("i", j)
                            put("touch", num(c.touchLl))
                            put("lm", num(c.ngramLp ?: c.uniLp))
                            put("model", num(c.lmWholeWordLogprob))
                        })
                    }
                })
            })
            val c = d?.cascade
            if (c == null) put("model", JsonNull) else put("model", buildJsonObject {
                put("asked", c.status in 1..3 || (c.unsure == 1 && c.setMask != 0))
                put("answered", d.candidates.any { it.lmWholeWordLogprob != null })
                put("out", modelOut)
                put("live_status", c.status)
            })
            put("decoder_model", decModelOut)
            put("live", liveSystem(d))
            put("committed", w.committed)
            put("kept", w.finalWord)
            // a learned correction acted (automatic: it replaced the typed string) or was offered in the strip, with its position bucket
            if (learned != null) put("learned", buildJsonObject { put("state", learned[0]); put("pos", learned[1]); put("word", learned[2]) })
            if (w.spaceSplit) { put("space_split", true); if (w.splitWords > 0) put("segment", buildJsonObject { put("words", w.splitWords); put("bounds", w.splitBounds) }) }
            if (prevCheck != null) put("prev_check", buildJsonObject { put("alt", prevCheck.best); put("lead", num(prevCheck.score)); put("rule", prevCheck.version) })
            put("how", CorrHow.name(how))
            put("why", JsonArray(why.map { JsonPrimitive(it) }))
        }
    }

    private val fmt = ThreadLocal.withInitial { SimpleDateFormat("yyyy-MM-dd'T'HH:mm'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") } }
    fun minute(wallMs: Long): String = fmt.get()!!.format(Date(wallMs / 60_000L * 60_000L))
}

/**
 * The sink the tuning log calls while the switch is on. Builds the entry where the word became final (the collector's thread; microseconds, no I/O)
 * and hands the encrypted append to [runner] (the collection's background thread). Outside normal text fields, or while the collection is
 * suspended (incognito), it does nothing at all, not even count.
 */
class CorrLogger(
    val store: CorrLogStore,
    private val runner: (Runnable) -> Unit,
    private val wallNow: () -> Long,
    private val versionCode: Int,
    private val active: () -> Boolean,
) : CorrSink {
    /** time spent, for the viewer: building entries (collector thread) and appending them (background thread) */
    @Volatile var buildNanos = 0L; private set
    @Volatile var builds = 0; private set
    @Volatile var appendNanos = 0L; private set
    @Volatile var appends = 0; private set
    @Volatile var appendFailures = 0; private set
    /** appends that started a new file (made and wrapped its key with the Keystore): counted apart from the others */
    @Volatile var keyNanos = 0L; private set
    @Volatile var keys = 0; private set

    override fun word(w: CorrWord) {
        if (w.fieldClass != FieldClass.NORMAL.id || !active()) return
        val t0 = System.nanoTime()
        val entry = CorrEntries.build(w, wallNow(), versionCode)
        val line = entry?.toString()
        buildNanos += System.nanoTime() - t0; builds++
        if (line == null) { store.countUntouched(); return }
        val bytes = line.toByteArray(Charsets.UTF_8)
        runner(Runnable {
            val t1 = System.nanoTime()
            val ok = try { store.append(bytes) } catch (_: Throwable) { false }
            val dt = System.nanoTime() - t1
            if (ok && store.madeKey) { keyNanos += dt; keys++ } else { appendNanos += dt; appends++ }
            if (!ok) appendFailures++
        })
    }
}

/** One entry as the viewer shows it (parsed back from its JSON line), with the two filters. */
class CorrRow(
    val time: String, val typed: String, val prev: List<String>, val heliboard: String?, val decoder: String?, val decoderModel: String?,
    val live: String, val committed: String?, val kept: String?, val how: String,
    /** "learned automatic (start)" / "learned offered (mid)": what a learned correction did, null none */ val learned: String? = null,
    /** the missing-space repair split the typed string ("space-split") */ val spaceSplit: Boolean = false,
    /** its reading: "2 words, t" (word count, boundary kinds); null not known */ val segment: String? = null,
    /** format 2: the number shared with the numbers-only word event (0 none) */ val ref: Int = 0,
    /** format 2: "start" / "mid", null unknown */ val pos: String? = null,
    /** the decoder's candidates other than the typed string, with their index among its candidates */ val cands: List<kotlin.Pair<String, Int>> = emptyList(),
    /** the index of the typed (literal) string among the decoder's candidates, -1 unknown; [decoderRan]: the entry has a decoder part */
    val lit: Int = -1, val decoderRan: Boolean = false,
    /** the word a learned correction acted with or offered, null none */ val learnedWord: String? = null,
) {
    private fun n(s: String?) = s?.let(CorrEntries::norm)
    /** what each would have put in the text: the decoder defers to the keyboard's rules where it does not decide, the model to the decoder where it says nothing */
    val dec get() = decoder ?: heliboard
    val decM get() = decoderModel ?: dec
    /** the keyboard's corrector, the decoder and the decoder with the model would not all have done the same */
    val disagree: Boolean get() = listOfNotNull(n(heliboard), n(dec), n(decM)).toSet().size > 1
    /** what acted (the committed word) is not what the user finally kept */
    val wrong: Boolean get() = committed != null && kept != null && n(committed) != n(kept)
    /** the committed word differs from the typed string: a correction acted (the one "never make it" blocks) */
    val corrected: Boolean get() = committed != null && n(committed) != n(typed)
    /** identifies the entry for the review marks: the shared number, else time, typed string and previous words (entries of format 1) */
    val key: String get() = if (ref != 0) "r$ref" else "t|$time|$typed|" + prev.joinToString(" ")
    /** the position bucket: as logged, else the first word of a message when nothing came before it */
    val startOfSentence: Boolean get() = pos?.let { it == "start" } ?: prev.isEmpty()

    fun headline(): String = "$typed → ${heliboard ?: "?"} / ${decoder ?: "-"} / ${decoderModel ?: "-"} → ${kept ?: "?"} ($how)"
    fun details(): String = "$time · acted: $live${if (committed != null) " ($committed)" else ""}${if (learned != null) " · $learned" else ""}${if (spaceSplit) " · space-split" + (segment?.let { " ($it)" } ?: "") else ""}${if (prev.isNotEmpty()) " · after: " + prev.joinToString(" ") else ""}"

    companion object {
        private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonElement?.obj(): JsonObject? = this as? JsonObject

        fun parse(line: String): CorrRow? = try {
            val o = kotlinx.serialization.json.Json.parseToJsonElement(line) as JsonObject
            CorrRow(
                o["t"].str() ?: "", o["typed"].str() ?: return null, (o["prev"] as? JsonArray)?.mapNotNull { it.str() } ?: emptyList(),
                o["heliboard"].obj()?.get("out").str(), o["decoder"].obj()?.get("out").str(), o["decoder_model"].str(),
                o["live"].str() ?: "", o["committed"].str(), o["kept"].str(), o["how"].str() ?: "",
                o["learned"].obj()?.let { l -> "learned " + (l["state"].str() ?: "?") + " (" + (l["pos"].str() ?: "?") + ")" },
                o["space_split"]?.toString() == "true",
                o["segment"].obj()?.let { s -> "${s["words"]?.toString() ?: "?"} words, ${s["bounds"].str() ?: ""}" },
                (o["ref"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0,
                o["pos"].str(),
                (o["decoder"].obj()?.get("cands") as? JsonArray)?.mapIndexedNotNull { k, c ->
                    val co = c.obj() ?: return@mapIndexedNotNull null
                    val w = co["w"].str() ?: return@mapIndexedNotNull null
                    w to ((co["i"] as? JsonPrimitive)?.content?.toIntOrNull() ?: k)
                } ?: emptyList(),
                (o["decoder"].obj()?.get("lit") as? JsonPrimitive)?.content?.toIntOrNull() ?: -1,
                o["decoder"].obj() != null,
                o["learned"].obj()?.get("word").str(),
            )
        } catch (_: Exception) { null }
    }
}

/** The pieces of the switch (preference) and the export file. */
object CorrLog {
    const val PREF = "vb_correction_log"
    const val DEFAULT = false
    const val FILE = "vibeboard/corrlog.bin"

    /** The first line of an exported file. */
    fun exportHeader(entries: Int, untouched: Long, unreadable: Int, taught: Int = 0): String = buildJsonObject {
        put("format", "vibeboard-correction-log")
        put("version", CorrEntries.FORMAT)
        put("entries", entries)
        put("order", "oldest first")
        put("words_only_counted", untouched)
        put("unreadable_entries", unreadable)
        put("taught_entries", taught) // entries with a "taught" object: what the user taught on the review screen (see CorrReview)
    }.toString()
}
