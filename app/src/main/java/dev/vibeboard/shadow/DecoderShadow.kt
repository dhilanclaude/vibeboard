// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import android.content.Context
import android.os.SystemClock
import dev.vibeboard.collect.Cpu
import dev.vibeboard.collect.DecoderCandidate
import dev.vibeboard.collect.DecoderEvent
import dev.vibeboard.collect.KeyGeometry
import dev.vibeboard.collect.Tap
import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.CharModel
import dev.vibeboard.engine.decode.Decoder
import dev.vibeboard.engine.decode.DecoderParams
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.AssetLm
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.NgramAsset
import dev.vibeboard.engine.decode.UnigramLm
import dev.vibeboard.engine.decode.UserWords
import dev.vibeboard.glue.DecoderHook
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.latin.RichInputMethodManager
import helium314.keyboard.latin.utils.prefs
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** The taps of one token, copied on the main thread: touch points in keyboard px and the geometry they were made under. */
class CapturedTouches(val xs: DoubleArray, val ys: DoubleArray, val geometry: KeyGeometry, val live: Boolean = false, val liveReason: Int = LiveWhy.NOT_ASKED,
                      /** what Suggest noted for this word (previous words, user dictionaries, the keyboard's own autocorrection) and the string the live decision output; references only, read on the decoder thread */
                      val note: LiveDecoder.ShadowNote? = null, val liveOut: String? = null,
                      /** the cascade's record of the live decision (status and change), read at the commit; the shadow adds what the cascade would do */
                      val cascade: dev.vibeboard.collect.CascadeLog? = null,
                      /** the model request for this word (CascadeLive.noteCommit: live or every-word shadow), and whether every-word asking was on at the commit (schema 17) */
                      val answer: dev.vibeboard.collect.ModelAnswer? = null, val askingOn: Boolean = false,
                      /** schema 38: why the model was or was not in play at the word's last decision ([dev.vibeboard.glue.ModelWhy]) */
                      val modelWhy: Int = -1,
                      /** the spelling-channel edit kinds of the live output (LiveDecoder.spellFor at the commit) */
                      val spell: String? = null)

/**
 * Shadow mode of the word decoder: for every committed token whose taps are known it runs the decoder (unigram model of the keyboard's
 * own dictionary words, the user's touch model) and logs, in numbers only, what it would have done, attached to the token's tuning-log
 * event. It changes nothing the user sees: nothing here touches the text, the suggestions or the key handling, the work runs on its own
 * low-priority thread, and every entry point swallows its exceptions. Setting [PREF] (default on) switches it off completely.
 *
 * The lexicon is built once in the background ([start]) and rebuilt when the main dictionary or the personal dictionary changes; until it is
 * ready the decoder does not run. Where the work happens: [capture] (main thread, copies the points), [run] (decoder thread).
 */
object DecoderShadow : DecoderHook {
    const val PREF = "vb_decoder_shadow"
    const val DEFAULT = true
    const val REBUILD_MS = 3 * 60 * 1000L
    const val EARLY_REBUILD_MS = 20 * 1000L
    /** candidates logged per token: this many decoder words (not the literal) plus the literal */
    const val TOP_WORDS = 5
    const val NGRAM_ASSET = "ngram-en.bin"
    /** the second, large vocabulary of the run-together rule (assets/bigvocab-en.bin, a dev.vibeboard.engine.decode.BloomSet; docs section "A second, large dictionary for the run-together rule") */
    const val BIGVOCAB_ASSET = "bigvocab-en.bin"

    @Volatile @JvmField var enabled = DEFAULT
    /** the experimental switch vb_decoder_corrects: the live decision needs the lexicon and the touch model too */
    @Volatile @JvmField var liveCorrects = false
    /** swipe typing (vb_swipe_typing) uses the lexicon, the n-gram asset and the trie of user words too */
    @Volatile @JvmField var swipeOn = false
    /** the missing-space repair is in play (SpaceRepair): it decodes with the live decoder, so the lexicon and the n-gram are loaded for it too */
    @Volatile @JvmField var repairOn = false

    private class LexState(val lexicon: Lexicon, val chars: CharModel, val mainKey: String, val personalPrint: Long, val compounds: dev.vibeboard.engine.decode.CompoundLexicon? = null) {
        @Volatile var asset: NgramAsset? = null
        @Volatile var ngramStatus = NgramStatus.NOT_REQUESTED
        /** the language of the dictionary this lexicon was built from: the n-gram asset is English only and follows it */
        @Volatile var lang = ""
    }

    @Volatile private var app: Context? = null
    @Volatile private var lex: LexState? = null
    @Volatile private var building = false
    @Volatile private var lastCheckMs = 0L

    private class Entry(val kg: KeyboardGeometry?, val touch: ShadowTouchModel?)
    private val touchModels = ConcurrentHashMap<String, Entry>()
    private val touchRequested = ConcurrentHashMap<String, Long>()
    private val usable = ConcurrentHashMap<String, KeyboardGeometry>()
    /** signatures of layouts without the 26 letters (symbols, numbers): a ConcurrentHashMap cannot hold a null, so they are remembered here */
    private val unusable = ConcurrentHashMap.newKeySet<String>()

    // decoder thread only
    private var decoder: Decoder? = null
    private var decoderLex: Lexicon? = null
    private var decoderTouch: ShadowTouchModel? = null
    private var decoderAsset: NgramAsset? = null
    /** the same decoder with the OTHER setting of the spelling channel, built and run only while "Let the keyboard choose" is comparing the two (dev.vibeboard.auto.AutoSettings.spellWanted) */
    private var decoderAlt: Decoder? = null
    private var decoderAltLex: Lexicon? = null
    private var decoderAltTouch: ShadowTouchModel? = null
    private var decoderAltAsset: NgramAsset? = null
    private var shadowUni: UnigramLm? = null

    private val thread by lazy {
        Executors.newSingleThreadExecutor { r -> Thread(r, "vb-decoder").also { it.isDaemon = true; it.priority = Thread.MIN_PRIORITY } }
    }
    private val builder by lazy {
        Executors.newSingleThreadExecutor { r -> Thread(r, "vb-lexicon").also { it.isDaemon = true; it.priority = Thread.MIN_PRIORITY } }
    }

    /** Runs [block] on the decoder thread (the glue uses it for [run]). */
    /** tests: run the decoder jobs on the calling thread */
    @Volatile @JvmField var inlineForTest = false
    val executor: java.util.concurrent.Executor = java.util.concurrent.Executor { r -> if (inlineForTest) r.run() else thread.execute(r) }

    val lexiconSize: Int get() = lex?.lexicon?.size ?: 0
    /** the decoder's lexicon (the dictionaries' words; null: not built), read only, any thread; the personal store judges new strings against it (SlipEvidence) */
    @JvmStatic fun mainLexicon(): Lexicon? = lex?.lexicon
    /** whether [w] (lower case) is a word of the main lexicon (false while it is not built) */
    @JvmStatic fun isLexiconWord(w: String): Boolean = (lex?.lexicon?.indexOf(w) ?: -1) >= 0

    /**
     * The next-word starters need the n-gram asset, which is otherwise requested by the first typed word or at the field start AFTER the lexicon exists: the very first field after the
     * process started found none and showed nothing until the next field. Called (main thread) where the starters find no tables: asks for the asset now (a no-op when it was asked for).
     */
    @JvmStatic fun wantNgramForPredictions() { try { if (VbCollect.fieldClassId() == dev.vibeboard.collect.FieldClass.NORMAL.id) lex?.let { wantNgram(it) } } catch (_: Throwable) {} }

    /** Schema 41 (numbers only): the personal store knows [word] (kept at least twice, or vouched). The keyboard's history is not asked: a word committed just now is in it. */
    @JvmStatic fun userStoreHas(word: String): Boolean =
        dev.vibeboard.personal.VbPersonal.modelForUse()?.entryOf(word)?.let { it[2] == 1 || it[2] == 3 } == true
    /** the phone lexicon (null: not built); the right-context check of the previous word looks up real-word neighbors in it (any thread, read only) */
    @JvmStatic fun lexiconNow(): dev.vibeboard.engine.decode.Lexicon? = lex?.lexicon


    @Volatile private var lastAttemptMs = 0L

    /** The setting was read (every field start): switching off frees the lexicon, switching on (or a lexicon that is missing) starts a build, at most every [REBUILD_MS]. */
    @JvmStatic fun applyPref(shadow: Boolean, corrects: Boolean = false, swipe: Boolean = false, repair: Boolean = false) {
        enabled = shadow; liveCorrects = corrects; swipeOn = swipe; repairOn = repair
        if (!shadow && !corrects && !swipe && !repair) { if (lex != null || touchModels.isNotEmpty()) reset(); return }
        val now = SystemClock.uptimeMillis()
        if (lex == null && app != null && !building && now - lastAttemptMs > REBUILD_MS) { lastAttemptMs = now; scheduleLexicon() }
        val ls = lex
        val ctx = app
        if ((corrects || swipe || repair) && ls != null && ctx != null && ls.ngramStatus == NgramStatus.NOT_REQUESTED) {
            ls.ngramStatus = NgramStatus.LOADING
            try { builder.execute { try { loadNgram(ctx, ls, currentLocale()) } catch (_: Throwable) { ls.ngramStatus = NgramStatus.FAILED } } } catch (_: Throwable) { ls.ngramStatus = NgramStatus.NOT_REQUESTED }
        }
    }
    // ---- lexicon

    /** From the collection's start (a few seconds after the service is created). Builds the lexicon in the background if the setting is on. */
    @JvmStatic fun start(context: Context) {
        try { app = context.applicationContext } catch (_: Throwable) { return }
        startMs = now(); lastRetryMs.set(startMs)   // the retries (no lexicon) count from this first attempt
        if (enabled || liveCorrects || swipeOn || repairOn) { lastAttemptMs = SystemClock.uptimeMillis(); scheduleLexicon() }
    }

    /** the lexicon, the n-gram and the user words are needed for the text while the decoder decides, repairs spaces or reads swipes; else only the shadow reads them */
    private fun lexStage() = if (liveCorrects || swipeOn || repairOn) Cpu.Stage.LEXICON else Cpu.Stage.DECODER_SHADOW

    /** whether the keyboard's own main dictionary file for the current language exists (false in the first process after an install, for the first seconds) */
    @JvmStatic fun ownDictionaryPresent(ctx: Context): Boolean =
        try { DictionarySources.mainDictFile(ctx.applicationContext, currentLocale()) != null } catch (_: Throwable) { false }

    /** the builds scheduled so far: a swipe that waits for the lexicon starts one when none was tried, and gives up when one was tried and left nothing */
    private val attempts = java.util.concurrent.atomic.AtomicInteger(0)

    /** whether a lexicon can still come: it exists, a build is in flight, or none was tried yet (the decoder is not started or has not been asked) */
    @JvmStatic fun lexiconComing(): Boolean = lex != null || building || app == null || attempts.get() == 0

    /**
     * Blocks the calling thread (the input handler thread of a swipe, never the main thread) until the lexicon exists, for at most [maxMs]. Starts a build when none was
     * tried yet; returns false at once when a build was tried and left no lexicon (no main dictionary file: waiting would not help), and after [maxMs] when it is still building.
     */
    @JvmStatic fun awaitLexicon(maxMs: Long): Boolean {
        val end = System.nanoTime() + maxMs * 1_000_000L
        var kicked = false
        while (true) {
            if (lex != null) return true
            if (System.nanoTime() >= end) return false
            if (app != null && !building && lex == null) {
                if (attempts.get() == 0 && !kicked) { kicked = true; scheduleLexicon() }
                else if (attempts.get() > 0) return lex != null
            }
            try { Thread.sleep(10) } catch (_: InterruptedException) { return lex != null }
        }
    }

    private fun scheduleLexicon(retryNo: Int = 0) {
        val ctx = app ?: return
        if (building) return
        building = true
        attempts.incrementAndGet()
        try {
            builder.execute {
                val t0 = System.nanoTime()
                val cpu0 = Cpu.begin()
                try {
                    buildThreadForTest = Thread.currentThread()
                    val hook = buildForTest
                    if (hook != null) hook(ctx) else buildLexicon(ctx)
                } catch (_: Throwable) { Timing.record("decoder_lexicon_failed", 0f, 1) } finally { building = false; Cpu.end(lexStage(), cpu0) }
                if (retryNo > 0) Timing.record("decoder_lexicon_retry", (System.nanoTime() - t0) / 1e6f, retryNo)
            }
        } catch (_: Throwable) { building = false }
    }

    // ---- retry while there is no lexicon
    // The first build runs a few seconds after the process starts and finds no extracted main dictionary when the keyboard has not written it yet (first
    // process after an install) or the settings screen just deleted it. The periodic check in [refreshLexiconIfDue] needs a lexicon, so without one nothing
    // would ever build again: [retryLexiconIfDue] (from [wanted], which the typing path asks for every word) schedules a new build on the builder thread.

    /** the retry interval during the first [RETRY_FAST_WINDOW_MS] after the process start, and after it */
    const val RETRY_FAST_MS = 15 * 1000L
    const val RETRY_SLOW_MS = 60 * 1000L
    const val RETRY_FAST_WINDOW_MS = 2 * 60 * 1000L
    /** [now] when the collection started the decoder (0 = not yet seen) and of the latest build attempt (the first one included) */
    @Volatile private var startMs = 0L
    private val lastRetryMs = java.util.concurrent.atomic.AtomicLong(0L)
    private val retryCount = java.util.concurrent.atomic.AtomicInteger(0)
    /** tests: replaces the build itself (it runs on the builder thread like the real one) and tells which thread ran it */
    @Volatile @JvmField var buildForTest: ((Context) -> Unit)? = null
    @Volatile @JvmField var buildThreadForTest: Thread? = null

    /**
     * No lexicon yet: asks for a new build if the interval since the previous attempt has passed (every [RETRY_FAST_MS] in the first [RETRY_FAST_WINDOW_MS]
     * after the start, then every [RETRY_SLOW_MS]). Cheap (a few volatile reads, no work on the calling thread); the build runs on the builder thread and
     * never overlaps another one. Does nothing once a lexicon exists: the check of [refreshLexiconIfDue] takes over.
     */
    private fun retryLexiconIfDue() {
        if (lex != null || building || app == null) return
        val t = now()
        if (startMs == 0L) startMs = t
        val last = lastRetryMs.get()
        val gap = if (t - startMs < RETRY_FAST_WINDOW_MS) RETRY_FAST_MS else RETRY_SLOW_MS
        if (t - last < gap || !lastRetryMs.compareAndSet(last, t)) return
        scheduleLexicon(retryCount.incrementAndGet())
    }

    /** tests: forgets the retry state (the process start is taken again at the next call) */
    @JvmStatic fun resetRetryForTest() { startMs = 0L; lastRetryMs.set(0L); retryCount.set(0); buildForTest = null; buildThreadForTest = null }

    /** tests: returns when everything queued on the builder thread so far has run */
    @JvmStatic fun awaitBuilderForTest() { try { builder.submit {}.get(120, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Throwable) {} }   // a real lexicon build in flight can take far longer than 10 s on a loaded machine; the limit only ends a hang
    /** tests: returns when every decoder job queued so far has run (and so has what it handed to the collection's thread); the timeout only guards against a hang */
    @JvmStatic fun awaitDecoderForTest() { try { thread.submit {}.get(60, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Throwable) {}; VbCollect.drainForTest() }
    @JvmStatic fun retriggerForTest() = retryLexiconIfDue()

    private fun currentLocale(): Locale = try { RichInputMethodManager.getInstance().currentSubtypeLocale } catch (_: Throwable) { Locale.getDefault() }

    const val CHARS_EXTRA_ASSET = "chars-extra-en.txt"

    /**
     * Strings the character model (the probability of an unknown string) learns from besides the lexicon: names, slang, product names and jargon that are frequent in the cleared corpora
     * of the n-gram asset but not in the keyboard's dictionary (assets/chars-extra-en.txt, one per line), English only. Missing file: none, as before.
     */
    private fun charExtras(ctx: Context, locale: Locale): List<Pair<String, Double>> {
        if (locale.language != "en") return emptyList()
        return try { ctx.assets.open(CHARS_EXTRA_ASSET).bufferedReader().useLines { ls -> ls.filter { it.isNotBlank() }.map { it.trim() to 1.0 }.toList() } }
        catch (_: Throwable) { Timing.record("decoder_chars_extra_missing", 0f, 1); emptyList() }
    }

    private fun buildLexicon(ctx: Context) {
        val t0 = System.nanoTime()
        val locale = currentLocale()
        // the keyboard's own file if it exists, else the decoder's private copy of the bundled dictionary (the keyboard's file may be deleted by the settings cleanup while it stays mapped)
        val source = DictionarySources.mainSource(ctx, locale) ?: run { Timing.record("decoder_lexicon_nodict", 0f, 1); return }
        val file = source.file
        if (source.isPrivate) Timing.record("decoder_lexicon_source_private", 0f, 1)
        val key = DictionarySources.identity(file) ?: run { Timing.record("decoder_lexicon_noheader", 0f, 1); return }
        val cacheFile = File(File(ctx.filesDir, "vibeboard"), "decoder-lexicon.bin")
        var main = LexiconCache.read(cacheFile, key)
        // the dictionary's hyphenated words (section "Hyphens"), cached beside the lexicon: the lexicon's cache holds no hyphenated words
        val hyFile = File(File(ctx.filesDir, "vibeboard"), "decoder-hyphenated.bin")
        var hyphenated = LexiconCache.read(hyFile, key)
        if (main == null || hyphenated == null) {
            val raw = DictionarySources.readMain(file, locale)
            if (raw.isEmpty()) { Timing.record("decoder_lexicon_empty", 0f, 1); return }
            val merged = LexiconBuilder.merge(raw)
            hyphenated = LexiconBuilder.hyphenated(raw)
            LexiconCache.write(cacheFile, key, merged)
            LexiconCache.write(hyFile, key, hyphenated)
            main = merged
        }
        val personal = DictionarySources.personal(ctx, locale)
        val lexicon = LexiconBuilder.toLexicon(LexiconBuilder.merge(main, personal))
        val state = LexState(lexicon, CharModel(lexicon.words, 1.0, 3, charExtras(ctx, locale)), key, LexiconBuilder.fingerprint(personal),
            try { dev.vibeboard.engine.decode.CompoundLexicon.build(lexicon, hyphenated) } catch (_: Throwable) { null })
        // the n-gram asset follows the language of the lexicon: a rebuilt lexicon of the same language keeps what was loaded (or found missing) instead of reading
        // the file again; another language drops the asset (English only: status 3) and a return to English loads it again at the next need
        state.lang = locale.language
        adoptNgram(lex, state)
        if ((liveCorrects || swipeOn || repairOn) && state.ngramStatus == NgramStatus.NOT_REQUESTED) loadNgram(ctx, state, locale)
        lex = state
        Timing.record("decoder_lexicon_build", (System.nanoTime() - t0) / 1e6f, lexicon.size)
    }

    /** The n-gram asset of a rebuilt lexicon: kept for the same language, dropped for another (English only: status 3), loaded again at the next need after a return to English. */
    private fun adoptNgram(old: LexState?, state: LexState) {
        if (state.lang != "en") { state.ngramStatus = NgramStatus.NOT_ENGLISH; return }
        if (old != null && old.lang == state.lang && old.ngramStatus != NgramStatus.LOADING && old.ngramStatus != NgramStatus.NOT_REQUESTED) { state.asset = old.asset; state.ngramStatus = old.ngramStatus }
    }

    /** The bundled background n-gram (assets/ngram-en.bin), only for the live decision and only for English; a missing or damaged file leaves the unigram model and says why. */
    private fun loadNgram(ctx: Context, ls: LexState, locale: Locale) {
        if (locale.language != "en") { ls.ngramStatus = NgramStatus.NOT_ENGLISH; dev.vibeboard.engine.decode.SplitVocab.set = null; return }
        // the second vocabulary of the run-together rule: a missing or damaged file leaves the rule as it is without it (numbers only: a timing stage)
        try { dev.vibeboard.engine.decode.SplitVocab.set = ctx.assets.open(BIGVOCAB_ASSET).use { dev.vibeboard.engine.decode.BloomSet.read(it) } }
        catch (_: Throwable) { dev.vibeboard.engine.decode.SplitVocab.set = null; Timing.record("decoder_bigvocab_missing", 0f, 1) }
        val t0 = System.nanoTime()
        try {
            ls.asset = ctx.assets.open(NGRAM_ASSET).use { NgramAsset.read(it) }
            ls.ngramStatus = NgramStatus.LOADED
            Timing.record("decoder_ngram_load", (System.nanoTime() - t0) / 1e6f, ls.asset!!.sizeBytes)
        } catch (_: java.io.FileNotFoundException) { ls.ngramStatus = NgramStatus.MISSING; Timing.record("decoder_ngram_missing", 0f, 1)
        } catch (_: Throwable) { ls.ngramStatus = NgramStatus.FAILED; Timing.record("decoder_ngram_failed", 0f, 1) }
    }

    /** Cheap check, at most every [REBUILD_MS]: has the main or the personal dictionary changed since the lexicon was built? Then rebuild (background). */
    private fun refreshLexiconIfDue(now: Long) {
        if (now - lastCheckMs < REBUILD_MS) return
        lastCheckMs = now
        val ctx = app ?: return
        val cur = lex ?: return
        try {
            builder.execute {
                try {
                    val locale = currentLocale()
                    val file = DictionarySources.mainDictFile(ctx, locale)
                    val key = file?.let { DictionarySources.identity(it) }
                    val print = LexiconBuilder.fingerprint(DictionarySources.personal(ctx, locale))
                    if (key != null && (key != cur.mainKey || print != cur.personalPrint) && !building) {
                        building = true
                        try { buildLexicon(ctx) } finally { building = false }
                    }
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    // ---- the user's own words (history, personal, contacts): a small second trie next to the phone lexicon

    /** the user words found for one phone lexicon: [words] holds only words that lexicon does not (null: none) */
    /** [words]: the keyboard's user dictionaries and the personal store's known words; [base]: without the store (fields where the store is not used: e-mail, address, ...) */
    private class UserLex(val main: Lexicon, val words: Lexicon?, val base: Lexicon?)
    @Volatile private var userLex: UserLex? = null
    @Volatile private var userBuilding = false
    /** start of the latest walk of the user dictionaries, 0 = none yet */
    @Volatile private var lastWalkStartMs = 0L
    /** the trie is out of date (missing, built for another lexicon, older than [USER_REFRESH_MS], or a typed word turned out to be known but is not in it) and waits for an idle moment */
    @Volatile private var userStale = false
    @Volatile private var userMain: Lexicon? = null
    @Volatile private var userSource: UserDict? = null
    @Volatile private var lastKeyMs = 0L
    private val idlePosted = java.util.concurrent.atomic.AtomicBoolean(false)
    private val mainHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    /** tests: the clock */
    @Volatile @JvmField var nowForTest: (() -> Long)? = null
    private fun now(): Long = nowForTest?.invoke() ?: SystemClock.uptimeMillis()
    /** the walk of the user dictionaries never starts less than this long after the last key press (it holds the dictionaries' read lock) ... */
    const val USER_IDLE_MS = 3 * 1000L
    /** ... and at most this often */
    const val USER_REFRESH_MS = 60 * 1000L
    /** at most this many words are read from the dictionaries (they hold a few thousand at most) */
    private const val USER_ENUM_MAX = 60_000

    /** A key was pressed (main thread, from the tap hook): one volatile write. */
    @JvmStatic fun keyPressed() { lastKeyMs = now() }

    /**
     * The user words for [main], null while there are none or they were built for another lexicon (a rebuilt lexicon needs them filtered again).
     * A field read. If the trie is missing, built for another lexicon or older than [USER_REFRESH_MS] it is only marked stale: the walk of the dictionaries
     * happens at the next idle moment ([USER_IDLE_MS] without a key, the keyboard hidden or the field ended), never from inside a decision.
     */
    fun userWords(main: Lexicon, src: UserDict, personal: Boolean = dev.vibeboard.personal.VbPersonal.modelForUse() != null): Lexicon? {
        val u = userLex
        val fresh = u != null && u.main === main
        userSource = src
        if (!fresh || now() - lastWalkStartMs >= USER_REFRESH_MS) markUserStale(main)
        return if (fresh) (if (personal) u!!.words else u!!.base) else null
    }

    /** Marks the trie stale (a typed word is known to a user dictionary but not in it, or it is old); the walk waits for an idle moment. Any thread. */
    @JvmStatic fun markUserStale(main: Lexicon) {
        userMain = main
        userStale = true
        scheduleIdleCheck(USER_IDLE_MS)
    }

    /**
     * A word was just learned into the user dictionaries by the user's own explicit act (a restored autocorrection): the trie of user words is read again at the next
     * idle moment, whatever the 60 second rule says, so that slips on the word are corrected to it soon. Any thread; a no-op before the first decision.
     */
    @JvmStatic fun userWordLearned() {
        val m = userMain ?: lex?.lexicon ?: return
        lastWalkStartMs = 0L
        markUserStale(m)
    }

    private fun scheduleIdleCheck(delayMs: Long) {
        if (!idlePosted.compareAndSet(false, true)) return
        try { mainHandler.postDelayed({ idlePosted.set(false); idleCheck(now()) }, maxOf(delayMs, 50L)) } catch (_: Throwable) { idlePosted.set(false) }
    }

    /** The field started or ended, or the keyboard was hidden (main thread): a stale trie is read now, there is no typing to disturb. */
    @JvmStatic fun idleMoment() { try { walkIfDue(now(), requireIdle = false) } catch (_: Throwable) {} }

    /** The field started: a trie that was never built is marked stale (the first use after start), then as [idleMoment]. */
    @JvmStatic fun fieldStarted() {
        try {
            val ls = lex
            if (ls != null && userSource != null && lastWalkStartMs == 0L) { userMain = ls.lexicon; userStale = true }
            walkIfDue(now(), requireIdle = false)
        } catch (_: Throwable) {}
    }

    /** tests: the idle check at time [t] */
    @JvmStatic fun idleCheckForTest(t: Long) = idleCheck(t)

    private fun idleCheck(t: Long) {
        try {
            if (!userStale) return
            val sinceKey = t - lastKeyMs
            if (sinceKey < USER_IDLE_MS) { scheduleIdleCheck(USER_IDLE_MS - sinceKey + 50); return }
            walkIfDue(t, requireIdle = true)
        } catch (_: Throwable) {}
    }

    private fun walkIfDue(t: Long, requireIdle: Boolean) {
        if (!userStale || userBuilding || !VbCollect.machinery()) return   // the user-word trie is read-only knowledge: also for private fields
        val m = userMain ?: return
        val src = userSource ?: return
        if (requireIdle && t - lastKeyMs < USER_IDLE_MS) return
        val sinceWalk = t - lastWalkStartMs
        if (lastWalkStartMs != 0L && sinceWalk < USER_REFRESH_MS) { scheduleIdleCheck(USER_REFRESH_MS - sinceWalk + 50); return }
        userStale = false
        requestUserWords(m, src, urgent = false)
    }

    /** Walks the user dictionaries in the background and builds the trie (tests call it directly); a no-op while a walk is running. Its duration is the timing stage decoder_user_words. */
    @JvmStatic fun requestUserWords(main: Lexicon, src: UserDict, urgent: Boolean) {
        if (userBuilding) return
        userBuilding = true; lastWalkStartMs = now()
        val job = Runnable {
            val cpu0 = Cpu.begin()
            try {
                val t0 = System.nanoTime()
                val entries = ArrayList<Pair<String, Int>>()
                src.forEach { w, f -> if (entries.size < USER_ENUM_MAX) LexiconBuilder.accept(w)?.let { entries.add(it to f) } }
                val baseCount = entries.size
                dev.vibeboard.personal.VbPersonal.forEachTrieWord { w, f -> if (entries.size < USER_ENUM_MAX) LexiconBuilder.accept(w)?.let { entries.add(it to f) } } // vibeboard: the personal store's words
                val base = UserWords.build(main, entries.subList(0, baseCount))
                val words = if (entries.size == baseCount) base else UserWords.build(main, entries)
                userLex = UserLex(main, words, base)
                dev.vibeboard.predict.PredictIndexStore.idleRebuild(now())   // vibeboard: an idle moment: a stale first-token index is rebuilt too
                Timing.record("decoder_user_words", (System.nanoTime() - t0) / 1e6f, words?.size ?: 0)
            } catch (_: Throwable) { Timing.record("decoder_user_words_failed", 0f, 1)
            } finally { userBuilding = false; Cpu.end(lexStage(), cpu0) }
        }
        try { if (inlineForTest) job.run() else builder.execute(job) } catch (_: Throwable) { userBuilding = false }
    }

    // ---- touch model (collection thread, like the hit regions' table)

    /** A keyboard was set on the main keyboard view: schedules the rebuild of the touch model for its geometry if due (at most every [REBUILD_MS]). */
    @JvmStatic fun keyboardShown(keyboard: Keyboard) {
        if (!enabled && !liveCorrects) return
        try {
            val g = dev.vibeboard.collect.VbTouch.geometryFor(keyboard) ?: return
            requestTouchModel(g)
        } catch (_: Throwable) {}
    }

    private fun requestTouchModel(g: KeyGeometry) {
        val sig = g.profile.signature
        val now = SystemClock.uptimeMillis()
        val last = touchRequested[sig]
        // a model that is still the printed-center default (too few taps when it was built) is rebuilt soon, not after the usual interval: a new typist's own model is ready within seconds of the 300th tap
        val wait = if (touchModels[sig]?.touch?.personal == false) EARLY_REBUILD_MS else REBUILD_MS
        if (last != null && now - last < wait) return
        touchRequested[sig] = now
        val generation = touchGeneration
        VbCollect.background {
            val data = VbCollect.data() ?: return@background
            val kg = usableGeometry(g) ?: return@background
            val cpu0 = Cpu.begin()
            val entry = Entry(kg, ShadowTouch.build(data.stats.snapshot(), g, kg, now))
            synchronized(touchModels) { if (generation == touchGeneration) touchModels[sig] = entry }   // forgotten while it waited or was built: not stored
            Cpu.end(Cpu.Stage.TOUCH_MODEL, cpu0)
        }
    }

    /** The statistics were loaded from disk or changed: rebuild at the next opportunity. */
    @JvmStatic fun invalidate() { touchRequested.clear() }

    /**
     * The collected statistics were erased: the personal touch models fitted from them go too, at once. Until enough taps are collected again the decoder uses the printed-center
     * model (before this, a model fitted from the erased taps kept deciding for up to [REBUILD_MS], which made a run's first minutes depend on what had been typed before the erase).
     */
    @JvmStatic fun forgetTouchModels() = synchronized(touchModels) { touchGeneration++; touchModels.clear(); touchRequested.clear(); shadowDefaults.clear() }
    /** counts the times the models were forgotten: one that was asked for before that is not stored after it */
    @Volatile private var touchGeneration = 0
    /** tests: how many touch models are held */
    @JvmStatic fun touchModelCountForTest() = touchModels.size

    private fun usableGeometry(g: KeyGeometry): KeyboardGeometry? =
        g.profile.signature.let { sig ->
            if (sig in unusable) null
            else usable[sig] ?: ShadowTouch.keyboardGeometry(g).let { kg -> if (ShadowTouch.usable(kg)) (usable.putIfAbsent(sig, kg) ?: kg) else { unusable.add(sig); null } }
        }


    /** For the live decision (main thread): null while there is no lexicon or the layout is not usable. */
    fun liveState(g: KeyGeometry): LiveState? {
        val ls = lex ?: return null
        val kg = usableGeometry(g) ?: return null
        val sig = g.profile.signature
        requestTouchModel(g)
        val entry = touchModels[sig] ?: Entry(kg, ShadowTouch.default(kg, SystemClock.uptimeMillis())).let { fresh -> touchModels.putIfAbsent(sig, fresh) ?: fresh }   // not re-read: forgetTouchModels() may clear the map in between
        return LiveState(ls.lexicon, ls.chars, entry.touch ?: return null, ls.asset, ls.ngramStatus, ls.compounds)
    }
    /** the printed-center touch models the key-target shadow uses while a geometry has none of its own (kept, so its decoder is not rebuilt for every word) */
    private val shadowDefaults = ConcurrentHashMap<String, ShadowTouchModel>()

    /**
     * What the key-target shadow ([KeyTargetShadow]) decodes with, from any thread: the same lexicon, n-gram and touch model as [liveState], but it only
     * reads (it neither asks for a touch model nor stores one): with the key prior off nothing about the live decision may change.
     */
    fun shadowState(g: KeyGeometry): LiveState? {
        val ls = lex ?: return null
        val kg = usableGeometry(g) ?: return null
        val sig = g.profile.signature
        val touch = touchModels[sig]?.touch ?: shadowDefaults.getOrPut(sig) { ShadowTouch.default(kg, SystemClock.uptimeMillis()) }
        return LiveState(ls.lexicon, ls.chars, touch, ls.asset, ls.ngramStatus, ls.compounds)
    }

    // ---- DecoderHook

    override fun wanted(): Boolean {
        // asked for every word on the typing path, also when there is no lexicon (capture is only reached with one): the place to retry a missed first build
        if (lex == null && (enabled || liveCorrects)) retryLexiconIfDue()
        return enabled && lex != null
    }

    /**
     * Main thread, just before a word is committed: copies the points of its taps and picks up the references the decoder thread will need (the note
     * Suggest left for this word, what the live decision did). Constant work, no decoding, no dictionary access; the first call in an eligible field also
     * asks the builder thread to load the n-gram asset ([wantNgram]). Null (and a counter) if the taps do not spell the composing word.
     */
    override fun capture(typed: String): Any? {
        val t0 = System.nanoTime()
        try {
            val taps: List<Tap> = VbCollect.composingTaps(typed) ?: run { Timing.record("decoder_skipped_taps", 0f, 1); return null }
            val g = taps[0].geometry
            if (taps.any { it.geometry.profile != g.profile }) { Timing.record("decoder_skipped_taps", 0f, 1); return null }
            refreshLexiconIfDue(SystemClock.uptimeMillis())
            requestTouchModel(g)
            lex?.let { wantNgram(it) }
            val c = CapturedTouches(DoubleArray(taps.size) { taps[it].x.toDouble() }, DoubleArray(taps.size) { taps[it].y.toDouble() }, g, LiveDecoder.decidedFor(typed), LiveDecoder.reasonFor(typed),
                note = LiveDecoder.shadowNoteFor(typed), liveOut = LiveDecoder.outputFor(typed), cascade = LiveDecoder.cascadeLogFor(typed),
                answer = CascadeLive.noteCommit(typed), askingOn = CascadeLive.askEveryWord && dev.vibeboard.glue.LlmGlue.cascadeReady(), modelWhy = CascadeLive.whyOf(typed).let { w -> if (w < 0) dev.vibeboard.glue.LlmGlue.modelWhy() else w }, spell = LiveDecoder.spellFor(typed))
            val dt = System.nanoTime() - t0
            Timing.record("decoder_capture", dt / 1e6f, taps.size)
            captureNanos += dt; captureCount++
            return c
        } catch (_: Throwable) { return null }
    }

    /** Asks for the n-gram asset once, in the background, the first time the shadow decoder is wanted for a word (never from the field start of a field that is not collected from). */
    private fun wantNgram(ls: LexState) {
        if (ls.ngramStatus != NgramStatus.NOT_REQUESTED) return
        val ctx = app ?: return
        ls.ngramStatus = NgramStatus.LOADING
        ngramLoadRequests++
        val job = Runnable { val c = Cpu.begin(); try { loadNgram(ctx, ls, currentLocale()) } catch (_: Throwable) { ls.ngramStatus = NgramStatus.FAILED } finally { Cpu.end(lexStage(), c) } }
        try { if (inlineForTest) job.run() else builder.execute(job) } catch (_: Throwable) { ls.ngramStatus = NgramStatus.NOT_REQUESTED }
    }

    /** time the main thread spent in [capture], summed (tests, and the timing log has the stage decoder_capture) */
    @Volatile @JvmField var captureNanos = 0L
    @Volatile @JvmField var captureCount = 0

    /** How many times the asset was asked for (tests: nothing is loaded when the collection is off). */
    @Volatile @JvmField var ngramLoadRequests = 0
    /** the thread of the latest decoder run (tests: not the one that types) */
    @Volatile @JvmField var lastRunThread: Thread? = null

    private fun norm(s: String) = s.lowercase().replace('’', '\'')

    /** the live rule would not ask the decoder for this word (not eligible, or too few taps): there is nothing to compare */
    private fun notDecidedEarly(eligible: Boolean?, taps: Int) = eligible == false || taps < LiveDecoder.MIN_TAPS

    /**
     * Decoder thread: scores the word exactly as the live decision would (same decoder, operating point, language model, previous words and user
     * dictionaries), logs its numbers, flags and indices on the event, and returns the candidate strings so that the language model can score them.
     * Whatever vb_decoder_corrects says; with the n-gram not loaded (yet) it scores with the unigram and says so in ngram_status.
     */
    override fun run(eventId: Long, captured: Any, typed: String): List<String> {
        val cpu0 = Cpu.begin()
        try { return runImpl(eventId, captured, typed) } finally { Cpu.end(Cpu.Stage.DECODER_SHADOW, cpu0) }
    }

    private fun runImpl(eventId: Long, captured: Any, typed: String): List<String> {
        try {
            lastRunThread = Thread.currentThread()
            val c = captured as? CapturedTouches ?: return emptyList()
            val ls = lex ?: return emptyList()
            val kg = usableGeometry(c.geometry) ?: run { Timing.record("decoder_skipped_layout", 0f, 1); return emptyList() }
            val sig = c.geometry.profile.signature
            val now = SystemClock.uptimeMillis()
            val touch = touchModels[sig]?.touch ?: ShadowTouch.default(kg, now)
            val asset = ls.asset
            val status = ls.ngramStatus
            var d = decoder
            if (d == null || decoderLex !== ls.lexicon || decoderTouch !== touch || decoderAsset !== asset || d.params.channel !== LiveDecoder.channelNow()) {
                d = LiveDecoder.newDecoder(ls.lexicon, ls.chars, touch, asset)
                decoder = d; decoderLex = ls.lexicon; decoderTouch = touch; decoderAsset = asset
                shadowUni = UnigramLm(ls.lexicon, ls.chars)
            }
            val note = c.note
            val uc = LiveDecoder.userContext(ls.lexicon, typed, note?.user)
            d.userWords = uc.words
            val knownUser = uc.knownF >= 1
            val context = if (asset != null && note?.ngram != null) LiveDecoder.contextFrom(note.ngram.extractPrevWordsContextArray()) else emptyList()
            val t0 = System.nanoTime()
            val plm = d.lm as? dev.vibeboard.engine.personal.PersonalLm
            plm?.startDecision()
            // the same extras as the live decode (a learned-correction candidate, the Backspace readings), so that the live output is among the ranked readings logged below
            val ex = note?.extras ?: LiveDecoder.DecodeExtras.NONE
            d.params.bkspLive = LiveDecoder.bkspLetter
            d.params.splitCommonMargin = if (LiveDecoder.eagerSplit && asset != null) dev.vibeboard.engine.decode.LiveParams.EAGER_SPLIT_MARGIN else null
            PersonalSpaceRate.apply(d.params, touch)
            val r = d.decode(c.xs, c.ys, context, if (knownUser) UserWords.lpOf(ls.lexicon, uc.knownF) else null, typed.lowercase(), extra = ex.pair, bksp = ex.bksp)
            val ms = (System.nanoTime() - t0) / 1e6f
            Timing.record("decoder_shadow", ms, c.xs.size)
            // "Let the keyboard choose": the run-together split decided again with the OTHER state (a bounded window, shadow thread only), to be scored against the final word
            var splitAlt: String? = null
            if (asset != null && dev.vibeboard.auto.AutoSettings.duelWanted(dev.vibeboard.auto.AutoSettings.K_SPLIT) && !notDecidedEarly(note?.eligible, c.xs.size)) {
                val saved = d.params.splitCommonMargin; val savedRun = d.params.runGaps
                try {
                    d.params.splitCommonMargin = if (LiveDecoder.eagerSplit) null else dev.vibeboard.engine.decode.LiveParams.EAGER_SPLIT_MARGIN
                    if (d.params.splitCommonMargin == null) d.params.runGaps = 0
                    (d.lm as? dev.vibeboard.engine.personal.PersonalLm)?.startDecision()
                    splitAlt = d.decode(c.xs, c.ys, context, if (knownUser) UserWords.lpOf(ls.lexicon, uc.knownF) else null, typed.lowercase(), extra = ex.pair, bksp = ex.bksp).output
                } catch (_: Throwable) { splitAlt = null } finally { d.params.splitCommonMargin = saved; d.params.runGaps = savedRun }
            }
            // "Let the keyboard choose": the word decided again with the other setting of the spelling channel, to be scored against the final word (bounded window, off the typing path: this is the shadow thread)
            var altOut: String? = null
            if (dev.vibeboard.auto.AutoSettings.spellWanted() && !notDecidedEarly(note?.eligible, c.xs.size)) try {
                val altChannel = if (LiveDecoder.spellingChannel) null else dev.vibeboard.engine.decode.SpellingChannel.DEFAULT
                var d2 = decoderAlt
                if (d2 == null || decoderAltLex !== ls.lexicon || decoderAltTouch !== touch || decoderAltAsset !== asset || d2.params.channel !== altChannel) {
                    d2 = LiveDecoder.newDecoder(ls.lexicon, ls.chars, touch, asset, altChannel)
                    decoderAlt = d2; decoderAltLex = ls.lexicon; decoderAltTouch = touch; decoderAltAsset = asset
                }
                d2.userWords = uc.words
                d2.params.bkspLive = LiveDecoder.bkspLetter
                d2.params.splitCommonMargin = d.params.splitCommonMargin
                (d2.lm as? dev.vibeboard.engine.personal.PersonalLm)?.startDecision()
                altOut = d2.decode(c.xs, c.ys, context, if (knownUser) UserWords.lpOf(ls.lexicon, uc.knownF) else null, typed.lowercase(), extra = ex.pair, bksp = ex.bksp).output
            } catch (_: Throwable) { altOut = null }
            RunTogether.suspectBin(r, ls.lexicon, asset != null)?.let { dev.vibeboard.collect.VbCollect.countOnly(RunTogether.C_SUSPECT + it) }   // numbers only: a kept non-word that reads as two common words
            if (dev.vibeboard.inspect.DecisionInspector.on && !c.live) dev.vibeboard.inspect.DecisionInspector.noteShadow(typed, r, c.xs, c.ys, context,
                LiveState(ls.lexicon, ls.chars, touch, asset, status), uc.words, d.params, c.answer as? CascadeLive.Ticket, note?.stockWord?.takeIf { note.stockAuto == 1 })
            val picked = r.ranked.filter { !it.isLiteral }.take(TOP_WORDS) + r.ranked.filter { it.isLiteral }.take(1)
            val uni = shadowUni!!
            val uw = uc.words
            fun uniLp(text: String): Double = text.split(' ').sumOf { w -> val u = uw?.indexOf(w) ?: -1; maxOf(uni.lp(w), if (u >= 0) uw!!.lp[u] else Double.NEGATIVE_INFINITY) }
            val cands = picked.map { h ->
                DecoderCandidate(h.touchLogLik.toFloat(), (if (h.isLiteral && knownUser) maxOf(uniLp(h.text), UserWords.lpOf(ls.lexicon, uc.knownF)) else uniLp(h.text)).toFloat(), h.text.count { it in 'a'..'z' }, h.words, h.isLiteral).also {
                    if (asset != null) { it.ngramLp = h.lmLogProb.toFloat(); it.userLp = (h.lmLogProb - h.lmBase).toFloat() }
                    it.userWord = h.userWord
                }
            }
            val strings = picked.map { it.text }
            // the decision the live rule would take, as an index into the logged candidates
            // would_kind 3: the live path would not ask the decoder (a number, an ineligible field or token, fewer than MIN_TAPS taps): the keyboard's own rules would decide
            val notDecided = note?.eligible == false || c.xs.size < LiveDecoder.MIN_TAPS
            val wouldIdx = if (notDecided) picked.indexOfFirst { it.isLiteral } else picked.indexOfFirst { it.text == r.output && it.isLiteral == (r.output == r.literal) }
            val wouldKind = if (notDecided) 3 else if (r.output == r.literal) 0 else if (' ' in r.output) 2 else 1
            // the keyboard's own autocorrection (switch on only: Suggest noted it) and the live decision's actual output
            val stockAuto = note?.stockAuto ?: -1
            val stockIdx = if (stockAuto == 1 && note?.stockWord != null) { val w = norm(note.stockWord); picked.indexOfFirst { !it.isLiteral && it.text == w } } else -1
            val liveIdx = if (c.live && c.liveOut != null) picked.indexOfFirst { it.text == c.liveOut && it.isLiteral == (c.liveOut == r.literal) } else -1
            // the cascade, whatever the switch says: was the decision unsure, and which candidates would the model be asked about (the model's scores arrive later: TuningLog.cascadeLook)
            val cascadeLog = c.cascade ?: dev.vibeboard.collect.CascadeLog()
            cascadeLog.answer = c.answer; cascadeLog.askingOn = c.askingOn; cascadeLog.modelWhy = c.modelWhy
            if (!notDecided) {
                val set = dev.vibeboard.engine.decode.CascadeRule.candidateSet(r)
                cascadeLog.unsure = if (dev.vibeboard.engine.decode.CascadeRule.unsure(r, CascadeLive.marginFor(asset != null), LiveDecoder.APOSTROPHE_MARGIN, CascadeLive.thresholdNow, CascadeLive.unknownMarginFor(asset != null))) 1 else 0
                var mask = 0
                for ((j, h) in picked.withIndex()) if (j < 31 && set.any { it.text == h.text && it.isLiteral == h.isLiteral }) mask = mask or (1 shl j)
                cascadeLog.setMask = mask
            }
            val event = DecoderEvent(ms, ls.lexicon.size, touch.personal, c.xs.size, r.hiddenSpaceTried, cands, live = c.live, liveReason = c.liveReason,
                lmKind = if (asset != null) 1 else 0, ngramStatus = status, knownViaUser = knownUser,
                wouldKind = wouldKind, wouldIndex = wouldIdx, stockAutocorrect = stockAuto, stockIndex = stockIdx, liveIndex = liveIdx, cascade = cascadeLog)
            // the personal store: -1 not in use, 0 no entry contributed to the output, else the rounded capped weight of the output (never the word)
            event.ruleVersion = LiveDecoder.RULE_VERSION
            event.spellEdit = c.spell
            if (altOut != null) { event.spellCur = r.output; event.spellAlt = altOut }
            if (splitAlt != null) { event.splitCur = r.output; event.splitAlt = splitAlt }
        event.build = dev.vibeboard.collect.BuildMark.versionCode; event.modelMarker = dev.vibeboard.collect.BuildMark.modelMarker
            event.literalUnknown = r.literalUnknown // memory only: the learner's class margins
            // schema 24: what of the short-word rule applied to the typed string (numbers only): the short-unknown bonus, the chat-letter bonus
            event.shortKind = if (knownUser || ls.lexicon.indexOf(r.literal) >= 0) 0 else
                (if (r.literal.length <= LiveDecoder.SHORT_UNKNOWN_MAX_LEN) 1 else 0) or (if (r.literal in dev.vibeboard.engine.decode.PhoneLexicon.CHAT_LETTERS) 2 else 0)
            // schema 22: the best multi-word reading, numbers only (its string stays in memory until the event closes, for the comparison with what was kept)
            event.segment = segLogOf(r)
            event.personalStore = if (plm == null || dev.vibeboard.personal.VbPersonal.modelForUse() == null) -1 else plm.logCodeOf(r.output.substringBefore(' '))
            // debug correction log only (switch on): the previous words Suggest noted for this word (the decoder's context) and the keyboard's own correction
            val texts = if (VbCollect.corrLogOn()) dev.vibeboard.collect.CorrDecoderTexts(note?.ngram?.let { LiveDecoder.contextFrom(it.extractPrevWordsContextArray()) } ?: emptyList(), note?.stockWord) else null
            if (!VbCollect.attachDecoder(eventId, event, strings, texts)) return emptyList()   // the event is closed
            // schema 41: the full ranking and the typed string's store entry stay in memory until the word is final (numbers about a hand fix are made then)
            try {
                val pm = dev.vibeboard.personal.VbPersonal.modelForUse()
                VbCollect.attachFixSnap(eventId, dev.vibeboard.collect.FixLook.snapOf(r, kg, pm?.entryOf(typed.lowercase()), pm != null, dev.vibeboard.collect.VbPosture.deciding.ordinal + (if (dev.vibeboard.collect.VbPosture.unknownOne) 3 else 0)))
            } catch (_: Throwable) {}
            return strings
        } catch (_: Throwable) {
            Timing.record("decoder_failed", 0f, 1)
            return emptyList()
        }
    }

    /** The `segment` element of a decode: its best reading as two to four words against its best one-word reading and the typed string; null if it has none. */
    @JvmStatic fun segLogOf(r: dev.vibeboard.engine.decode.DecodeResult): dev.vibeboard.collect.SegLog? {
        val b = r.bestMulti ?: return null
        val one = r.ranked.firstOrNull { it.words == 1 } ?: return null
        val lit = r.ranked.firstOrNull { it.isLiteral } ?: return null
        fun q(x: Double) = (Math.round(x * 4) / 4.0).toFloat()
        return dev.vibeboard.collect.SegLog(b.words, b.bounds.count { it == dev.vibeboard.engine.decode.Hypothesis.BOUNDARY_TAP },
            b.bounds.count { it == dev.vibeboard.engine.decode.Hypothesis.BOUNDARY_OMIT }, q(b.score - one.score), q(b.score - lit.score), r.ranked.indexOf(b)).also { it.text = b.text }
    }

    /** Forgets the models and the lexicon (tests, and when the setting is switched off and memory should go). */
    @JvmStatic fun reset() {
        userLex = null; lastWalkStartMs = 0L; userStale = false; userMain = null; userSource = null; lastKeyMs = 0L; idlePosted.set(false); lex = null; attempts.set(0); forgetTouchModels(); usable.clear(); unusable.clear(); lastCheckMs = 0L
        decoder = null; decoderLex = null; decoderTouch = null; decoderAsset = null; shadowUni = null
        KeyTargetShadow.reset()
    }

    /** Installs a ready lexicon (tests). */
    /** Installs a ready n-gram asset (tests). */
    @JvmStatic fun installNgramForTest(asset: NgramAsset?) { lex?.let { it.asset = asset; it.ngramStatus = if (asset != null) NgramStatus.LOADED else NgramStatus.MISSING } }

    @JvmStatic fun setAppForTest(context: Context?) { app = context?.applicationContext }
    @JvmStatic fun setNgramStatusForTest(status: Int) { lex?.let { it.asset = null; it.ngramStatus = status } }

    /** What swipe typing decodes with: the lexicon, its character model, the n-gram asset (null while not loaded). */
    class LexiconParts(val lexicon: Lexicon, val chars: CharModel, val asset: NgramAsset?)
    @JvmStatic fun lexiconParts(): LexiconParts? = lex?.let { LexiconParts(it.lexicon, it.chars, it.asset) }

    @JvmStatic fun installLexiconForTest(lexicon: Lexicon, hyphenated: List<Pair<String, Int>> = emptyList()) {
        lex = LexState(lexicon, CharModel(lexicon.words), "test", 0L, dev.vibeboard.engine.decode.CompoundLexicon.build(lexicon, hyphenated)).also { it.lang = "en" }
    }

    /** tests: the lexicon was rebuilt for the language [lang] (the same adoption of the n-gram asset as after a real rebuild) */
    @JvmStatic fun rebuildLexiconForTest(lexicon: Lexicon, lang: String) {
        val s = LexState(lexicon, CharModel(lexicon.words), "test", 0L); s.lang = lang
        adoptNgram(lex, s); lex = s
    }
    @JvmStatic fun ngramStatusForTest(): Int = lex?.ngramStatus ?: -1
    @JvmStatic fun hasAssetForTest(): Boolean = lex?.asset != null
}

/** What the live decision needs: the lexicon, the touch model of the geometry (the default one until the personal one is built) and the engine's geometry. */
class LiveState(val lexicon: Lexicon, val chars: CharModel, val touch: ShadowTouchModel, val asset: NgramAsset? = null, val ngramStatus: Int = NgramStatus.NOT_REQUESTED,
                /** the hyphenated dictionary words (engine Compounds, docs section "Hyphens"); null: none */
                val compounds: dev.vibeboard.engine.decode.CompoundLexicon? = null)
