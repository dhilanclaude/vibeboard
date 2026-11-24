// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

/**
 * The scorecard: the few numbers that say whether typing got better, as per-week counters named `sc.<arm>.<name>` (docs/vibeboard-collect-schema.md,
 * "Scorecard"). The arm is a small integer of the switches in force when the field started ([Arm]), so periods with different settings can be told
 * apart within one export without storing any time finer than the week the counters already carry. Counted by the [Collector] only where taps are
 * collected (never in password, incognito, no-learning, e-mail address or URL fields, the app's own fields or a locked device). Numbers only.
 */
object Arm {
    /** the word decoder decides corrections (vb_decoder_corrects); without it HeliBoard's autocorrection acts */
    const val DECODER_ACTS = 1
    /** a language model is installed and switched on */
    const val MODEL = 2
    /** the model is asked about every word (vb_model_every_word) */
    const val EVERY_WORD = 4
    /** context-aware key targets (vb_key_priors) */
    const val KEY_TARGETS = 8
    /** missing-space repair (vb_repair_missing_spaces) */
    const val SPACE_REPAIR = 16
    /** learned corrections (vb_learned_corrections) */
    const val LEARNED_CORRECTIONS = 32
    /** HeliBoard's autocorrection is on in this field */
    const val AUTOCORRECT = 64
    /** model predictions only after a pause (vb_model_predict_pause; the switch was removed, the bit is always 0 from build 77 on) */
    const val PREDICT_PAUSE = 128
    /** personal hit regions (vb_personal_hit_regions) */
    const val HIT_REGIONS = 256
    val NAMES = listOf("decoder_acts", "model", "every_word", "key_targets", "space_repair", "learned_corrections", "autocorrect", "predict_pause", "hit_regions")

    fun of(decoderActs: Boolean, model: Boolean, everyWord: Boolean, keyTargets: Boolean, spaceRepair: Boolean, learnedCorrections: Boolean,
           autocorrect: Boolean, predictPause: Boolean, hitRegions: Boolean): Int {
        var a = 0
        if (decoderActs) a = a or DECODER_ACTS
        if (model) a = a or MODEL
        if (everyWord) a = a or EVERY_WORD
        if (keyTargets) a = a or KEY_TARGETS
        if (spaceRepair) a = a or SPACE_REPAIR
        if (learnedCorrections) a = a or LEARNED_CORRECTIONS
        if (autocorrect) a = a or AUTOCORRECT
        if (predictPause) a = a or PREDICT_PAUSE
        if (hitRegions) a = a or HIT_REGIONS
        return a
    }

    /** "model+every_word+..." (for tests and the debug overlay) */
    fun describe(arm: Int): String = NAMES.filterIndexed { i, _ -> arm and (1 shl i) != 0 }.joinToString("+").ifEmpty { "none" }
}

/** Which corrector changed a committed word ([CorrKind.NONE]: none did). */
object CorrKind {
    const val NONE = 0
    /** HeliBoard's own autocorrection */
    const val HB = 1
    /** the word decoder's live decision */
    const val DECODER = 2
    /** an automatic learned correction */
    const val LEARNED = 3
    /** the missing-space repair split the token */
    const val SPACEFIX = 4
    /** two tokens joined over a stray Space (dev.vibeboard.shadow.StrayJoin) */
    const val STRAYSPACE = 5
    fun name(k: Int) = when (k) { HB -> "hb"; DECODER -> "decoder"; LEARNED -> "learned"; SPACEFIX -> "spacefix"; STRAYSPACE -> "strayspace"; else -> "none" }
}

/** What a Backspace press did, decided when the keyboard has finished handling it (strongest first). */
object BsKind {
    const val NONE = 0
    /** deleted committed text without re-opening a word (a space, punctuation, letters of a word the keyboard did not resume) */
    const val COMMITTED = 1
    /** deleted the last letter of the composing word */
    const val LETTER = 2
    /** deleted the composing word with its text (word deletion) */
    const val WORD = 3
    /** re-opened a committed word as composing text (Backspace into a word) */
    const val REOPEN = 4
    /** restored what had been typed over a correction (an autocorrection reverted, the missing-space repair undone) */
    const val RESTORE = 5
    fun name(k: Int) = when (k) { COMMITTED -> "committed"; LETTER -> "letter"; WORD -> "word"; REOPEN -> "reopen"; RESTORE -> "restore"; else -> "other" }
}

object Scorecard {
    const val PREFIX = "sc."
    fun name(arm: Int, metric: String) = "$PREFIX$arm.$metric"
    /** bucket of the time from the key that committed a word (its release) to the commit: <10, <20, <40, <80, >=80 ms */
    fun waitBucket(ms: Long): Int = when { ms < 10 -> 0; ms < 20 -> 1; ms < 40 -> 2; ms < 80 -> 3; else -> 4 }
    val WAIT_LOWER_MS = intArrayOf(0, 10, 20, 40, 80)
}
