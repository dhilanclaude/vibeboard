// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.content.SharedPreferences

/** The little bit of the preferences the switch logic needs (so that it can be tested without Android). */
interface SwitchStore {
    fun has(key: String): Boolean
    fun get(key: String, default: Boolean): Boolean
    fun put(key: String, value: Boolean)
    fun remove(key: String)
    fun getText(key: String): String?
    fun putText(key: String, value: String)
}

class PrefsSwitchStore(private val p: SharedPreferences) : SwitchStore {
    override fun has(key: String) = p.contains(key)
    override fun get(key: String, default: Boolean) = try { p.getBoolean(key, default) } catch (_: ClassCastException) { default }
    override fun put(key: String, value: Boolean) = p.edit().putBoolean(key, value).apply()
    override fun remove(key: String) = p.edit().remove(key).apply()
    override fun getText(key: String): String? = try { p.getString(key, null) } catch (_: ClassCastException) { null }
    override fun putText(key: String, value: String) = p.edit().putString(key, value).apply()
}

/** One switch that an imported model turns on: [key] its preference, [on] the value to set, [default] the value it has when nothing was ever stored (the app's own default). */
class TurnOnEntry(val key: String, val on: Boolean, val default: Boolean)

enum class TurnOnState {
    /** this import changed it */
    TURNED_ON,
    /** it was already so before (an earlier import of ours, or the app's default): nothing changed now */
    ALREADY,
    /** the user set it themselves earlier, or undid it: left as the user has it */
    USER_CHOICE,
}

class TurnOnResult(val entry: TurnOnEntry, val state: TurnOnState, val newly: Boolean)

/**
 * What an imported language model turns on, and how that is taken back. The list is the table in dev.vibeboard.llm.ModelDependents (app): one place, edited by the final-defaults
 * decision. Rules:
 *  - a switch the user touched is never changed: "touched" is a stored value that is not the one this logic wrote ([APPLIED] remembers what it wrote), or a switch the user undid
 *    ([DECLINED]);
 *  - a switch that already has the wanted value (the app's default, say) is left alone and is not written;
 *  - [undo] returns what this logic turned on to what it was (no stored value, the default) and remembers that the user did not want it, so that another import does not turn it on again;
 *  - [onModelRemoved] does the same for what this logic turned on and is still as it wrote it, without the memory (a new model turns it on again), and leaves every value the user chose.
 */
object SwitchPlan {
    const val APPLIED = "vb_setup_applied"
    const val DECLINED = "vb_setup_declined"

    private fun readMap(s: SwitchStore, key: String): MutableMap<String, Boolean> {
        val m = LinkedHashMap<String, Boolean>()
        s.getText(key)?.split(';')?.forEach { kv -> val i = kv.indexOf('='); if (i > 0) m[kv.substring(0, i)] = kv.substring(i + 1) == "1" }
        return m
    }
    private fun writeMap(s: SwitchStore, key: String, m: Map<String, Boolean>) {
        if (m.isEmpty()) s.remove(key) else s.putText(key, m.entries.joinToString(";") { it.key + "=" + if (it.value) "1" else "0" })
    }
    private fun readSet(s: SwitchStore, key: String): MutableSet<String> = (s.getText(key)?.split(';')?.filter { it.isNotEmpty() } ?: emptyList()).toMutableSet()
    private fun writeSet(s: SwitchStore, key: String, v: Set<String>) { if (v.isEmpty()) s.remove(key) else s.putText(key, v.joinToString(";")) }

    /** whether the user has made this switch their own: it holds a value that this logic did not write, or they undid it */
    fun userTouched(s: SwitchStore, key: String): Boolean {
        if (key in readSet(s, DECLINED)) return true
        if (!s.has(key)) return false
        val applied = readMap(s, APPLIED)[key] ?: return true
        return s.get(key, !applied) != applied
    }

    /** Turns on what a model that was just installed needs; returns one result per entry (the screen shows the changed ones). */
    fun turnOn(s: SwitchStore, entries: List<TurnOnEntry>): List<TurnOnResult> {
        val applied = readMap(s, APPLIED)
        val out = ArrayList<TurnOnResult>()
        for (e in entries) {
            when {
                userTouched(s, e.key) -> out += TurnOnResult(e, TurnOnState.USER_CHOICE, false)
                applied[e.key] == e.on -> out += TurnOnResult(e, TurnOnState.TURNED_ON, false)   // ours from an earlier import, unchanged since
                s.get(e.key, e.default) == e.on -> out += TurnOnResult(e, TurnOnState.ALREADY, false)
                else -> { s.put(e.key, e.on); applied[e.key] = e.on; out += TurnOnResult(e, TurnOnState.TURNED_ON, true) }
            }
        }
        writeMap(s, APPLIED, applied)
        return out
    }

    /** The user took back what the import turned on (the "undo" of the screen): what it wrote goes, and is not written again by a later import. */
    fun undo(s: SwitchStore, entries: List<TurnOnEntry>) {
        val applied = readMap(s, APPLIED); val declined = readSet(s, DECLINED)
        for (e in entries) {
            val w = applied[e.key] ?: continue
            if (s.has(e.key) && s.get(e.key, !w) == w) s.remove(e.key)   // still as written: back to before; changed by the user since: theirs stays
            applied.remove(e.key); declined += e.key
        }
        writeMap(s, APPLIED, applied); writeSet(s, DECLINED, declined)
    }

    /** The model was removed: what the import turned on and the user did not change goes back to the no-model behavior; the user's own values stay. */
    fun onModelRemoved(s: SwitchStore, entries: List<TurnOnEntry>) {
        val applied = readMap(s, APPLIED)
        for (e in entries) {
            val w = applied[e.key] ?: continue
            if (s.has(e.key) && s.get(e.key, !w) == w) s.remove(e.key)
            applied.remove(e.key)
        }
        writeMap(s, APPLIED, applied)
    }
}
