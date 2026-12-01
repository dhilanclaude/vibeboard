// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.OffsetTable
import dev.vibeboard.engine.KeyOffset
import dev.vibeboard.engine.decode.Posture
import dev.vibeboard.engine.decode.PostureCentres
import dev.vibeboard.engine.decode.PostureDetector
import dev.vibeboard.engine.decode.PostureLearned
import dev.vibeboard.engine.decode.SideModel

/**
 * How the phone is held (docs/engine-decoder.md, "Posture"): the detector's posterior over two thumbs / right thumb only / left thumb only,
 * updated at every tap on the collector's thread; the per-posture centers of the touch model (the pooled centers moved by what the taps
 * attributed to a posture show, [PostureCentres]); the shadow counters; the calibration rounds the user runs from the data screen.
 * With [live] off (the default until generation 1, still the value of an install made before) nothing it computes changes a key: the posterior is logged as counters and shown on the overlay.
 */
object VbPosture {
    const val PREF = "vb_posture_touch"
    const val DEFAULT = true
    /** test hook (debug builds and the emulator rig only: a stored preference nobody sets from the UI): "two", "right" or "left" forces the
     *  posterior to that posture (the rig cannot make thumb ellipses or real two-thumb timing); empty: the detector */
    const val PREF_TEST = "vb_posture_test"
    const val DEFAULT_TEST = false

    /** the switch: the posture-conditional centers decide (Protected and Free key targets with the personal hit regions on) */
    @Volatile @JvmStatic var live = DEFAULT
    @Volatile @JvmStatic var forced: Posture? = null
    /** test hook "one": one thumb, side unknown (the posterior is forced to two 0.2, right 0.4, left 0.4) */
    @Volatile @JvmStatic var forcedUnknown = false

    private var detector = PostureDetector()
    private var learnedFrom: StatsStore? = null
    private var lastMap = -1
    private var lastCode = Keys.SPACE
    private var sinceSave = 0
    /** the posterior after the last tap (for the overlay and the deciding posture) */
    @Volatile private var post: DoubleArray = detector.posterior()
    /** the posture the next touch's decision uses */
    @Volatile @JvmStatic var deciding: Posture = Posture.TWO; private set
    /** one thumb is likely but neither side passes the threshold: the decision uses the mixture of both one-thumb models ([unknownTable]) */
    @Volatile @JvmStatic var unknownOne = false; private set
    @Volatile private var rightShare = 0.5
    /** the geometry of the last tap per layout signature (the posture centers need its rows and halves) */
    private val geoms = java.util.concurrent.ConcurrentHashMap<String, KeyGeometry>()

    // ---- calibration (only while the user runs it from the data screen)
    /** the posture being recorded now (-1: none) */
    @Volatile @JvmStatic var calibrating = -1; private set
    private val calibRows = ArrayList<IntArray>()
    private var calibStart = 0L
    private var calibPrevDown = 0L
    private var calibPrevCode = 0
    private var calibPrevUp = Long.MIN_VALUE

    @JvmStatic fun posterior(): DoubleArray = post.clone()

    /** the posture (or the side-unknown mixture) the next touch's decision uses, for a posterior */
    private fun setDeciding(p: DoubleArray) {
        deciding = forced ?: PostureDetector.deciding(p)
        unknownOne = forced == null && PostureDetector.oneSideUnknown(p)
        rightShare = PostureDetector.rightShare(p)
    }

    /** the learned sums the detector starts from ([StatsStore.postureModel]); called when the store is (re)loaded or erased */
    @Synchronized @JvmStatic fun attach(store: StatsStore?) {
        if (store === learnedFrom) return
        learnedFrom = store; sideStore = null
        val v = store?.postureModelCopy()
        detector = PostureDetector(if (v != null && v.size == PostureLearned.SIZE) PostureLearned(v) else PostureLearned())
        post = detector.posterior(); deciding = Posture.TWO; unknownOne = false; lastMap = -1
    }

    /** everything in memory goes (the erase of the collected data) */
    @Synchronized @JvmStatic fun forget() {
        detector = PostureDetector(); post = detector.posterior(); deciding = Posture.TWO; unknownOne = false; lastMap = -1; learnedFrom = null; sideStore = null; sideR = null; sideL = null
        synchronized(tables) { tables.clear() }; synchronized(mixed) { mixed.clear() }
        synchronized(calibRows) { calibRows.clear() }; calibrating = -1
    }

    /**
     * A tap arrived (collector thread, after [TapLinker.link]). [store] null in a private field: the posterior moves (in memory) but nothing
     * is learned, counted or kept.
     */
    @Synchronized @JvmStatic fun onTap(tap: Tap, store: StatsStore?, week: Int) {
        try {
            if (store != null && store !== learnedFrom) attach(store)
            geoms[tap.geometry.profile.signature] = tap.geometry
            tap.postureDeciding = if (unknownOne) UNKNOWN else deciding.ordinal; tap.postureRight = rightShare.toFloat()
            val wordStart = !Keys.isAlignable(lastCode) || !tap.hasPrev
            lastCode = tap.code
            val gap = if (tap.hasPrev) tap.gapMs else -1L
            val dist = if (tap.hasPrev) Math.hypot((tap.x - tap.prevX).toDouble(), (tap.y - tap.prevY).toDouble()) / tap.pitch else 0.0
            val before = if (store == null) detector.learned.v.clone() else null
            ensureSide(store, tap)
            var p = detector.tap(if (tap.side == Side.L) 0 else 1, tap.orientation.toDouble(), tap.major > 0f, wordStart, gap,
                tap.hasPrev && !tap.prevSameSide, dist, tap.hasPrev && tap.rollover, if (tap.minor > 0f) tap.minor / tap.pitch.toDouble() else 0.0, tap.pressure.toDouble())
            if (before != null) System.arraycopy(before, 0, detector.learned.v, 0, before.size)   // nothing learned in a private field
            forced?.let { f -> p = DoubleArray(3) { if (it == f.ordinal) 1.0 else 0.0 } }
            if (forcedUnknown) p = doubleArrayOf(0.2, 0.4, 0.4)
            post = p
            tap.posture = FloatArray(3) { p[it].toFloat() }
            setDeciding(p)
            dev.vibeboard.engine.PostureBadge.changed()
            if (store == null) return
            val map = argmax(p)
            // a one-thumb tap whose side is unknown is counted as that, not as "right" (argmax takes the first of a tie); the switches below keep the old reading
            store.count(week, "posture.taps." + NAMES[if (unknownOne) UNKNOWN else map])
            if (lastMap >= 0 && map != lastMap) store.count(week, "posture.switches")
            lastMap = map
            if (tap.postureDeciding != 0) store.count(week, "posture.deciding." + NAMES[tap.postureDeciding])
            if (p[1] + p[2] >= 0.5) {
                store.count(week, if (maxOf(p[1], p[2]) >= PostureDetector.DECIDE_MIN) "posture.one_side_known" else "posture.one_side_unknown")
                store.count(week, if (detector.side != null) "posture.one_side_calibrated" else "posture.one_side_proxy")
            }
            if (live && tap.postureDeciding != 0) store.count(week, "posture.live_taps")
            if (++sinceSave >= 50) { sinceSave = 0; store.keepPostureModel(detector.learned.v) }
        } catch (_: Throwable) {}
    }

    /** a swipe gesture was committed: evidence for one thumb (memory only; counted when it may be kept) */
    @Synchronized @JvmStatic fun onSwipe() {
        try {
            var p = detector.swipe()
            forced?.let { f -> p = DoubleArray(3) { if (it == f.ordinal) 1.0 else 0.0 } }
            if (forcedUnknown) p = doubleArrayOf(0.2, 0.4, 0.4)
            post = p; setDeciding(p); lastCode = Keys.SPACE
            dev.vibeboard.engine.PostureBadge.changed()
            if (Keep.allowed()) VbCollect.countOnly("posture.swipes")
        } catch (_: Throwable) {}
    }

    /**
     * The shadow of a labeled tap (called from [StatsStore.addLabel], so behind Keep): the key the centers of the posture its decision would
     * use give and the key the pooled centers give (both without context), against the final text's key. Counters posture.shadow.* for taps
     * with a one-thumb deciding posture, posture.shadow_two.* for the others (the two-thumb centers, learned from two-thumb taps only).
     */
    @JvmStatic fun shadow(tap: Tap, target: Int, store: StatsStore, week: Int) {
        try {
            val pd = tap.postureDeciding
            if (tap.fromFunction || tap.posture == null || !Keys.isAlignable(target) && target != Keys.SPACE) return
            val pre = when (pd) { 0 -> "posture.shadow_two."; UNKNOWN -> "posture.shadow_unknown."; else -> "posture.shadow." }
            store.count(week, pre + "taps")
            val sig = tap.geometry.profile.signature
            val pooled = dev.vibeboard.engine.HitEngine.tableFor(sig) ?: return
            val table = tableFor(sig, pooled, Posture.of(pd)) ?: return
            val f0 = dev.vibeboard.engine.KeyPriors.zeroFieldPooled(sig) ?: return
            val fp = dev.vibeboard.engine.KeyPriors.zeroFieldWith(sig, table) ?: return
            val printed = if (tap.stockCode != Tap.NO_CODE) tap.stockCode else tap.code
            val k0 = f0.decide(tap.x.toDouble(), tap.y.toDouble(), printed)
            val kp = fp.decide(tap.x.toDouble(), tap.y.toDouble(), printed)
            store.count(week, pre + "decided")
            if (k0 != kp) {
                store.count(week, pre + "differs")
                if (kp == target) store.count(week, pre + "posture_right")
                if (k0 == target) store.count(week, pre + "pooled_right")
            }
        } catch (_: Throwable) {}
    }

    // ---- the per-posture centers

    private class Built(val pooled: OffsetTable, val version: Long, val table: OffsetTable)
    private val tables = HashMap<String, Built>()

    /**
     * The centers the decision uses now for [signature] given the pooled ones: null = the pooled ones (the switch off, or no personal centers).
     * With the switch on every posture has its own: a one-thumb posture while the detector is sure of it (posterior >= 0.6), else the two-thumb
     * centers, learned from the taps attributed to two thumbs only, so that a stretch of one-handed tapping does not move them. One thumb with the side
     * unknown (likely, but neither side at the threshold): the mixture of both one-thumb models ([unknownTable]).
     *
     * Dormant until calibrated: until both one-thumb calibration rounds are stored ([calibrated]) the decision keeps the pooled centers, exactly as
     * with the switch off, while the detector, the per-posture sums and the shadow counters go on learning. Simulated new users (public typists, How We
     * Type) who never calibrate lose with the centers in effect: 0.6 more wrong keys per 1,000 letter taps in their words 201 to 1,000 and 0.2 in
     * words 1,001 to 5,000 when they never type one-handed, about as much when they do so for a tenth of their words, and only those typing one-handed
     * half of the time gain (about 1 per 1,000 after 1,000 words, none if the side is mostly read wrong)
     * (docs/engine-decoder.md "The constants against public typists"). The test hooks ([forced], [forcedUnknown]) bypass the wait.
     */
    @JvmStatic fun decidingTable(signature: String, pooled: OffsetTable?): OffsetTable? {
        if (!live || pooled == null) return null
        if (!calibrated() && forced == null && !forcedUnknown) return null
        if (unknownOne) return try { unknownTable(signature, pooled, rightShare) } catch (_: Throwable) { null }   // never let the mixture break a key decision
        return tableFor(signature, pooled, deciding)
    }

    /** both one-thumb calibration rounds are stored (the posture centers decide only then; see [decidingTable]) */
    @JvmStatic fun calibrated(): Boolean = sideR != null && sideL != null

    /**
     * The centers of [posture] for [signature]: the pooled centers moved by the posture's own taps ([PostureCentres]: per group with 20 taps
     * of the pooled value, per key with 8). The pooled history (from before the posture was tracked, one-handed taps included) cannot be
     * re-attributed; it is only the starting point, and each key's center becomes the mean of the posture's own taps as they accumulate.
     */
    @JvmStatic fun tableFor(signature: String, pooled: OffsetTable, posture: Posture): OffsetTable? {
        val store = VbCollect.data()?.stats ?: return null
        val g = geoms[signature] ?: return null
        val version = store.postureVersion()
        val key = signature + "/" + posture.ordinal
        synchronized(tables) {
            tables[key]?.let { if (it.pooled === pooled && version - it.version < REBUILD_EVERY) return it.table }
        }
        val table = build(store, g, pooled, posture)
        synchronized(tables) { tables[key] = Built(pooled, version, table) }
        return table
    }

    private class Mixed(val two: OffsetTable, val right: OffsetTable, val left: OffsetTable, val table: OffsetTable)
    private val mixed = HashMap<String, Mixed>()

    /**
     * The centers for one thumb whose side is not known ([PostureDetector.oneSideUnknown]): the two-thumb centers moved [PostureDetector.UNKNOWN_SHRINK]
     * of the way to the mix of the right-thumb and left-thumb centers, weighted by [rightShare] (their posterior; in tenths, cached). Each of the
     * three is itself shrunk toward the pooled centers, so with no data for a thumb this is today's function.
     */
    @JvmStatic fun unknownTable(signature: String, pooled: OffsetTable, rightShare: Double): OffsetTable? {
        val two = tableFor(signature, pooled, Posture.TWO) ?: return null
        val right = tableFor(signature, pooled, Posture.RIGHT) ?: return null
        val left = tableFor(signature, pooled, Posture.LEFT) ?: return null
        val level = Math.round(rightShare.coerceIn(0.0, 1.0) * 10.0).toInt()
        val key = "$signature/u$level"
        synchronized(mixed) { mixed[key]?.let { if (it.two === two && it.right === right && it.left === left) return it.table } }
        val table = mix(two, right, left, level / 10.0)
        synchronized(mixed) { mixed[key] = Mixed(two, right, left, table) }
        return table
    }

    /** [unknownTable] without the cache (tests) */
    @JvmStatic fun mix(two: OffsetTable, right: OffsetTable, left: OffsetTable, wRight: Double): OffsetTable {
        val r = right.offsets.associateBy { it.code }; val l = left.offsets.associateBy { it.code }
        val s = PostureDetector.UNKNOWN_SHRINK
        val out = two.offsets.map { o ->
            val ro = r[o.code]; val lo = l[o.code]
            if (ro == null || lo == null) o
            else KeyOffset(o.code, PostureCentres.mixUnknown(o.x.toDouble(), ro.x.toDouble(), lo.x.toDouble(), wRight, s).toFloat(),
                PostureCentres.mixUnknown(o.y.toDouble(), ro.y.toDouble(), lo.y.toDouble(), wRight, s).toFloat(), o.n, o.spaceEdge, o.spaceEdgeContext)
        }
        return OffsetTable(two.signature, out, two.profilesUsed)
    }

    /** [tableFor] without the cache (tests) */
    @JvmStatic fun build(store: StatsStore, g: KeyGeometry, pooled: OffsetTable, posture: Posture): OffsetTable {
        val sums = store.postureSums(g.profile.signature, posture.ordinal)
        val half = g.profile.widthPx / 2f
        val cells = g.keyTable().associateBy { it.code }
        val codes = pooled.offsets.filter { Keys.isAlignable(it.code) && cells.containsKey(it.code) }
        val k = codes.size
        val pitch = g.profile.pitch.toDouble()
        val pp = DoubleArray(2 * k); val grp = IntArray(k); val n = DoubleArray(k); val sx = DoubleArray(k); val sy = DoubleArray(k); val lim = DoubleArray(k)
        for ((i, o) in codes.withIndex()) {
            val c = cells[o.code]!!
            pp[2 * i] = o.x.toDouble(); pp[2 * i + 1] = o.y.toDouble()
            grp[i] = g.rowOf(o.code) * 2 + (if (c.cx < half) 0 else 1)
            val s = sums[o.code]
            if (s != null) { n[i] = s[0]; sx[i] = s[1] * pitch; sy[i] = s[2] * pitch }
            val side = if (c.width > 0f && c.height > 0f) minOf(c.width, c.height).toDouble() else pitch
            lim[i] = 0.5 * side
        }
        val out = PostureCentres.derive(pp, grp, n, sx, sy, lim)
        val moved = HashMap<Int, KeyOffset>()
        for ((i, o) in codes.withIndex()) moved[o.code] = KeyOffset(o.code, out[2 * i].toFloat(), out[2 * i + 1].toFloat(), o.n, o.spaceEdge, o.spaceEdgeContext)
        return OffsetTable(pooled.signature, pooled.offsets.map { moved[it.code] ?: it }, pooled.profilesUsed)
    }

    // ---- which thumb: the calibration rounds as the side model

    private var sideStore: StatsStore? = null
    private var sideR: List<IntArray>? = null
    private var sideL: List<IntArray>? = null
    private var sideWidth = 0f

    /** the detector's side model follows the stored calibration rounds (rebuilt when a round is redone or deleted; null without both thumbs' rounds) */
    private fun ensureSide(store: StatsStore?, tap: Tap) {
        if (store == null) return
        val r = store.calibrationRows(1); val l = store.calibrationRows(2)
        val w = tap.geometry.profile.widthPx / tap.pitch
        if (store === sideStore && r === sideR && l === sideL && w == sideWidth) return
        sideStore = store; sideR = r; sideL = l; sideWidth = w
        detector.side = if (r == null || l == null) null else buildSide(r, l, w.toDouble())
    }

    /** [SideModel] from the stored rows of the right-thumb and left-thumb rounds ([CALIB_FIELDS]); [widthPitches] the keyboard's width in key pitches (the halves) */
    @JvmStatic fun buildSide(right: List<IntArray>, left: List<IntArray>, widthPitches: Double): SideModel? {
        val key = CALIB_FIELDS.indexOf("key"); val x = CALIB_FIELDS.indexOf("x_100"); val major = CALIB_FIELDS.indexOf("major_100")
        val minor = CALIB_FIELDS.indexOf("minor_100"); val ori = CALIB_FIELDS.indexOf("orientation_100"); val pr = CALIB_FIELDS.indexOf("pressure_100")
        val rows = ArrayList<Pair<Int, IntArray>>()
        for (r in right) rows.add(0 to r)
        for (r in left) rows.add(1 to r)
        val use = rows.filter { it.second.size == CALIB_FIELDS.size && it.second[key] != Keys.SPACE && it.second[major] > 0 }
        return SideModel.build(IntArray(use.size) { use[it].first }, IntArray(use.size) { if (use[it].second[x] / 100.0 < widthPitches / 2) 0 else 1 },
            DoubleArray(use.size) { use[it].second[ori] / 100.0 }, DoubleArray(use.size) { use[it].second[minor] / 100.0 }, DoubleArray(use.size) { use[it].second[pr] / 100.0 })
    }

    // ---- calibration

    /** the user started recording [posture] (0 two thumbs, 1 right thumb, 2 left thumb): taps in a non-private field are kept in memory */
    @JvmStatic fun startCalibration(posture: Int) {
        synchronized(calibRows) { calibRows.clear(); calibStart = 0L; calibPrevDown = 0L; calibPrevCode = 0; calibPrevUp = Long.MIN_VALUE }
        calibrating = posture
    }

    /** the round is finished: its rows go into the store (replacing an earlier round of the same posture); returns the taps kept (-1: the
     *  incognito switch refused it) */
    @JvmStatic fun finishCalibration(): Int {
        val p = calibrating; calibrating = -1
        if (p < 0) return 0
        val rows = synchronized(calibRows) { ArrayList(calibRows).also { calibRows.clear() } }
        if (rows.isEmpty()) return 0
        if (!Keep.allowed()) return -1
        val store = VbCollect.data()?.stats ?: return 0
        store.setCalibration(p, rows)
        VbCollect.saveSoon()
        return rows.size
    }

    @JvmStatic fun cancelCalibration() { calibrating = -1; synchronized(calibRows) { calibRows.clear() } }
    @JvmStatic fun calibrationTaps(): Int = synchronized(calibRows) { calibRows.size }

    /**
     * A key press in the calibration screen's own field while a round is recorded ([dev.vibeboard.collect.VbTouch] hands it over: the keyboard's
     * own app is otherwise never looked at). Its numbers stay in memory until the round is finished.
     */
    @JvmStatic fun calibrationTap(tap: Tap) {
        val p = calibrating
        if (p < 0) return
        val store = VbCollect.data()?.stats ?: return
        val g = tap.geometry
        if (!g.hasKey(tap.code)) return
        val pitch = tap.pitch.toDouble()
        synchronized(calibRows) {
            if (calibRows.size >= MAX_CALIB_TAPS) return
            if (calibRows.isEmpty()) calibStart = tap.downMs
            val gap = if (calibRows.isEmpty()) -1 else (tap.downMs - calibPrevDown).toInt()
            calibRows.add(intArrayOf(store.profileId(g), p, calibRows.size, (tap.downMs - calibStart).toInt(), gap, tap.code, calibPrevCode,
                r100((tap.x - g.centreX(tap.code)) / pitch), r100((tap.y - g.centreY(tap.code)) / pitch), r100(tap.x / pitch), r100(tap.y / pitch),
                tap.durationMs.toInt(), r100(tap.major / pitch), r100(tap.minor / pitch), r100(tap.orientation.toDouble()),
                r100(tap.pressure.toDouble()), if (calibPrevUp > tap.downMs) 1 else 0))
            calibPrevDown = tap.downMs; calibPrevCode = tap.code; calibPrevUp = if (tap.upMs == Tap.NO_TIME) Long.MAX_VALUE else tap.upMs
        }
    }

    // ---- display

    /** one line for the debug overlay */
    @JvmStatic fun overlayLine(): String {
        val p = post
        val f = if (forced != null || forcedUnknown) " (test: forced)" else ""
        val use = if (live) (if (unknownOne) "one thumb, side unknown" else NAMES[deciding.ordinal]) else "pooled"
        return String.format(java.util.Locale.ROOT, "Posture: two %.2f  right %.2f  left %.2f  model %s%s", p[0], p[1], p[2], use, f)
    }

    private fun argmax(p: DoubleArray): Int { var b = 0; for (i in 1 until p.size) if (p[i] > p[b]) b = i; return b }
    private fun r100(v: Double) = Math.round(v * 100.0).toInt()
    val NAMES = arrayOf("two", "right", "left", "one_unknown")
    /** the decision state of a tap besides the three postures: one thumb, side unknown ([Tap.postureDeciding]) */
    const val UNKNOWN = 3
    /** calibration row fields (export touch.calibration.fields) */
    val CALIB_FIELDS = listOf("profile", "posture", "seq", "t_ms", "gap_ms", "key", "prev_key", "dx_100", "dy_100", "x_100", "y_100",
        "duration_ms", "major_100", "minor_100", "orientation_100", "pressure_100", "rollover")
    const val MAX_CALIB_TAPS = 400
    private const val REBUILD_EVERY = 25L
    /** the public sentence typed in each calibration round */
    const val CALIBRATION_TEXT = "the quick brown fox jumps over the lazy dog"
}
