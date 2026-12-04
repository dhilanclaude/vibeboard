// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

/**
 * The time limit of the hidden test hook: it switches itself off one hour after it was turned on. Pure (no clock, no preferences), so a test can drive it with a fake clock.
 * `since` is the wall-clock millisecond the hook was turned on, 0 when none is stored.
 */
object HookClock {
    const val LIMIT_MS = 60L * 60L * 1000L

    class Result(@JvmField val on: Boolean, @JvmField val since: Long) {
        override fun equals(other: Any?) = other is Result && other.on == on && other.since == since
        override fun hashCode() = on.hashCode() * 31 + since.hashCode()
        override fun toString() = "Result(on=$on, since=$since)"
    }

    /**
     * - off: stays off, the stamp is cleared (turning it off and on again gives a fresh hour);
     * - on without a stamp (a step set the pref directly) or with a stamp in the future (the clock was set back): stamp now;
     * - on for [LIMIT_MS] or more: off, stamp cleared;
     * - otherwise on, the stamp unchanged.
     */
    fun step(prefOn: Boolean, since: Long, now: Long): Result = when {
        !prefOn -> Result(false, 0L)
        since <= 0L || since > now -> Result(true, now)
        now - since >= LIMIT_MS -> Result(false, 0L)
        else -> Result(true, since)
    }
}
