// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.vibeboard.collect.Counter
import dev.vibeboard.collect.VbTouch
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyDetector
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.MainKeyboardView
import helium314.keyboard.latin.common.Constants
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

/** The choices of "Long-press symbols use" (stored as [pref]). */
enum class SymbolKeys(val pref: String) {
    /** the key the tap decision gave, as the keys move now (today's behavior) */
    MOVING("moving"),
    /** the key of the learned key positions of the posture in effect, without the language-model term */
    LEARNED("learned"),
    /** the printed cell */
    PRINTED("printed");
    companion object { @JvmStatic fun of(p: String?): SymbolKeys = entries.firstOrNull { it.pref == p } ?: MOVING }
}

/**
 * "Long-press symbols use" (Typing accuracy): which key a long press takes its symbol (popup) from. A tap is decided exactly as before; only when a press becomes
 * a long press the key is chosen from the touch-DOWN point by the rule: [SymbolKeys.MOVING] (default): the tap's key; [SymbolKeys.LEARNED]: the decision function
 * with the context term zero (the learned centers of the posture in effect and the touch term in effect: [KeyPriors.zeroFor]); [SymbolKeys.PRINTED]: the printed cell.
 * The hint symbols are drawn where the long press will find them (a fixed place per key under LEARNED: a little up and to the right of the middle of the key's
 * context-free region; the printed place under PRINTED), and while a long press lasts the moved letters and the key shapes show that rule's regions.
 * Only on the main alphabet keyboard, with key targets on, in a field where the key-target machinery runs; everywhere else the choice is [SymbolKeys.MOVING].
 */
object SymbolPos {
    const val PREF = "vb_symbol_keys"
    const val DEFAULT = "moving"

    /** the stored choice */
    @Volatile @JvmField var choice = SymbolKeys.of(DEFAULT)

    fun load(p: SharedPreferences) { choice = SymbolKeys.of(p.getString(PREF, DEFAULT)); changed() }

    /** the choice in effect now: the stored one with key targets on in a field where the machinery runs, else [SymbolKeys.MOVING] */
    @JvmStatic fun effective(): SymbolKeys = if (choice != SymbolKeys.MOVING && KeyPriors.wanted() && !KeyPriors.oldRule) choice else SymbolKeys.MOVING

    /** whether the hint symbols follow the letters (the setting "Hint symbols follow the letters" applies only to [SymbolKeys.MOVING]) */
    @JvmStatic fun hintsMayFollow(): Boolean = effective() == SymbolKeys.MOVING

    // ---- the decision

    /** a key a long press may take its menu from under "learned" and "printed": the swappable keys, the space bar (its picker) and a key that has popups (the same rule for every key, whatever key the tap decision gave) */
    @JvmStatic fun usable(key: Key?): Boolean = key != null && (swappable(key) || key.code == Constants.CODE_SPACE || key.popupKeys != null)

    /** a key whose symbol may be taken over by, or from, another: the letters, digits, comma and period (the keys the key targets decide between) */
    @JvmStatic fun swappable(key: Key?): Boolean {
        if (key == null) return false
        val pc = VbTouch.mapKey(key.code)
        return Character.isLetterOrDigit(pc) || pc == ','.code || pc == '.'.code
    }

    /**
     * What a long press that began with a touch at ([x], [y]) (keyboard coordinates) on tap key [tap] decides: [applied] the key whose symbol it uses (the tap's key for
     * [SymbolKeys.MOVING]), and the keys both rules give, for the counters.
     */
    class Pick(@JvmField val choice: SymbolKeys, @JvmField val applied: Key, @JvmField val learned: Key?, @JvmField val printed: Key?, @JvmField val spaceRedirect: Boolean = false,
               @JvmField val keyRedirect: Boolean = false) {
        /** the long press takes its key from this pick: a choice other than moving, or a long press taken over from a key without a long-press action ([spaceRedirect], [keyRedirect]) */
        fun decides(): Boolean = choice != SymbolKeys.MOVING || spaceRedirect || keyRedirect
    }

    /** whether a popup list would show something: at least one entry with a label, an output text, an icon or a code (a list of empty entries opens no panel) */
    @JvmStatic fun hasShownPopup(specs: Array<helium314.keyboard.keyboard.internal.PopupKeySpec>?): Boolean =
        specs != null && specs.any { !it.mLabel.isNullOrEmpty() || !it.mOutputText.isNullOrEmpty() || !it.mIconName.isNullOrEmpty() || it.mCode > 0 }

    /** whether a long press on [key] does something: it has popup keys, or it is the space bar with its long press set to the picker */
    @JvmStatic fun hasAction(key: Key): Boolean =
        hasShownPopup(key.popupKeys) || (key.code == Constants.CODE_SPACE && try { helium314.keyboard.latin.settings.Settings.getValues().mVbTyping.spaceLongPressPicker } catch (_: Throwable) { false })

    /**
     * The general rule (the user's, after the space bar case): the key of the map in use ([map]: the key at a point) with a long-press action that is closest to ([x], [y]),
     * found by looking at rings of growing radius around the point (the closest point of that map's own regions, up to one and a half key heights), null if there is none.
     * With 24 directions per ring, the first key found on the smallest ring wins.
     */
    @JvmStatic fun nearestWithAction(x: Int, y: Int, width: Int, height: Int, keyHeight: Int, map: (Int, Int) -> Key?): Key? {
        val step = maxOf(2, keyHeight / 16); val max = keyHeight * 3 / 2
        var r = step
        while (r <= max) {
            for (i in 0 until 24) {
                val a = i * Math.PI / 12
                val px = x + Math.round(r * Math.cos(a)).toInt(); val py = y + Math.round(r * Math.sin(a)).toInt()
                if (px < 0 || py < 0 || px >= width || py >= height) continue
                val k = map(px, py)
                if (k != null && hasAction(k)) return k
            }
            r += step
        }
        return null
    }

    /**
     * A long press whose spot the key targets (moving or learned) give to the space bar, on the PRINTED cell of another key, is a long press on that printed key: the space
     * bar's own long press (nothing or the picker) is for the touches inside its own printed cell. [key] is the key the rule gave, [printed] the printed key at the spot.
     */
    @JvmStatic fun spaceRedirects(key: Key, printed: Key?): Boolean = key.code == Constants.CODE_SPACE && printed != null && printed.code != Constants.CODE_SPACE

    /** the key map of the choice [c]: moving = the live tap decision, learned = the context-free decision, printed = the printed cells */
    private fun mapOf(c: SymbolKeys, keyboard: Keyboard, hit: KeyHit?): (Int, Int) -> Key? = when (c) {
        SymbolKeys.LEARNED -> { val zero = KeyPriors.zeroFor(keyboard); val f: (Int, Int) -> Key? = { px, py -> KeyDetector.vbDecideAt(keyboard, hit, null, zero, px, py, null) }; f }
        SymbolKeys.PRINTED -> { val f: (Int, Int) -> Key? = { px, py -> KeyDetector.stockKeyAt(keyboard, px, py) }; f }
        else -> { val snap = KeyPriors.usable(keyboard); val f: (Int, Int) -> Key? = { px, py -> KeyDetector.vbDecideAt(keyboard, hit, snap, px, py, null) }; f }
    }

    /** null: not in play (the choice is moving and no shadow wanted, the keyboard is not the main alphabet keyboard, the tap key cannot change hands) */
    @JvmStatic fun pick(keyboard: Keyboard, hit: KeyHit?, x: Int, y: Int, tap: Key): Pick? = try {
        if (!KeyPriors.wanted() || KeyPriors.oldRule || !KeyPriors.applicable(keyboard)) null
        else {
            val learned = KeyDetector.vbDecideAt(keyboard, hit, null, KeyPriors.zeroFor(keyboard), x, y, null)?.takeIf { usable(it) }
            val printed = KeyDetector.stockKeyAt(keyboard, x, y)?.takeIf { usable(it) }
            val c = effective()
            val byRule = when (c) { SymbolKeys.LEARNED -> learned ?: tap; SymbolKeys.PRINTED -> printed ?: tap; else -> tap }
            val redirect = spaceRedirects(byRule, printed)
            // the general rule: a press that began on a key with a long-press action, whose spot the map in use gives to a key with none, goes to the closest key of that map with one
            val start = KeyDetector.stockKeyAt(keyboard, x, y)
            // the press began on a key with a menu (the key the tap decided, the lit one, or the printed key) and the map in use gave a key without one: the long press goes to the CLOSEST
            // key of THAT map with a menu (the map stays the authority; the tap key only where it happens to be the closest, or where the search finds nothing)
            val near = if (redirect || hasAction(byRule)) null
                else if (start?.code == Constants.CODE_SPACE) null   // inside the space bar's own printed cell nothing changes
                else if (!hasAction(tap) && (start == null || !hasAction(start))) null
                else nearestWithAction(x, y, keyboard.mOccupiedWidth, keyboard.mOccupiedHeight, maxOf(keyboard.mMostCommonKeyHeight, 1), mapOf(c, keyboard, hit))
                    ?: tap.takeIf { hasAction(it) }
            Pick(c, if (redirect) printed!! else near ?: byRule, learned, printed, redirect, near != null)
        }
    } catch (_: Throwable) { null }

    /** one long press was decided: the counters (numbers only): by the choice in effect, and while it is moving, in shadow what each rule would have changed */
    @JvmStatic fun count(p: Pick, tap: Key) {
        if (!swappable(tap) && p.applied === tap && !(p.choice == SymbolKeys.MOVING && (p.learned != null && p.learned !== tap || p.printed != null && p.printed !== tap))) return   // a key outside the swappable ones whose long press this rule left alone: not a long press of this setting
        dev.vibeboard.engine.DiagLog.typed("VbSymbolPos") { "long press: choice=${p.choice.pref} tap=${tap.code.toChar()} applied=${p.applied.code.toChar()} learned=${p.learned?.code?.toChar()} printed=${p.printed?.code?.toChar()} space_redirect=${p.spaceRedirect} key_redirect=${p.keyRedirect}" }   // which keys were pressed: only in a debug build or while the test hook is on
        VbTouch.counted(Counter.SYMBOL_LP_TOTAL + p.choice.pref)
        if (p.choice == SymbolKeys.MOVING) {
            if (p.learned != null && p.learned !== tap) VbTouch.counted(Counter.SYMBOL_LP_SHADOW + "learned")
            if (p.printed != null && p.printed !== tap) VbTouch.counted(Counter.SYMBOL_LP_SHADOW + "printed")
        } else if (p.applied !== tap) VbTouch.counted(Counter.SYMBOL_LP_DIFFERS + p.choice.pref)
    }

    // ---- the drawing: the fixed hint places under LEARNED (the centroid offsets of the context-free regions, cached)

    /** per mapped key code, the offset (px) from its printed cell's centroid to the centroid of its context-free region, for one keyboard and one zero function */
    class Statics(val keyboard: Keyboard, val field: dev.vibeboard.engine.decode.TapField?, val cx: Int, val cy: Int, val offsets: HashMap<Int, FloatArray>)
    @Volatile private var statics: Statics? = null
    private var viewRef: WeakReference<MainKeyboardView>? = null
    private var lastCheck = 0L
    private var computing = false
    private var lastEffective = SymbolKeys.MOVING
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val executor by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "vb-symbol-hints").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }

    /** the cached context-free offsets of [keyboard] (any thread); null if none were made for it yet */
    @JvmStatic fun staticOffsets(keyboard: Keyboard): HashMap<Int, FloatArray>? = statics?.let { if (it.keyboard === keyboard) it.offsets else null }

    /**
     * From the keyboard view's onDraw, for the hint symbol of [key] (main thread): how far (px) to draw it from its printed place, or null (printed place). Under
     * LEARNED a fixed place per key, kept inside the key by [KeyLabels.followDelta]; never moves with the context.
     */
    @JvmStatic fun hintDelta(view: MainKeyboardView, key: Key, w: Float, h: Float, hw: Float, hh: Float, slack: Float): FloatArray? {
        if (effective() != SymbolKeys.LEARNED) return null
        val kb = view.keyboard ?: return null
        if (viewRef?.get() !== view) viewRef = WeakReference(view)
        val st = statics
        val now = SystemClock.uptimeMillis()
        if (st == null || st.keyboard !== kb || (now - lastCheck > 300 && KeyPriors.zeroFor(kb) !== st.field)) { lastCheck = now; refresh(view, kb) }
        if (st == null || st.keyboard !== kb) return null
        val c = st.offsets[VbTouch.mapKey(key.code)] ?: return null
        return KeyLabels.followDelta(c[0], c[1], w, h, hw, hh, slack)
    }

    /** makes the offsets again if the function or the keyboard changed (main thread); the keyboard is drawn again when they are there */
    private fun refresh(view: MainKeyboardView, kb: Keyboard) {
        if (computing) return
        val field = KeyPriors.zeroFor(kb)
        val old = statics
        if (old != null && old.keyboard === kb && old.field === field) return
        val cx = view.keyDetectorCorrectionX(); val cy = view.keyDetectorCorrectionY()
        computing = true
        executor.execute {
            val res = try { if (field == null) HashMap() else KeyLabels.centroids(kb, field, cx, cy) } catch (_: Throwable) { null }
            main.post {
                computing = false
                if (res != null) {
                    statics = Statics(kb, field, cx, cy, res)
                    view.invalidateAllKeys()
                    if (hold != null) { KeyLabels.holdChanged(); KeyViz.holdChanged() }
                }
            }
        }
    }

    /** a state, the learned centers, the posture or the settings changed (any thread): drawn again if the choice in effect changed, the offsets made again if due */
    @JvmStatic fun changed() {
        try { main.post {
            val v = viewRef?.get()
            val e = effective()
            if (v != null && e != lastEffective) { lastEffective = e; v.invalidateAllKeys() }
            val kb = v?.keyboard
            if (v != null && kb != null && e == SymbolKeys.LEARNED) refresh(v, kb)
        } } catch (_: Throwable) {}
    }

    // ---- while a long press lasts: what is drawn is the rule's picture

    /** the rule of the long press that is going on (null: none; main thread to write) */
    @Volatile @JvmField var hold: SymbolKeys? = null
    /** when the picture of the long press was asked for (uptime ms), for the timing lines of the debug log */
    @Volatile @JvmField var holdAt = 0L

    /** a press became a long press under [c] ([SymbolKeys.LEARNED] or [SymbolKeys.PRINTED]; main thread): the letters and the key shapes show that rule's regions at once */
    @JvmStatic fun holdStart(c: SymbolKeys) {
        if (c == SymbolKeys.MOVING || hold == c) return
        hold = c; holdAt = SystemClock.uptimeMillis()
        try { KeyLabels.holdChanged(); KeyViz.holdChanged() } catch (_: Throwable) {}
    }

    /** the long press ended (finger up or canceled; main thread): back to the moving picture */
    @JvmStatic fun holdEnd() {
        if (hold == null) return
        hold = null
        try { KeyLabels.holdChanged(); KeyViz.holdChanged() } catch (_: Throwable) {}
    }

    /** tests */
    fun resetForTest() { choice = SymbolKeys.MOVING; statics = null; viewRef = null; hold = null; computing = false; lastEffective = SymbolKeys.MOVING; lastCheck = 0L }
    fun setStaticsForTest(s: Statics?) { statics = s }
}
