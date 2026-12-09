// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

/**
 * The defaults of the settings that were changed on purpose, one [Generation] per change, and the one-time migration that keeps an install made before a
 * change at its old behavior.
 *
 * A default only applies where the user never set the switch, so changing one silently changes every existing install. Therefore, at the first start after
 * an upgrade, every setting that has no stored value is given its OLD default as an explicit stored value ([freezeWrites]): the install behaves exactly as
 * before, and a fresh install (nothing stored, nothing learned) skips the migration and gets the new defaults. A stored "defaults generation"
 * ([MARKER], an int) says which generations an install has seen; it is written at every first start.
 *
 * The next default change needs ONLY a new [Generation] (the next id, a date, one [Change] per changed key with its old value as a literal and its new
 * value), plus the constant itself and the expected row of VbDefaultsTest. Nothing else: the migration, the "Use the recommended defaults" action and the
 * unit tests read this list. A key that a later generation changes again keeps its earlier row; DefaultGenerationsTest checks that the rows chain
 * (the new value of one is the old value of the next) and that the new values of the latest row of every key are what the code uses.
 *
 * Everything in here is a pure function of its arguments (no Android classes), so it is unit tested without a device.
 */
object DefaultGenerations {
    /** the preference that holds the generation an install has seen (int); absent: made by a build before generations */
    const val MARKER = "vb_defaults_generation"

    /**
     * One setting whose default changed: [old] is what the default was (a literal: it is history), [new] what it is now. [aliases] are older preferences that
     * decide the setting when stored (the migration does not write over them). [group] names the setting as the person sees it: rows that share a group are
     * one setting (the two stored switches behind "Move key labels"). A row whose old and new values are equal is dormant (nothing to freeze or to clear): it
     * only holds the place of a default that may change before release. A row with [correction] = true is a default change that EXISTING installs must follow: an install with nothing stored for the key is NOT frozen at the old value (it gets the new default on the update, as a fresh install does), an install that stored a value keeps it; the row still counts as a change for "Use the recommended defaults".
     */
    class Change(val key: String, val old: Any, val new: Any, val aliases: List<String> = emptyList(), val group: String = key, val correction: Boolean = false) {
        val active: Boolean get() = old != new
    }

    class Generation(val id: Int, val date: String, val changes: List<Change>)

    /** what a fresh install of this build gets that earlier builds did not give; ids rise by one */
    val GENERATIONS: List<Generation> = listOf(
        Generation(1, "2026-11-28", listOf(
            Change("vb_key_targets", "off", dev.vibeboard.engine.decode.TapMode.BALANCED.pref, aliases = listOf(dev.vibeboard.engine.KeyPriors.PREF)),
            Change(dev.vibeboard.engine.KeyPriors.LABELS_PROTECTED_PREF, false, dev.vibeboard.engine.KeyPriors.LABELS_PROTECTED_DEFAULT, group = "vb_key_labels"),
            Change(dev.vibeboard.engine.KeyPriors.LABELS_FREE_PREF, true, dev.vibeboard.engine.KeyPriors.LABELS_FREE_DEFAULT, group = "vb_key_labels"),   // dormant: Free already moved the labels
            Change(dev.vibeboard.engine.KeyLabels.HINTS_FOLLOW_PREF, false, dev.vibeboard.engine.KeyLabels.HINTS_FOLLOW_DEFAULT),
            Change(dev.vibeboard.engine.ModelKeyPriors.PREF, false, dev.vibeboard.engine.ModelKeyPriors.DEFAULT),
            Change(dev.vibeboard.collect.VbLearner.PREF_LEARN_GAMMA, false, dev.vibeboard.collect.VbLearner.DEFAULT_LEARN_GAMMA),
            Change(dev.vibeboard.engine.KeyPriors.PREF_TOUCH_TAIL, false, true),   // literal: it was on from generation 1 to 0.3.1-rc6 (generation 4 turns it off again as a correction),
            Change(dev.vibeboard.typing.VbTypingSettings.PREF_COMPLETIONS, false, dev.vibeboard.typing.VbTypingSettings.DEFAULT_COMPLETIONS),
            Change(dev.vibeboard.typing.VbTypingSettings.PREF_SWIPE_START_MS, "off", dev.vibeboard.typing.VbTypingSettings.DEFAULT_SWIPE_START),
            Change(dev.vibeboard.collect.CollectPrefs.TUNING, true, dev.vibeboard.collect.CollectPrefs.DEF_TUNING),
            Change(dev.vibeboard.collect.CollectPrefs.TIMING, true, dev.vibeboard.collect.CollectPrefs.DEF_TIMING),
            Change(dev.vibeboard.predict.VbPredict.PREF_PREVMSG_SHADOW, true, dev.vibeboard.predict.VbPredict.DEFAULT_PREVMSG_SHADOW),
            Change(helium314.keyboard.latin.settings.Settings.PREF_AUTO_CAP, false, helium314.keyboard.latin.settings.Defaults.PREF_AUTO_CAP),
            Change(helium314.keyboard.latin.settings.Settings.PREF_KEY_USE_DOUBLE_SPACE_PERIOD, false, helium314.keyboard.latin.settings.Defaults.PREF_KEY_USE_DOUBLE_SPACE_PERIOD),
            Change(helium314.keyboard.latin.settings.Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false, helium314.keyboard.latin.settings.Defaults.PREF_BACKSPACE_REVERTS_AUTOCORRECT),
            Change(dev.vibeboard.typing.VbTypingSettings.PREF_KEEP_LOWERCASE, true, dev.vibeboard.typing.VbTypingSettings.DEFAULT_KEEP_LOWERCASE),
            Change(dev.vibeboard.typing.VbTypingSettings.PREF_ABSORB_SPACE_AFTER_PICK, false, dev.vibeboard.typing.VbTypingSettings.DEFAULT_ABSORB_SPACE_AFTER_PICK),   // after a pick or an automatic space after a mark
            // "Key centers per posture": on for fresh installs since 2026-11-28 (VbPosture.DEFAULT); this row freezes
            // existing installs at off and the "recommended defaults" action covers it.
            Change(dev.vibeboard.collect.VbPosture.PREF, false, dev.vibeboard.collect.VbPosture.DEFAULT),
        )),
        Generation(2, "2026-11-29", listOf(
            // a friend must be able to type an emoji out of the box
            Change(helium314.keyboard.latin.settings.Settings.PREF_SHOW_EMOJI_KEY, false, helium314.keyboard.latin.settings.Defaults.PREF_SHOW_EMOJI_KEY),
            // the keyboard follows the system's light / dark setting: light by day (this row), the project's own dark theme by night (unchanged; "day/night mode" is on by default).
            // An install made before keeps the black theme by day.
            Change(helium314.keyboard.latin.settings.Settings.PREF_THEME_COLORS, "swiftkey", helium314.keyboard.latin.settings.Defaults.PREF_THEME_COLORS),
        )),
        Generation(3, "2026-11-29", listOf(
            // "Show key shapes" (thin outlines of the key areas, next to Key targets): on for a fresh install; an install made before keeps it off unless it was switched on
            Change(dev.vibeboard.engine.KeyViz.PREF_SHAPES, false, dev.vibeboard.engine.KeyViz.DEFAULT_SHAPES),
        )),
        Generation(4, "2026-11-30", listOf(
            // "Touch term with a tail": off again (docs section 123). A CORRECTION: installs that never set the switch, including those made fresh with 0.3.0-rc2 or 0.3.1-rc2, must follow the new default, so nothing is frozen
            // at the old "on"; an install that stored a value (a person's choice, or the "off" that generation 1 froze for an install made before it) keeps it.
            Change(dev.vibeboard.engine.KeyPriors.PREF_TOUCH_TAIL, true, dev.vibeboard.engine.KeyPriors.DEFAULT_TOUCH_TAIL, correction = true),
            // "Free: Balanced's limits until a word's first key" (a comparison aid of 0.3.1-rc4 to rc6, where it acted as the rule): off by default, also a correction (docs section 123)
            Change(dev.vibeboard.engine.KeyPriors.PREF_FREE_REST_LIMITS, true, dev.vibeboard.engine.KeyPriors.DEFAULT_FREE_REST_LIMITS, correction = true),
        )),
        Generation(5, "2026-12-01", listOf(
            // "Comma and period decided by touch" (docs section "Comma and period by touch"): on. A CORRECTION: the context took part of the comma and the period after a word at a high context weight (the language source knows no punctuation), so every install follows the new default; an install that stored a value keeps it.
            Change(dev.vibeboard.engine.KeyPriors.PREF_PUNCT_TOUCH, false, dev.vibeboard.engine.KeyPriors.DEFAULT_PUNCT_TOUCH, correction = true),
        )),
        Generation(6, "2026-12-01", listOf(
            // "Comma and period can grow when likely" (docs section "Comma and period can grow when likely"): on. A CORRECTION: a mark the context favors may lead the letter beside it by up to 2 nats (fewer wrong commas and periods, no letter, space or digit worse in the benchmark), so every install follows the new default; an install that stored a value keeps it. A new setting: "old" is the rule before it (off).
            Change(dev.vibeboard.engine.KeyPriors.PREF_PUNCT_CONTEXT_LEAD, false, dev.vibeboard.engine.KeyPriors.DEFAULT_PUNCT_CONTEXT_LEAD, correction = true),
        )),
        Generation(7, "2026-12-02", listOf(
            // "Space bar swipe distance" (vb_space_swipe_step, tenths of a dp per cursor step, a slider): the cursor swipe was 10 dp per step, fixed; the default is now 4.5 dp, about 2.2 times as sensitive. A new setting, so "old" is the fixed distance of before (100).
            // A CORRECTION: an install that never set the slider follows the new default at once; an install that stored a value keeps it. Not a change of the key decision or of the touch term.
            Change(dev.vibeboard.typing.VbTypingSettings.PREF_SPACE_SWIPE_STEP, dev.vibeboard.typing.VbTypingSettings.OLD_SPACE_SWIPE_STEP, dev.vibeboard.typing.VbTypingSettings.DEFAULT_SPACE_SWIPE_STEP, correction = true),
        )),
        Generation(8, "2026-12-02", listOf(
            // "Wait for the model" (vb_llm_wait_ms, ms, a slider on the Language model screen; docs section 144): the commit at Space waits up to 60 ms for the model's answer, always the whole budget. It was a hidden 40 ms that the adaptive wait often cut short or skipped; now the wait is always the whole budget. A new setting, so "old" is the budget of before (40).
            // A CORRECTION: an install that never set the slider follows the new default at once; an install that stored a value keeps it. Not a change of the key decision or of the touch term.
            Change(dev.vibeboard.typing.VbTypingSettings.PREF_LLM_WAIT_MS, dev.vibeboard.typing.VbTypingSettings.OLD_LLM_WAIT_MS, dev.vibeboard.typing.VbTypingSettings.OLD2_LLM_WAIT_MS, correction = true),   // 60: generation 13 moves it on to the current default
        )),
        Generation(9, "2026-12-02", listOf(
            // "Suggest emojis" (HeliBoard's suggest_emojis; docs section 146): the strip may give an emoji the third slot, and the emoji dictionary is added to the normal suggestions. It was on; the default is now OFF so that nobody's typing changes with this build.
            // A CORRECTION: an install that never set the switch follows the new default (off); an install that stored a value keeps it. Not a change of the key decision or of the touch term. Emoji search (":"), the emoji panel's search and the emoji descriptions are not tied to this switch.
            Change(helium314.keyboard.latin.settings.Settings.PREF_SUGGEST_EMOJIS, true, helium314.keyboard.latin.settings.Defaults.PREF_SUGGEST_EMOJIS, correction = true),
        )),
        Generation(10, "2026-12-02", listOf(
            // "Swipe start distance" (vb_swipe_start_distance, percent of a key width, a slider): 75 instead of 50, so that a finger that rolls a little when it presses a key is less often taken for a swipe. A CORRECTION: an install that never set the slider follows the new default; an install that stored a value keeps it.
            Change(dev.vibeboard.typing.VbTypingSettings.PREF_SWIPE_START_DISTANCE, dev.vibeboard.typing.VbTypingSettings.OLD_SWIPE_START_DISTANCE, dev.vibeboard.typing.VbTypingSettings.OLD2_SWIPE_START_DISTANCE, correction = true),   // 75: generation 14 moves it on to the current default
        )),
        Generation(11, "2026-12-02", listOf(
            // "Space bar swipe vibration" (vb_space_swipe_vibration, percent of the strength the cursor swipe's tick had, a slider; 0 = none): 40 instead of the former 100 (softer). A new setting, so "old" is the strength of before (100).
            // A CORRECTION: an install that never set the slider follows the new default; an install that stored a value keeps it. Not a change of the key decision or of the touch term.
            Change(dev.vibeboard.typing.VbTypingSettings.PREF_SPACE_SWIPE_VIBRATION, dev.vibeboard.typing.VbTypingSettings.OLD_SPACE_SWIPE_VIBRATION, dev.vibeboard.typing.VbTypingSettings.DEFAULT_SPACE_SWIPE_VIBRATION, correction = true),
        )),
        Generation(12, "2026-12-03", listOf(
            // "Split run-together words" (vb_eager_split, docs section "Run-together words"): a new setting, on by default; "old" is the behavior of before (off: two common words typed with no space were split only on the evidence of the
            // omitted-space prior 0.001). A CORRECTION: an install that never set the switch follows the new default (it is meant for every install); an install that stored a value keeps it.
            Change(dev.vibeboard.typing.VbTypingSettings.PREF_EAGER_SPLIT, false, dev.vibeboard.typing.VbTypingSettings.DEFAULT_EAGER_SPLIT, correction = true),
        )),
        Generation(13, "2026-12-03", listOf(
            // "Wait for the model" (vb_llm_wait_ms): 80 ms instead of 60. On the user's phone most model answers that missed the 60 ms wait arrived 61 to 80 ms after the Space; an 80 ms wait takes about a quarter of the misses
            // for under a millisecond of extra delay at Space on average (docs section 154). A CORRECTION: an install that never set the slider follows the new default; an install that stored a value keeps it.
            // Not a change of the key decision or of the touch term. Same key as generation 8, whose row stays: old is 60 here.
            Change(dev.vibeboard.typing.VbTypingSettings.PREF_LLM_WAIT_MS, dev.vibeboard.typing.VbTypingSettings.OLD2_LLM_WAIT_MS, dev.vibeboard.typing.VbTypingSettings.DEFAULT_LLM_WAIT_MS, correction = true),
        )),
        Generation(14, "2026-12-04", listOf(
            // "Swipe typing" (vb_swipe_typing): on for a FRESH install; "old" is the default of before (off). NOT a correction: an install made before keeps its state (nothing stored is frozen at
            // off, a stored value, on or off, is never touched). "Use the recommended defaults" removes a stored value of this setting too, so after it an existing install gets on, like a fresh one.
            // Not a change of the key decision or of the touch term; the swipe start distance and delay are unchanged.
            Change(dev.vibeboard.typing.VbTypingSettings.PREF_SWIPE_TYPING, false, dev.vibeboard.typing.VbTypingSettings.DEFAULT_SWIPE_TYPING),
            // "Swipe start distance" (vb_swipe_start_distance): 100 percent of a key width instead of 75, for a FRESH install; also NOT a correction: an install that never set the slider is frozen at 75, one that
            // stored a value keeps it. Same key as generation 10, whose row stays: old is 75 here. The start delay is unchanged.
            Change(dev.vibeboard.typing.VbTypingSettings.PREF_SWIPE_START_DISTANCE, dev.vibeboard.typing.VbTypingSettings.OLD2_SWIPE_START_DISTANCE, dev.vibeboard.typing.VbTypingSettings.DEFAULT_SWIPE_START_DISTANCE),
        )),
        Generation(15, "2026-12-09", listOf(
            // "Labels at learned key centers" (vb_key_labels_learned; docs section 184): on for a FRESH install; "old" is the behavior of before (the setting did not exist: the letters were printed in the middle of the keys
            // while "Move key labels" is off). NOT a correction: an install made before keeps the printed places (nothing stored is frozen at off, a stored value is never touched); "Use the recommended defaults" removes a
            // stored value, so after it an existing install gets on, like a fresh one. Drawing only: not a change of the key decision or of the touch term.
            Change(dev.vibeboard.engine.KeyLabels.LEARNED_PREF, false, dev.vibeboard.engine.KeyLabels.LEARNED_DEFAULT),
        )),
        Generation(16, "2026-12-09", listOf(
            // "Emoji view font scale" (HeliBoard's emoji_font_scale, a slider of 50 to 150 percent; docs section 189): 67 percent instead of 100 for a FRESH install, so the emoji palette (and the emoji search row)
            // shows smaller emoji and, with "Emoji key fit" on (the default), more of them per row. NOT a correction: an install made before keeps 100 percent (nothing stored is frozen at 1.0, a stored value is never
            // touched); "Use the recommended defaults" removes a stored value, so after it an existing install gets 67 percent, like a fresh one. Drawing only. The first float in this table (DefaultsMigration writes floats).
            Change(helium314.keyboard.latin.settings.Settings.PREF_EMOJI_FONT_SCALE, 1.0f, helium314.keyboard.latin.settings.Defaults.PREF_EMOJI_FONT_SCALE),
        )),
    )

    val CURRENT: Int get() = GENERATIONS.last().id

    /** the defaults before generation [id] (key to value of every key a generation up to and including [id] changed): the "old defaults table" */
    fun oldTable(upTo: Int = CURRENT, gens: List<Generation> = GENERATIONS): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        for (g in gens.sortedBy { it.id }) if (g.id <= upTo) for (c in g.changes) if (c.key !in out) out[c.key] = c.old
        return out
    }

    /** the defaults as of generation [upTo]: the new value of the latest row of every key: the "new defaults table" */
    fun newTable(upTo: Int = CURRENT, gens: List<Generation> = GENERATIONS): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        for (g in gens.sortedBy { it.id }) if (g.id <= upTo) for (c in g.changes) out[c.key] = c.new
        return out
    }

    /**
     * The writes that keep an install that has seen generation [from] (0: none) at the behavior it has: for every changed setting with no stored value (in
     * [stored], the preferences as they are, key to value) the old default as an explicit value. A stored value is never overwritten, a setting an alias of
     * which is stored is left to that alias, a row whose old and new values are equal needs nothing, nor does a [Change.correction] (those installs follow the new default). Generations are taken in order, so a key that two
     * generations changed gets the old value of the first one the install has not seen. Idempotent: applying the writes and asking again gives none.
     */
    fun freezeWrites(stored: Map<String, Any?>, from: Int, gens: List<Generation> = GENERATIONS): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        for (g in gens.sortedBy { it.id }) {
            if (g.id <= from) continue
            for (c in g.changes) {
                if (!c.active || c.correction || c.key in stored || c.key in out) continue
                if (c.aliases.any { it in stored }) continue
                out[c.key] = c.old
            }
        }
        return out
    }

    enum class Kind { FRESH, UPGRADE, MARKED }

    /** a package whose last update is later than its first install by more than this was updated (a fresh install sets both to the same moment) */
    const val UPDATE_GAP_MS = 2000L

    /**
     * Whether this start is the first of a fresh install, of an upgrade (or of a restore of the preferences of an install that was made before generations),
     * or of an install that already carries a generation ([MARKED]). Without a marker, ANY sign of earlier use makes it an upgrade: stored preferences other
     * than the marker (a restore from backup onto a fresh install brings the old install's preferences, so it lands here), learned data on the device, or an
     * install time earlier than the update time. Wrongly taking an upgrade for a fresh install changes someone's settings; the other mistake only keeps the
     * old defaults, so doubt means upgrade.
     */
    fun classify(stored: Map<String, Any?>, hasLearnedData: Boolean, firstInstallMs: Long, lastUpdateMs: Long): Kind {
        if (stored[MARKER] is Int) return Kind.MARKED
        val hadPreferences = stored.isNotEmpty()   // a marker of the wrong type is a sign of earlier use too
        return if (hadPreferences || hasLearnedData || lastUpdateMs - firstInstallMs > UPDATE_GAP_MS) Kind.UPGRADE else Kind.FRESH
    }

    /** what the first start does: the preferences to write and the generation to store ([marker]; an install from a later build keeps its higher one) */
    class Plan(val kind: Kind, val writes: Map<String, Any>, val marker: Int)

    fun plan(stored: Map<String, Any?>, hasLearnedData: Boolean, firstInstallMs: Long, lastUpdateMs: Long, gens: List<Generation> = GENERATIONS): Plan {
        val current = gens.maxOf { it.id }
        return when (val kind = classify(stored, hasLearnedData, firstInstallMs, lastUpdateMs)) {
            Kind.FRESH -> Plan(kind, emptyMap(), current)
            Kind.UPGRADE -> Plan(kind, freezeWrites(stored, 0, gens), current)
            Kind.MARKED -> { val seen = stored[MARKER] as Int; Plan(kind, freezeWrites(stored, seen, gens), maxOf(seen, current)) }
        }
    }

    /** the keys that "Use the recommended defaults" removes: every key of a setting (group) with a changed default, and their aliases; dormant settings stay untouched */
    fun clearKeys(gens: List<Generation> = GENERATIONS): Set<String> {
        val rows = gens.flatMap { it.changes }
        val activeGroups = rows.filter { it.active }.map { it.group }.toSet()
        return rows.filter { it.group in activeGroups }.flatMap { listOf(it.key) + it.aliases }.toSet()
    }

    /** how many settings (as the person counts them) "Use the recommended defaults" would change now: those with a stored value that differs from the current default */
    fun changeCount(stored: Map<String, Any?>, gens: List<Generation> = GENERATIONS): Int {
        val newest = LinkedHashMap<String, Change>()
        for (g in gens.sortedBy { it.id }) for (c in g.changes) newest[c.key] = c
        val activeGroups = gens.flatMap { it.changes }.filter { it.active }.map { it.group }.toSet()
        val groups = HashSet<String>()
        for (c in newest.values) {
            if (c.group !in activeGroups) continue
            val v = stored[c.key]
            if (v != null && !sameValue(v, c.new)) groups.add(c.group)
            if (c.aliases.any { it in stored }) groups.add(c.group)
        }
        return groups.size
    }

    private fun sameValue(a: Any?, b: Any?): Boolean = if (a is Boolean || b is Boolean) a.toString() == b.toString() else a == b
}
