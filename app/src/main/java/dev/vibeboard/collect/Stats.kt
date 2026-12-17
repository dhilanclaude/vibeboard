// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.util.Random

/**
 * All sums of one cell (profile, week, tier, target key, ctx, speed bin). Offsets d are (touch - target center)/P;
 * m is (target center - previous same-side touch)/P and exists for the subset of taps with a same-side tap
 * within 1500 ms. Taps with |d| > 2.5 only increment [FAR]. Plain doubles so cells add up element-wise.
 */
class TouchCell {
    val v = DoubleArray(SIZE)

    fun addBase(dx: Double, dy: Double) {
        v[N] += 1.0; v[SDX] += dx; v[SDY] += dy; v[SDXX] += dx * dx; v[SDYY] += dy * dy; v[SDXY] += dx * dy
    }

    fun addWithM(dx: Double, dy: Double, mx: Double, my: Double) {
        v[NM] += 1.0; v[MDX] += dx; v[MDY] += dy; v[MDXX] += dx * dx; v[MDYY] += dy * dy; v[MDXY] += dx * dy
        v[SMX] += mx; v[SMY] += my; v[SMXX] += mx * mx; v[SMYY] += my * my; v[SMXY] += mx * my
        v[SMXDX] += mx * dx; v[SMXDY] += mx * dy; v[SMYDX] += my * dx; v[SMYDY] += my * dy
    }

    fun add(o: TouchCell) { for (i in v.indices) v[i] += o.v[i] }

    val n get() = v[N]
    val nm get() = v[NM]
    val far get() = v[FAR]

    companion object {
        const val N = 0; const val SDX = 1; const val SDY = 2; const val SDXX = 3; const val SDYY = 4; const val SDXY = 5
        // the same sums of d over the subset that has m, followed by the sums involving m
        const val NM = 6; const val MDX = 7; const val MDY = 8; const val MDXX = 9; const val MDYY = 10; const val MDXY = 11
        const val SMX = 12; const val SMY = 13; const val SMXX = 14; const val SMYY = 15; const val SMXY = 16
        const val SMXDX = 17; const val SMXDY = 18; const val SMYDX = 19; const val SMYDY = 20
        const val FAR = 21
        const val SIZE = 22
        const val FAR_LIMIT = 2.5
    }
}

/** One key of a personal hit offsets table: the landing offset in px and the number of taps behind it. */
data class HitOffsetRow(val code: Int, val offsetX: Float, val offsetY: Float, val n: Int, /** px the top edge of the space bar moves up in this letter's column (0: not moved) */ val spaceEdge: Float = 0f)

data class CellKey(val profile: Int, val week: Int, val tier: Tier, val target: Int, val ctx: Ctx, val speed: Int)
data class ConfusionKey(val profile: Int, val week: Int, val tier: Tier, val target: Int, val pressed: Int)
/** gapBin: see [StatsStore.raceGapBin] (negative: the key meant second went down first); travel 0 <-0.5, 1 middle, 2 >0.5, 3 unknown; all in the order the keys were meant */
data class RaceKey(val profile: Int, val week: Int, val tier: Tier, val gapBin: Int, val cross: Boolean, val rollover: Boolean,
                   val travelBin: Int, val swapped: Boolean)
data class CounterKey(val week: Int, val name: String)
data class HistKey(val profile: Int, val name: String, val side: Int)
/** A near-edge cell: taps within [NearEdge.BAND_P] key pitches of the space bar's printed top edge, see [NearEdge]. All fields are small integers (key = key code produced). */
/** The personal swipe statistics of one profile and ISO week: [dev.vibeboard.engine.swipe.SwipeSums] (25 additive sums), added only in batches of at least 10 kept swipes. */
data class SwipeSumKey(val profile: Int, val week: Int)
/** The landing sums of one key's labeled taps attributed to a posture (0 two thumbs, 1 right only, 2 left only) by the detector's posterior. */
data class PostureKey(val profile: Int, val posture: Int, val target: Int)

data class EdgeKey(val profile: Int, val week: Int, val mode: Int, val side: Int, val xBucket: Int, val distBucket: Int, val key: Int)

/** Fixed-width histogram: the first bin also holds underflow, the last overflow; a zero-bin holds exact zeros ("not reported"). */
class HistSpec(val name: String, val lo: Double, val width: Double, val bins: Int, val zeroBin: Boolean = false) {
    val size get() = bins + (if (zeroBin) 1 else 0)
    fun bin(value: Double): Int {
        if (zeroBin && value == 0.0) return 0
        val i = Math.floor((value - lo) / width).toInt().coerceIn(0, bins - 1)
        return i + (if (zeroBin) 1 else 0)
    }
}

object HistSpecs {
    /** down-to-down time between consecutive taps; side index 0 same side, 1 other side */
    val INTERVAL = HistSpec("interval_ms", 0.0, 10.0, 100)
    val DURATION = HistSpec("duration_ms", 0.0, 5.0, 80)
    val MAJOR = HistSpec("major_p", 0.0, 0.02, 100, zeroBin = true)
    val MINOR = HistSpec("minor_p", 0.0, 0.02, 100, zeroBin = true)
    val ORIENTATION = HistSpec("orientation_rad", -1.6, 0.1, 33)
    val PRESSURE = HistSpec("pressure", 0.0, 0.02, 51, zeroBin = true)
    val ALL = listOf(INTERVAL, DURATION, MAJOR, MINOR, ORIENTATION, PRESSURE)
    fun byName(name: String) = ALL.firstOrNull { it.name == name }
}

/** Names of the per-week counters. */
object Counter {
    // words by alignment class (labeled words only)
    fun wordClass(c: AlignClass) = "words." + c.name.lowercase()
    const val WORDS_UNTRACKED = "words.untracked" // letters not all from taps, or text changed behind our back
    const val WORDS_EDITED = "words.edited_unlabelled" // text of a pending word deleted without re-opening it
    fun skipped(c: FieldClass) = "words_skipped." + c.name.lowercase()
    const val MIDWORD_FIX = "mid_word_fixes"
    /** a touch whose personal hit-region detection threw: the stock key was used for that touch (a number, to see that it happens) */
    const val HIT_FAILED = "hit.failed"
    /** a key-shape picture (lines or key borders) was traced while the decision changed under it and was dropped and made again (numbers only: how often it happens in real use) */
    const val KEYVIZ_MIXED = "keyviz.mixed_field"
    /** the same, and the picture was still mixed after the retries: nothing was drawn until the next state */
    const val KEYVIZ_GAVE_UP = "keyviz.gave_up"
    /** key-shape pictures (lines or key borders) the fast trace finished: made or not (numbers only; the denominator of [KEYVIZ_NOT_MADE]) */
    const val KEYVIZ_PICTURES = "keyviz.pictures"
    /** of those, the ones that were not made: the trace hit a limit or failed its self-check, or the decision changed under it (the last valid picture stays on screen) */
    const val KEYVIZ_NOT_MADE = "keyviz.not_made"
    /** fields that opened with a key-shape picture due (numbers only): 1.5 s after the start, and of those the ones with no picture to draw (`keyviz.field_nopic`, with the reason in `keyviz.field_nopic_unasked|asked|otherkb|noshow`) */
    const val KEYVIZ_FIELD_CHECKS = "keyviz.field_checks"
    const val KEYVIZ_FIELD_NOPIC = "keyviz.field_nopic"
    /** the work of the key-viz thread, counted like `keyviz.pictures` (numbers only): requests that traced, the decision evaluations they made, and their thread CPU in microseconds; evaluations per request is the work of a picture, microseconds per evaluation is what that work costs on this phone */
    const val KEYVIZ_WORK_CALLS = "keyviz.work_calls"
    const val KEYVIZ_EVALS = "keyviz.evals"
    const val KEYVIZ_WORK_US = "keyviz.work_us"
    /** pictures by kind (numbers only): key borders (the shapes of "Key borders"), the lit regions of every key made after a line picture, and the picture of a long press's rule made ahead */
    const val KEYVIZ_KIND_BORDERS = "keyviz.kind_borders"
    const val KEYVIZ_KIND_LIT = "keyviz.kind_lit"
    const val KEYVIZ_KIND_HOLD = "keyviz.kind_hold"
    /** taps labeled as aimed at the space bar although they landed on a letter key (the space was missed) */
    const val MISSED_SPACE = "words.missed_space"
    /** taps on the space bar labeled as aimed at the letter the final word has there */
    const val SPACE_FOR_LETTER = "words.space_for_letter"
    const val AC_FIRED = "autocorrect.fired"
    const val AC_UNDONE = "autocorrect.undone"
    const val AC_FIXED_RETYPE = "autocorrect.fixed_retype"
    const val PICK_PREDICTION = "pick.prediction"
    fun pickSlot(slot: Int) = "pick.slot." + slot.coerceIn(0, 9)
    fun pickLetters(n: Int) = "pick.letters." + n.coerceIn(0, 12)
    const val CHARS = "chars_typed"
    const val BACKSPACES = "backspaces"
    const val POPUP_LONGPRESS = "popup_longpress"
    /** "Long-press symbols use" (docs/engine-decoder.md): long presses on a letter, digit, comma or period key of the main keyboard, per choice in effect (moving, learned, printed): total; those where the choice moved the symbol to another key than the tap's (learned, printed); and, while the choice is moving, those where each rule would have (shadow) */
    const val SYMBOL_LP_TOTAL = "symbol_lp.total."
    const val SYMBOL_LP_DIFFERS = "symbol_lp.differs."
    const val SYMBOL_LP_SHADOW = "symbol_lp.shadow_differs."
    const val KEY_REPEAT = "key_repeat"
    const val SWIPE_SPACE = "swipe_space"
    const val SWIPE_BACKSPACE = "swipe_backspace"
    /** a touch on the space bar that slid at least one cursor step sideways and still ended as a typed space (how often "Instant" would have swallowed a space) */
    const val SPACE_SLIDE_TYPED_SPACE = "space_slide_typed_space"
    /** a space bar swipe that really moved the cursor */
    const val SPACE_SWIPE_CURSOR_MOVED = "space_swipe_cursor_moved"
    const val OFF_LAYOUT_TAPS = "taps_off_alphabet_layout"
    const val OTHER_KEY_TAPS = "taps_other_keys"
    const val INVERTED_TAPS = "taps_inverted_order"
    const val LABELS_NO_KEY = "labels_without_key_centre"
    /** taps whose key was decided by the personal hit regions (per row, 0 = top) and those where that differed from the stock decision */
    fun engineTaps(row: Int) = "engine_taps.row" + row.coerceIn(0, 9)
    fun engineDiffers(row: Int) = "engine_differs.row" + row.coerceIn(0, 9)
    /** Space presses that the stock detection would have given to a letter key: the movable top edge of the space bar decided them */
    const val ENGINE_SPACE_GAINED = "engine_space_gained"
}

/** One labeled tap in the reservoir sample. No timestamp, no sequence number. Offsets in P*100, times in ms. */
data class TapSample(
    val profile: Int, val tier: Int, val target: Int, val pressed: Int, val dx100: Int, val dy100: Int, val ctx: Int,
    val intervalPrevMs: Int, val intervalSameMs: Int, val durationMs: Int,
    val prevSameKey: Int, val prevSameDx100: Int, val prevSameDy100: Int, val prevKey: Int,
    val major100: Int, val minor100: Int, val orientation100: Int, val swapped: Boolean, val pos: Int, val lenClass: Int,
    /** schema 25: the decision function's terms and the thumb's travel ([TapTerms.FIELDS]); [TapTerms.NONE] for rows of earlier documents */
    val ext: TapTerms.Ext = TapTerms.NONE,
)

/**
 * Every additive statistic of the touch and race models and the counters, histograms and the tap sample.
 * Thread safe; [merge] adds another store (used to combine counts gathered while storage was unreadable).
 * Nothing in here can hold text: keys are single key codes, everything else is numbers.
 */
class StatsStore(private val random: Random = Random()) {
    val profiles = ArrayList<Profile>()
    val cells = HashMap<CellKey, TouchCell>()
    val confusion = HashMap<ConfusionKey, Long>()
    val race = HashMap<RaceKey, Long>()
    val counters = HashMap<CounterKey, Long>()
    val hists = HashMap<HistKey, LongArray>()
    /** near-edge counts: [0] taps, [1] of those whose character was deleted within the next two key presses */
    val edge = HashMap<EdgeKey, LongArray>()
    /** personal swipe statistics (schema 13): per profile and week the 25 sums of [dev.vibeboard.engine.swipe.SwipeSums], added as kept swipes come (schema 42: at once) */
    val swipeSums = HashMap<SwipeSumKey, DoubleArray>()
    /** one row of numbers per swiped word (schema 42, [dev.vibeboard.swipe.SwipeLog.FIELDS]), oldest first, at most [dev.vibeboard.swipe.SwipeLog.MAX_ROWS]; per-swipe rows like the tap samples */
    val swipeLog = ArrayList<IntArray>()
    /** one row of numbers per qualifying Backspace tap inside a committed word (schema 43, [BkspLog.FIELDS]), oldest first, at most [BkspLog.MAX_ROWS]; per-tap rows like the tap samples */
    val bkspLog = ArrayList<IntArray>()
    val sample = ArrayList<TapSample>()
    var sampleSeen = 0L; private set
    /**
     * Space-bar taps, in a reservoir of their own so that the Space taps (one in six) do not crowd the letter rows out of [sample]: taps that
     * registered as Space (tier plain) and taps labeled as aimed at Space (the missed spaces). Same rows as [sample], offsets from the center
     * of the bar; same guarantees (uniform, random order, no timestamp, no sequence number).
     */
    val sampleSpace = ArrayList<TapSample>()
    var sampleSpaceSeen = 0L; private set
    /** incremented on every change; lets the storage skip saves when nothing happened */
    @Volatile var changes = 0L; private set

    /** key tables of the profiles (profile id -> table), kept for the export; profiles of data stored earlier have none */
    val keyTables = HashMap<Int, List<KeyCell>>()

    /** the personal hit offsets in use per profile (profile id -> rows), for the export */
    val hitOffsets = HashMap<Int, List<HitOffsetRow>>()

    /**
     * Posture (schema 28; docs/engine-decoder.md, "Posture"): per profile, posture and key the soft sums of the labeled taps' landing
     * ([POSTURE_FIELDS]: weight, sum dx, sum dy, sum dx^2, sum dy^2 in key pitches from the printed center, weighted by the posterior of
     * the posture at the tap); the same kind of numbers as [cells], split by posture. Behind Keep like every labeled statistic.
     */
    val postureCells = HashMap<PostureKey, DoubleArray>()
    /** the posture detector's learned sums ([dev.vibeboard.engine.decode.PostureLearned]; numbers only), null before any */
    var postureModel: DoubleArray? = null
    /** the user's calibration rounds (posture -> rows of [VbPosture.CALIB_FIELDS]): kept only when the user runs a round on the data screen */
    val calibration = HashMap<Int, List<IntArray>>()
    @Volatile private var postureChanges = 0L
    fun postureVersion() = postureChanges

    @Synchronized fun keepPostureModel(v: DoubleArray) { if (!Keep.allowed()) return; changes++; postureModel = v.clone() }
    @Synchronized fun postureModelCopy(): DoubleArray? = postureModel?.clone()
    @Synchronized fun setCalibration(posture: Int, rows: List<IntArray>) { changes++; calibration[posture] = rows.map { it.clone() } }
    @Synchronized fun clearCalibration() { changes++; calibration.clear() }
    @Synchronized fun calibrationCount(posture: Int) = calibration[posture]?.size ?: 0
    /** the stored calibration rows of a posture (0 two thumbs, 1 right, 2 left), null if none; the list is replaced, never changed, when a round is redone */
    @Synchronized fun calibrationRows(posture: Int): List<IntArray>? = calibration[posture]
    /** per key of the profiles of [signature]: (weight, sum dx, sum dy) in key pitches of [posture] */
    @Synchronized fun postureSums(signature: String, posture: Int): Map<Int, DoubleArray> {
        val ids = profiles.indices.filter { profiles[it].signature == signature }.toSet()
        val out = HashMap<Int, DoubleArray>()
        // the side-unknown part (slots 4 and 5) belongs to the right and left thumb's sums; it is faded out after the calibration
        for ((k, v) in postureCells) if ((if (k.posture >= UNKNOWN_SLOT) k.posture - UNKNOWN_SLOT + 1 else k.posture) == posture && k.profile in ids) {
            // stored under the cell's letter; read back for the key that types that letter now ([dev.vibeboard.layout.CellMap])
            val o = out.getOrPut(dev.vibeboard.layout.CellMap.fromCell(profiles[k.profile].layout, k.target)) { DoubleArray(3) }; o[0] += v[0]; o[1] += v[1]; o[2] += v[2]
        }
        return out
    }
    /** both calibration rounds of the one-thumb postures are stored: the side-unknown taps no longer enter the per-thumb sums and what they added fades */
    private fun bothRounds() = calibration.containsKey(1) && calibration.containsKey(2)
    private fun addPosture(pid: Int, target: Int, post: FloatArray, dx: Double, dy: Double) {
        val calibrated = bothRounds()
        if (calibrated) fadeUnknownSide(pid)
        val unknownSide = post.size == 3 && dev.vibeboard.engine.decode.PostureDetector.oneSideUnknown(DoubleArray(3) { post[it].toDouble() })
        for (i in post.indices) {
            val w = post[i].toDouble()
            if (w < 1e-3) continue
            // a one-thumb weight of a tap whose side is unknown goes to its own slot (4 right, 5 left): the same sums, kept apart
            val slot = if (unknownSide && i >= 1) i - 1 + UNKNOWN_SLOT else i
            if (calibrated && slot >= UNKNOWN_SLOT) continue
            val a = postureCells.getOrPut(PostureKey(pid, slot, target)) { DoubleArray(POSTURE_FIELDS.size) }
            a[0] += w; a[1] += w * dx; a[2] += w * dy; a[3] += w * dx * dx; a[4] += w * dy * dy
        }
        postureChanges++
    }
    /** one tap of the profile after the calibration: the side-unknown sums of the profile fade by half every [UNKNOWN_HALF_LIFE] taps */
    private fun fadeUnknownSide(pid: Int) {
        val f = Math.pow(0.5, 1.0 / UNKNOWN_HALF_LIFE)
        for ((k, a) in postureCells) if (k.posture >= UNKNOWN_SLOT && k.profile == pid) for (i in a.indices) a[i] *= f
    }
    /**
     * Stores of schema 50 and older hold the unknown-side taps inside the right and left sums. The split is not recoverable per tap: the share
     * of side-unknown taps among the one-thumb taps (counters posture.one_side_unknown / posture.one_side_known) of the whole store is moved
     * from every right and left cell to the unknown-side slots, where the calibration fades it. No counters: nothing moves.
     */
    @Synchronized internal fun migratePostureUnknownSplit() {
        val unk = counterTotal("posture.one_side_unknown").toDouble(); val kn = counterTotal("posture.one_side_known").toDouble()
        if (unk + kn <= 0.0) return
        val u = unk / (unk + kn)
        for (k in postureCells.keys.filter { it.posture in 1..2 }) {
            val a = postureCells[k] ?: continue
            val moved = DoubleArray(a.size) { a[it] * u }
            for (i in a.indices) a[i] -= moved[i]
            val to = postureCells.getOrPut(PostureKey(k.profile, k.posture - 1 + UNKNOWN_SLOT, k.target)) { DoubleArray(a.size) }
            for (i in a.indices) to[i] += moved[i]
        }
        postureChanges++
    }

    /** touch: hit offsets are derived from the touch cells ([Keep.allowedTouch]) */
    @Synchronized fun setHitOffsets(profile: Int, rows: List<HitOffsetRow>) { if (!Keep.allowedTouch()) return; changes++; hitOffsets[profile] = rows }
    /** [setHitOffsets] for the profile of [g], which is registered only when the rows may be kept ([Keep]) */
    @Synchronized fun setHitOffsets(g: KeyGeometry, rows: List<HitOffsetRow>) {
        if (!Keep.allowedTouch()) return
        // the rows are of the keys as typed; the store keeps them by cell ([dev.vibeboard.layout.CellMap]), so a changed letter does not change what is stored
        val layout = g.profile.layout
        setHitOffsets(profileId(g), if (!dev.vibeboard.layout.CellMap.active(layout)) rows else rows.map { it.copy(code = dev.vibeboard.layout.CellMap.toCell(layout, it.code)) })
    }

    /** the code of the cell of the key that types [code] under the profile of [g] (the letter the layout file has there) */
    internal fun cellOf(g: KeyGeometry, code: Int) = dev.vibeboard.layout.CellMap.toCell(g.profile.layout, code)

    /** the id of the profile of [g], which is new when any key moved or changed size; remembers the key table of a new profile */
    @Synchronized fun profileId(g: KeyGeometry): Int {
        val id = profileId(g.profile)
        if (!keyTables.containsKey(id) && g.profile.signature.isNotEmpty()) {
            val layout = g.profile.layout
            keyTables[id] = if (!dev.vibeboard.layout.CellMap.active(layout)) g.keyTable()
                else g.keyTable().map { KeyCell(dev.vibeboard.layout.CellMap.toCell(layout, it.code), it.cx, it.cy, it.width, it.height) }.sortedBy { it.code } // by cell, like everything stored, in the same order as without a change
        }
        return id
    }

    @Synchronized fun profileId(p: Profile): Int {
        val i = profiles.indexOf(p)
        if (i >= 0) return i
        profiles.add(p)
        return profiles.size - 1
    }

    /** Guards [counters] only. count() runs on the main thread for every touch and must never wait for a save's copy of the rest of the store, which is taken under the store's own lock (lock order: store, then this one). */
    private val counterLock = Any()
    /** the newest week count() has seen or a load found; the counters of weeks older than [COUNTER_WEEKS] before it are folded into [OLDER_WEEK] when it moves forward */
    private var prunedFor = 0

    fun count(week: Int, name: String, by: Long = 1) {
        if (!Keep.allowed()) return // nothing is kept from a private field ([Keep])
        if (Quiet.on && !Quiet.countsAnyway(name)) return // "Only what typing needs": counters cost a lock and a map entry each
        add(week, name, by)
    }

    /**
     * A health counter (HealthLog: a crash, an ANR, a load-guard trip): a number about the app that is made from nothing typed, so no field state matters and the [Keep] gate does not apply
     * (the collection switch is checked by the caller). The quiet switch still stops it, like every counter that is not typing's own.
     */
    fun countHealth(week: Int, name: String, by: Long = 1) {
        if (Quiet.on && !Quiet.countsAnyway(name)) return
        add(week, name, by)
    }

    private fun add(week: Int, name: String, by: Long) {
        synchronized(counterLock) {
            val k = CounterKey(week, name)
            counters[k] = (counters[k] ?: 0L) + by
            if (week > prunedFor) { prunedFor = week; foldBefore(week) }
            changes++ // after the update: a save that reads the change count first never sees a count it does not hold
        }
    }

    /** Sums the counters of weeks more than [COUNTER_WEEKS] before [week] into the bucket [OLDER_WEEK], name by name: the totals over all weeks stay exact, the number of keys stays bounded. Idempotent. Caller holds [counterLock]. */
    private fun foldBefore(week: Int) {
        val cutoff = weeksBefore(week, COUNTER_WEEKS)
        val old = counters.entries.filter { it.key.week in 1 until cutoff }.map { it.key to it.value }
        if (old.isEmpty()) return
        for ((k, n) in old) {
            counters.remove(k)
            val o = CounterKey(OLDER_WEEK, k.name)
            counters[o] = (counters[o] ?: 0L) + n
        }
        changes++
    }

    /** Folds old weeks of counters that arrived by a load or a merge (count() folds as time moves forward). */
    fun foldCounters() {
        synchronized(counterLock) {
            val newest = maxOf(prunedFor, counters.keys.maxOfOrNull { it.week } ?: 0)
            if (newest > 0) { prunedFor = newest; foldBefore(newest) }
        }
        foldTouchWeeks()
    }

    /**
     * The same fold for the statistics keyed by week besides the counters (touch cells, confusion, race, near-edge, swipe sums): every week more than [COUNTER_WEEKS] before the newest week is
     * summed into [OLDER_WEEK], key by key (all of them are additive sums or counts, so the totals over all weeks, which the learners and the analyses read, stay exact; only the split by
     * week of the old weeks goes). Without it these grew by about 1,200 cells and 300 other rows per week of use, for ever. Idempotent; called at every save and export, after a load and a merge.
     */
    @Synchronized fun foldTouchWeeks() {
        var newest = synchronized(counterLock) { prunedFor }
        for (k in cells.keys) if (k.week > newest) newest = k.week
        for (k in confusion.keys) if (k.week > newest) newest = k.week
        for (k in race.keys) if (k.week > newest) newest = k.week
        for (k in edge.keys) if (k.week > newest) newest = k.week
        for (k in swipeSums.keys) if (k.week > newest) newest = k.week
        if (newest <= 0) return
        val cutoff = weeksBefore(newest, COUNTER_WEEKS)
        var any = false
        for (k in cells.keys.filter { it.week in 1 until cutoff }) { val c = cells.remove(k)!!; cells.getOrPut(k.copy(week = OLDER_WEEK)) { TouchCell() }.add(c); any = true }
        for (k in confusion.keys.filter { it.week in 1 until cutoff }) { val n = confusion.remove(k)!!; val o = k.copy(week = OLDER_WEEK); confusion[o] = (confusion[o] ?: 0L) + n; any = true }
        for (k in race.keys.filter { it.week in 1 until cutoff }) { val n = race.remove(k)!!; val o = k.copy(week = OLDER_WEEK); race[o] = (race[o] ?: 0L) + n; any = true }
        for (k in edge.keys.filter { it.week in 1 until cutoff }) { val a = edge.remove(k)!!; val m = edge.getOrPut(k.copy(week = OLDER_WEEK)) { LongArray(a.size) }; for (i in a.indices) m[i] += a[i]; any = true }
        for (k in swipeSums.keys.filter { it.week in 1 until cutoff }) { val a = swipeSums.remove(k)!!; val m = swipeSums.getOrPut(k.copy(week = OLDER_WEEK)) { DoubleArray(a.size) }; for (i in a.indices) m[i] += a[i]; any = true }
        if (any) changes++
    }

    /** A copy of the counters, for readers that walk them. */
    fun counterCopy(): Map<CounterKey, Long> = synchronized(counterLock) { HashMap(counters) }

    /** The sum of the counters whose key passes [pred]. */
    fun counterSumWhere(pred: (CounterKey) -> Boolean): Long = synchronized(counterLock) { counters.entries.filter { pred(it.key) }.sumOf { it.value } }

    fun counter(week: Int, name: String) = synchronized(counterLock) { counters[CounterKey(week, name)] ?: 0L }

    /** A batch of kept swipes (at least [dev.vibeboard.swipe.SwipeFitStore.BATCH]) of profile [profile]: adds their sums. */
    @Synchronized fun addSwipeSums(profile: Int, week: Int, sums: DoubleArray) {
        if (!Keep.allowed()) return // nothing is kept from a private field ([Keep])
        changes++
        val a = swipeSums.getOrPut(SwipeSumKey(profile, week)) { DoubleArray(sums.size) }
        for (i in sums.indices) a[i] += sums[i]
    }

    /** One qualifying Backspace tap's row of numbers ([BkspLog]); kept as given (its outcome is filled in when the word is final); the oldest row goes when the log is full. */
    @Synchronized fun addBkspLog(row: IntArray) {
        if (!Keep.allowed()) return
        changes++
        bkspLog.add(row)
        while (bkspLog.size > BkspLog.MAX_ROWS) bkspLog.removeAt(0)
    }

    /** One swiped word's row of numbers ([dev.vibeboard.swipe.SwipeLog]); the oldest row goes when the log is full. */
    @Synchronized fun addSwipeLog(row: IntArray) {
        if (!Keep.allowed()) return // nothing is kept from a private field ([Keep])
        changes++
        swipeLog.add(row.clone())
        while (swipeLog.size > dev.vibeboard.swipe.SwipeLog.MAX_ROWS) swipeLog.removeAt(0)
    }

    /** All swipe sums added up (every profile and week: the sums are in key pitches, the same on every layout); null if there are none. */
    @Synchronized fun swipeSumsTotal(): DoubleArray? {
        if (swipeSums.isEmpty()) return null
        val t = DoubleArray(swipeSums.values.first().size)
        for (a in swipeSums.values) for (i in t.indices) t[i] += a.getOrElse(i) { 0.0 }
        return t
    }

    /** The sums the personal swipe fit is made from: every profile, older weeks faded ([dev.vibeboard.engine.swipe.SwipeSums.faded]); null if there are none. */
    @Synchronized fun swipeSumsForFit(): DoubleArray? {
        val byWeek = HashMap<Int, DoubleArray>()
        for ((k, a) in swipeSums) { val t = byWeek.getOrPut(k.week) { DoubleArray(a.size) }; for (i in t.indices) t[i] += a.getOrElse(i) { 0.0 } }
        return dev.vibeboard.engine.swipe.SwipeSums.faded(byWeek)
    }

    /** One finished near-edge observation. */
    @Synchronized fun addNearEdge(k: EdgeKey, deleted: Boolean) {
        if (!Keep.allowed()) return // nothing is kept from a private field ([Keep])
        changes++
        val a = edge.getOrPut(k) { LongArray(2) }
        a[0]++; if (deleted) a[1]++
    }
    /** the sums over the weeks of every counter whose name starts with [prefix], in one pass (the battery line reads about sixty) */
    fun counterSums(prefix: String): Map<String, Long> = synchronized(counterLock) {
        val out = HashMap<String, Long>()
        for ((k, v) in counters) if (k.name.startsWith(prefix)) out[k.name] = (out[k.name] ?: 0L) + v
        out
    }

    fun counterTotal(name: String) = synchronized(counterLock) { counters.entries.filter { it.key.name == name }.sumOf { it.value } }

    /** the weekly counters named in [names] (a copy; numbers only), for the learners that weigh counts by age */
    fun countersOf(names: Set<String>): Map<CounterKey, Long> = synchronized(counterLock) { counters.filter { it.key.name in names } }

    /**
     * The gate of one write of a tap's statistics: [touchOnly] (the field keeps nothing general, but its "learn key positions here" switch is on, [FieldLearn]): only the
     * aggregate touch statistics may be written ([Keep.allowedTouch]); otherwise the general gate ([Keep.allowed]).
     */
    private fun gate(touchOnly: Boolean) = if (touchOnly) Keep.allowedTouch() && FieldLearn.positionsHere() else Keep.allowed()

    /** touch: tap-observation histograms ([Keep.allowedTouch]; its only writer is [addTapObservation], which has its own gate) */
    @Synchronized fun histAdd(profile: Int, spec: HistSpec, side: Int, value: Double) {
        if (!Keep.allowedTouch()) return // nothing is kept from a private field ([Keep])
        changes++
        val h = hists.getOrPut(HistKey(profile, spec.name, side)) { LongArray(spec.size) }
        h[spec.bin(value)]++
    }

    /**
     * Histograms and counters that need no label; called when a tap arrives. [touchOnly]: the histograms only (no counter), see [gate].
     * One tap of a field with no composing word (a password field, e-mail and address fields ...) is learned by [addKeyTapped].
     */
    @Synchronized fun addTapObservation(tap: Tap, week: Int, touchOnly: Boolean = false) {
        if (!gate(touchOnly)) return // nothing is kept from a private field ([Keep])
        if (Quiet.on) return
        val pid = profileId(tap.geometry)
        val p = tap.pitch.toDouble()
        val s = tap.side.ordinal
        if (tap.upMs != Tap.NO_TIME && tap.durationMs >= 0) histAdd(pid, HistSpecs.DURATION, s, tap.durationMs.toDouble())
        histAdd(pid, HistSpecs.MAJOR, s, tap.major / p)
        histAdd(pid, HistSpecs.MINOR, s, tap.minor / p)
        histAdd(pid, HistSpecs.ORIENTATION, s, tap.orientation.toDouble())
        histAdd(pid, HistSpecs.PRESSURE, s, tap.pressure.toDouble())
        if (tap.hasPrev) {
            if (tap.gapMs < 0) { if (!touchOnly) count(week, Counter.INVERTED_TAPS) }
            else if (tap.gapMs <= Tap.CONTEXT_MS) histAdd(pid, HistSpecs.INTERVAL, if (tap.prevSameSide) 0 else 1, tap.gapMs.toDouble())
        }
    }

    /**
     * One tap learned by the key it registered on, in a field of the touch-only kind that has no composing word to label it with (a password field, e-mail and address
     * fields, the lock screen ...): its histograms and its cell (label: the key itself, tier plain). Aggregates only: no sample row, no counter, no posture, learner or shadow.
     * Needs the field's positions switch ([FieldLearn.positionsHere]).
     */
    @Synchronized fun addKeyTapped(tap: Tap, week: Int) {
        if (!gate(true)) return
        addTapObservation(tap, week, true)
        if (!Keys.isTargetKey(tap.code) || tap.engineGained) return
        addLabel(TapLabel(tap, tap.code, PosClass.FIRST, 1, false), Tier.PLAIN, week, false, true)
    }

    /** A tap on space, apostrophe, comma, period, backspace, enter, shift or 123: the label is the key itself (tier plain). [touchOnly]: see [gate]. */
    @Synchronized fun addSpecialTap(tap: Tap, week: Int, withSample: Boolean = false, touchOnly: Boolean = false) {
        if (!gate(touchOnly)) return // nothing is kept from a private field ([Keep])
        if (!Keys.isTargetKey(tap.code) || Keys.isAlignable(tap.code)) return
        addLabel(TapLabel(tap, tap.code, PosClass.FIRST, 1, false), Tier.PLAIN, week, withSample && tap.code == Keys.SPACE, touchOnly)
    }

    /** A Space press that the stock detection would have given to a letter: only a row of the Space sample, no cell (see [Tap.engineGained]). Individual taps: [Keep.allowedSamples] when [touchOnly]. */
    @Synchronized fun addSpaceSampleOnly(tap: Tap, week: Int, touchOnly: Boolean = false) {
        if (!(if (touchOnly) Keep.allowedSamples() && FieldLearn.positionsHere() else Keep.allowed())) return // nothing is kept from a private field ([Keep])
        val g = tap.geometry
        if (!g.hasKey(Keys.SPACE)) return
        changes++
        val p = tap.pitch.toDouble()
        val dx = (tap.x - g.centreX(Keys.SPACE)) / p; val dy = (tap.y - g.centreY(Keys.SPACE)) / p
        if (Math.hypot(dx, dy) > TouchCell.FAR_LIMIT) return
        addSpaceSample(sampleOf(TapLabel(tap, Keys.SPACE, PosClass.FIRST, 1, false), Tier.PLAIN, profileId(g), dx, dy))
    }

    /** Labeled taps outside a word alignment (gold mid-word fixes). Space labels are counted as missed spaces or spaces for letters. */
    @Synchronized fun addLabelled(labels: List<TapLabel>, tier: Tier, week: Int, withSample: Boolean, touchOnly: Boolean = false) {
        if (!gate(touchOnly)) return // nothing is kept from a private field ([Keep])
        for (l in labels) {
            if (!addLabel(l, tier, week, withSample, touchOnly)) continue
            if (touchOnly) continue // counters are general
            if (l.target == Keys.SPACE && l.tap.code != Keys.SPACE) count(week, Counter.MISSED_SPACE)
            else if (l.tap.code == Keys.SPACE && l.target != Keys.SPACE) count(week, Counter.SPACE_FOR_LETTER)
        }
    }

    /**
     * Statistics of one labeled word. [r].cls null counts the word as untracked. [touchOnly] (see [gate]): the word of a field that keeps nothing general but learns key
     * positions: its cells only, no counter, learner, posture, shadow, confusion or race row.
     */
    @Synchronized fun addWord(r: LabelResult, week: Int, withSample: Boolean, touchOnly: Boolean = false) {
        if (!gate(touchOnly)) return // nothing is kept from a private field ([Keep])
        val cls = r.cls
        if (cls == null || r.tier == null) {
            if (!touchOnly) count(week, if (cls == null) Counter.WORDS_UNTRACKED else Counter.wordClass(cls))
            return
        }
        if (!touchOnly) {
            count(week, Counter.wordClass(cls))
            if (r.labels.any { (it.tap.acroInfo and 3) != 0 }) { count(week, dev.vibeboard.typing.AcroWord.Counters.WORDS); count(week, dev.vibeboard.typing.AcroWord.Counters.WORDS + "." + Counter.wordClass(cls).removePrefix("words.")) }   // "Trust taps more in acronyms": the word had an acronym-like tap
            if (r.missedSpaces > 0) count(week, Counter.MISSED_SPACE, r.missedSpaces.toLong())
        }
        val targets = java.util.IdentityHashMap<Tap, Int>()
        for (l in r.labels) {
            if (addLabel(l, r.tier, week, withSample, touchOnly)) targets[l.tap] = l.target
        }
        if (!touchOnly && !Quiet.on) for (pr in r.racePairs) {
            val t1 = targets[pr.first] ?: continue
            val t2 = targets[pr.second] ?: continue
            addRace(pr, t1, t2, r.tier, week)
        }
    }

    /** Adds one labeled tap (cell, confusion, sample). Returns false if the target key has no center in the tap's geometry. */
    private fun addLabel(l: TapLabel, tier: Tier, week: Int, withSample: Boolean, touchOnly: Boolean = false): Boolean {
        val tap = l.tap
        val g = tap.geometry
        if (!g.hasKey(l.target)) { if (!touchOnly) count(week, Counter.LABELS_NO_KEY); return false }
        // [touchOnly]: the field keeps nothing general ([Keep.allowedTouch]): the touch cell and, where individual taps may be kept ([Keep.allowedSamples]), the sample row; no counter,
        // learner, posture, shadow or confusion
        val general = !touchOnly
        if (general && !Quiet.on) dev.vibeboard.typing.AcroWord.onLabel(tap, l.target) { n -> count(week, n) }   // "Trust taps more in acronyms": the acronym-like tap and what the label says of the two rules
        // the learner of the key targets' gamma (numbers only; this entry is behind Keep): the label against its nearest plausible competitor
        val quiet = Quiet.on || touchOnly // (the learner, shadows and confusions below are general statistics: not in a touch-only field)
        // every tier weighs the same (docs/engine-decoder.md, "Learning the context weight": the tiers split taps by what happened to the word)
        // both touch terms: the one in effect and the other in shadow, each to its own learner (docs/engine-decoder.md "A touch term with a tail")
        if (!quiet) { val tl = Cpu.begin(); try { val tn = when (tier) { Tier.PLAIN -> 0; Tier.AUTO -> 1; else -> 2 }; for (o in TapTerms.gammaTaps(tap, l.target)) VbLearner.onTap(o, tn) } catch (_: Throwable) {}; Cpu.end(Cpu.Stage.LEARNER, tl) }
        // a learner block of the context weight that is empty while its sibling has learned is re-estimated once from the tap sample (LearnerSeed)
        if (!quiet && LearnerSeed.pending()) { val ts = Cpu.begin(); try { LearnerSeed.seed(tap, this) } catch (_: Throwable) {}; Cpu.end(Cpu.Stage.LEARNER, ts) }
        changes++
        val pid = profileId(g)
        val p = tap.pitch.toDouble()
        val cx = g.centreX(l.target).toDouble(); val cy = g.centreY(l.target).toDouble()
        val dx = (tap.x - cx) / p; val dy = (tap.y - cy) / p
        val cellTarget = cellOf(g, l.target) // stored by cell, whatever the key types now ([dev.vibeboard.layout.CellMap]): a changed letter keeps its cell's aim
        val cell = cells.getOrPut(CellKey(pid, week, tier, cellTarget, tap.ctx, tap.speedBin)) { TouchCell() }
        if (Math.hypot(dx, dy) > TouchCell.FAR_LIMIT) {
            cell.v[TouchCell.FAR] += 1.0
        } else {
            cell.addBase(dx, dy)
            if (tap.hasSame) cell.addWithM(dx, dy, (cx - tap.sameX) / p, (cy - tap.sameY) / p)
            if (general) tap.posture?.let { if (!g.profile.landscape && g.profile.oneHanded == 0) addPosture(pid, cellTarget, it, dx, dy) }
        }
        if (!quiet) {
            val ts = Cpu.begin()
            VbPosture.shadow(tap, l.target, this, week)
            TailShadow.observe(tap, l.target, tier == Tier.PLAIN, this, week)
            ModesShadow.observe(tap, l.target, tier == Tier.PLAIN, this, week, when (tier) { Tier.PLAIN -> 0; Tier.AUTO -> 1; else -> 2 })   // "Compare key-target modes" (off by default): queued here, decided on its own thread
            if (tap.code != l.target) {
                val k = ConfusionKey(pid, week, tier, cellTarget, cellOf(g, tap.code))
                confusion[k] = (confusion[k] ?: 0L) + 1
            }
            Cpu.end(Cpu.Stage.STATS_EXTRA, ts)
        }
        if (withSample && (general || Keep.allowedSamples()) && Math.hypot(dx, dy) <= TouchCell.FAR_LIMIT) {
            val row = sampleOf(l, tier, pid, dx, dy)
            if (l.target == Keys.SPACE) addSpaceSample(row) else addSample(row)
        }
        return true
    }

    private fun r100(v: Double) = Math.round(v * 100.0).toInt()
    private fun r5(ms: Long) = (Math.round(ms / 5.0) * 5).toInt()

    private fun sampleOf(l: TapLabel, tier: Tier, pid: Int, dx: Double, dy: Double): TapSample {
        val t = l.tap
        val p = t.pitch.toDouble()
        var psKey = 0; var psDx = 0; var psDy = 0
        if (t.hasSame && t.geometry.hasKey(t.sameCode)) {
            psKey = cellOf(t.geometry, t.sameCode)
            psDx = r100((t.sameX - t.geometry.centreX(t.sameCode)) / p)
            psDy = r100((t.sameY - t.geometry.centreY(t.sameCode)) / p)
        }
        return TapSample(
            pid, tier.ordinal, cellOf(t.geometry, l.target), cellOf(t.geometry, t.code), r100(dx), r100(dy), t.ctx.ordinal,
            if (t.hasPrev && t.ctx != Ctx.FIRST) r5(t.gapMs) else -1,
            if (t.hasSame) r5(t.downMs - t.sameDownMs) else -1,
            t.durationMs.toInt(), psKey, psDx, psDy, if (t.hasPrev) cellOf(t.geometry, t.prevCode) else 0,
            r100(t.major / p), r100(t.minor / p), r100(t.orientation.toDouble()), l.swapped, l.pos.ordinal,
            when { l.wordLen <= 3 -> 0; l.wordLen <= 6 -> 1; else -> 2 },
            extByCell(TapTerms.of(t, l.target), t.geometry),
        )
    }

    /** the row's competitor key (field 2) by cell, like the target and the pressed key of the row */
    private fun extByCell(e: TapTerms.Ext, g: KeyGeometry): TapTerms.Ext {
        if (!dev.vibeboard.layout.CellMap.active(g.profile.layout) || e.v.size < 3 || e.v[2] <= 0) return e
        val v = e.v.clone(); v[2] = cellOf(g, v[2]); return TapTerms.Ext(v)
    }

    /** Uniform reservoir; new rows go to a random position so the order carries no sequence information. */
    private fun addSample(s: TapSample) {
        sampleSeen++
        if (sample.size < SAMPLE_CAP) sample.add(random.nextInt(sample.size + 1), s)
        else {
            val j = (random.nextDouble() * sampleSeen).toLong()
            if (j < SAMPLE_CAP) sample[j.toInt()] = s
        }
    }

    private fun addSpaceSample(s: TapSample) {
        sampleSpaceSeen++
        if (sampleSpace.size < SPACE_SAMPLE_CAP) sampleSpace.add(random.nextInt(sampleSpace.size + 1), s)
        else {
            val j = (random.nextDouble() * sampleSpaceSeen).toLong()
            if (j < SPACE_SAMPLE_CAP) sampleSpace[j.toInt()] = s
        }
    }

    /**
     * One pair of consecutive taps of a labeled word. Everything is expressed in the order the user MEANT the two keys
     * (first = the key meant first): for a swapped pair that is the tap that arrived second. This keeps the covariates
     * (gap, travel) comparable between swapped and not swapped pairs, which is what a model of P(swapped | covariates) needs.
     * [target1] and [target2] are the keys of [RacePair.first] and [RacePair.second] (arrival order).
     */
    private fun addRace(pr: RacePair, target1: Int, target2: Int, tier: Tier, week: Int) {
        val a = if (pr.swapped) pr.second else pr.first
        val b = if (pr.swapped) pr.first else pr.second
        val ta = if (pr.swapped) target2 else target1
        val tb = if (pr.swapped) target1 else target2
        val pid = profileId(a.geometry)
        val d1 = travel(a, ta); val d2 = travel(b, tb)
        val travelBin = if (d1 < 0 || d2 < 0) 3 else {
            val diff = log2(d2 / a.pitch + 1) - log2(d1 / a.pitch + 1)
            if (diff < -0.5) 0 else if (diff > 0.5) 2 else 1
        }
        // rollover: the finger that went down first was still down when the other went down
        val early = if (a.downMs <= b.downMs) a else b
        val late = if (early === a) b else a
        val rollover = early.upMs == Tap.NO_TIME || early.upMs > late.downMs
        val k = RaceKey(pid, week, tier, raceGapBin(b.downMs - a.downMs), a.side != b.side, rollover, travelBin, pr.swapped)
        race[k] = (race[k] ?: 0L) + 1
    }


    /** distance from the tap's previous same-side touch to its target's center in px, or -1 if unknown */
    private fun travel(t: Tap, target: Int): Double {
        if (!t.hasSame || !t.geometry.hasKey(target)) return -1.0
        return Math.hypot((t.geometry.centreX(target) - t.sameX).toDouble(), (t.geometry.centreY(target) - t.sameY).toDouble())
    }

    private fun log2(v: Double) = Math.log(v) / Math.log(2.0)

    /** Adds all of [o] into this store; profile ids are remapped, the sample is merged as a (weighted) reservoir. */
    @Synchronized fun merge(o: StatsStore) {
        if (o === this) return
        synchronized(o) {
            changes++
            val map = IntArray(o.profiles.size) { profileId(o.profiles[it]) }
            for ((id, table) in o.keyTables) if (!keyTables.containsKey(map[id])) keyTables[map[id]] = table
            for ((id, rows) in o.hitOffsets) if (!hitOffsets.containsKey(map[id])) hitOffsets[map[id]] = rows
            for ((k, c) in o.cells) cells.getOrPut(k.copy(profile = map[k.profile])) { TouchCell() }.add(c)
            for ((k, n) in o.confusion) { val nk = k.copy(profile = map[k.profile]); confusion[nk] = (confusion[nk] ?: 0L) + n }
            for ((k, n) in o.race) { val nk = k.copy(profile = map[k.profile]); race[nk] = (race[nk] ?: 0L) + n }
            val theirs = o.counterCopy()
            synchronized(counterLock) { for ((k, n) in theirs) counters[k] = (counters[k] ?: 0L) + n }
            foldCounters()
            for (r in o.swipeLog) swipeLog.add(r.clone())
            for (r in o.bkspLog) bkspLog.add(r.clone())
            while (bkspLog.size > BkspLog.MAX_ROWS) bkspLog.removeAt(0)
            while (swipeLog.size > dev.vibeboard.swipe.SwipeLog.MAX_ROWS) swipeLog.removeAt(0)
            for ((k, a) in o.swipeSums) { val mine = swipeSums.getOrPut(k.copy(profile = map[k.profile])) { DoubleArray(a.size) }; for (i in a.indices) mine[i] += a[i] }
            for ((k, a) in o.edge) { val mine = edge.getOrPut(k.copy(profile = map[k.profile])) { LongArray(2) }; mine[0] += a[0]; mine[1] += a[1] }
            for ((k, a) in o.postureCells) { val mine = postureCells.getOrPut(k.copy(profile = map[k.profile])) { DoubleArray(a.size) }; for (i in a.indices) mine[i] += a[i] }
            o.postureModel?.let { a -> val mine = postureModel; if (mine == null || mine.size != a.size) postureModel = a.clone() else for (i in a.indices) mine[i] += a[i] }
            for ((p, rows) in o.calibration) if (!calibration.containsKey(p)) calibration[p] = rows.map { r -> r.clone().also { if (it.isNotEmpty()) it[0] = map.getOrElse(it[0]) { i -> i } } }
            if (o.postureCells.isNotEmpty()) postureChanges++
            for ((k, h) in o.hists) {
                val mine = hists.getOrPut(k.copy(profile = map[k.profile])) { LongArray(h.size) }
                for (i in h.indices) mine[i] += h[i]
            }
            val seenBefore = sampleSeen
            val incoming = o.sample.map { it.copy(profile = map[it.profile]) }
            if (incoming.isNotEmpty() && sample.isEmpty() && incoming.size <= SAMPLE_CAP) {
                sample.addAll(incoming) // already in random order
            } else if (incoming.isNotEmpty()) {
                val all = ArrayList<TapSample>(sample)
                all.addAll(incoming)
                // keep each side in proportion to how many taps it represents
                if (all.size > SAMPLE_CAP) {
                    val total = (seenBefore + o.sampleSeen).coerceAtLeast(1)
                    val takeMine = Math.round(SAMPLE_CAP.toDouble() * seenBefore / total).toInt().coerceIn(0, minOf(sample.size, SAMPLE_CAP))
                    val takeTheirs = minOf(incoming.size, SAMPLE_CAP - takeMine)
                    val mine = ArrayList(sample).also { it.shuffle(random) }.take(takeMine)
                    val theirs = ArrayList(incoming).also { it.shuffle(random) }.take(takeTheirs)
                    all.clear(); all.addAll(mine); all.addAll(theirs)
                }
                all.shuffle(random)
                sample.clear(); sample.addAll(all)
            }
            sampleSeen = seenBefore + o.sampleSeen

            // the Space sample the same way
            val spaceSeenBefore = sampleSpaceSeen
            val spaceIncoming = o.sampleSpace.map { it.copy(profile = map[it.profile]) }
            if (spaceIncoming.isNotEmpty()) {
                val all = ArrayList<TapSample>(sampleSpace)
                all.addAll(spaceIncoming)
                if (all.size > SPACE_SAMPLE_CAP) {
                    val total = (spaceSeenBefore + o.sampleSpaceSeen).coerceAtLeast(1)
                    val takeMine = Math.round(SPACE_SAMPLE_CAP.toDouble() * spaceSeenBefore / total).toInt().coerceIn(0, minOf(sampleSpace.size, SPACE_SAMPLE_CAP))
                    val takeTheirs = minOf(spaceIncoming.size, SPACE_SAMPLE_CAP - takeMine)
                    val mine = ArrayList(sampleSpace).also { it.shuffle(random) }.take(takeMine)
                    val theirs = ArrayList(spaceIncoming).also { it.shuffle(random) }.take(takeTheirs)
                    all.clear(); all.addAll(mine); all.addAll(theirs)
                }
                all.shuffle(random)
                sampleSpace.clear(); sampleSpace.addAll(all)
            }
            sampleSpaceSeen = spaceSeenBefore + o.sampleSpaceSeen
        }
    }

    /** A consistent copy, taken under the lock, that can be encoded without holding it (the rows are immutable or copied). */
    @Synchronized fun snapshot(withSample: Boolean = true): StatsStore {
        val s = StatsStore(random)
        s.profiles.addAll(profiles)
        s.keyTables.putAll(keyTables)
        s.hitOffsets.putAll(hitOffsets)
        for ((k, c) in cells) s.cells[k] = TouchCell().also { it.add(c) }
        s.confusion.putAll(confusion); s.race.putAll(race); s.counters.putAll(counterCopy())
        for ((k, a) in edge) s.edge[k] = a.clone()
        for ((k, a) in swipeSums) s.swipeSums[k] = a.clone()
        for ((k, h) in hists) s.hists[k] = h.clone()
        for ((k, a) in postureCells) s.postureCells[k] = a.clone()
        s.postureModel = postureModel?.clone()
        for ((p, rows) in calibration) s.calibration[p] = rows   // vibeboard: the posture calibration rounds go into the backup (a few hundred taps per posture; the side model is rebuilt from them, and redoing three rounds is what a restore must not cost)
        if (withSample) { // vibeboard: the backup copy leaves the tap samples out (sampleSeen stays 0 with them)
            for (r in swipeLog) s.swipeLog.add(r.clone())             // per-swipe rows: left out with the samples
            for (r in bkspLog) s.bkspLog.add(r.clone())               // per-tap rows: left out with the samples
            s.sample.addAll(sample)
            s.sampleSeen = sampleSeen
            s.sampleSpace.addAll(sampleSpace)
            s.sampleSpaceSeen = sampleSpaceSeen
        }
        return s
    }

    @Synchronized fun clear() {
        changes++
        profiles.clear(); keyTables.clear(); hitOffsets.clear(); cells.clear(); confusion.clear(); race.clear(); synchronized(counterLock) { counters.clear(); prunedFor = 0 }; edge.clear(); swipeSums.clear(); swipeLog.clear(); bkspLog.clear(); hists.clear(); sample.clear(); sampleSeen = 0; sampleSpace.clear(); sampleSpaceSeen = 0
        postureCells.clear(); postureModel = null; calibration.clear(); postureChanges++
    }

    @Synchronized fun isEmpty() = cells.isEmpty() && edge.isEmpty() && swipeSums.isEmpty() && swipeLog.isEmpty() && bkspLog.isEmpty() && synchronized(counterLock) { counters.isEmpty() } && race.isEmpty() && hists.isEmpty() && sample.isEmpty() && sampleSpace.isEmpty() &&
        postureCells.isEmpty() && postureModel == null && calibration.isEmpty()

    /** Restores the sampling counter after loading from storage. */
    @Synchronized internal fun restoreSampleSeen(n: Long) { sampleSeen = n }
    @Synchronized internal fun restoreSampleSpaceSeen(n: Long) { sampleSpaceSeen = n }

    companion object {
        /** the sums of a [postureCells] entry */
        val POSTURE_FIELDS = listOf("w", "sum_dx", "sum_dy", "sum_dxdx", "sum_dydy")
        /** the posture slot of the right thumb's sums that came from side-unknown taps; the left thumb's is the next one (schema 51) */
        const val UNKNOWN_SLOT = 4
        /** taps (of a profile, after the calibration) for the side-unknown sums to halve: the key decision learner's half-life in events */
        const val UNKNOWN_HALF_LIFE = dev.vibeboard.engine.learn.WordLearner.HALF_LIFE
        const val SAMPLE_CAP = 20000
        /** weeks of counters kept one by one: twice the longest window anything reads (TypingStats.MAX_WEEKS is 12), at least 26; older weeks are summed into [OLDER_WEEK] */
        const val COUNTER_WEEKS = 26
        /** the counter bucket of every week older than the window (week 0 is no ISO week): lifetime sums include it, windows over recent weeks never do */
        const val OLDER_WEEK = 0
        /** the ISO week (year * 100 + week) [n] weeks before [week]; a 53-week year makes it up to a week later, which only keeps more */
        fun weeksBefore(week: Int, n: Int): Int {
            var y = week / 100; var w = week % 100 - n
            while (w <= 0) { y--; w += 52 }
            return y * 100 + w
        }
        const val SPACE_SAMPLE_CAP = 4000
        private val GAP_EDGES = intArrayOf(20, 40, 60, 80, 100, 130, 170, 220, 300)
        val GAP_EDGES_MS: List<Int> = GAP_EDGES.toList()
        /** Signed gap (second meant key minus first meant key, down to down): 0..9 as the spec, negative gaps -1 - bin(abs gap) i.e. -1..-10. */
        fun raceGapBin(gapMs: Long): Int {
            if (gapMs < 0) return -1 - magnitudeBin(-gapMs)
            return magnitudeBin(gapMs)
        }

        private fun magnitudeBin(ms: Long): Int {
            for (i in GAP_EDGES.indices) if (ms < GAP_EDGES[i]) return i
            return GAP_EDGES.size
        }
    }
}

/** A fixed-capacity ring; the oldest entry is overwritten. Thread safe. */
class Ring<T : Any>(val capacity: Int) {
    private val items = ArrayList<T>()
    private var next = 0
    @Synchronized fun add(item: T) {
        if (items.size < capacity) items.add(item) else { items[next] = item; next = (next + 1) % capacity }
    }
    /** Puts [older] (oldest first) before everything already in the ring, keeping the newest [capacity] entries. */
    @Synchronized fun prepend(older: List<T>) {
        val all = older + toList()
        items.clear(); next = 0
        items.addAll(if (all.size > capacity) all.subList(all.size - capacity, all.size) else all)
    }
    /** oldest first */
    @Synchronized fun toList(): List<T> = if (items.size < capacity) ArrayList(items) else items.subList(next, items.size) + items.subList(0, next)
    @Synchronized fun size() = items.size
    @Synchronized fun clear() { items.clear(); next = 0 }
}
