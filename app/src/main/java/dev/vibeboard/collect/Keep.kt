// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import helium314.keyboard.latin.settings.SettingsValues
import java.util.concurrent.atomic.AtomicLong

/**
 * The one gate for everything Vibeboard keeps: statistics and counters, timing entries, the suggestion (shadow) log and its export fields, the
 * correction log, the editor trace, the personal word store, learned capitals and learned corrections, hit-region data, and the in-memory
 * learning that outlives a word (missing-space repair's restore memory, the model's answer-time estimate).
 *
 * Rule: nothing is kept from a private field. A field is private when it asks for no personalized learning, when it asked for no suggestions and
 * the keyboard shows them anyway, when it is incognito, and in every field while the user's own incognito switch is on ([FieldClass.machinery]
 * says where the typing machinery still runs: it reads the taps and the text in memory, and that memory is dropped when the field ends).
 *
 * Every store calls [allowed] at its write entry points (not the consumers that feed it): a new consumer that writes through any existing store
 * is refused there. The gate closes when a private field starts and stays closed after it ends until the next field that may be collected from
 * starts, so a late answer (model, background job) from the private field finds it closed. Work that may finish after the next field started
 * captures [ticket] when it begins and asks [allowed] with it when it lands.
 */
object Keep {
    @Volatile private var privateField = false
    /** the closed gate is a password field's (any variation): no timing, no counter, no trace line, nothing at all is recorded; it also reads true until the next field that may be collected from starts */
    @Volatile private var passwordField = false
    /** bumped whenever the gate closes: a ticket from before is void */
    @Volatile private var epoch = 0
    private val refused = AtomicLong()

    /** whether something may be kept now; a refusal is counted in memory (tests, the debug overlay), never stored */
    @JvmStatic fun allowed(): Boolean {
        if (!privateField) return true
        refused.incrementAndGet(); return false
    }

    /** a ticket for work that may land later ([allowed] with it): -1 when taken in a private field */
    @JvmStatic fun ticket(): Int = if (privateField) -1 else epoch

    /** whether work that took [ticket] may keep its result now: it began outside a private field and no private field started since */
    @JvmStatic fun allowed(ticket: Int): Boolean {
        if (ticket >= 0 && ticket == epoch && !privateField) return true
        refused.incrementAndGet(); return false
    }

    /** when the gate last opened after a private field ([System.nanoTime]) */
    @Volatile private var openedAtNs = Long.MIN_VALUE

    /**
     * [allowed], for sinks that are also fed from other threads without a ticket (timing entries: a model answer, a background computation): refused
     * for a short while after a private field ended, so a late entry that began there is not kept. Costs the first [lateMs] of timing entries after it.
     */
    @JvmStatic fun allowedLate(): Boolean {
        if (!allowed()) return false
        if (openedAtNs != Long.MIN_VALUE && System.nanoTime() - openedAtNs < lateMs * 1_000_000L) { refused.incrementAndGet(); return false }
        return true
    }

    /** replaced by tests */
    @Volatile @JvmField var lateMs = 2_000L

    /** the open field (or the last one, until the next starts) is private */
    @JvmStatic fun isPrivate(): Boolean = privateField

    /** writes refused since the process started (in memory only) */
    @JvmStatic fun refusedCount(): Long = refused.get()

    /** the closed gate belongs to a password field (see [passwordField]) */
    @JvmStatic fun isPassword(): Boolean = passwordField

    // ---- the per-field "learn here" switches ([FieldLearn]): variants of the gate for the sites that are not general

    /**
     * Aggregate touch statistics (touch cells, tap-observation histograms, hit offsets): kept where [allowed] says so, and in a field whose "learn key positions here"
     * switch is on ([FieldLearn.positionsHere]), password fields included.
     */
    @JvmStatic fun allowedTouch(): Boolean {
        if (!privateField || FieldLearn.positionsHere()) return true
        refused.incrementAndGet(); return false
    }

    /**
     * Individual taps (the sample reservoir, decision records, tap-ledger rows, anything exported per tap): [allowed], and in a field with the positions switch on, except in a
     * password field, where no single tap is ever kept.
     */
    @JvmStatic fun allowedSamples(): Boolean {
        if (!privateField || (FieldLearn.positionsHere() && !passwordField)) return true
        refused.incrementAndGet(); return false
    }

    /** the open field's words may be learned: the class decides ([FieldLearn.wordsHere]; true in an ordinary field, false in the private classes unless their switch is on) */
    @JvmStatic fun allowedWords(): Boolean {
        if (FieldLearn.wordsHere()) return true
        refused.incrementAndGet(); return false
    }

    /**
     * THE helper of every word-learning site that holds the field's settings ([sv]): the open field's class decides ([allowedWords]), and the settings must agree with the gate:
     * a field the settings call private (incognito, no personalized learning, a password field) while the gate is not closed is refused (the gate was not set for this field).
     * A private field whose "learn words here" switch is on passes: its words are learned as in an ordinary field. Never asked at a site that only shows or applies learned data.
     */
    @JvmStatic fun wordsFor(sv: SettingsValues?): Boolean {
        if (sv != null) {
            val ia = sv.mInputAttributes
            if ((sv.mIncognitoModeEnabled || ia.mNoLearning || ia.mIsPasswordField) && !privateField) { refused.incrementAndGet(); return false }
        }
        return allowedWords()
    }

    /** for the in-memory word helpers that have always refused password fields: true in a password field whose "learn words here" switch is off (a field of any other kind: false) */
    @JvmStatic fun passwordRefused(sv: SettingsValues): Boolean = sv.mInputAttributes.mIsPasswordField && !wordsFor(sv)

    /** a ticket for word learning that may land later ([allowedWords] with it): -1 when taken in a field whose words are not learned */
    @JvmStatic fun ticketWords(): Int = if (FieldLearn.wordsHere()) epoch else -1

    /** whether word learning that took [ticket] ([ticketWords]) may land now: it began where words are learned, and no field with another (private, password, positions, words) state started since */
    @JvmStatic fun allowedWords(ticket: Int): Boolean {
        if (ticket >= 0 && ticket == epoch && FieldLearn.wordsHere()) return true
        refused.incrementAndGet(); return false
    }

    /**
     * Set by the collection runtime when a field starts and when the user's incognito switch changes (main thread). [password]: the field is a password field.
     * Closes everything ([setField] with positions and words off) when [private]; an open gate has both on.
     */
    @JvmStatic @JvmOverloads fun setPrivate(private: Boolean, password: Boolean = false) = setField(private, password, !private, !private)

    /**
     * The one place the gate is set: [private] (nothing general is kept), [password] (a password field: nothing individual is ever kept), and the two switches of the field's
     * class ([positions]: key positions teach the touch model; [words]: its words are learned). The epoch bumps whenever this tuple changes, so a late answer from another
     * field is refused ([ticket], [ticketWords]).
     */
    @JvmStatic @JvmOverloads fun setField(private: Boolean, password: Boolean, positions: Boolean, words: Boolean, effective: FieldClass = FieldClass.NORMAL, wordsStored: Boolean = false) {
        val pw = private && password
        // compared with the tuple of the previous call, not with the live state: the collector closes the switches of a field class without the machinery for the moment between its
        // start and this call ([Collector.startField]), which is no change of the field's state (an address typed in an e-mail field is kept when the same kind of field restarts)
        val changed = private != privateField || pw != passwordField || positions != tPositions || words != tWords || effective != tClass || wordsStored != tStored
        if (!private && privateField) openedAtNs = System.nanoTime()
        passwordField = pw
        privateField = private
        tPositions = positions; tWords = words; tClass = effective; tStored = wordsStored
        FieldLearn.set(positions, words, effective, wordsStored)
        if (changed) epoch++
    }

    @Volatile private var tPositions = true
    @Volatile private var tWords = true
    @Volatile private var tClass = FieldClass.NORMAL
    @Volatile private var tStored = false

    fun resetForTest() { privateField = false; passwordField = false; tPositions = true; tWords = true; tClass = FieldClass.NORMAL; tStored = false; FieldLearn.set(true, true); epoch++; refused.set(0); openedAtNs = Long.MIN_VALUE }
}
