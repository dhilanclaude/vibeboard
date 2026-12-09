// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typingtest

/**
 * One session of the typing test, without any screen: which phrase is next, the tracker of the current phrase, the scored rows, and the result.
 * [limitPhrases] phrases at most, and [limitMinutes] minutes (0: none) from the start; the phrase in progress when the time is up is finished.
 */
class TypingTestRun(
    val number: Int,
    val limitPhrases: Int,
    val limitMinutes: Int,
    private val meta: Meta,
    private val now: () -> Long,
) {
    /** what says under which settings the session ran (numbers; see [TypingTestMeta]) */
    class Meta(val week: Int, val build: Int, val model: Int, val mode: Int, val arm: Int, val fp: Int, val changed: Int)

    class Result(val session: IntArray, val rows: List<IntArray>, val previous: IntArray?) {
        val wpm10: Int get() = session[TypingTestStore.S_WPM]
        val cer1000: Int get() = session[TypingTestStore.S_CER]
        val done: Int get() = session[12]
        val wordsWrong: Int get() = session[S_WORDS_WRONG]
        val corrections: Int get() = session[S_CORR]
        val backspaces: Int get() = session[S_BKSP]
        val commitCer1000: Int get() = session[TypingTestStore.S_C_CER]
        val commitWordsWrong: Int get() = session[TypingTestStore.S_C + 1]
        val handFixed: Int get() = session[TypingTestStore.S_C + 9]
        val fixedViaCursor: Int get() = session[TypingTestStore.S_C + 11]
        val bksRevert: Int get() = session[TypingTestStore.S_C + 15]
        val bksTypo: Int get() = session[TypingTestStore.S_C + 16]
        val bksWord: Int get() = session[TypingTestStore.S_C + 17]
        /** change against the last session, in tenths of a word per minute and in thousandths; null when there was none (or it had no scored phrase) */
        val wpmChange10: Int? get() = previous?.takeIf { it[12] > 0 }?.let { wpm10 - it[TypingTestStore.S_WPM] }
        val cerChange1000: Int? get() = previous?.takeIf { it[12] > 0 }?.let { cer1000 - it[TypingTestStore.S_CER] }
    }

    companion object {
        const val ENDED_ALL = 0; const val ENDED_TIME = 1; const val ENDED_USER = 2
        private const val S_WORDS_WRONG = 18; private const val S_CORR = 26; private const val S_BKSP = 31
    }

    private val order = TypingTestPhrases.order(number, limitPhrases.coerceIn(1, TypingTestPhrases.EN.size))
    private val rows = ArrayList<IntArray>()
    private var index = 0
    private var skipped = 0
    private var startMs = -1L
    private var tracker: TypingTestTracker? = null
    var ended = -1; private set

    val planned: Int get() = order.size
    /** phrases scored or skipped so far */
    val finished: Int get() = rows.size
    val isOver: Boolean get() = ended >= 0
    val target: String get() = TypingTestPhrases.EN[order[index.coerceAtMost(order.size - 1)]]
    /** the number of the phrase on show in [TypingTestPhrases.EN] */
    val currentPhraseId: Int get() = order[index.coerceAtMost(order.size - 1)]

    /** the tracker for the phrase on show (made when asked for the first time; its clock starts with the first call on it) */
    fun tracker(): TypingTestTracker = tracker ?: TypingTestTracker(target, now).also { tracker = it; if (!(resumed && focused)) it.onForeground(false) }

    fun elapsedMs(): Long = if (startMs < 0) 0 else now() - startMs
    /** 0 to 1: the larger of the share of phrases and of the time */
    fun progress(): Float {
        val byPhrases = finished.toFloat() / planned
        val byTime = if (limitMinutes > 0) elapsedMs().toFloat() / (limitMinutes * 60_000f) else 0f
        return maxOf(byPhrases, byTime).coerceIn(0f, 1f)
    }
    fun timeUp(): Boolean = limitMinutes > 0 && startMs >= 0 && elapsedMs() >= limitMinutes * 60_000L

    private var resumed = true; private var focused = true
    /** the screen is resumed / not (another app, the screen off); the phrase on show does not count the time the screen is away ([TypingTestTracker.onForeground]) */
    fun setResumed(b: Boolean) { val was = resumed && focused; resumed = b; changed(was) }
    /** the window has input focus / not (the notification shade, a system dialog over it) */
    fun setFocused(b: Boolean) { val was = resumed && focused; focused = b; changed(was) }
    private fun changed(was: Boolean) { val now = resumed && focused; if (now != was) tracker?.onForeground(now) }

    /** the person starts: the clock of the session runs from here */
    fun start() { if (startMs < 0) startMs = now() }

    /** the phrase on show is finished with [typed] as the final text of the field; scored, and the next one is ready (or the session is over) */
    fun next(typed: String) {
        if (isOver) return
        start()
        val t = tracker()
        val e = TypingTestScore.errors(target, typed)
        val fin = TypingTestScore.clean(typed).codePointCount(0, TypingTestScore.clean(typed).length)
        val len = TypingTestScore.clean(target).length
        val ms = t.activeMs
        rows.add(intArrayOf(number, index, order[index], len, fin, e.msd, TypingTestScore.words(target).size, TypingTestScore.wordsWrong(target, typed),
            e.sub, e.omit, e.ins, e.trans, e.missedSpace, e.extraSpace, e.caseDiff, t.corrections, t.fixed, t.broke, t.other, t.reverts, t.backspaces,
            ms.toInt().coerceAtLeast(0), TypingTestScore.wpm10(fin, ms), 0) + commitColumns(t, typed))
        advance()
    }

    /**
     * The columns that say what stood when each word was committed and how it was fixed by hand ([TypingTestStore.NEW_PHRASE]): the errors of the committed text
     * against the target by the same classes as the final text, the target words that were wrong at commit and right at the end (split by whether the cursor
     * had been moved back into earlier text), the ones that were right at commit and wrong at the end, the cursor moves and the words edited there, and the backspace classes.
     */
    private fun commitColumns(t: TypingTestTracker, typed: String): IntArray {
        t.finish()
        val at = if (t.events == 0) typed else t.committedText()   // no call on the input connection (text put in another way): nothing is known about commit
        val ce = TypingTestScore.errors(target, at)
        val atHit = TypingTestScore.matchedWords(target, at); val endHit = TypingTestScore.matchedWords(target, typed)
        var fixed = 0; var broke = 0
        for (i in atHit.indices) { if (endHit[i] && !atHit[i]) fixed++; if (atHit[i] && !endHit[i]) broke++ }
        val viaCursor = minOf(fixed, t.cursorWords)
        return intArrayOf(ce.msd, TypingTestScore.wordsWrong(target, at), ce.sub, ce.omit, ce.ins, ce.trans, ce.missedSpace, ce.extraSpace, ce.caseDiff,
            fixed, fixed - viaCursor, viaCursor, broke, t.cursorMoves, t.cursorWords, t.bksRevert, t.bksTypo, t.bksWord)
    }

    fun skip() {
        if (isOver) return
        start()
        val len = TypingTestScore.clean(target).length
        rows.add(IntArray(TypingTestStore.PHRASE_FIELDS.size).also { it[0] = number; it[1] = index; it[2] = order[index]; it[3] = len; it[23] = 1 })
        skipped++
        advance()
    }

    private fun advance() {
        index++; tracker = null
        if (index >= order.size) ended = ENDED_ALL else if (timeUp()) ended = ENDED_TIME
    }

    /** the person ends the session now (the phrase on show does not count) */
    fun end() { if (!isOver) ended = ENDED_USER }

    /** the session row and the phrase rows of what is done so far; [previous] is the last stored session */
    fun result(previous: IntArray?): Result {
        val scored = rows.filter { it[23] == 0 }
        val sum = IntArray(19) { c -> scored.sumOf { it[3 + c] } }
        val s = IntArray(TypingTestStore.SESSION_FIELDS.size)
        val nc = TypingTestStore.NEW_PHRASE.size
        val csum = IntArray(nc) { c -> scored.sumOf { it[TypingTestStore.P_NEW + c] } }
        s[0] = number; s[1] = meta.week; s[2] = meta.build; s[3] = meta.model; s[4] = meta.mode; s[5] = meta.arm; s[6] = meta.fp; s[7] = meta.changed
        s[8] = TypingTestPhrases.SET_ID; s[9] = limitPhrases; s[10] = limitMinutes; s[11] = if (ended < 0) ENDED_USER else ended
        s[12] = scored.size; s[13] = skipped
        for (c in 0 until 19) s[TypingTestStore.S_SUMS + c] = sum[c]
        s[TypingTestStore.S_WPM] = TypingTestScore.wpm10(sum[1] - scored.size + 1, sum[18].toLong().coerceAtLeast(0))
        s[TypingTestStore.S_CER] = TypingTestScore.cer1000(sum[2], sum[0], sum[1])
        for (c in 0 until nc) s[TypingTestStore.S_C + c] = csum[c]
        s[TypingTestStore.S_C_CER] = TypingTestScore.cer1000(csum[0], sum[0], sum[0])
        return Result(s, rows.toList(), previous)
    }
}
