// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.view.View
import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.Decision
import dev.vibeboard.engine.decode.KeyOutlines
import dev.vibeboard.engine.decode.RegionBorders
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyDetector
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.MainKeyboardView
import helium314.keyboard.latin.settings.Settings

/**
 * "Key borders" together with moving key shapes ("Show key shapes" with Key targets on; docs/engine-decoder.md "Key borders follow the key shapes"): with the theme's key
 * borders on, each letter key's background is drawn as its CURRENT REGION instead of the printed rectangle, so that the keyboard is a set of bordered keys whose shapes
 * follow the context, with the label in the middle of each. The lines of the shapes view are not drawn then (the borders are the shapes).
 *
 * Look: sampled from the theme's own key drawable (a few small bitmaps per theme, [lookOf]): its fill and bevel colors (also with translucent keys), its pressed colors,
 * its corner radius. The shape is the region's outline ([KeyOutlines]) eroded by the gap the printed keys leave, so a static region gives the printed key.
 * Keys that never change (everything but the letters and, with the number row taking part, the digits) keep their stock drawing and their printed cell: a letter's region
 * borders them along their printed edge ([KeyOutlines.partition]).
 *
 * Cost: the outlines are made on the render thread from the same traced borders as the shapes lines, once per picture (cached with it: per context state, layout, theme).
 * onDraw draws two aggregate paths (the base layer and the top layer of every key) and, for each key held down, its own two cached paths: no allocation per frame.
 */
object KeyBorders {
    /**
     * The theme's key look: [radius] px, the [bevel] px of its darker bottom edge (0: none); colors as drawn: [base] (the bevel layer, or the whole key if there is no bevel),
     * [top] (the layer over it) and the same for a pressed key ([pBase], [pTop]); [padX], [padBottom]: what the drawable's own padding adds to the key
     */
    class Look(val colors: Any?, val drawable: Any?, val density: Float, val radius: Float, val bevel: Float, val base: Int, val top: Int, val pBevel: Float, val pBase: Int, val pTop: Int)

    /** One picture's shapes (built once, immutable but for the paints' colors): the paths and the per-key data. */
    class Shapes(val look: Look, val outlines: List<KeyOutlines.Outline>, val paths: Array<Path>, val tops: Array<Path>, val allBase: Path, val allTop: Path,
                 /** sorted mapped codes of the keys whose background the shapes draw (all outlined letters and those with no region at all) */
                 val owned: IntArray,
                 /** the offset from the printed middle of each outlined key to the middle of its shape, by sorted code ([labelCodes]), and the offset of the shape's top / middle for the preview */
                 val labelCodes: IntArray, val labelDx: FloatArray, val labelDy: FloatArray, val previewDx: FloatArray, val previewDy: FloatArray,
                 val labelTargets: HashMap<Int, FloatArray>, val covered: Set<Int>, val pathCode: IntArray,
                 /** "Key targets over function keys": what the letters took of the function keys [bitten] (view px, with the gap between keys), null: nothing */
                 val bite: Path? = null, val bitten: Array<Key> = emptyArray(),
                 /** the lit key's region of a key the shapes do not outline, by key code: its printed cell less what the shapes cover ([restOfCell]) */
                 val rest: java.util.HashMap<Int, Path> = java.util.HashMap())

    // ---- the look of the theme's key (main thread)

    @Volatile private var lookCache: Look? = null

    /** the look for [view]'s theme, or null if the shapes are not wanted now: the setting, key targets on, the theme with key borders, no debug overlay */
    @JvmStatic fun wantedLook(view: View): Look? {
        if (!KeyViz.shapes || KeyViz.enabled || !KeyPriors.wanted()) return null
        if (view !is MainKeyboardView) return null
        val cols = Settings.getValues().mColors
        if (!cols.hasKeyBorders) return null
        return lookOf(view, cols)
    }

    private fun lookOf(view: MainKeyboardView, cols: Any): Look? {
        val d = view.vbKeyBackground() ?: return null
        val dens = view.resources.displayMetrics.density
        lookCache?.let { if (it.colors === cols && it.drawable === d && it.density == dens) return it }
        return try { sample(d, cols, dens).also { lookCache = it } } catch (_: Throwable) { null }
    }

    private const val S = 96

    private class Px(val argb: Int) { val a = Color.alpha(argb); val r = Color.red(argb); val g = Color.green(argb); val b = Color.blue(argb) }

    /** the colors the drawable gives a normal and a pressed key, by drawing it into a small bitmap (the stock drawing sets the state again before every key) */
    private fun sample(d: Drawable, cols: Any, dens: Float): Look {
        val bm = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888)
        val c = Canvas(bm)
        val oldBounds = d.copyBounds()
        try {
            fun draw(state: IntArray) { d.state = state; d.setBounds(0, 0, S, S); bm.eraseColor(0); d.draw(c) }
            draw(IntArray(0))
            val centre = bm.getPixel(S / 2, S / 2); val bottom = bm.getPixel(S / 2, S - 1)
            // the corner: the alpha missing in the top left 48 x 48 pixels is (1 - pi / 4) r squared
            var deficit = 0.0
            for (y in 0 until 48) for (x in 0 until 48) deficit += (255 - Color.alpha(bm.getPixel(x, y))) / 255.0
            val inset = Color.alpha(bm.getPixel(S / 2, 0)) < 200       // the drawable has a margin of its own: no reading of the corner
            var radius = if (inset) 5f * dens else Math.sqrt(deficit / (1.0 - Math.PI / 4)).toFloat()
            radius = radius.coerceIn(0f, 40f)
            var bevel = 0f
            if (bottom != centre) { var n = 0; while (n < S / 4 && bm.getPixel(S / 2, S - 1 - n) == bottom) n++; bevel = n.toFloat() }
            draw(intArrayOf(android.R.attr.state_pressed))
            val pCentre = bm.getPixel(S / 2, S / 2); val pBottom = bm.getPixel(S / 2, S - 1)
            var pBevel = 0f
            if (pBottom != pCentre) { var n = 0; while (n < S / 4 && bm.getPixel(S / 2, S - 1 - n) == pBottom) n++; pBevel = n.toFloat() }
            val tops = top(centre, bottom, bevel > 0f); val pTops = top(pCentre, pBottom, pBevel > 0f)
            return Look(cols, d, dens, radius, bevel, if (bevel > 0f) bottom else centre, tops, pBevel, if (pBevel > 0f) pBottom else pCentre, pTops)
        } finally {
            d.state = IntArray(0); d.bounds = oldBounds; bm.recycle()
        }
    }

    /**
     * The color of the layer over the bevel layer, given the color at the middle of the key (both layers composited) and the bevel layer's own at the bottom edge: what composited
     * over the bevel layer gives the middle (the layers are drawn overlapping; with translucent keys the middle is not the top layer's color on its own).
     */
    private fun top(centre: Int, bottom: Int, bevel: Boolean): Int {
        if (!bevel) return centre
        val c = Px(centre); val b = Px(bottom)
        if (b.a >= 255 || c.a <= b.a) return centre
        val ac = c.a / 255.0; val ab = b.a / 255.0
        val at = (ac - ab) / (1 - ab)
        if (at <= 0.003) return Color.TRANSPARENT
        fun ch(cv: Int, bv: Int): Int = ((cv * ac - bv * ab * (1 - at)) / at).toInt().coerceIn(0, 255)
        return Color.argb((at * 255 + 0.5).toInt().coerceIn(0, 255), ch(c.r, b.r), ch(c.g, b.g), ch(c.b, b.b))
    }

    // ---- building the shapes (render thread)

    /**
     * The shapes of the regions of the decision function with [prior] on [keyboard] (view px: key position + the view's padding, [padL], [padT]), or null if the trace hit a
     * limit or failed its self-check (the caller then draws the keys as they are). [printed]: the printed cells (a long press under "printed keys").
     */
    internal fun build(keyboard: Keyboard, ki: KeyViz.KeyIndex, hit: KeyHit?, prior: KeyPriors.Snapshot?, w: Int, h: Int, padL: Int, padT: Int, printed: Boolean, look: Look, inputsSnap: KeyPriors.Snapshot? = null): Shapes? {
        val n = ki.keys.size
        if (n == 0 || w <= 0 || h <= 0) return null
        val cx = -padL; val cy = -padT
        val mover = BooleanArray(n + 1) { it > 0 && Keys.isAlignable(VbTouch.mapKey(ki.keys[it - 1].code)) && ki.keys[it - 1].backgroundType == Key.BACKGROUND_TYPE_NORMAL }
        val isMover = { l: Int -> l > 0 && l <= n && mover[l] }
        // "Key targets over function keys": the function keys that can lose area (their stock background is then drawn without the part a letter took, [biteFor])
        val giver = BooleanArray(n + 1) { it > 0 && !printed && FnKeys.plays(keyboard, ki.keys[it - 1]) }
        val gives = { l: Int -> l > 0 && l <= n && giver[l] }
        val dec = KeyViz.decider(keyboard, cx, cy, hit, prior, ki, printed)
        // the printed cell of every key (the key and half its gap at each side, the whole vertical gap below), 1 px wider than it is (the printed cells of a keyboard may miss each other by a pixel):
        // a pixel outside the cell of its own printed key belongs to no key (the margins of a row that the stock hit boxes give to the edge key), so a key is never drawn into them
        val cl = IntArray(n * 4)
        for (i in 0 until n) { val k = ki.keys[i]
            cl[4 * i] = k.x - k.horizontalGap / 2 - 1; cl[4 * i + 1] = k.y - 1; cl[4 * i + 2] = k.x + k.width + (k.horizontalGap + 1) / 2 + 1; cl[4 * i + 3] = k.y + k.height + k.verticalGap + 1 }
        val decide = Decision { x, y ->
            val s = KeyDetector.stockKeyAt(keyboard, x + cx, y + cy)
            val sl = if (s == null) 0 else ki.index[s] ?: 0
            if (sl == 0) 0 else {
                val kx = x + cx; val ky = y + cy; val o = 4 * (sl - 1)
                if (kx < cl[o] || ky < cl[o + 1] || kx >= cl[o + 2] || ky >= cl[o + 3]) 0 else KeyOutlines.partition(sl, dec.at(x, y), isMover, gives)
            }
        }
        val sx = IntArray(n) { (ki.keys[it].hitBox.centerX() - cx).coerceIn(0, maxOf(0, w - 1)) }
        val sy = IntArray(n) { (ki.keys[it].hitBox.centerY() - cy).coerceIn(0, maxOf(0, h - 1)) }
        val draw = { a: Int, b: Int -> a != b && (isMover(a) || isMover(b)) }
        val t0 = System.nanoTime()
        val in0 = KeyViz.inputsOf(keyboard, inputsSnap)
        val b = RegionBorders.trace(w, h, sx, sy, draw, (keyboard.mMostCommonKeyWidth * 9 / 20).coerceIn(6, 48), decide)
        if (!b.sameField) { KeyViz.mixedField("borders", w, h, keyboard, inputsSnap, in0); return null }   // the decision changed while it was traced: two functions in one picture, never drawn
        val edge = marginDepth(decide, sx, sy, w, h)
        traceSink?.invoke(TraceParts(b, draw, decide, edge))
        if (!b.complete || b.lines.isEmpty() || RegionBorders.verifyInside(b, SELF_CHECKS, seedOf(b), draw, decide, edge) > 0) return null
        val t1 = System.nanoTime()
        // the gap the printed keys leave: half the horizontal gap at each side, the whole vertical gap at the bottom (the keys' own numbers)
        val ref = ki.keys.firstOrNull { isMover(ki.index[it] ?: 0) } ?: return null
        val bounds = floatArrayOf(padL.toFloat(), padT.toFloat(), (padL + keyboard.mOccupiedWidth).toFloat().coerceAtMost(w.toFloat()), (padT + keyboard.mOccupiedHeight).toFloat().coerceAtMost(h.toFloat()))
        val res = KeyOutlines.build(b, isMover, bounds, KeyOutlines.Look(ref.horizontalGap / 2f, ref.verticalGap.toFloat(), look.radius, 0.06f * ref.width * ref.height))
        val t2 = System.nanoTime()
        return assemble(keyboard, ki, res, mover, padL, padT, look, giver).also { phases = "trace %.0f, outlines %.0f, paths %.0f ms".format((t1 - t0) / 1e6, (t2 - t1) / 1e6, (System.nanoTime() - t2) / 1e6) }
    }

    /** the last picture's time by phase (render thread; debug log) */
    @Volatile @JvmField var phases = ""
    const val SELF_CHECKS = 60

    /**
     * The seed of the self-check's random segments: from the trace itself (its size and shape), not from the clock, so that the same state gives the same check every time and a state
     * that fails fails every time (a test finds it) instead of one picture in three at random.
     */
    internal fun seedOf(b: RegionBorders): Long = b.evals * 1_000_003L + b.lines.size * 7919L + b.junctions.size * 104_729L + b.w * 131L + b.h * 17L

    /**
     * How deep the empty margin between the view's edge and the keys is (view px, at the keys' own rows and columns), plus 2: the trace does not draw the borders of a strip that
     * narrow at the view's edge (the margin of the keyboard), so the self-check keeps its sample segments out of it. Between 3 and 40.
     */
    internal fun marginDepth(decide: Decision, sx: IntArray, sy: IntArray, w: Int, h: Int): Int {
        var depth = 1
        for (i in sx.indices) {
            var d = 0; while (d < 40 && d < h - 1 && decide.at(sx[i], d) == 0) d++; depth = maxOf(depth, d)
            d = 0; while (d < 40 && d < h - 1 && decide.at(sx[i], h - 1 - d) == 0) d++; depth = maxOf(depth, d)
            d = 0; while (d < 40 && d < w - 1 && decide.at(d, sy[i]) == 0) d++; depth = maxOf(depth, d)
            d = 0; while (d < 40 && d < w - 1 && decide.at(w - 1 - d, sy[i]) == 0) d++; depth = maxOf(depth, d)
        }
        return (depth + 2).coerceIn(3, 40)
    }

    /** tests: the traced lines with the function that was traced, the pairs that are drawn and the margin the self-check keeps out of, handed over before the self-check */
    internal class TraceParts(val b: RegionBorders, val draw: (Int, Int) -> Boolean, val decide: Decision, val edge: Int)
    @Volatile @JvmField internal var traceSink: ((TraceParts) -> Unit)? = null

    private fun assemble(keyboard: Keyboard, ki: KeyViz.KeyIndex, res: KeyOutlines.Result, mover: BooleanArray, padL: Int, padT: Int, look: Look, giver: BooleanArray): Shapes {
        val outs = res.outlines
        // one path per key (its outlines, the holes of an island of another key cut out by the even-odd rule)
        val labels = ArrayList<Int>(); for (o in outs) if (o.label !in labels) labels.add(o.label)
        val paths = Array(labels.size) { Path().also { p -> p.fillType = Path.FillType.EVEN_ODD } }; val tops = Array(labels.size) { Path().also { p -> p.fillType = Path.FillType.EVEN_ODD } }
        val allBase = Path().also { it.fillType = Path.FillType.EVEN_ODD }; val allTop = Path().also { it.fillType = Path.FillType.EVEN_ODD }
        val shift = Path()
        for (o in outs) {
            val p = paths[labels.indexOf(o.label)]
            p.moveTo(o.xs[0], o.ys[0]); for (k in 1 until o.size) p.lineTo(o.xs[k], o.ys[k]); p.close()
        }
        for (i in labels.indices) {
            val p = paths[i]
            if (look.bevel > 0f) {
                p.offset(0f, -look.bevel, shift)
                // the top layer: the shape without its bottom edge (the stock drawable: the same rounded rectangle one bevel shorter at the bottom)
                if (!tops[i].op(p, shift, Path.Op.INTERSECT)) { tops[i].reset(); tops[i].fillType = Path.FillType.EVEN_ODD; tops[i].addPath(p) }
            } else tops[i].addPath(p)
            allBase.addPath(p); allTop.addPath(tops[i])
        }
        val failed = res.failed
        val ownedList = ArrayList<Int>(); val coveredSet = HashSet<Int>()
        val outlined = HashSet<Int>(); for (o in outs) if (!o.hole) outlined.add(o.label)
        for (l in 1..ki.keys.size) {
            if (!mover[l] || l in failed) continue
            val code = VbTouch.mapKey(ki.keys[l - 1].code)
            ownedList.add(code)
            if (l !in outlined) coveredSet.add(code)
        }
        ownedList.sort()
        // per key: its largest outline gives the label's place and the preview's anchor
        val best = HashMap<Int, KeyOutlines.Outline>()
        for (o in outs) { if (o.hole) continue; val b = best[o.label]; if (b == null || o.area > b.area) best[o.label] = o }
        val codes = ArrayList<Pair<Int, Int>>()
        for ((l, _) in best) codes.add(Pair(VbTouch.mapKey(ki.keys[l - 1].code), l))
        codes.sortBy { it.first }
        val lc = IntArray(codes.size); val ldx = FloatArray(codes.size); val ldy = FloatArray(codes.size); val pdx = FloatArray(codes.size); val pdy = FloatArray(codes.size)
        val targets = HashMap<Int, FloatArray>()
        for ((i, pr) in codes.withIndex()) {
            val key = ki.keys[pr.second - 1]; val o = best[pr.second]!!
            val mx = key.drawX + padL + key.drawWidth / 2f; val my = key.y + padT + key.height / 2f
            lc[i] = pr.first; ldx[i] = o.px - mx; ldy[i] = o.py - my
            pdx[i] = (o.left + o.right) / 2f - mx; pdy[i] = o.top - (key.y + padT)
            targets[pr.first] = floatArrayOf(ldx[i], ldy[i])
        }
        val pc = IntArray(labels.size) { VbTouch.mapKey(ki.keys[labels[it] - 1].code) }
        val bitten = ArrayList<Key>()
        val bite = if (giver.any { it }) biteOf(ki, outs, labels, paths, giver, padL, padT, bitten) else null
        return Shapes(look, outs, paths, tops, allBase, allTop, ownedList.toIntArray(), lc, ldx, ldy, pdx, pdy, targets, coveredSet, pc, bite, bitten.toTypedArray())
    }

    /** the letters' shapes that reach into a function key, widened by the gap between keys; the function keys they reach into are added to [bitten] */
    private fun biteOf(ki: KeyViz.KeyIndex, outs: List<KeyOutlines.Outline>, labels: List<Int>, paths: Array<Path>, giver: BooleanArray, padL: Int, padT: Int, bitten: ArrayList<Key>): Path? {
        val took = HashSet<Int>()
        for (l in 1..ki.keys.size) {
            if (!giver[l]) continue
            val k = ki.keys[l - 1]
            val x0 = k.x + padL + BITE_MIN; val x1 = k.x + padL + k.width - BITE_MIN; val y0 = k.y + padT + BITE_MIN; val y1 = k.y + padT + k.height - BITE_MIN
            var any = false
            for (o in outs) if (!o.hole && (0 until o.size).any { o.xs[it] > x0 && o.xs[it] < x1 && o.ys[it] > y0 && o.ys[it] < y1 }) { took.add(o.label); any = true }
            if (any) bitten.add(k)
        }
        if (took.isEmpty()) return null
        val gap = ki.keys.firstOrNull { ki.rule[ki.index[it] ?: 0] }?.horizontalGap ?: 0
        val pen = Paint().apply { style = Paint.Style.FILL_AND_STROKE; strokeWidth = 2f * gap; strokeJoin = Paint.Join.ROUND }
        val out = Path(); val wide = Path()
        for (i in labels.indices) {
            if (labels[i] !in took) continue
            if (gap <= 0 || !pen.getFillPath(paths[i], wide)) wide.set(paths[i])
            if (!out.op(wide, Path.Op.UNION)) out.addPath(wide)
        }
        return out
    }
    /** a shape reaches into a function key from this depth on (px) */
    private const val BITE_MIN = 3

    /** what the drawing of the function key [key]'s background leaves out in this pass (main thread; view px), null: nothing */
    @JvmStatic fun biteFor(key: Key): Path? {
        val sh = applied ?: return null
        if (sh.bite == null || owned == null) return null
        for (k in sh.bitten) if (k === key) return sh.bite
        return null
    }

    /**
     * The lit shape of a key whose background the shapes do not draw as a region (a function key that takes part, the space bar, comma, period; main thread): its printed cell, rounded like
     * the shapes, less what the shapes of the letters cover there, so that the lit fill is exactly the border the person sees: for a function key the cell less [Shapes.bite] (what its own
     * background leaves out), for the others the cell less all the letters' shapes. Made once per picture and key; null where path operations are not available.
     */
    @JvmStatic fun restOfCell(sh: Shapes, key: Key, padL: Int, padT: Int, isGiver: Boolean, radius: Float = sh.look.radius): Path? {
        sh.rest[key.code]?.let { return it }
        if (android.os.Build.VERSION.SDK_INT < 19) return null
        val x = (key.drawX + padL).toFloat(); val y = (key.y + padT).toFloat()
        val cell = android.graphics.RectF(x, y, x + key.drawWidth, y + key.height)
        val r = minOf(radius, cell.width() / 2f, cell.height() / 2f)
        val p = Path(); p.addRoundRect(cell, r, r, Path.Direction.CW)
        val cut = if (isGiver) (if (sh.bite != null && sh.bitten.any { it === key }) sh.bite else null) else sh.allBase
        if (cut != null && !p.op(cut, Path.Op.DIFFERENCE)) return null
        sh.rest[key.code] = p
        return p
    }

    private val radiusCache = HashMap<Int, Float>()

    /**
     * The corner radius (px) of what [d] draws for a key of [w] x [h] px, read from the corner of a bitmap it is drawn into (as [sample] does, but at the key's own size, skipping a margin of the
     * drawable's own): the lit fill uses it, so its corners are the drawn key's (main thread).
     */
    @JvmStatic fun measuredRadius(d: Drawable, w: Int, h: Int): Float {
        if (w < 8 || h < 8) return 0f
        val ck = System.identityHashCode(d) * 31 + w * 7 + h
        radiusCache[ck]?.let { return it }
        val bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val old = d.copyBounds()
        var r = 0f
        try {
            d.state = IntArray(0); d.setBounds(0, 0, w, h); d.draw(Canvas(bm))
            var il = 0; while (il < w / 2 && Color.alpha(bm.getPixel(il, h / 2)) < 200) il++
            var it = 0; while (it < h / 2 && Color.alpha(bm.getPixel(w / 2, it)) < 200) it++
            val m = minOf(48, w / 2 - il, h / 2 - it)
            if (m > 2) {
                var deficit = 0.0
                for (y in it until it + m) for (x in il until il + m) deficit += (255 - Color.alpha(bm.getPixel(x, y))) / 255.0
                r = Math.sqrt(deficit / (1.0 - Math.PI / 4)).toFloat().coerceIn(0f, 40f)
            }
        } catch (_: Throwable) {} finally { d.bounds = old; bm.recycle() }
        if (radiusCache.size > 64) radiusCache.clear()
        radiusCache[ck] = r
        return r
    }

    // ---- drawing (main thread)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    /** what the last draw pass drew from: the keys it owns the background of, for [owns] (main thread) */
    private var owned: IntArray? = null
    @Volatile private var applied: Shapes? = null

    /** whether shapes are being drawn (a pass of the main keyboard view drew them): the whole keyboard is redrawn then */
    @JvmStatic fun active(): Boolean = applied != null

    /**
     * The start of the main keyboard view's draw pass (before any key): the shapes of the current picture are drawn under the keys' labels, and [owns] says which keys leave
     * their background to them. A picture that is not for this keyboard, theme or field draws nothing (the keys are drawn as they are).
     */
    @JvmStatic fun begin(canvas: Canvas, view: MainKeyboardView, keyboard: Keyboard) {
        val t0 = System.nanoTime()
        try { beginImpl(canvas, view, keyboard) } catch (_: Throwable) { owned = null; applied = null }   // never a crash in onDraw: the keys are drawn as they are
        if (applied != null) {
            drawNs += System.nanoTime() - t0; drawN++
            if (drawN >= DRAW_LOG) { dev.vibeboard.engine.DiagLog.d("VbKeyBorders", "onDraw of the shapes: mean ${drawNs / drawN / 1000} us over $drawN draws"); drawNs = 0L; drawN = 0 }
        }
    }

    /** onDraw's cost of the shapes (debug log every [DRAW_LOG] draws): ns summed, and the number */
    private var drawNs = 0L
    private var drawN = 0
    private const val DRAW_LOG = 50

    private fun beginImpl(canvas: Canvas, view: MainKeyboardView, keyboard: Keyboard) {
        val sh = try { KeyViz.borderShapes(view, keyboard) } catch (_: Throwable) { null }
        if (sh == null) {
            owned = null
            if (applied != null) { applied = null; KeyLabels.shapesGone() }
            return
        }
        if (sh !== applied) {
            applied = sh; KeyLabels.attach(view); KeyLabels.shapeTargets(sh.labelTargets, sh.covered)
            dev.vibeboard.engine.DiagLog.d("VbKeyBorders", "shapes drawn: ${sh.outlines.size} outlines, ${sh.owned.size} keys, ${sh.covered.size} without a region")
        }
        owned = sh.owned
        val l = sh.look
        if (l.bevel > 0f) {
            fill.color = l.base; canvas.drawPath(sh.allBase, fill)
            fill.color = l.top; canvas.drawPath(sh.allTop, fill)
        } else { fill.color = l.base; canvas.drawPath(sh.allBase, fill) }
        // the keys held down: their own paths over the others, in the pressed colors
        val keys = keyboard.sortedKeys
        for (i in 0 until keys.size) {
            val k = keys[i]
            if (!k.vbPressed() || k.isSpacer) continue
            val code = VbTouch.mapKey(k.code)
            for (j in sh.pathCode.indices) {
                if (sh.pathCode[j] != code) continue
                if (l.pBevel > 0f) { fill.color = l.pBase; canvas.drawPath(sh.paths[j], fill); fill.color = l.pTop; canvas.drawPath(sh.tops[j], fill) }
                else { fill.color = l.pBase; canvas.drawPath(sh.paths[j], fill) }
            }
        }
    }

    /** whether the shapes draw the background of [key] in this pass (main thread; the stock drawing leaves it out) */
    @JvmStatic fun owns(key: Key): Boolean {
        val o = owned ?: return false
        return key.backgroundType == Key.BACKGROUND_TYPE_NORMAL && java.util.Arrays.binarySearch(o, VbTouch.mapKey(key.code)) >= 0
    }

    private val shiftOut = FloatArray(2)

    /**
     * Where the key preview and the popup keys of [key] anchor (main thread): the move (px, shared array) of the preview's horizontal middle and of the key's top edge from
     * the printed key to its shape; null if the shapes do not draw it (the printed place).
     */
    @JvmStatic fun anchorShift(key: Key): FloatArray? {
        val sh = applied ?: return null
        if (owned == null) return null
        val i = java.util.Arrays.binarySearch(sh.labelCodes, VbTouch.mapKey(key.code))
        if (i < 0) return null
        shiftOut[0] = sh.previewDx[i]; shiftOut[1] = sh.previewDy[i]
        if (shiftOut[0] != 0f || shiftOut[1] != 0f) dev.vibeboard.engine.DiagLog.d("VbKeyBorders", "preview and popup anchor move by %.0f, %.0f px".format(shiftOut[0], shiftOut[1]))
        return shiftOut
    }

    /** which look the pictures were made for (part of the rule a picture is reused under) */
    @JvmStatic fun lookId(): Int = System.identityHashCode(lookCache)

    /** tests and the settings: forget what was drawn */
    @JvmStatic fun reset() { owned = null; applied = null; lookCache = null }
}
