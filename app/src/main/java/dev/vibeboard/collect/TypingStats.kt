// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

/**
 * The numbers of the "Your typing" screen, computed from what [StatsStore] already keeps (per-week counters, touch cells, confusion rows).
 * Nothing is stored for this and nothing is counted for it; the screen only reads. Everything here is a number or a key code: no typed text.
 *
 * Definitions (the same as the analysis of the export, so the screen and the export agree):
 *  - wrong letters per 1,000 taps: sum over arms of sc.<arm>.taps_wrong over sc.<arm>.taps_labelled, times 1,000
 *  - hand fixes per 100 words: sc.<arm>.fix.later_typed + fix.later_corrected over sc.<arm>.words, times 100
 *  - taps per week: sc.<arm>.taps; characters: chars_typed; backspaces: backspaces; autocorrections: autocorrect.fired / autocorrect.undone;
 *    suggestion picks: pick.slot.N plus pick.prediction
 *  - fast taps: touch cells with a speed bin of 0 or 1 (under 170 ms since the previous tap) over all cells that have a speed bin (cell n plus far taps)
 *  - miss rate of a key: confusion rows with that target over the cell taps with that target; the neighbor is the key most often pressed instead
 * A figure whose sample is below its minimum is null: the screen shows "Not enough typing yet".
 */
object TypingStats {
    /** minimum samples: taps for a rate per 1,000 taps, words for a rate per 100 words, taps of one key for its miss rate */
    const val MIN_TAPS = 500L
    const val MIN_WORDS = 200L
    const val MIN_KEY_TAPS = 200L
    /** the keys listed as missed most, and the weeks drawn */
    const val TOP_KEYS = 5
    const val MAX_WEEKS = 12

    /** The sums of one ISO week ([week] 0: all weeks together). */
    class Week(val week: Int) {
        var words = 0L; var taps = 0L; var chars = 0L
        var labelled = 0L; var wrong = 0L
        var fixes = 0L
        var backspaces = 0L
        var acFired = 0L; var acUndone = 0L
        var picks = 0L
        var fastTaps = 0L; var intervalTaps = 0L

        /** wrong letters per 1,000 taps, null when fewer than [MIN_TAPS] labeled taps */
        val wrongPer1000: Double? get() = if (labelled >= MIN_TAPS) wrong * 1000.0 / labelled else null
        val fixesPer100: Double? get() = per100(fixes)
        val backspacesPer100: Double? get() = per100(backspaces)
        val acFiredPer100: Double? get() = per100(acFired)
        val picksPer100: Double? get() = per100(picks)
        /** share of the autocorrections that were undone, percent; null when fewer than 20 fired */
        val acUndonePercent: Double? get() = if (acFired >= 20) acUndone * 100.0 / acFired else null
        /** share of taps that came less than 170 ms after the one before, percent */
        val fastPercent: Double? get() = if (intervalTaps >= MIN_TAPS) fastTaps * 100.0 / intervalTaps else null
        private fun per100(n: Long): Double? = if (words >= MIN_WORDS) n * 100.0 / words else null
    }

    /** One key of the list of most missed keys. [neighbor] is the key code pressed instead most often, [neighborShare] its share of the misses, percent. */
    class MissedKey(val code: Int, val taps: Long, val misses: Long, val neighbor: Int, val neighborShare: Double) {
        val per1000: Double get() = misses * 1000.0 / taps
    }

    class Result(val weeks: List<Week>, val total: Week, val missed: List<MissedKey>, val keysWithEnoughTaps: Int)

    private fun scName(name: String, metric: String): Boolean = name.startsWith(Scorecard.PREFIX) && name.endsWith(".$metric") &&
        name.length > Scorecard.PREFIX.length + metric.length + 1 && name.substring(Scorecard.PREFIX.length, name.length - metric.length - 1).all { it.isDigit() }

    fun compute(store: StatsStore): Result = synchronized(store) {
        // the keys are stored by cell ([dev.vibeboard.layout.CellMap]); the screen names them by the letter they type now
        val counters = store.counterCopy()
        if (store.profiles.none { dev.vibeboard.layout.CellMap.active(it.layout) }) compute(counters, store.cells, store.confusion)
        else {
            fun typed(profile: Int, cell: Int) = dev.vibeboard.layout.CellMap.fromCell(store.profiles.getOrNull(profile)?.layout, cell)
            val cells = HashMap<CellKey, TouchCell>()
            for ((k, v) in store.cells) cells.getOrPut(k.copy(target = typed(k.profile, k.target))) { TouchCell() }.add(v)
            val conf = HashMap<ConfusionKey, Long>()
            for ((k, v) in store.confusion) { val nk = k.copy(target = typed(k.profile, k.target), pressed = typed(k.profile, k.pressed)); conf[nk] = (conf[nk] ?: 0L) + v }
            compute(counters, cells, conf)
        }
    }

    fun compute(counters: Map<CounterKey, Long>, cells: Map<CellKey, TouchCell>, confusion: Map<ConfusionKey, Long>): Result {
        val byWeek = java.util.TreeMap<Int, Week>()
        fun w(week: Int) = byWeek.getOrPut(week) { Week(week) }
        for ((k, n) in counters) {
            val name = k.name
            when {
                name == Counter.CHARS -> w(k.week).chars += n
                name == Counter.BACKSPACES -> w(k.week).backspaces += n
                name == Counter.AC_FIRED -> w(k.week).acFired += n
                name == Counter.AC_UNDONE -> w(k.week).acUndone += n
                name == Counter.PICK_PREDICTION || name.startsWith("pick.slot.") -> w(k.week).picks += n
                name.startsWith(Scorecard.PREFIX) -> when {
                    scName(name, "words") -> w(k.week).words += n
                    scName(name, "taps") -> w(k.week).taps += n
                    scName(name, "taps_labelled") -> w(k.week).labelled += n
                    scName(name, "taps_wrong") -> w(k.week).wrong += n
                    scName(name, "fix.later_typed") || scName(name, "fix.later_corrected") -> w(k.week).fixes += n
                }
            }
        }
        val keyTaps = HashMap<Int, Long>()
        for ((k, c) in cells) {
            val n = (c.n + c.far).toLong()
            if (k.speed >= 0) { val wk = w(k.week); wk.intervalTaps += n; if (k.speed <= 1) wk.fastTaps += n }
            if (Keys.isLetter(k.target)) keyTaps[k.target] = (keyTaps[k.target] ?: 0L) + n
        }
        // misses per target key and what was pressed instead
        val misses = HashMap<Int, HashMap<Int, Long>>()
        for ((k, n) in confusion) if (Keys.isLetter(k.target) && k.pressed != k.target) {
            val m = misses.getOrPut(k.target) { HashMap() }
            m[k.pressed] = (m[k.pressed] ?: 0L) + n
        }
        val ranked = ArrayList<MissedKey>()
        var enough = 0
        for ((code, taps) in keyTaps) {
            if (taps < MIN_KEY_TAPS) continue
            enough++
            val m = misses[code] ?: continue
            val total = m.values.sum()
            if (total <= 0) continue
            val top = m.entries.sortedWith(compareBy({ -it.value }, { it.key })).first()
            ranked.add(MissedKey(code, taps, total, top.key, top.value * 100.0 / total))
        }
        ranked.sortWith(compareBy({ -it.per1000 }, { it.code }))
        val total = Week(0)
        for (wk in byWeek.values) {
            total.words += wk.words; total.taps += wk.taps; total.chars += wk.chars; total.labelled += wk.labelled; total.wrong += wk.wrong
            total.fixes += wk.fixes; total.backspaces += wk.backspaces; total.acFired += wk.acFired; total.acUndone += wk.acUndone
            total.picks += wk.picks; total.fastTaps += wk.fastTaps; total.intervalTaps += wk.intervalTaps
        }
        // the older bucket (week 0) is in the total but is no week of the list; weeks with nothing at all are not listed; the newest MAX_WEEKS are kept, oldest first
        val weeks = byWeek.values.filter { it.week != StatsStore.OLDER_WEEK && (it.words > 0 || it.taps > 0 || it.chars > 0 || it.intervalTaps > 0) }.takeLast(MAX_WEEKS)
        return Result(weeks, total, ranked.take(TOP_KEYS), enough)
    }

    /** Monday of the ISO week [week] (year * 100 + number) as (month 1-12, day of month). */
    fun weekStart(week: Int): Pair<Int, Int> {
        val year = week / 100; val number = week % 100
        val jan4 = IsoWeek.daysFromCivil(year, 1, 4)
        val dow = (((jan4 + 3) % 7 + 7) % 7 + 1).toInt()
        val day = jan4 - (dow - 1) + (number - 1) * 7L
        // civil from days (Hinnant)
        val z = day + 719468
        val era = Math.floorDiv(z, 146097L)
        val doe = z - era * 146097
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
        val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
        return m to d
    }

    /** the label of a key for the screen: a letter in capitals, other keys by name */
    fun keyLabel(code: Int): String = if (Keys.isLetter(code)) String(Character.toChars(Character.toUpperCase(code))) else Keys.name(code)
}
