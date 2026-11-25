// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.content.Context
import android.os.SystemClock
import dev.vibeboard.engine.learn.Alt
import dev.vibeboard.engine.learn.GammaLearner
import dev.vibeboard.engine.learn.WordLearner
import dev.vibeboard.engine.learn.WordWeights
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * What the learner of the decision weights keeps (docs/engine-decoder.md, section "Learned decision weights"): numbers only, never a word. Per language
 * model (at most [MAX_MODELS], keyed by a number derived from the model's profile, the least recently used dropped first) the defaults it started from
 * and [WordLearner.STORED] numbers; for the key targets [GammaLearner.STORED] numbers.
 */
class LearnerModel : StorePayload {
    private val words = LinkedHashMap<Int, WordLearner>(8, 0.75f, true)
    val gamma = GammaLearner(dev.vibeboard.engine.KeyPriors.GAMMA)
    @Volatile private var changes = 0L

    override fun changeCount() = changes
    @Synchronized override fun clear() { words.clear(); gamma.clear(); changes++ }
    @Synchronized fun touched() { changes++ }

    /** the learner of the model profile [key] with defaults [w0] (made if [create]) */
    @Synchronized fun word(key: Int, w0: WordWeights, create: Boolean): WordLearner? {
        words[key]?.let { if (it.w0 == w0) return it }
        if (!create) return null
        val l = WordLearner(w0)
        words[key] = l
        while (words.size > MAX_MODELS) words.remove(words.keys.first())
        return l
    }

    /** how many copies read since the start had gamma statistics of another key-decision version (dropped; docs section "Key-decision version") */
    @Volatile var gammaResets = 0
    @Synchronized fun wordCount() = words.size
    @Synchronized fun <T> withWords(block: (Map<Int, WordLearner>) -> T): T = block(words)

    @Synchronized override fun encode(): ByteArray {
        val bo = ByteArrayOutputStream()
        DataOutputStream(bo).use { o ->
            o.writeInt(MAGIC); o.writeInt(VERSION); o.writeInt(words.size)
            for ((k, l) in words) {
                o.writeInt(k); o.writeDouble(l.w0.ngram); o.writeDouble(l.w0.model)
                for (v in l.encode()) o.writeDouble(v)
            }
            for (v in gamma.encode()) o.writeDouble(v)
            o.writeInt(dev.vibeboard.engine.decode.KeyDecision.VERSION)   // the version of the key decision the gamma statistics were gathered under
        }
        return bo.toByteArray()
    }

    /** an older copy (the file, a backup) is added: a model block that has learned nothing here is taken whole, else its sums are added to ours */
    @Synchronized override fun mergeOlder(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return true
        val blocks = ArrayList<Pair<Int, WordLearner>>()
        val g = GammaLearner(gamma.g0)
        var gammaOld = false   // the copy's gamma statistics came from another version of the key decision (or none is recorded): they are dropped
        try {
            DataInputStream(ByteArrayInputStream(bytes)).use { i ->
                if (i.readInt() != MAGIC || i.readInt() != VERSION) return false
                val n = i.readInt()
                if (n < 0 || n > 64) return false
                repeat(n) {
                    val k = i.readInt(); val ng = i.readDouble(); val m = i.readDouble()
                    val l = WordLearner(WordWeights.defaults(ng, m))
                    if (!l.decode(DoubleArray(WordLearner.STORED) { i.readDouble() })) return false
                    blocks.add(k to l)
                }
                val ga = DoubleArray(GammaLearner.STORED) { i.readDouble() }
                val gv = try { i.readInt() } catch (_: java.io.EOFException) { 0 }
                if (gv != dev.vibeboard.engine.decode.KeyDecision.VERSION) gammaOld = true
                else if (!g.decode(ga)) return false
            }
        } catch (_: Exception) { return false }
        for ((k, old) in blocks) {
            val cur = words[k]
            if (cur == null || cur.events == 0L || cur.w0 != old.w0) words[k] = old
            else { add(cur.sums, old.sums); cur.signals += old.signals; cur.strongEvents += old.strongEvents; cur.keptEvents += old.keptEvents; cur.events += old.events }
        }
        if (gammaOld) gammaResets++
        if (gamma.taps == 0L) gamma.decode(g.encode())
        else { add(gamma.sums, g.sums); gamma.signals += g.signals; gamma.strongTaps += g.strongTaps; gamma.keptTaps += g.keptTaps; gamma.taps += g.taps }
        while (words.size > MAX_MODELS) words.remove(words.keys.first())
        changes++
        return true
    }

    private fun add(a: dev.vibeboard.engine.learn.LogitSums, b: dev.vibeboard.engine.learn.LogitSums) {
        for (j in a.h.indices) a.h[j] += b.h[j]
        for (j in a.b.indices) a.b[j] += b.b[j]
        a.nEff += b.nEff
    }

    override fun encodeForTransport(): ByteArray = encode()

    companion object {
        const val MAX_MODELS = 3
        const val MAGIC = 0x56424c57   // "VBLW"
        const val VERSION = 1
    }
}

/** The numbers of a judged word the learner needs, kept in memory with the word's log event so that a later lesson of the review screen can be learned too. */
class LearnRow(val key: Int, val w0: WordWeights, val alts: List<Alt>, val letters: Int, val unknown: Boolean, val idx: IntArray, val lit: Int)

/**
 * The on-device learner of the decision weights (docs/engine-decoder.md, section "Learned decision weights"). It learns in every field where something may
 * be kept ([Keep]; never from a private field), always (shadow); the setting [PREF] (off by default) makes what it learned live for the word decision
 * (CascadeLive / the mixture) and the key targets' gamma. Stored encrypted in files/vibeboard/learner.bin with its own keys (only while the phone is
 * unlocked), in the backup copy and file only when the learned-data backup is on, erased by "Reset learned weights" and with all collected data.
 */
object VbLearner {
    const val PREF = "vb_learned_weights"
    const val DEFAULT = false
    val model = LearnerModel()

    /** the setting (set by Suggest before every decision, like the decoder's switches) */
    @Volatile @JvmField var live = false
    @Volatile private var loaded = false

    private class Rt(val app: Context) {
        private var storeObj: SecureStore? = null
        @Synchronized fun store(): SecureStore = storeObj ?: SecureStore(File(VbCollect.credentialFilesDir(app), "vibeboard/learner.bin"),
            KeystoreCipher(app, "vb_learner_v1", "vb_learner_open_v1"), model, { SystemClock.uptimeMillis() },
            { !(lockedForTest ?: KeystoreCipher.isDeviceLocked(app)) }).also { storeObj = it }
        @Volatile var saveScheduled = false
    }
    @Volatile private var rt: Rt? = null
    private val executor: ScheduledExecutorService by lazy {
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "vb-learner").also { it.isDaemon = true; it.priority = Thread.MIN_PRIORITY } }
    }
    /** tests: the lock state the store sees (null: the real one) */
    @Volatile @JvmField var lockedForTest: Boolean? = null
    /** tests: run the learner's work on the calling thread */
    @Volatile @JvmField var inlineForTest = false
    private fun run(job: () -> Unit) {
        val r = Runnable { try { job() } catch (_: Throwable) {} }
        if (inlineForTest) r.run() else try { executor.execute(r) } catch (_: Throwable) {}
    }

    @JvmStatic fun init(context: Context) {
        val app = context.applicationContext
        if (rt?.app === app) return
        val r = Rt(app)
        rt = r
        run { load(r) }
    }

    private fun load(r: Rt) {
        val st = r.store()
        if (st.load() != SecureStore.State.READY) return
        loaded = true
        try { LearnedBackup.of(r.app).afterLoad(BackupTransport.Part.LEARNER, st) } catch (_: Throwable) {}
    }

    // ---- the decisions (any thread; never blocks)

    private fun keyOf(p: dev.vibeboard.llm.ModelProfile) = p.id.hashCode()
    private fun defaultsOf(p: dev.vibeboard.llm.ModelProfile) = WordWeights.defaults(p.ngramWeight, p.modelWeight)

    /** the word weights a live decision uses with the model [p]: null with the switch off, before the store is read, or while nothing was learned (the defaults then act) */
    @JvmStatic fun liveWord(p: dev.vibeboard.llm.ModelProfile): WordWeights? {
        if (!live || !loaded) return null
        if (dev.vibeboard.llm.MixWeights.isCustom()) return null   // the user's own mixture weights win over the learned ones (the learner keeps learning in shadow)
        val l = model.word(keyOf(p), defaultsOf(p), create = false) ?: return null
        return synchronized(model) { if (l.isDefault()) null else l.weights() }
    }

    /** the gamma the key targets use: null with the switch off or while nothing was learned */
    @JvmStatic fun liveGamma(): Double? {
        if (!live || !loaded) return null
        val g = synchronized(model) { model.gamma.applied }
        return if (g == model.gamma.g0) null else g
    }

    // ---- learning

    private fun norm(s: String) = s.lowercase().replace("'", "").replace("’", "")

    /**
     * A word's log event was completed (TuningLog.finish, collector's thread): its numbers go to the learner's thread. Only words the model scored with
     * the candidates the mixture looks at, whose final word is known and among them, in a field where something may be kept.
     */
    @JvmStatic fun onWord(fieldClass: Int, d: DecoderEvent, strings: List<String>, outcome: TuningOutcome, how: Int) {
        if (Quiet.on || fieldClass != FieldClass.NORMAL.id || !Keep.allowed() || !loaded) return
        val row = rowOf(d, strings) ?: return
        d.learnRow = row
        val y = finalOf(row, d.finalIndex, d.finalIsTyped) ?: return
        val com = d.candidates.indexOfFirst { it.equalsCommitted }
        val acting: Int? = when { com < 0 -> null; com == row.lit || d.candidates[com].equalsTyped -> -1; else -> row.idx.indexOf(com).takeIf { it >= 0 } }
        val signal = outcome.undone || outcome.fixedLater || outcome.commitKind == CommitKind.PICK ||
            how == CorrHow.RESTORED || how == CorrHow.PICKED || how == CorrHow.RETYPED
        run { learn(row, y, signal, acting) }
    }

    /** The review screen taught the final word of an event still in memory ([TaughtOutcome]): a signal of its own. */
    @JvmStatic fun onTaught(d: DecoderEvent?, taught: IntArray?) {
        val row = d?.learnRow ?: return
        if (Quiet.on || taught == null || taught.size < TaughtOutcome.SIZE || !loaded || !Keep.allowed()) return
        val y = finalOf(row, taught[3], taught[1]) ?: return
        run { learn(row, y, true, null) }
    }

    private fun finalOf(row: LearnRow, finalIndex: Int, finalIsTyped: Int): Int? = when {
        finalIsTyped == 1 || finalIndex == row.lit -> -1
        finalIndex < 0 -> null
        else -> row.idx.indexOf(finalIndex).takeIf { it >= 0 }
    }

    private fun rowOf(d: DecoderEvent, strings: List<String>): LearnRow? {
        val c = d.cascade ?: return null
        if (c.setMask == 0) return null
        val lit = d.candidates.indexOfFirst { it.isLiteral }
        if (lit < 0) return null
        fun lm(j: Int): Double? = d.candidates[j].lmWholeWordLogprob?.takeIf { it.isFinite() }?.toDouble()
        val litM = lm(lit) ?: return null
        val litText = strings.getOrNull(lit) ?: return null
        fun user(j: Int) = (d.candidates[j].userLp ?: 0f).toDouble()
        fun base(j: Int) = (d.candidates[j].ngramLp ?: d.candidates[j].uniLp).toDouble() - user(j)
        val idx = d.candidates.indices.filter { j -> j != lit && j < 31 && (c.setMask shr j) and 1 != 0 && lm(j) != null && strings.getOrNull(j).let { it != null && it != litText } }
        val lc = d.candidates[lit]
        val alts = idx.map { j -> val h = d.candidates[j]
            Alt((h.touchLl - lc.touchLl).toDouble(), base(j) - base(lit), user(j) - user(lit), lm(j)!! - litM, norm(strings[j]) == norm(litText)) }
        val p = dev.vibeboard.llm.ModelProfiles.active
        return LearnRow(keyOf(p), defaultsOf(p), alts, WordWeights.letters(litText), d.literalUnknown, idx.toIntArray(), lit)
    }

    private fun learn(row: LearnRow, y: Int, signal: Boolean, acting: Int?) {
        synchronized(model) {
            val l = model.word(row.key, row.w0, create = true) ?: return
            l.observe(row.alts, row.letters, row.unknown, y, signal, acting)
            model.touched()
        }
        scheduleSave()
    }

    /**
     * A labeled tap (Stats.addLabel, behind [Keep]): [dTouch] / [dPrior] the label's touch term and prior log-probability minus its nearest plausible
     * competitor's; [explicit] the word's label came from the user (picked, corrected); [registeredDefault] the key that registered is the one the default
     * gamma prefers of the two.
     */
    @JvmStatic fun onTap(dTouch: Double, dPrior: Double, explicit: Boolean, registeredDefault: Boolean) {
        if (Quiet.on || !loaded || !dTouch.isFinite() || !dPrior.isFinite() || !Keep.allowed()) return
        run {
            synchronized(model) { model.gamma.observe(dTouch, dPrior, explicit, registeredDefault); model.touched() }
            scheduleSave()
        }
    }

    private fun scheduleSave() {
        val r = rt ?: return
        if (inlineForTest || r.saveScheduled) return
        r.saveScheduled = true
        try {
            executor.schedule({
                r.saveScheduled = false
                try { val st = r.store(); if (st.save(force = true)) LearnedBackup.of(r.app).afterSave(BackupTransport.Part.LEARNER, st) } catch (_: Throwable) {}
            }, SAVE_DELAY_S, TimeUnit.SECONDS)
        } catch (_: Throwable) { r.saveScheduled = false }
    }

    // ---- settings screen and export (numbers only)

    class Summary(val model: WordWeights?, val defaults: WordWeights?, val strong: Long, val kept: Long, val changed: Long, val gamma: Double, val gammaDefault: Double,
                  val gammaTaps: Long, val live: Boolean)

    /** what the learner holds for the active model (null weights: nothing learned for it yet) */
    @JvmStatic fun summary(): Summary {
        val p = dev.vibeboard.llm.ModelProfiles.active
        return synchronized(model) {
            val l = model.word(keyOf(p), defaultsOf(p), create = false)
            Summary(l?.weights(), defaultsOf(p), l?.strongEvents ?: 0, l?.keptEvents ?: 0, l?.changed ?: 0, model.gamma.applied, model.gamma.g0,
                model.gamma.strongTaps + model.gamma.keptTaps, live)
        }
    }

    private fun f(v: Double) = String.format(java.util.Locale.ROOT, "%.3f", v)
    private fun ws(w: WordWeights) = listOf(w.ngram, w.user, w.model, w.kWord, w.kUnknown, w.kShort).joinToString(",") { f(it) }

    /** schema 27, numbers only: `mix_weights_in_effect` "ngram,model" as the word decision uses them now; `mix_weights_custom` 1 when they are the user's own */
    @JvmStatic fun exportMix(out: MutableMap<String, String>, liveNow: Boolean) {
        val p = dev.vibeboard.llm.ModelProfiles.active
        val custom = dev.vibeboard.llm.MixWeights.isCustom()
        val lw = if (liveNow && !custom) liveWord(p) else null
        out["mix_weights_fields"] = "ngram,model"
        out["mix_weights_in_effect"] = if (lw != null) dev.vibeboard.llm.MixWeights.pair(lw.ngram, lw.model)
            else dev.vibeboard.llm.MixWeights.pair(dev.vibeboard.llm.MixWeights.ngram(p), dev.vibeboard.llm.MixWeights.model(p))
        out["mix_weights_custom"] = if (custom) "1" else "0"
        // schema 28: the replacement margin of the mixture as it applies to a lexicon word (the user's while custom, else the learned one while it acts, else the default)
        out["mix_margin_in_effect"] = dev.vibeboard.llm.MixWeights.format(if (lw != null) lw.kWord else dev.vibeboard.llm.MixWeights.margin(dev.vibeboard.engine.decode.CascadeRule.MIX_MARGIN))
    }

    /** export fields (schema 26), numbers only: per model block (in order of last use) its values, estimate, defaults and counts; gamma's */
    @JvmStatic fun exportMeta(out: MutableMap<String, String>, liveNow: Boolean) {
        // schema 27: the word weights the decision uses now (the user's custom ones, else the learned ones while they act, else the catalog's) and whether they are custom
        exportMix(out, liveNow)
        // schema 33: the key decision's context weight in effect and whether it is the user's own; the version of its touch term (the learner's gamma statistics belong to one version)
        out["key_gamma_in_effect"] = String.format(java.util.Locale.ROOT, "%.3f", dev.vibeboard.engine.KeyPriors.gammaInEffect())
        out["key_gamma_custom"] = if (dev.vibeboard.engine.ContextWeight.custom() != null) "1" else "0"
        out["key_decision_version"] = dev.vibeboard.engine.decode.KeyDecision.VERSION.toString()
        out["learner_gamma_resets"] = model.gammaResets.toString()
        synchronized(model) {
            out["learner_mode"] = if (liveNow) "live" else "shadow"
            out["learner_fields"] = "ngram,user,model,k_word,k_unknown,k_short"
            var i = 0
            model.withWords { m ->
                for ((_, l) in m) {
                    val p = "learner_word$i"
                    out["${p}_applied"] = ws(l.weights()); out["${p}_estimate"] = ws(l.estimate()); out["${p}_defaults"] = ws(l.w0)
                    out["${p}_counts"] = listOf(l.events, l.strongEvents, l.keptEvents, l.fallbacks, l.changed, l.changedLearned, l.changedDefault, l.changedNeither).joinToString(",")
                    out["${p}_evidence"] = f(l.sums.nEff) + "," + f(l.signals)
                    i++
                }
            }
            out["learner_word_counts_fields"] = "events,signal_events,kept_events,fallbacks,would_change,changed_user_learned,changed_user_default,changed_user_neither"
            val g = model.gamma
            out["learner_gamma"] = f(g.applied) + "," + f(g.estimate()) + "," + f(g.g0)
            out["learner_gamma_counts"] = listOf(g.taps, g.strongTaps, g.keptTaps, g.changed).joinToString(",")
        }
    }

    /** "Reset learned weights": memory, file and backup copy */
    @JvmStatic fun reset() {
        model.clear()
        val r = rt ?: return
        run { r.store().erase(); try { LearnedBackup.of(r.app).delete(BackupTransport.Part.LEARNER) } catch (_: Throwable) {} }
    }

    @JvmStatic fun backupPrefChanged() { val r = rt ?: return; run { try { LearnedBackup.of(r.app).sync(BackupTransport.Part.LEARNER, r.store()) } catch (_: Throwable) {} } }
    @JvmStatic fun transportBytes(): ByteArray? = try { rt?.store()?.let { if (it.load() == SecureStore.State.READY) { loaded = true; it.transportBytes() } else null } } catch (_: Throwable) { null }
    @JvmStatic fun canImport(): Boolean = try { rt?.store()?.load() == SecureStore.State.READY } catch (_: Throwable) { false }
    @JvmStatic fun importOlder(bytes: ByteArray): SecureStore.ImportResult = try {
        rt?.store()?.let { if (it.load() == SecureStore.State.READY) { loaded = true; it.importOlder(bytes) } else SecureStore.ImportResult.NOT_READY } ?: SecureStore.ImportResult.NOT_READY
    } catch (_: Throwable) { SecureStore.ImportResult.NOT_READY }

    @JvmStatic fun saveNowForTest() { val r = rt ?: return; r.store().save(force = true, minIntervalMs = 0) }
    @JvmStatic fun resetForTest() { rt = null; loaded = false; live = false; model.clear() }
    @JvmStatic fun markLoadedForTest() { loaded = true }

    private const val SAVE_DELAY_S = 60L
}
