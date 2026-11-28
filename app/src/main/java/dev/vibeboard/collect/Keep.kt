// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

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

    /** Set by the collection runtime when a field starts and when the user's incognito switch changes (main thread). [password]: the field is a password field. */
    @JvmStatic @JvmOverloads fun setPrivate(private: Boolean, password: Boolean = false) {
        passwordField = private && password
        if (private && !privateField) epoch++
        if (!private && privateField) openedAtNs = System.nanoTime()
        privateField = private
    }

    fun resetForTest() { privateField = false; passwordField = false; epoch++; refused.set(0); openedAtNs = Long.MIN_VALUE }
}
