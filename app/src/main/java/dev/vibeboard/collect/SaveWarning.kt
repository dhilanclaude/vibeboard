// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

/** How well the collected data is being saved, as far as the user needs to know. */
enum class SaveHealth {
    /** nothing known yet (no save attempted, device locked): never a reason to warn, and does not change the remembered state */
    UNKNOWN,
    /** saved with the key that needs an unlocked device */
    SAVED_PROTECTED,
    /** saved with the fallback key because the phone has no screen lock */
    SAVED_UNPROTECTED,
    /** the data cannot be saved (after the fallback was tried) */
    NOT_SAVED,
}

enum class SaveWarningKind { NOT_SAVED, UNPROTECTED }

/**
 * Decides when the keyboard tells the user about the state of the data storage. Pure logic: the state is a [State] that the caller
 * keeps in ordinary preferences, the clock is passed in.
 * - NOT_SAVED: when it begins, and again at most every 24 hours while it lasts.
 * - SAVED_UNPROTECTED: once, when it begins (again only after the state went elsewhere and came back).
 * - SAVED_PROTECTED: never; it only resets the remembered state.
 */
object SaveWarningPolicy {
    const val REPEAT_MS = 24L * 60 * 60 * 1000

    class State(var health: SaveHealth = SaveHealth.UNKNOWN, var lastWarnedMs: Long = 0L)

    /** Updates [state] and returns the warning to show now, or null. With [enabled] false the state is tracked but nothing is shown. */
    fun evaluate(state: State, health: SaveHealth, nowMs: Long, enabled: Boolean): SaveWarningKind? {
        if (health == SaveHealth.UNKNOWN) return null
        val changed = state.health != health
        state.health = health
        val kind = when (health) {
            SaveHealth.NOT_SAVED -> if (changed || nowMs - state.lastWarnedMs >= REPEAT_MS || nowMs < state.lastWarnedMs) SaveWarningKind.NOT_SAVED else null
            SaveHealth.SAVED_UNPROTECTED -> if (changed) SaveWarningKind.UNPROTECTED else null
            else -> null
        }
        if (kind == null || !enabled) return null
        state.lastWarnedMs = nowMs
        return kind
    }

    /** The health of a store, from what it knows. */
    fun healthOf(store: SecureStore): SaveHealth = when {
        store.lastError != null -> SaveHealth.NOT_SAVED
        store.state == SecureStore.State.UNREADABLE -> SaveHealth.NOT_SAVED
        store.keyKind == KeyKind.OPEN -> SaveHealth.SAVED_UNPROTECTED
        store.keyKind == KeyKind.LOCKED -> SaveHealth.SAVED_PROTECTED
        else -> SaveHealth.UNKNOWN
    }

    /** Short reason for the warning text. */
    fun reasonOf(store: SecureStore): String = store.lastError ?: "stored data unreadable"
}
