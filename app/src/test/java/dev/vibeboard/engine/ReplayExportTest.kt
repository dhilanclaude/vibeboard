// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodSubtype
import dev.vibeboard.collect.CollectCodec
import dev.vibeboard.collect.KeyGeometry
import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.PosClass
import dev.vibeboard.collect.Profile
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.collect.Tap
import dev.vibeboard.collect.TapLabel
import dev.vibeboard.collect.Tier
import dev.vibeboard.collect.VbTouch
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowProximityInfo
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardId
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.KeyDetector
import helium314.keyboard.keyboard.internal.KeyboardBuilder
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.keyboard.internal.UniqueKeysCache
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.RichInputMethodSubtype
import helium314.keyboard.latin.settings.Settings
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Random
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test

/**
 * Replays an export from a phone (path in the environment variable VB_REPLAY_EXPORT or the system property vb.replay.export; skipped when
 * there is none, so it never runs in the normal suite) on the real layout and the real engine code, and prints how many letters
 * the stock detection and the personal hit regions get wrong. The export is read from the path only; nothing of it is printed
 * except aggregates.
 *
 * Each sampled tap becomes a touch point: the center of its target key's cell plus (dx, dy) of the sample. The wanted key is the
 * tap's label (the key it was aimed at), the decision is the stock KeyDetector or the engine's KeyHit.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class ReplayExportTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val path: String? = System.getenv("VB_REPLAY_EXPORT") ?: System.getProperty("vb.replay.export")

    private class Pt(val target: Int, val x: Float, val y: Float, val tier: Int, val pressed: Int) {
        val dx get() = x; val dy get() = y
    }

    private fun subtype(locale: String = "en_US"): InputMethodSubtype {
        val xml = File("src/main/res/xml/method.xml").readText()
        val block = xml.substringAfter("android:imeSubtypeLocale=\"$locale\"").substringBefore("/>")
        val extra = Regex("android:imeSubtypeExtraValue=\"([^\"]*)\"").find(block)!!.groupValues[1]
        return InputMethodSubtype.InputMethodSubtypeBuilder().setSubtypeLocale(locale).setLanguageTag(locale.replace('_', '-'))
            .setSubtypeMode("keyboard").setSubtypeExtraValue(extra).build()
    }

    private fun buildKeyboard(width: Int, height: Int): Keyboard {
        val layoutParams = KeyboardLayoutSet.Params()
        fun set(name: String, value: Any) = KeyboardLayoutSet.Params::class.java.getDeclaredField(name).apply { isAccessible = true }.set(layoutParams, value)
        set("editorInfo", EditorInfo()); set("subtype", RichInputMethodSubtype.get(subtype()))
        set("keyboardWidth", width); set("keyboardHeight", height); set("settingsValues", Settings.getValues())
        val builder = KeyboardBuilder(latinIME, KeyboardParams(UniqueKeysCache.NO_CACHE))
        builder.load(KeyboardId(KeyboardElement.ALPHABET, layoutParams))
        return builder.build()
    }

    private fun rowHeightOf(kb: Keyboard): Float {
        val h = kb.sortedKeys.filter { it.code > 0 && Character.isLetter(it.code) }.map { (it.height + kb.mVerticalGap).toFloat() }.sorted()
        return h[h.size / 2]
    }

    private fun mean(v: List<Double>) = v.average()
    private fun sd(v: List<Double>) = if (v.size < 2) 0.0 else sqrt(v.sumOf { (it - mean(v)) * (it - mean(v)) } / (v.size - 1))
    private fun f1(v: Double) = "%.1f".format(v)

    @Test fun replayOnTheRealExport() {
        assumeTrue("no export given (VB_REPLAY_EXPORT)", path != null)
        val data = CollectCodec.fromGzip(File(path!!).readBytes(), { 0L })
        val exported = data.stats
        // the profile with the most labeled taps
        val perProfile = HashMap<Int, Double>()
        for ((k, c) in exported.cells) perProfile.merge(k.profile, c.n, Double::plus)
        val pid = perProfile.maxByOrNull { it.value }!!.key
        val p = exported.profiles[pid]
        println("REPLAY profile: layout=${p.layout} ${p.widthPx}x${p.heightPx} pitch=${p.pitch} row=${p.rowHeight} numberRow=${p.numberRow} signature='${p.signature}' taps=${perProfile[pid]!!.toInt()} samples=${exported.sample.count { it.profile == pid }}")

        // the real layout at the profile's size
        var height = p.heightPx
        var kb = buildKeyboard(p.widthPx, height)
        repeat(6) {
            val rh = rowHeightOf(kb)
            if (abs(rh - p.rowHeight) > 0.6f) { height = (height * p.rowHeight / rh).toInt(); kb = buildKeyboard(p.widthPx, height) }
        }
        VbTouch.onKeyboardSet(View(latinIME))                                  // gives VbTouch the context it needs to describe a keyboard
        val real = VbTouch.geometryFor(kb)!!
        println("REPLAY built keyboard: ${kb.mOccupiedWidth}x${kb.mOccupiedHeight} (asked height $height) pitch=${real.profile.pitch} row=${real.profile.rowHeight} keys=${real.keyCodes().size}")
        val cur = KeyGeometry(Profile.of(p.landscape, p.widthPx, p.heightPx, p.pitch, p.rowHeight, p.layout, p.oneHanded, p.split, p.floating, p.numberRow, real.profile.signature),
            real.keyTable().associate { it.code to floatArrayOf(it.cx, it.cy, it.width, it.height) })
        val pitch = p.pitch.toDouble(); val rowH = p.rowHeight.toDouble()

        val detector = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val pts = exported.sample.filter { it.profile == pid && cur.hasKey(it.target) }.map {
            Pt(it.target, (cur.centreX(it.target) + it.dx100 / 100.0 * pitch).toFloat(), (cur.centreY(it.target) + it.dy100 / 100.0 * pitch).toFloat(), it.tier, it.pressed)
        }
        println("REPLAY replayed taps: ${pts.size}; by tier plain/auto/pick/gold = ${(0..3).map { t -> pts.count { it.tier == t } }}; aimed != pressed: ${pts.count { it.target != it.pressed }}")

        // decisions
        fun stockKey(pt: Pt) = detector.detectStockHitKey(pt.x.toInt(), pt.y.toInt())
        fun codeOf(key: helium314.keyboard.keyboard.Key?) = if (key == null) -1 else VbTouch.mapKey(key.code)
        val stockCodes = IntArray(pts.size) { codeOf(stockKey(pts[it])) }
        fun decide(table: OffsetTable): IntArray {
            val hit = KeyHit.build(kb, table, VbTouch::mapKey) ?: return stockCodes
            return IntArray(pts.size) { i -> val s = stockKey(pts[i]); if (s == null) -1 else codeOf(hit.detect(pts[i].x.toInt(), pts[i].y.toInt(), s)) }
        }
        fun wrong(codes: IntArray, idx: List<Int>) = idx.count { codes[it] != pts[it].target }
        fun per1000(w: Int, n: Int) = if (n == 0) 0.0 else 1000.0 * w / n
        val all = pts.indices.toList()

        // in sample (optimistic): the offsets from the export's own statistics
        val inSample = OffsetBuilder.build(exported, cur)
        println("REPLAY in-sample table: keys with taps=${inSample.offsets.count { it.n > 0 }} profiles used=${inSample.profilesUsed} (export profile is $pid)")
        val inCodes = decide(inSample)
        println("REPLAY in-sample: stock ${f1(per1000(wrong(stockCodes, all), pts.size))} engine ${f1(per1000(wrong(inCodes, all), pts.size))} wrong letters per 1000 taps; presses changed ${all.count { inCodes[it] != stockCodes[it] }}")
        val spacesAndLetters = all.filter { Keys.isAlignable(pts[it].target) }
        println("REPLAY (letters and digits only) stock ${f1(per1000(wrong(stockCodes, spacesAndLetters), spacesAndLetters.size))} engine ${f1(per1000(wrong(inCodes, spacesAndLetters), spacesAndLetters.size))}")

        // the honest test: offsets from a random half of the sample, tested on the other half
        fun statsOf(idx: List<Int>, filter: (Pt) -> Boolean = { true }): StatsStore {
            val s = StatsStore()
            for (i in idx) {
                val pt = pts[i]
                if (!filter(pt)) continue
                val tap = Tap(pt.target, pt.x, pt.y, 1000L + i * 1000L, cur); tap.upMs = tap.downMs + 60
                s.addLabelled(listOf(TapLabel(tap, pt.target, PosClass.INNER, 3, false)), Tier.PLAIN, 202647, false)
            }
            return s
        }
        fun means(idx: List<Int>, estimator: (List<Pt>) -> Pair<Double, Double>): Map<Int, OffsetBuilder.KeyMean> {
            val m = HashMap<Int, OffsetBuilder.KeyMean>()
            for ((code, list) in idx.map { pts[it] }.groupBy { it.target }) {
                val c = estimator(list)
                val cx = cur.centreX(code); val cy = cur.centreY(code)
                m[code] = OffsetBuilder.KeyMean(list.size.toDouble(), c.first - cx, c.second - cy)
            }
            return m
        }
        fun plainMean(l: List<Pt>) = l.map { it.x.toDouble() }.average() to l.map { it.y.toDouble() }.average()
        fun median(v: List<Double>) = v.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }
        fun medianCentre(l: List<Pt>) = median(l.map { it.x.toDouble() }) to median(l.map { it.y.toDouble() })
        fun trimmedMean(l: List<Pt>, drop: Double): Pair<Double, Double> {
            val m = medianCentre(l)
            val keep = l.sortedBy { (it.x - m.first) * (it.x - m.first) + (it.y - m.second) * (it.y - m.second) }.let { it.take(maxOf(1, (it.size * (1 - drop)).toInt())) }
            return plainMean(keep)
        }
        fun farSlip(pt: Pt): Boolean {
            val cx = cur.centreX(pt.target); val cy = cur.centreY(pt.target)
            return abs(pt.x - cx) > 0.75 * pitch || abs(pt.y - cy) > 0.75 * rowH
        }

        fun scaled(t: OffsetTable, sx: Double, sy: Double) = OffsetTable(t.signature, t.offsets.map { KeyOffset(it.code, (it.x * sx).toFloat(), (it.y * sy).toFloat(), it.n) }, t.profilesUsed)
        class Variant(val name: String, val build: (List<Int>) -> OffsetTable)
        val variants = listOf(
            Variant("a as built (all tiers pooled, key prior 8)") { OffsetBuilder.build(statsOf(it), cur) },
            Variant("b without taps >0.75 key/row from the target") { OffsetBuilder.build(statsOf(it) { pt -> !farSlip(pt) }, cur) },
            Variant("b2 b, mean from sample") { OffsetBuilder.fromMeans(means(it.filter { i -> !farSlip(pts[i]) }, ::plainMean), cur) },
            Variant("c1 mean after dropping the farthest 10% from the median") { OffsetBuilder.fromMeans(means(it) { l -> trimmedMean(l, 0.10) }, cur) },
            Variant("c2 per key median") { OffsetBuilder.fromMeans(means(it, ::medianCentre), cur) },
            Variant("d row and half only") { OffsetBuilder.build(statsOf(it), cur, OffsetBuilder.Params(perKey = false)) },
            Variant("e4 key prior 4") { OffsetBuilder.build(statsOf(it), cur, OffsetBuilder.Params(keyPrior = 4.0)) },
            Variant("e16 key prior 16") { OffsetBuilder.build(statsOf(it), cur, OffsetBuilder.Params(keyPrior = 16.0)) },
            Variant("e32 key prior 32") { OffsetBuilder.build(statsOf(it), cur, OffsetBuilder.Params(keyPrior = 32.0)) },
            Variant("f75 offsets scaled by 0.75") { scaled(OffsetBuilder.build(statsOf(it), cur), 0.75, 0.75) },
            Variant("f50 offsets scaled by 0.5") { scaled(OffsetBuilder.build(statsOf(it), cur), 0.5, 0.5) },
            Variant("g1 vertical offsets only") { scaled(OffsetBuilder.build(statsOf(it), cur), 0.0, 1.0) },
            Variant("g2 horizontal offsets only") { scaled(OffsetBuilder.build(statsOf(it), cur), 1.0, 0.0) },
        )

        // a sanity check of the harness: the builder on the half's cells equals the builder on the same means
        val repeats = 20
        val stockW = ArrayList<Double>()
        val results = variants.associateWith { ArrayList<Double>() }
        val changed = ArrayList<Double>()
        val rowStock = HashMap<String, Int>(); val rowEngine = HashMap<String, Int>(); val rowN = HashMap<String, Int>()
        class Pair2(var fixed: Int = 0, var broken: Int = 0, var other: Int = 0)
        val pairs = HashMap<String, Pair2>()
        for (r in 0 until repeats) {
            val order = all.shuffled(Random(1000L + r))
            val train = order.take(order.size / 2); val test = order.drop(order.size / 2)
            stockW.add(per1000(wrong(stockCodes, test), test.size))
            for ((v, list) in results) {
                val codes = decide(v.build(train))
                list.add(per1000(wrong(codes, test), test.size))
                if (v === variants[0]) {
                    changed.add(per1000(test.count { codes[it] != stockCodes[it] }, test.size))
                    for (i in test) {
                        val pt = pts[i]
                        val rk = "row${cur.rowOf(pt.target)} " + (if (cur.centreX(pt.target) < p.widthPx / 2f) "left" else "right")
                        rowN.merge(rk, 1, Int::plus)
                        if (stockCodes[i] != pt.target) rowStock.merge(rk, 1, Int::plus)
                        if (codes[i] != pt.target) rowEngine.merge(rk, 1, Int::plus)
                        if (codes[i] != stockCodes[i]) {
                            val pr = pairs.getOrPut(Keys.name(stockCodes[i]) + " -> " + Keys.name(codes[i])) { Pair2() }
                            when {
                                codes[i] == pt.target -> pr.fixed++
                                stockCodes[i] == pt.target -> pr.broken++
                                else -> pr.other++
                            }
                        }
                    }
                }
            }
        }
        println("REPLAY split test, offsets from a random half, tested on the other half, $repeats repeats, wrong letters per 1000 taps (mean +- sd over repeats):")
        println("REPLAY   stock                                            ${f1(mean(stockW))} +- ${f1(sd(stockW))}")
        for ((v, list) in results) {
            val diff = list.indices.map { list[it] - stockW[it] }
            val vsA = list.indices.map { list[it] - results[variants[0]]!![it] }
            println("REPLAY   ${v.name.padEnd(52)} ${f1(mean(list))} +- ${f1(sd(list))}   vs stock ${f1(mean(diff))} (${"%.0f".format(100 * mean(diff) / mean(stockW))}%) +- ${f1(sd(diff))}   vs a ${f1(mean(vsA))} +- ${f1(sd(vsA))}")
        }
        println("REPLAY presses whose key the engine (variant a) changes: ${f1(mean(changed))} per 1000 taps")
        println("REPLAY by row and half of the keyboard (variant a, summed over the repeats; taps / stock wrong / engine wrong, per 1000 taps):")
        for (k in rowN.keys.sorted()) println("REPLAY   ${k.padEnd(11)} n=${rowN[k]!! / repeats} stock ${f1(per1000(rowStock[k] ?: 0, rowN[k]!!))} engine ${f1(per1000(rowEngine[k] ?: 0, rowN[k]!!))}")
        println("REPLAY the ten most changed key pairs (stock key -> engine key; presses per repeat that went wrong->right / right->wrong / other):")
        for ((k, v) in pairs.entries.sortedByDescending { it.value.fixed + it.value.broken + it.value.other }.take(10))
            println("REPLAY   ${k.padEnd(16)} fixed ${f1(v.fixed.toDouble() / repeats)} broken ${f1(v.broken.toDouble() / repeats)} other ${f1(v.other.toDouble() / repeats)}")
    }

    /**
     * The movable top edge of the space bar on an export from a phone: the shift each column above the bar would get, and what it costs, measured
     * on the labeled taps that were aimed at the letters above the bar (those the stock detection gave to the letter). Prints aggregates only.
     * The benefit (missed spaces recovered) cannot be measured here: the export has no label for a tap that was aimed at the bar and landed on a
     * letter before the build that labels them.
     */
    @Test fun replaySpaceEdgeOnTheRealExport() {
        assumeTrue("no export given (VB_REPLAY_EXPORT)", path != null)
        val data = CollectCodec.fromGzip(File(path!!).readBytes(), { 0L })
        val exported = data.stats
        val perProfile = HashMap<Int, Double>()
        for ((k, c) in exported.cells) perProfile.merge(k.profile, c.n, Double::plus)
        val pid = perProfile.maxByOrNull { it.value }!!.key
        val p = exported.profiles[pid]
        println("SPACE profile: ${p.widthPx}x${p.heightPx} pitch=${p.pitch} row=${p.rowHeight} signature='${p.signature}' labelled taps=${perProfile[pid]!!.toInt()} keyTable=${exported.keyTables[pid]?.size}")
        var height = p.heightPx
        var kb = buildKeyboard(p.widthPx, height)
        repeat(6) {
            val rh = rowHeightOf(kb)
            if (abs(rh - p.rowHeight) > 0.6f) { height = (height * p.rowHeight / rh).toInt(); kb = buildKeyboard(p.widthPx, height) }
        }
        VbTouch.onKeyboardSet(View(latinIME))
        val real = VbTouch.geometryFor(kb)!!
        val cur = KeyGeometry(Profile.of(p.landscape, p.widthPx, p.heightPx, p.pitch, p.rowHeight, p.layout, p.oneHanded, p.split, p.floating, p.numberRow, real.profile.signature),
            real.keyTable().associate { it.code to floatArrayOf(it.cx, it.cy, it.width, it.height) })
        val pitch = p.pitch.toDouble()
        val bar = cur.keyTable().first { it.code == Keys.SPACE }
        println("SPACE built keyboard ${kb.mOccupiedWidth}x${kb.mOccupiedHeight}; bar cell x ${(bar.cx - bar.width / 2).toInt()}..${(bar.cx + bar.width / 2).toInt()} y ${(bar.cy - bar.height / 2).toInt()}..${(bar.cy + bar.height / 2).toInt()} (height ${f1(bar.height / pitch)} P)")

        // what the export says about the Space taps that registered as Space (all in units of P, relative to the bar's cell center)
        var n = 0.0; var sx = 0.0; var sxx = 0.0; var sy = 0.0; var syy = 0.0; var far = 0.0
        for ((k, c) in exported.cells) if (k.profile == pid && k.target == Keys.SPACE && k.tier == dev.vibeboard.collect.Tier.PLAIN) { n += c.n; sx += c.v[dev.vibeboard.collect.TouchCell.SDX]; sxx += c.v[dev.vibeboard.collect.TouchCell.SDXX]; sy += c.v[dev.vibeboard.collect.TouchCell.SDY]; syy += c.v[dev.vibeboard.collect.TouchCell.SDYY]; far += c.far }
        val mY = sy / n; val sdY = sqrt(syy / n - mY * mY); val mX = sx / n; val sdX = sqrt(sxx / n - mX * mX)
        println("SPACE registered space taps n=${n.toInt()} (far ${far.toInt()}): landing x ${"%.3f".format(mX)} P (sd ${"%.3f".format(sdX)}), y ${"%.3f".format(mY)} P (sd ${"%.3f".format(sdY)}); bar top edge at ${"%.3f".format(-bar.height / 2 / pitch)} P")
        val fit = SpaceEdge.fitCutOff(-mY, sdY * sdY, bar.height / 2 / pitch)
        println("SPACE cut-off fit of y: mean ${"%.3f".format(-fit.first)} P sd ${"%.3f".format(fit.second)} P (share of intended spaces above the edge, model: ${"%.1f".format(100 * (1 - SpaceEdge.cdf((bar.height / 2 / pitch - fit.first) / fit.second)))}%)")

        // columns from the export's own statistics
        val columns = HashMap<Int, SpaceColumn>()
        val table = OffsetBuilder.build(exported, cur, columnsOut = columns)
        println("SPACE table: profiles used ${table.profilesUsed} (export profile $pid), letters with data ${table.offsets.count { it.n > 0 && Keys.isAlignable(it.code) }}")
        for (c in columns.values.sortedBy { cur.centreX(it.code) }) println("SPACE column ${Keys.name(c.code)}: shift ${f1(c.shiftPx.toDouble())} px = ${"%.3f".format(c.shiftPx / pitch)} P (unclamped ${"%.3f".format(c.rawShiftPx / pitch)} P); space landing ${"%.3f".format(c.spaceMeanPx / pitch)} P sd ${"%.3f".format(c.spaceSigmaPx / pitch)}; letter landing ${"%.3f".format(c.letterMeanPx / pitch)} P sd ${"%.3f".format(c.letterSigmaPx / pitch)}; letter taps ${c.letterTaps.toInt()}, Space taps in column (model) ${c.spaceTapsInColumn.toInt()}")

        // the labeled taps as touch points
        val detector = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        class Pt(val target: Int, val x: Float, val y: Float, val pressed: Int)
        val pts = exported.sample.filter { it.profile == pid && cur.hasKey(it.target) }.map {
            Pt(it.target, (cur.centreX(it.target) + it.dx100 / 100.0 * pitch).toFloat(), (cur.centreY(it.target) + it.dy100 / 100.0 * pitch).toFloat(), it.pressed)
        }
        fun codeOf(key: helium314.keyboard.keyboard.Key?) = if (key == null) -1 else VbTouch.mapKey(key.code)
        val stockCodes = IntArray(pts.size) { codeOf(detector.detectStockHitKey(pts[it].x.toInt(), pts[it].y.toInt())) }
        fun decide(t: OffsetTable): IntArray {
            val hit = KeyHit.build(kb, t, VbTouch::mapKey, forceEngine = true) ?: return stockCodes
            return IntArray(pts.size) { i -> val s = detector.detectStockHitKey(pts[i].x.toInt(), pts[i].y.toInt()); if (s == null) -1 else codeOf(hit.detect(pts[i].x.toInt(), pts[i].y.toInt(), s)) }
        }
        val above = "cvbnm".map { it.code }.toSet()
        val bottom = "zxcvbnm".map { it.code }.toSet()
        val rowIdx = pts.indices.filter { pts[it].target in above && stockCodes[it] != Keys.SPACE }
        val bottomIdx = pts.indices.filter { pts[it].target in bottom && stockCodes[it] != Keys.SPACE }
        val allLetters = pts.indices.filter { Keys.isAlignable(pts[it].target) && stockCodes[it] != Keys.SPACE }
        println("SPACE labelled sample taps aimed at c v b n m: ${pts.count { it.target in above }} (${rowIdx.size} that the stock detection gives to a letter), at z..m ${bottomIdx.size}, at any letter ${allLetters.size}; aimed at one of c v b n m but registered as Space by stock: ${pts.indices.count { pts[it].target in above && stockCodes[it] == Keys.SPACE }}")
        fun cost(codes: IntArray, idx: List<Int>) = idx.count { codes[it] == Keys.SPACE }
        fun per1000(w: Int, m: Int) = if (m == 0) 0.0 else 1000.0 * w / m

        // the cost of a setting, in sample and on the honest split (letters from a random half of the sample, Space from the export)
        fun statsOf(idx: List<Int>): StatsStore {
            val s = StatsStore()
            for (i in idx) {
                val pt = pts[i]
                val tap = Tap(pt.target, pt.x, pt.y, 1000L + i * 1000L, cur); tap.upMs = tap.downMs + 60
                s.addLabelled(listOf(TapLabel(tap, pt.target, PosClass.INNER, 3, false)), Tier.PLAIN, 202647, false)
            }
            val id = s.profileId(cur)
            for ((k, c) in exported.cells) if (k.profile == pid && k.target == Keys.SPACE && k.tier == dev.vibeboard.collect.Tier.PLAIN)
                s.cells.getOrPut(dev.vibeboard.collect.CellKey(id, k.week, k.tier, k.target, k.ctx, k.speed)) { dev.vibeboard.collect.TouchCell() }.add(c)
            return s
        }
        class Setting(val name: String, val params: SpaceParams)
        val settings = listOf(
            Setting("shipped: guard 4.5, columns with >= 5 Space taps", SpaceParams()),
            Setting("no tail guard (the plain decision)", SpaceParams(tailK = 0.0)),
            Setting("tail guard 3.0 spreads", SpaceParams(tailK = 3.0)),
            Setting("tail guard 3.5 spreads", SpaceParams(tailK = 3.5)),
            Setting("tail guard 4.0 spreads", SpaceParams(tailK = 4.0)),
            Setting("tail guard 4.5 spreads", SpaceParams(tailK = 4.5)),
            Setting("tail guard 5.0 spreads", SpaceParams(tailK = 5.0)),
            Setting("no guard, clamp 0.10 P", SpaceParams(tailK = 0.0, maxShiftP = 0.10)),
            Setting("no guard, clamp 0.05 P", SpaceParams(tailK = 0.0, maxShiftP = 0.05)),
            Setting("no guard, Space weight x0.1", SpaceParams(tailK = 0.0, priorScale = 0.1)),
            Setting("no guard, Space weight x0.01", SpaceParams(tailK = 0.0, priorScale = 0.01)),
        )
        println("SPACE cost = labelled taps aimed at c v b n m that the stock detection gives to a letter and the engine turns into Space, per 1000 such taps (and per 1000 at z..m, at any letter):")
        for (st in settings) {
            val cols = HashMap<Int, SpaceColumn>()
            val t = OffsetBuilder.build(exported, cur, OffsetBuilder.Params(space = st.params), cols)
            val codes = decide(t)
            val shifts = "cvbnm".toList().joinToString(" ") { c -> "${c}=${f1((cols[c.code]?.shiftPx ?: 0f).toDouble())}" }
            val inS = per1000(cost(codes, rowIdx), rowIdx.size)
            // what the model says it gains: intended spaces that landed above the stock edge and now land below the moved boundary, in the whole export
            val uEdge = bar.height / 2 / pitch; val pEdge = 1 - SpaceEdge.cdf((uEdge - fit.first) / fit.second)
            fun q(u: Double) = 1 - SpaceEdge.cdf((u - fit.first) / fit.second)
            val recovered = cols.values.sumOf { c -> c.spaceTapsInColumn / (1 - pEdge) * (q(uEdge) - q(uEdge + c.shiftPx / pitch)) }
            val letterTaps = cols.values.sumOf { it.letterTaps.toDouble() }
            val lost = cost(codes, rowIdx).toDouble() / rowIdx.size * letterTaps
            println("SPACE   (${st.name}) model: recovers ${"%.1f".format(recovered)} intended spaces (of ${"%.0f".format(n / (1 - pEdge) * pEdge)} that landed above the edge in the data's profile 0) against ${"%.1f".format(lost)} letter taps of ${letterTaps.toInt()} on the columns (in-sample rate)")
            val runs = ArrayList<Double>(); val runsB = ArrayList<Double>(); val runsAll = ArrayList<Double>(); val runsAbs = ArrayList<Double>()
            for (r in 0 until 20) {
                val order = pts.indices.shuffled(Random(2000L + r))
                val train = order.take(order.size / 2); val test = order.drop(order.size / 2).toHashSet()
                val tt = OffsetBuilder.build(statsOf(train), cur, OffsetBuilder.Params(space = st.params))
                val cc = decide(tt)
                val ti = rowIdx.filter { it in test }
                runs.add(per1000(cost(cc, ti), ti.size)); runsAbs.add(cost(cc, ti).toDouble())
                runsB.add(per1000(cost(cc, bottomIdx.filter { it in test }), bottomIdx.count { it in test }))
                runsAll.add(per1000(cost(cc, allLetters.filter { it in test }), allLetters.count { it in test }))
            }
            println("SPACE   ${st.name.padEnd(40)} shifts px $shifts | in sample ${"%.2f".format(inS)} (${cost(codes, rowIdx)} of ${rowIdx.size}) | split ${"%.2f".format(mean(runs))} +- ${"%.2f".format(sd(runs))} per 1000 on c v b n m, z..m ${"%.2f".format(mean(runsB))}, all letters ${"%.2f".format(mean(runsAll))}")
        }
    }

    /**
     * Summary of the Space sample of an export (when it has one): where taps land on the bar, as counts only. A coarse histogram of the
     * landing points of the taps that registered as Space, the same for the taps labeled as aimed at Space that landed on a letter key, and a
     * fit along the bar of one normal distribution against a mixture of two (means, spreads, shares). Nothing about the hit decision.
     */
    @Test fun replaySpaceSampleSummary() {
        assumeTrue("no export given (VB_REPLAY_EXPORT)", path != null)
        val exported = CollectCodec.fromGzip(File(path!!).readBytes(), { 0L }).stats
        val rows = exported.sampleSpace
        if (rows.isEmpty()) { println("SPACESAMPLE this export has no Space sample (seen ${exported.sampleSpaceSeen})"); return }
        val spaceKey = Keys.SPACE
        val registered = rows.filter { it.pressed == spaceKey }
        val missed = rows.filter { it.pressed != spaceKey }
        println("SPACESAMPLE rows ${rows.size} of ${exported.sampleSpaceSeen} seen: registered as Space ${registered.size}, aimed at Space but landed on another key ${missed.size}; profiles ${rows.groupBy { it.profile }.mapValues { it.value.size }}")
        // the bar's height in key widths, from the most used profile
        val pid = rows.groupBy { it.profile }.maxByOrNull { it.value.size }!!.key
        val prof = exported.profiles[pid]
        val half = prof.rowHeight / prof.pitch / 2.0
        val cols = 20; val nRows = 6; val lo = -2.5; val width = 5.0 / cols
        fun hist(list: List<dev.vibeboard.collect.TapSample>, label: String) {
            val grid = Array(nRows) { IntArray(cols) }
            var above = 0; var below = 0
            for (t in list) {
                val dx = t.dx100 / 100.0; val dy = t.dy100 / 100.0
                if (dy < -half) { above++; continue }
                if (dy >= half) { below++; continue }
                val c = Math.floor((dx - lo) / width).toInt().coerceIn(0, cols - 1)
                val r = Math.floor((dy + half) / (2 * half) * nRows).toInt().coerceIn(0, nRows - 1)
                grid[r][c]++
            }
            println("SPACESAMPLE $label: counts, columns of ${"%.2f".format(width)} key widths from dx=-2.5 to 2.5, rows of ${"%.3f".format(2 * half / nRows)} from the bar's top (dy=${"%.3f".format(-half)}) to its bottom; above the top edge $above, below the bottom $below")
            for (r in 0 until nRows) println("SPACESAMPLE   " + grid[r].joinToString(" ") { it.toString().padStart(3) })
        }
        hist(registered, "registered as Space")
        hist(missed, "labelled as aimed at Space, landed on a letter")
        // one normal distribution against two along the bar, on the horizontal landing of all rows
        val xs = rows.map { it.dx100 / 100.0 }
        fun ll(x: Double, m: Double, sd: Double) = -0.5 * Math.log(2 * Math.PI * sd * sd) - (x - m) * (x - m) / (2 * sd * sd)
        val m1 = xs.average(); val sd1 = Math.max(0.05, sqrt(xs.sumOf { (it - m1) * (it - m1) } / xs.size))
        val ll1 = xs.sumOf { ll(it, m1, sd1) }
        val sorted = xs.sorted()
        var mu = doubleArrayOf(sorted[sorted.size / 4], sorted[3 * sorted.size / 4]); var sd = doubleArrayOf(sd1 / 2, sd1 / 2); var w = doubleArrayOf(0.5, 0.5)
        repeat(300) {
            val resp = xs.map { x -> val a = w[0] * Math.exp(ll(x, mu[0], sd[0])); val b = w[1] * Math.exp(ll(x, mu[1], sd[1])); val t = a + b; if (t <= 0) 0.5 else a / t }
            for (k in 0..1) {
                val r = xs.indices.map { if (k == 0) resp[it] else 1 - resp[it] }
                val sr = r.sum().coerceAtLeast(1e-9)
                mu[k] = xs.indices.sumOf { r[it] * xs[it] } / sr
                sd[k] = Math.max(0.05, sqrt(xs.indices.sumOf { r[it] * (xs[it] - mu[k]) * (xs[it] - mu[k]) } / sr))
                w[k] = sr / xs.size
            }
        }
        val ll2 = xs.sumOf { x -> Math.log(w[0] * Math.exp(ll(x, mu[0], sd[0])) + w[1] * Math.exp(ll(x, mu[1], sd[1])) + 1e-300) }
        val n = xs.size.toDouble()
        val bic1 = 2 * Math.log(n) - 2 * ll1; val bic2 = 5 * Math.log(n) - 2 * ll2
        println("SPACESAMPLE horizontal landing, all ${xs.size} rows: one cluster mean ${"%.3f".format(m1)} sd ${"%.3f".format(sd1)} (log-likelihood ${"%.1f".format(ll1)}, BIC ${"%.1f".format(bic1)})")
        println("SPACESAMPLE   two clusters: mean ${"%.3f".format(mu[0])} sd ${"%.3f".format(sd[0])} share ${"%.2f".format(w[0])}; mean ${"%.3f".format(mu[1])} sd ${"%.3f".format(sd[1])} share ${"%.2f".format(w[1])} (log-likelihood ${"%.1f".format(ll2)}, BIC ${"%.1f".format(bic2)}; lower BIC wins: ${if (bic2 < bic1) "two" else "one"})")
        // the same on the vertical landing of each cluster, to see whether the thumbs differ in height too
        val split = (mu[0] + mu[1]) / 2
        for ((name, sel) in listOf("left cluster" to rows.filter { it.dx100 / 100.0 < split }, "right cluster" to rows.filter { it.dx100 / 100.0 >= split })) {
            if (sel.isEmpty()) continue
            val ys = sel.map { it.dy100 / 100.0 }; val my = ys.average()
            println("SPACESAMPLE   $name (dx ${if (name.startsWith("left")) "<" else ">="} ${"%.2f".format(split)}): ${sel.size} rows, dy mean ${"%.3f".format(my)} sd ${"%.3f".format(sqrt(ys.sumOf { (it - my) * (it - my) } / ys.size))}")
        }
    }
}
