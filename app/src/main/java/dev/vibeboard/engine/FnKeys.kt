// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.os.SystemClock
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.FunctionKeys
import dev.vibeboard.engine.decode.FunctionKeys.Kind
import dev.vibeboard.engine.decode.PriorRule
import dev.vibeboard.engine.decode.TapField
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.Constants
import java.util.IdentityHashMap
import kotlin.math.exp
import kotlin.math.pow

/**
 * "Key targets over function keys" (setting [PREF], off by default; docs/engine-decoder.md "Key targets over function keys"): with key targets on and a context
 * ready, a touch in the cell of Shift, 123, the language key, Emoji, Backspace or Enter may go to a neighboring letter, the space bar, comma or period
 * ([TapField.decideFunction]). Off, nothing here runs and nothing is counted.
 *
 * What it learns is in the counters `fnkey.*` of the touch statistics (numbers only; only fields that are collected from; erased with them):
 * how often each key is pressed on purpose, and how often a press in its cell was a slip, as [FnWatch] reads it from what follows.
 */
object FnKeys {
    const val PREF = "vb_function_key_targets"
    const val DEFAULT = false

    @Volatile @JvmField var on = DEFAULT

    /**
     * "Let the keyboard choose" is comparing the two settings (dev.vibeboard.auto.AutoSettings, a bounded window): with the setting off, a press on a function key is also decided as the setting would decide it
     * ([decide] with `force`), and its outcome is read as usual; counted under [SHADOW_PREFIX], never in the counters that train the setting. With the setting on the real decisions are labeled as before.
     */
    @Volatile @JvmField var shadowWanted = false
    const val SHADOW_PREFIX = "fnshadow."

    /** "Which function keys" (under the setting above): every function key as before ([SET_ALL], the default), or only 123, Enter and Emoji ([SET_NARROW]); a stored string choice, the key never changes */
    const val SET_PREF = "vb_function_key_targets_set"
    const val SET_ALL = "all"
    const val SET_NARROW = "narrow"
    const val SET_DEFAULT = SET_ALL
    val SETS = listOf(SET_ALL, SET_NARROW)

    /** true: only the kinds of [NARROW_KINDS] take part (any other stored value reads as [SET_ALL]) */
    @Volatile @JvmField var narrow = false

    /** the keys that stay in the narrow choice: Shift and Backspace are pressed too often on purpose and the language key is not a punctuation neighbor */
    val NARROW_KINDS = setOf(Kind.SYMBOLS, Kind.ENTER, Kind.EMOJI)

    /** whether a function key of this kind is part of the choice now (the decision, the picture and the counters ask this) */
    @JvmStatic fun inSet(k: Kind) = !narrow || k in NARROW_KINDS

    @JvmStatic fun setFrom(stored: String?) = if (stored == SET_NARROW) SET_NARROW else SET_ALL

    @JvmStatic fun kindOf(code: Int): Kind? = when (code) {
        KeyCode.SHIFT -> Kind.SHIFT
        KeyCode.SYMBOL_ALPHA, KeyCode.SYMBOL -> Kind.SYMBOLS
        KeyCode.LANGUAGE_SWITCH -> Kind.LANGUAGE
        KeyCode.EMOJI -> Kind.EMOJI
        KeyCode.DELETE -> Kind.BACKSPACE
        Constants.CODE_ENTER, KeyCode.SHIFT_ENTER -> Kind.ENTER
        else -> null
    }

    /**
     * The learned numbers in effect, immutable: per kind the share at a word start and inside a word, the correction, the correction of the keys above it (from the
     * slips that went up: [biasUp]; the plain correction until one such slip was seen) and how far below its printed center its meant presses land ([aim]).
     */
    class Rates(private val start: DoubleArray, private val inside: DoubleArray, private val bias: DoubleArray,
                private val biasUp: DoubleArray = bias, private val aim: DoubleArray = DoubleArray(bias.size),
                private val inset: Array<DoubleArray?> = arrayOfNulls(bias.size),
                /** where the presses meant for each kind land, as fractions of its cell's width and height from its center (right and down positive; [FunctionKeys.aimCentre]): the learned center of a key that competes as a key (docs section 215) */
                private val centre: Array<DoubleArray> = Array(bias.size) { DoubleArray(2) },
                /** the mean of p^[FunctionKeys.EMOJI_POWER] of the model's chance of an emoji at this user's word starts ([FunctionKeys.emojiNorm]) */
                val emojiNorm: Double = FunctionKeys.emojiNorm(0, 0)) {
        fun share(k: Kind, atStart: Boolean) = (if (atStart) start else inside)[k.ordinal]
        /** what the language model's chance of an emoji next, [emojiP], does to the share of [k] ([FunctionKeys.emojiFactor]: the emoji key at a word start only, docs section 211; NaN: not known, 1) */
        fun factor(k: Kind, atStart: Boolean, emojiP: Double): Double = if (k == Kind.EMOJI && atStart && !emojiP.isNaN()) FunctionKeys.emojiFactor(emojiP, emojiNorm) else 1.0
        fun bias(k: Kind) = bias[k.ordinal]
        fun biasUp(k: Kind) = biasUp[k.ordinal]
        fun aim(k: Kind) = aim[k.ordinal]
        /** how far each edge has moved in (by [FunctionKeys.Side] ordinal), null while none has */
        fun inset(k: Kind): DoubleArray? = inset[k.ordinal]
        /** the learned center of [k]: (right, down) as fractions of its cell (docs section 215) */
        fun centre(k: Kind): DoubleArray = centre[k.ordinal]

        companion object {
            /** from the sums of the counters that start with [PREFIX] */
            fun of(sums: Map<String, Long>): Rates {
                fun c(name: String) = sums[PREFIX + name] ?: 0L
                val ks = Kind.entries
                fun share(k: Kind, st: Boolean): Double {
                    val b = bin(st)
                    return FunctionKeys.share(k, st, c("${counterId(k)}.$b.$INTENDED") + c("${counterId(k)}.$b.$TAKEN_BACK"), c(allName(k, st)))
                }
                val bias = DoubleArray(ks.size) { i ->
                    val k = ks[i]
                    val slips = listOf(true, false).sumOf { c("${counterId(k)}.${bin(it)}.$SLIP") + c("${counterId(k)}.${bin(it)}.$TAKEN_KEPT") }
                    FunctionKeys.bias(slips, c("${counterId(k)}.$EXPECTED") / 1000.0)
                }
                val up = DoubleArray(ks.size) { i ->
                    val k = ks[i]; val n = c("${counterId(k)}.$UP")
                    if (n <= 0L) bias[i] else FunctionKeys.bias(n, c("${counterId(k)}.$EXPECTED_UP") / 1000.0)
                }
                val aim = DoubleArray(ks.size) { i -> val k = ks[i]; FunctionKeys.aimY(c("${counterId(k)}.$AIM_N"), (c("${counterId(k)}.$AIM_DOWN") - c("${counterId(k)}.$AIM_UP")) / 1000.0) }
                val inset = Array(ks.size) { i ->
                    val k = ks[i]
                    val d = DoubleArray(FunctionKeys.Side.entries.size) { si ->
                        val sd = FunctionKeys.Side.entries[si]
                        FunctionKeys.inset(LongArray(FunctionKeys.EDGE_BANDS) { b -> c(edgeName(k, sd, b, EDGE_SLIP)) }, LongArray(FunctionKeys.EDGE_BANDS) { b -> c(edgeName(k, sd, b, EDGE_MEANT)) })
                    }
                    if (d.any { it > 0.0 }) d else null
                }
                val centre = Array(ks.size) { i -> val k = ks[i]; val n = c("${counterId(k)}.$AIM_N")
                    doubleArrayOf(FunctionKeys.aimCentre(n, (c("${counterId(k)}.$AIM_RIGHT") - c("${counterId(k)}.$AIM_LEFT")) / 1000.0), FunctionKeys.aimCentre(n, (c("${counterId(k)}.$AIM_DOWN") - c("${counterId(k)}.$AIM_UP")) / 1000.0)) }
                return Rates(DoubleArray(ks.size) { share(ks[it], true) }, DoubleArray(ks.size) { share(ks[it], false) }, bias, up, aim, inset, centre,
                    FunctionKeys.emojiNorm(c("${Kind.EMOJI.id}.$EMOJI_N"), c("${Kind.EMOJI.id}.$EMOJI_SUM")))
            }
        }
    }

    @Volatile var rates = Rates.of(emptyMap())
        private set

    const val PREFIX = "fnkey."
    const val ALL = "all"
    /**
     * the name the emoji key's counters go by (`fnkey.emojikey.*`, docs section 216): they began when it began to compete as a key (section 215), so nothing counted
     * under the old rule (`fnkey.emoji.*`, where its area was another) teaches the new one. Its own count of first decisions ([allName]) began with them, so its
     * share is of the presses counted since. The model's normalizer ([EMOJI_N], [EMOJI_SUM]) does not depend on the key's rule and keeps its name.
     */
    const val EMOJI_KEY_ID = "emojikey"
    /** the name of [k]'s counters: [Kind.id], [EMOJI_KEY_ID] for the emoji key */
    @JvmStatic fun counterId(k: Kind): String = if (k == Kind.EMOJI) EMOJI_KEY_ID else k.id
    /** the count of first decisions [k]'s share is of ([ALL].BIN; the emoji key's own, from section 216) */
    @JvmStatic fun allName(k: Kind, start: Boolean): String = (if (k == Kind.EMOJI) "$EMOJI_KEY_ID.$ALL." else "$ALL.") + bin(start)
    const val INTENDED = "intended"
    const val SLIP = "slip"
    const val UNKNOWN = "unknown"
    /** the touch went to another key, and that key's character was kept / was deleted at once and the function key pressed */
    const val TAKEN_KEPT = "taken_kept"
    const val TAKEN_BACK = "taken_back"
    const val TAKEN_UNKNOWN = "taken_unknown"
    /** thousandths: the sum over the labeled presses of the slip's probability without the correction */
    const val EXPECTED = "expected"
    /** slips (and kept takes) that went to a key ABOVE the function key, and thousandths of their expected number (the best key above's probability, without the correction) */
    const val UP = "up"
    const val EXPECTED_UP = "expected_up"
    /** the presses meant for the key ([INTENDED] and [TAKEN_BACK]) and where they landed: the sums, in thousandths of the cell's height, of how far below and above its center */
    const val AIM_N = "aim_n"
    const val AIM_DOWN = "aim_down"
    const val AIM_UP = "aim_up"
    /** the same across, in thousandths of the cell's width: right and left of its center (docs section 215: the learned center of a key that competes as a key) */
    const val AIM_RIGHT = "aim_right"
    const val AIM_LEFT = "aim_left"
    /**
     * where the presses toward a neighbor on one side (slips, and touches that neighbor took and kept) and the meant presses landed, by band along that edge ([FunctionKeys.band]):
     * `KIND.edge.SIDEBAND.slip` and `KIND.edge.SIDEBAND.meant`, e.g. `emoji.edge.top0.slip` (counts only)
     */
    const val EDGE = "edge"
    /** the word starts pressed at with the model's chance p of an emoji known (`emoji.model_n`), and the sum of p^[FunctionKeys.EMOJI_POWER] times [FunctionKeys.EMOJI_SCALE] there (`emoji.model_sum`): the emoji key's normalizer (docs section 211; counts only) */
    const val EMOJI_N = "model_n"
    const val EMOJI_SUM = "model_sum"
    const val EDGE_SLIP = "slip"
    const val EDGE_MEANT = "meant"
    /** the counter (without [PREFIX]) of band [band] along the edge [side] of [k] */
    @JvmStatic fun edgeName(k: Kind, side: FunctionKeys.Side, band: Int, what: String) = "${counterId(k)}.$EDGE.${side.id}$band.$what"
    fun bin(atStart: Boolean) = if (atStart) "start" else "inside"

    /** the counters were read (off the main thread): the numbers in effect from here on */
    @JvmStatic fun load(sums: Map<String, Long>) { rates = Rates.of(sums) }

    private val watch = FnWatch({ name, by -> VbCollect.countOnly(name, by) }, { SystemClock.uptimeMillis() },
        { android.view.ViewConfiguration.getDoubleTapTimeout().toLong() }, onOutcome = { p, what -> outcomeSeen(p, what) })

    /** what the labels say about the setting in effect and the other one, for "Let the keyboard choose" (numbers only) */
    private fun outcomeSeen(p: FnWatch.Press, what: String) {
        try {
            if (p.prefix == PREFIX) {   // the setting as it was when the press started
                if (p.taken != FnWatch.NONE) when (what) {
                    TAKEN_KEPT -> dev.vibeboard.auto.AutoSettings.onFnPress(true, 1)   // the letter taken from the function key stayed: the setting was right
                    TAKEN_BACK -> dev.vibeboard.auto.AutoSettings.onFnPress(true, 2)   // it was deleted at once and the function key pressed: the other setting was right
                }
            } else if (p.would != FnWatch.NONE) when (what) {
                INTENDED -> { dev.vibeboard.auto.AutoSettings.onFnPress(false, 1); VbCollect.countOnly(SHADOW_PREFIX + "would.${p.kind.id}.cur_right") }   // meant: the setting (off) was right
                SLIP -> { dev.vibeboard.auto.AutoSettings.onFnPress(false, 2); VbCollect.countOnly(SHADOW_PREFIX + "would.${p.kind.id}.alt_right") }   // an accidental press the other setting would have given to a neighbor
            }
        } catch (_: Throwable) {}
    }

    // ---- the decision (any thread)

    private class Cells(val keyboard: Keyboard, val map: IdentityHashMap<Key, dev.vibeboard.engine.decode.Key>)
    @Volatile private var cells: Cells? = null
    /** the cell of the function key [k] (with its gaps, like the cells of the key table), null for a key that takes no part */
    private fun cellOf(keyboard: Keyboard, k: Key): dev.vibeboard.engine.decode.Key? {
        var c = cells
        if (c == null || c.keyboard !== keyboard) {
            val m = IdentityHashMap<Key, dev.vibeboard.engine.decode.Key>()
            for (key in keyboard.sortedKeys) if (!key.isSpacer && kindOf(key.code) != null)
                m[key] = dev.vibeboard.engine.decode.Key(VbTouch.mapKey(key.code), key.x + key.width / 2.0, key.y + (key.height + keyboard.mVerticalGap) / 2.0,
                    (key.width + key.horizontalGap).toDouble(), (key.height + keyboard.mVerticalGap).toDouble())
            c = Cells(keyboard, m); cells = c
        }
        return c.map[k]
    }

    /** whether [stock] is a function key that may lose area on [keyboard] now */
    @JvmStatic fun plays(keyboard: Keyboard, stock: Key, force: Boolean = false) = (on || force) && !KeyPriors.oldRule && kindOf(stock.code)?.let { inSet(it) } == true && KeyPriors.applicable(keyboard)

    /** the code (mapped) that takes a touch printed on the function key [stock], [TapField.KEEP] when it keeps it or takes no part */
    /** [acro]: the touch is in an acronym-like word, so the context weight is the reduced one (as for letters, "Trust taps more in acronyms") */
    fun decide(s: KeyPriors.Snapshot, keyboard: Keyboard, x: Int, y: Int, stock: Key, why: IntArray?, odds: DoubleArray? = null, acro: Boolean = false, force: Boolean = false): Int {
        if (!plays(keyboard, stock, force)) return TapField.KEEP
        val cell = cellOf(keyboard, stock) ?: return TapField.KEEP
        val k = kindOf(stock.code)!!
        val r = rates
        val f = s.field(KeyPriors.mode, KeyPriors.touchTail, acro)
        val start = s.prior.touches == 0
        if (k == Kind.EMOJI) {
            // the emoji key competes as a key in its own cell (docs section 215); the old rule only for the learners' odds
            if (odds != null) f.decideFunction(x.toDouble(), y.toDouble(), cell, r.share(k, start), r.bias(k), null, odds, r.biasUp(k), r.aim(k), r.inset(k), r.factor(k, start, s.emojiP))
            return asKey(f, cell, r, k, r.share(k, start) * r.factor(k, start, s.emojiP), x, y, why)
        }
        return f.decideFunction(x.toDouble(), y.toDouble(), cell, r.share(k, start), r.bias(k), why, odds, r.biasUp(k), r.aim(k), r.inset(k), r.factor(k, start, s.emojiP))
    }

    private class AsKey(val base: TapField, val code: Int, val p: Double, val ox: Double, val oy: Double, val field: TapField)
    @Volatile private var asKeyLast: AsKey? = null
    /**
     * A touch printed on the function key [cell] of kind [k] decided with that key as one more key (docs section 215): its probability [p], its learned center ([Rates.centre]),
     * the function [base] otherwise; the code that takes the touch, [TapField.KEEP] when the key keeps it. The function with the key is kept for the last inputs (the
     * key-target view asks for every pixel).
     */
    private fun asKey(base: TapField, cell: dev.vibeboard.engine.decode.Key, r: Rates, k: Kind, p: Double, x: Int, y: Int, why: IntArray?): Int {
        val c = r.centre(k); val ox = c[0] * cell.w; val oy = c[1] * cell.h
        val last = asKeyLast
        val f = if (last != null && last.base === base && last.code == cell.code && last.p == p && last.ox == ox && last.oy == oy) last.field
                else base.withKey(cell.code, p, ox, oy, cell).also { asKeyLast = AsKey(base, cell.code, p, ox, oy, it) }
        val d = f.decide(x.toDouble(), y.toDouble(), cell.code, why)
        return if (d == cell.code) TapField.KEEP else d
    }

    /**
     * [decide] with the function [f] (a web-address field: the no-context function with a flat prior, [KeyPriors.urlFnField]); the share is the word start's, which is what the flat
     * prior stands for. Nothing is counted there: an address field is not collected from.
     */
    fun decideWith(f: TapField, keyboard: Keyboard, x: Int, y: Int, stock: Key, why: IntArray? = null): Int {
        if (!plays(keyboard, stock)) return TapField.KEEP
        val cell = cellOf(keyboard, stock) ?: return TapField.KEEP
        val k = kindOf(stock.code)!!
        val r = rates
        if (k == Kind.EMOJI) return asKey(f, cell, r, k, r.share(k, true), x, y, why)
        return f.decideFunction(x.toDouble(), y.toDouble(), cell, r.share(k, true), r.bias(k), why, null, r.biasUp(k), r.aim(k), r.inset(k))
    }

    /** what the no-prior picture of a web-address field depends on besides its function: the function keys' choice and numbers (null elsewhere, or with the option off) */
    @JvmStatic fun urlToken(): Any? = if (on && KeyPriors.urlField) "${System.identityHashCode(rates)}|$narrow" else null

    // ---- what became of a press (main thread)

    /** the first decision of a touch with the snapshot [s]: [out] the key it got, [stock] the printed one */
    fun noteDown(s: KeyPriors.Snapshot, keyboard: Keyboard, x: Int, y: Int, stock: Key, out: Key, acro: Boolean = false) {
        val shadow = !on
        if ((shadow && !shadowWanted) || !VbCollect.collectingTaps()) return
        val start = s.prior.touches == 0
        VbCollect.countOnly((if (shadow) SHADOW_PREFIX else PREFIX) + ALL + "." + bin(start))
        VbCollect.countOnly((if (shadow) SHADOW_PREFIX else PREFIX) + allName(Kind.EMOJI, start))   // the emoji key's own, begun with its counters (section 216)
        // the model's chance of an emoji where a press began a word: its mean is the emoji key's normalizer (the same presses as the share's)
        if (start && !s.emojiP.isNaN() && s.emojiP >= 0.0) {
            val pre = if (shadow) SHADOW_PREFIX else PREFIX
            VbCollect.countOnly(pre + Kind.EMOJI.id + "." + EMOJI_N)
            VbCollect.countOnly(pre + Kind.EMOJI.id + "." + EMOJI_SUM, Math.round(s.emojiP.coerceAtLeast(0.0).pow(FunctionKeys.EMOJI_POWER) * FunctionKeys.EMOJI_SCALE))
        }
        val k = kindOf(stock.code)
        if (k == null || !inSet(k) || cellOf(keyboard, stock) == null) return
        val odds = DoubleArray(2)
        val would = decide(s, keyboard, x, y, stock, null, odds, acro, force = shadow)   // with the setting off: what it WOULD decide (KEEP: the press stays on the function key either way)
        val near = HashSet<Int>()
        for (c in s.field(KeyPriors.mode).codes) if (!dev.vibeboard.collect.Keys.isDigit(c) && PriorRule.near(s.geometry, c, x.toDouble(), y.toDouble(), KeyPriors.REACH)) near.add(c)
        val cell = cellOf(keyboard, stock)!!
        val top = cell.cy - cell.h / 2
        // the keys above it that the decision lets take its top (adjacent, center above its top edge): a slip toward one of them teaches the correction they get
        val above = near.filterTo(HashSet()) { c -> s.geometry.keys.any { it.code == c && it.cy < top && TapField.adjacent(cell, it, s.geometry.pitch) } }
        val dy = if (cell.h > 0) ((y - cell.cy) / cell.h).coerceIn(-0.5, 0.5) else Double.NaN
        val dx = if (cell.w > 0) ((x - cell.cx) / cell.w).coerceIn(-0.5, 0.5) else Double.NaN
        // the side of the key each key within reach lies on: a press toward it tells about that edge
        val sides = HashMap<Int, FunctionKeys.Side>()
        for (g in s.geometry.keys) if (g.code in near) sides[g.code] = FunctionKeys.side(cell, g)
        watch.down(FnWatch.Press(k, start, 1.0 / (1.0 + exp(-odds[0])), near, if (out === stock) FnWatch.NONE else VbTouch.mapKey(out.code),
            would = if (shadow && would != TapField.KEEP) would else FnWatch.NONE, prefix = if (shadow) SHADOW_PREFIX else PREFIX,
            expectedUp = if (odds[1] == Double.NEGATIVE_INFINITY) 0.0 else 1.0 / (1.0 + exp(-odds[1])), above = above, dy = dy, dx = dx, sides = sides))
    }

    /** a code is about to be handled ([before]: the code point before the cursor, read only for a Backspace that is being watched) */
    @JvmStatic fun onCode(code: Int, repeat: Boolean, before: () -> Int) { if (on || shadowWanted) try { if (VbCollect.collectingTaps()) watch.code(code, repeat, before) else watch.drop() } catch (_: Throwable) { watch.drop() } }
    /** a text was put in (an emoji, a paste, a key with a text) */
    @JvmStatic fun onText() { if (on || shadowWanted) try { if (VbCollect.collectingTaps()) watch.text() else watch.drop() } catch (_: Throwable) { watch.drop() } }
    /** the code (or, with [FnWatch.NONE], the text) of [onCode] or [onText] was handled: [length] characters were put in, [cursor] reads where the cursor is now (negative: not known) */
    @JvmStatic fun handled(code: Int, length: Int, cursor: () -> Int) { if (on || shadowWanted) try { watch.after(code, length, cursor) } catch (_: Throwable) { watch.drop() } }
    /** a swipe, a pick, a moved cursor, the end of a field: what follows says nothing about the press */
    @JvmStatic fun forget() { try { watch.clear() } catch (_: Throwable) { watch.drop() } }
    /** everything collected was erased: nothing waiting is counted any more (main thread) */
    @JvmStatic fun erased() = watch.drop()

    /** tests */
    fun resetForTest() { on = DEFAULT; shadowWanted = false; narrow = false; rates = Rates.of(emptyMap()); cells = null; watch.drop() }
}

/**
 * Reads from the keys that follow whether a press in a function key's cell was meant (main thread, memory only; nothing but the outcome is counted). A press
 * is a slip only when it was undone at once and the next key is one whose cell is within a key of the touch:
 *  - Emoji, 123, the language key: switched back without using what it opened, then such a key;
 *  - Shift: pressed again (not the double tap of caps lock), then such a key;
 *  - Backspace: the deleted character typed again, then such a key;
 *  - Enter: Backspace, then such a key.
 * Used as it is made for (a symbol, an emoji, a capital, another deletion), it was meant; but emoji typed at the pace of typing
 * (each within [QUICK_MS]) that are all deleted again before anything else is typed make the press of the emoji key a slip, whatever the next key is ([after]). Anything else (a cursor move, a swipe, half a minute, the end of
 * the field) is unknown and counted as that. A touch that went to another key ([Press.taken]) was a slip if its character stays, and meant if it is deleted
 * at once and the function key pressed.
 */
class FnWatch(private val count: (String, Long) -> Unit, private val now: () -> Long, private val doubleTapMs: () -> Long, private val onOutcome: ((Press, String) -> Unit)? = null) {
    /** [expected]: the slip's probability without the learned correction; [near]: the mapped codes of the keys within reach of the touch; [taken]: the key it went to, or [NONE] */
    class Press(val kind: Kind, val start: Boolean, val expected: Double, val near: Set<Int>, val taken: Int, val would: Int = NONE,
                /** the counter prefix in force when the press STARTED (the setting may change before its outcome is known); "" in tests */ val prefix: String = "",
                /** the slip's probability toward a key above (without the correction); [above]: the mapped codes of the keys of [near] in the row above the key */
                val expectedUp: Double = 0.0, val above: Set<Int> = emptySet(),
                /** where the touch was, as a fraction of the cell's height below its center (above: negative); NaN: not known */ val dy: Double = Double.NaN,
                /** as [dy], across: right of the center positive */ val dx: Double = Double.NaN,
                /** the side of the key's cell each key of [near] lies on */ val sides: Map<Int, FunctionKeys.Side> = emptyMap()) {
        internal var deleted = NONE
        /** the key that followed the undone press (a slip's aim) */
        internal var toward = NONE
        internal var at = 0L
        /** 0: its own code is still to come; 1: it came; 2: it was undone, the next key decides */
        internal var step = 0
        /** the emoji key: an emoji was typed; the panel was left since; where the first emoji began (-1: not known); a Backspace deleted back to there */
        internal var used = false
        internal var shut = false
        internal var from = -1
        internal var gone = false
    }

    /** the press whose code is still to come, and the one that is waiting for its outcome */
    private var fresh: Press? = null
    private var open: Press? = null

    fun down(p: Press) { p.at = now(); fresh = p }

    /** what is waiting is unknown */
    fun clear() { fresh = null; settle(open?.takeIf { it.used }?.let { usedAs(it) } ?: UNKNOWN) }
    /** what is waiting is not counted at all */
    fun drop() { fresh = null; open = null }

    fun text() {
        fresh = null
        val o = open ?: return
        if (o.kind == Kind.EMOJI && o.taken == NONE && o.step == 1 && !o.shut) { entered(o); return }
        if (o.used) { settle(usedAs(o)); return }
        settle(if (o.taken != NONE) KEPT else if (o.kind == Kind.SHIFT || o.kind == Kind.BACKSPACE || o.kind == Kind.ENTER || o.step == 1) MEANT else UNKNOWN)
    }

    /**
     * an emoji of the panel the press opened (or its space bar, among them). At the pace of typing (each within [QUICK_MS] of what came before it, the first of the emoji
     * key) it may be a letter's tap that landed there: the press is decided when it is known whether the emoji stay. Slower, the emoji was looked for: meant.
     */
    private fun entered(o: Press) { if (now() - o.at > QUICK_MS) { settle(MEANT); return }; o.used = true; o.gone = false; o.at = now() }

    /** what a press of the emoji key was whose emoji were typed: a slip if they are all deleted, else meant */
    private fun usedAs(o: Press) = if (o.gone) SLIPPED else MEANT

    /** the code (or, with [NONE], the text) was handled: it put in [length] characters, and the cursor is at [cursor] now (negative: not known) */
    fun after(code: Int, length: Int, cursor: () -> Int) {
        val o = open?.takeIf { it.used } ?: return
        if (FnKeys.kindOf(code) == Kind.BACKSPACE) { if (o.from >= 0) { val c = cursor(); if (c in 0..o.from) o.gone = true } }
        else if (o.from < 0 && length > 0) { val c = cursor(); if (c >= length) o.from = c - length }
    }

    fun code(code: Int, repeat: Boolean, before: () -> Int) {
        val f = fresh?.takeIf { it.step == 0 }
        fresh = null
        val own = f != null && (if (f.taken != NONE) mapped(code) == f.taken else FnKeys.kindOf(code) == f.kind)
        val o = open
        if (o != null) {
            if (own && f!!.kind == Kind.EMOJI) o.shut = true   // a press on the letters' emoji key: the panel was left
            if (now() - o.at > MAX_MS) settle(if (o.used) usedAs(o) else UNKNOWN) else next(o, code, repeat)
            // the press is part of undoing the one before: it was meant, whatever follows it
            if (open != null && own && f!!.taken == NONE) { outcome(f, MEANT); return }
        }
        if (own) {
            f!!.step = 1; f.at = now()
            if (f.taken == NONE && f.kind == Kind.BACKSPACE) f.deleted = before()
            if (open == null) open = f
        }
    }

    private fun next(o: Press, code: Int, repeat: Boolean) {
        val k = FnKeys.kindOf(code)
        if (o.taken != NONE) {
            if (o.step == 1) { if (k == Kind.BACKSPACE) o.step = 2 else settle(KEPT) }
            else settle(if (k == o.kind) BACK else TAKEN_LOST)
            return
        }
        if (o.step == 2) {
            if (o.kind == Kind.LANGUAGE && k == Kind.LANGUAGE) return   // on to the next language
            o.toward = mapped(code)
            settle(if (o.toward in o.near) SLIPPED else UNKNOWN)
            return
        }
        val back = code == KeyCode.ALPHA || k == Kind.SYMBOLS
        if (o.used) {
            when {
                k == Kind.BACKSPACE -> o.at = now()
                !o.shut && (back || k == Kind.EMOJI) -> { o.shut = true; o.at = now() }
                !o.shut && code >= 0x80 -> entered(o)
                !o.shut && !o.gone && code == Constants.CODE_SPACE -> entered(o)   // the panel's space bar, among the emoji
                o.gone && k == Kind.EMOJI -> settle(UNKNOWN)   // back for another emoji
                else -> { o.toward = mapped(code); settle(usedAs(o)) }
            }
            return
        }
        when (o.kind) {
            Kind.EMOJI -> if (back || k == Kind.EMOJI) o.step = 2 else if (code >= 0x80) entered(o) else settle(if (code > 0 && code != Constants.CODE_SPACE && code != Constants.CODE_ENTER) MEANT else UNKNOWN)
            Kind.SYMBOLS -> if (back) o.step = 2 else settle(if (code > 0) MEANT else UNKNOWN)
            Kind.LANGUAGE -> if (k == Kind.LANGUAGE) o.step = 2 else settle(if (code > 0) MEANT else UNKNOWN)
            Kind.SHIFT -> when {
                k == Kind.SHIFT -> if (now() - o.at <= doubleTapMs()) settle(MEANT) else o.step = 2
                // inside a word a capital of a key beside the touch may be the second try at that letter
                code > 0 -> settle(if (!o.start && mapped(code) in o.near) UNKNOWN else MEANT)
                else -> settle(UNKNOWN)
            }
            Kind.BACKSPACE -> when {
                repeat || k == Kind.BACKSPACE -> settle(MEANT)
                o.deleted > 0 && code == o.deleted -> o.step = 2
                else -> settle(if (code > 0) MEANT else UNKNOWN)
            }
            Kind.ENTER -> if (k == Kind.BACKSPACE && !repeat) o.step = 2 else settle(if (code > 0) MEANT else UNKNOWN)
        }
    }

    private fun mapped(code: Int) = VbTouch.mapKey(code)

    private fun settle(what: String) { val o = open ?: return; open = null; outcome(o, if (what == UNKNOWN && o.taken != NONE) TAKEN_LOST else what) }

    private fun outcome(p: Press, what: String) {
        try { onOutcome?.invoke(p, what) } catch (_: Throwable) {}
        count("${p.prefix}${FnKeys.counterId(p.kind)}.${FnKeys.bin(p.start)}.$what", 1)
        if (what != UNKNOWN && what != TAKEN_LOST) {
            Math.round(p.expected * 1000).let { if (it > 0) count("${p.prefix}${FnKeys.counterId(p.kind)}.${FnKeys.EXPECTED}", it) }
            Math.round(p.expectedUp * 1000).let { if (it > 0) count("${p.prefix}${FnKeys.counterId(p.kind)}.${FnKeys.EXPECTED_UP}", it) }
        }
        // a slip toward the row above (or a touch taken by a key there that stayed): what lets that row take the key's top ([FnKeys.Rates.biasUp])
        if ((what == SLIPPED && p.toward in p.above) || (what == KEPT && p.taken in p.above)) count("${p.prefix}${FnKeys.counterId(p.kind)}.${FnKeys.UP}", 1)
        // where on the key the presses toward a neighbor and the meant ones land, by band along each edge ([FnKeys.Rates.inset])
        if (!p.dx.isNaN() && !p.dy.isNaN()) {
            val to = if (what == SLIPPED) p.toward else if (what == KEPT) p.taken else NONE
            if (to != NONE) p.sides[to]?.let { sd -> FunctionKeys.band(FunctionKeys.depth(sd, p.dx, p.dy)).let { b -> if (b >= 0) count(p.prefix + FnKeys.edgeName(p.kind, sd, b, FnKeys.EDGE_SLIP), 1) } }
            if (what == MEANT || what == BACK) for (sd in FunctionKeys.Side.entries) FunctionKeys.band(FunctionKeys.depth(sd, p.dx, p.dy)).let { b -> if (b >= 0) count(p.prefix + FnKeys.edgeName(p.kind, sd, b, FnKeys.EDGE_MEANT), 1) }
        }
        // where the presses meant for the key land ([FnKeys.Rates.aim])
        if ((what == MEANT || what == BACK) && !p.dy.isNaN()) {
            count("${p.prefix}${FnKeys.counterId(p.kind)}.${FnKeys.AIM_N}", 1)
            val milli = Math.round(p.dy * 1000)
            if (milli > 0) count("${p.prefix}${FnKeys.counterId(p.kind)}.${FnKeys.AIM_DOWN}", milli) else if (milli < 0) count("${p.prefix}${FnKeys.counterId(p.kind)}.${FnKeys.AIM_UP}", -milli)
            if (!p.dx.isNaN()) { val mx = Math.round(p.dx * 1000); if (mx > 0) count("${p.prefix}${FnKeys.counterId(p.kind)}.${FnKeys.AIM_RIGHT}", mx) else if (mx < 0) count("${p.prefix}${FnKeys.counterId(p.kind)}.${FnKeys.AIM_LEFT}", -mx) }
        }
    }

    companion object {
        const val NONE = Int.MIN_VALUE
        /** a press whose outcome is not known after this time is unknown */
        const val MAX_MS = 30_000L
        /** the longest gap between the emoji key and the first emoji, and between one emoji and the next, of an accident (a chosen limit, not a measured one) */
        const val QUICK_MS = 400L
        private const val MEANT = FnKeys.INTENDED
        private const val SLIPPED = FnKeys.SLIP
        private const val UNKNOWN = FnKeys.UNKNOWN
        private const val KEPT = FnKeys.TAKEN_KEPT
        private const val BACK = FnKeys.TAKEN_BACK
        private const val TAKEN_LOST = FnKeys.TAKEN_UNKNOWN
    }
}
