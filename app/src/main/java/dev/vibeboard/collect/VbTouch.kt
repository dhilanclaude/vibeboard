// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.content.Context
import android.content.res.Configuration
import android.view.MotionEvent
import android.view.View
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.PopupKeysKeyboard
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.settings.isFloatingKeyboardEnabled
import java.lang.ref.WeakReference

/**
 * Turns pointer events of the main keyboard into [Tap]s. Hooks: [onKeyboardSet] (MainKeyboardView.setKeyboard), [down]
 * and [downKey] (PointerTracker, on a finger going down), [keyUp] (PointerTracker.detectAndSendKey, when a key press is
 * about to be sent), and [offered] for events that are counted only.
 *
 * Coordinates are the touch event's raw float x/y of the finger going down, minus the view's padding: the frame the key
 * geometry is in, before the key detector's vertical correction. A key press is a tap only if the finger went down on
 * the key that is finally pressed (no sliding), on an alphabet keyboard that is not a popup panel.
 */
object VbTouch {
    private class Slot {
        var valid = false
        /** the personal hit regions decided this touch (the stock key is known) and whether their key differs from the stock one */
        var engineActive = false
        var engineDiffers = false
        var x = 0f; var y = 0f
        var major = 0f; var minor = 0f; var orientation = 0f; var pressure = 0f
        var downMs = 0L
        var downCode = Int.MIN_VALUE
        /** what the key prior did for this touch (KeyPriors.takeDownState) */
        var priorState = 0
        /** the stock key under the touch and the static rule's key where the prior changed it (Tap.stockCode, Tap.staticCode) */
        var stockCode = Tap.NO_CODE
        var fromFunction = false
        var staticCode = Tap.NO_CODE
        /** the key prior snapshot of the touch (Tap.priorSnap) */
        var priorSnap: Any? = null
        /** the rest of what the key prior did (KeyPriors.takeDownInfo, packed) */
        var priorInfo = 0
        /** "Trust taps more in acronyms" (KeyPriors.takeDownAcro, takeDownAcroAlt; Tap.acroInfo, Tap.acroAlt) */
        var acroInfo = 0
        var acroAlt = Tap.NO_CODE
        /** the model's word-end odds at the decision with the comma and period switch off (KeyPriors.takeDownEnd; Tap.punctEnd) */
        var punctEnd: DoubleArray? = null
    }

    private const val MAX_POINTERS = 16
    private val slots = Array(MAX_POINTERS) { Slot() }
    private var padLeft = 0
    private var padTop = 0
    /** the keyboard view's padding (left, top): touch coordinates minus it are keyboard coordinates */
    @JvmStatic fun viewPadding() = intArrayOf(padLeft, padTop)
    private var appContext: Context? = null
    private var viewRef: WeakReference<View>? = null
    private class Cached(val keyboard: Keyboard?, val geometry: KeyGeometry?)
    /** one holder read once: the render thread and the main thread both ask, and a keyboard must never be paired with the geometry of another */
    @Volatile private var cached = Cached(null, null)

    @JvmStatic fun onKeyboardSet(view: View) {
        try {
            padLeft = view.paddingLeft; padTop = view.paddingTop
            viewRef = WeakReference(view)
            dev.vibeboard.research.ResearchHook.onKeyboard(view)
            appContext = view.context.applicationContext
            cached = Cached(null, null)
            (view as? helium314.keyboard.keyboard.KeyboardView)?.keyboard?.let { dev.vibeboard.engine.HitEngine.keyboardShown(it); dev.vibeboard.shadow.DecoderShadow.keyboardShown(it) }
        } catch (_: Throwable) {}
    }

    /** A finger went down (ACTION_DOWN / ACTION_POINTER_DOWN) at [index] of [me]. */
    @JvmStatic fun down(pointerId: Int, me: MotionEvent, index: Int) {
        if (pointerId !in 0 until MAX_POINTERS) return
        val s = slots[pointerId]
        s.valid = false; s.engineActive = false
        try {
            // also in private fields: the tap is followed in memory for the machinery; the collector keeps nothing there. Also while the user records
            // a posture calibration round in the keyboard's own app (VbPosture; nothing else is looked at there)
            if (!VbCollect.tapsWanted() && !VbCollect.calibratingHere()) return
            s.x = me.getX(index) - padLeft; s.y = me.getY(index) - padTop
            s.major = me.getTouchMajor(index); s.minor = me.getTouchMinor(index)
            s.orientation = me.getOrientation(index); s.pressure = me.getPressure(index)
            s.downMs = me.eventTime
            s.downCode = Int.MIN_VALUE
            s.valid = true
        } catch (_: Throwable) { s.valid = false }
    }

    /** The key the finger went down on has been determined (null: none). */
    /** [stockKey] is what the stock hit detection would have chosen at the touch point, null if the personal hit regions are not in use. */
    @JvmStatic fun downKey(pointerId: Int, key: Key?, stockKey: Key?) {
        val prior = try { dev.vibeboard.engine.KeyPriors.takeDownState() } catch (_: Throwable) { 0 }
        val static = try { dev.vibeboard.engine.KeyPriors.takeDownStatic() } catch (_: Throwable) { Tap.NO_CODE }
        val snap = try { dev.vibeboard.engine.KeyPriors.takeDownSnapshot() } catch (_: Throwable) { null }
        val info = try { dev.vibeboard.engine.KeyPriors.takeDownInfo() } catch (_: Throwable) { 0 }
        val acro = try { dev.vibeboard.engine.KeyPriors.takeDownAcro() } catch (_: Throwable) { 0 }
        val acroAlt = try { dev.vibeboard.engine.KeyPriors.takeDownAcroAlt() } catch (_: Throwable) { Tap.NO_CODE }
        val end = try { dev.vibeboard.engine.KeyPriors.takeDownEnd() } catch (_: Throwable) { null }
        if (pointerId !in 0 until MAX_POINTERS) return
        try {
            val s = slots[pointerId]
            if (!s.valid) return
            if (key == null) s.valid = false else s.downCode = key.code
            s.priorState = prior
            s.priorSnap = snap
            s.priorInfo = info
            s.acroInfo = acro; s.acroAlt = acroAlt; s.punctEnd = end
            // the key this finger will most likely type is known now: the prior of the state after it is prepared ahead (KeyPriors.touchDown)
            if (key != null) try { dev.vibeboard.engine.KeyPriors.touchDown(pointerId, key.code, s.x, s.y, s.downMs) } catch (_: Throwable) {}
            // and the model's letter table of the word after Space or a mark (docs section 82)
            if (key != null) try { dev.vibeboard.predict.VbPredict.specAtDown(key.code) } catch (_: Throwable) {}
            s.staticCode = if (prior == dev.vibeboard.engine.KeyPriors.READY_CHANGED && static != Tap.NO_CODE) mapKey(static) else Tap.NO_CODE
            s.stockCode = (stockKey ?: key)?.let { mapKey(it.code) } ?: Tap.NO_CODE
            s.fromFunction = key != null && stockKey != null && stockKey !== key && dev.vibeboard.engine.FnKeys.kindOf(stockKey.code) != null
            s.engineActive = key != null && stockKey != null
            s.engineDiffers = s.engineActive && stockKey!!.code != key!!.code
        } catch (_: Throwable) {}
    }

    /**
     * A key press is about to be sent to the input logic. Creates the tap if the press qualifies and hands it to the
     * collector; counts presses outside the alphabet layout.
     */
    @JvmStatic fun keyUp(pointerId: Int, key: Key, upMs: Long, keyboard: Keyboard?) {
        try { dev.vibeboard.engine.KeyViz.keyPressed() } catch (_: Throwable) {}   // a key press on a keyboard that counts as between fields: the field is open
        try { dev.vibeboard.engine.KeyPriors.touchUp(pointerId) } catch (_: Throwable) {}
        if (pointerId !in 0 until MAX_POINTERS || keyboard == null) return
        val s = slots[pointerId]
        try {
            if (!s.valid) return
            s.valid = false
            val calibrating = !VbCollect.seeingTaps() && VbCollect.calibratingHere()
            if (!VbCollect.tapsWanted() && !calibrating) return // (tapsWanted: also a field whose "learn key positions here" switch is on, with no composing word: only aggregates are kept there, [Collector.learnsTaps]) // also in private fields: the tap is followed in memory for the machinery; the collector keeps nothing there
            if (calibrating) {   // a posture calibration round on the data screen: only its own numbers, nothing else
                if (keyboard is PopupKeysKeyboard || !keyboard.mId.element.isAlphabet || s.downCode != key.code) return
                val g = geometryFor(keyboard) ?: return
                val t = Tap(mapKey(key.code), s.x, s.y, s.downMs, g, pointerId, s.major, s.minor, s.orientation, s.pressure)
                t.upMs = upMs
                VbPosture.calibrationTap(t)
                return
            }
            if (keyboard is PopupKeysKeyboard || !keyboard.mId.element.isAlphabet) {
                VbCollect.countOnly(Counter.OFF_LAYOUT_TAPS)
                return
            }
            if (s.downCode != key.code) return // slid to another key
            val geometry = geometryFor(keyboard) ?: return
            dev.vibeboard.engine.DiagLog.d("VbTouch", "tap: standard=${standardGeometry(keyboard)} landscape=${landscapeNow(keyboard)} keyboard=${keyboard.mOccupiedWidth}x${keyboard.mOccupiedHeight}")
            if (!standardGeometry(keyboard)) { VbCollect.countOnly("touch.nonstandard_geometry"); return }   // landscape, one-handed, split, floating: nothing is learned from the touch (numbers only)
            val tap = Tap(mapKey(key.code), s.x, s.y, s.downMs, geometry, pointerId, s.major, s.minor, s.orientation, s.pressure)
            tap.upMs = upMs
            tap.assistive = exploring()
            tap.priorState = s.priorState
            dev.vibeboard.engine.KeyPriors.unpackInfo(s.priorInfo, tap)
            tap.fromFunction = s.fromFunction
            tap.acroInfo = s.acroInfo; tap.acroAlt = s.acroAlt
            tap.stockCode = s.stockCode; tap.staticCode = s.staticCode; tap.priorSnap = s.priorSnap; tap.punctEnd = s.punctEnd
            VbCollect.rememberForOverlay(s.x, s.y)
            if (VbCollect.overlayEnabled()) viewRef?.get()?.postInvalidate()
            if (s.engineActive && s.engineDiffers && tap.code == Keys.SPACE) {
                tap.engineGained = true // only the bar's movable top edge can turn a letter press into Space
                if (!s.fromFunction) VbCollect.countOnly(Counter.ENGINE_SPACE_GAINED)
            }
            if (s.engineActive) {
                val row = geometry.rowOf(tap.code)
                if (row >= 0) {
                    VbCollect.countOnly(Counter.engineTaps(row))
                    if (s.engineDiffers) VbCollect.countOnly(Counter.engineDiffers(row))
                }
            }
            VbCollect.onTap(tap)
        } catch (_: Throwable) {}
    }

    /** whether touch exploration (TalkBack) is on: its taps arrive centered on the key. Tests replace it. */
    @Volatile internal var exploringProbe: () -> Boolean = { helium314.keyboard.accessibility.AccessibilityUtils.instance.isTouchExplorationEnabled }
    private fun exploring(): Boolean = try { exploringProbe() } catch (_: Throwable) { false }

    /** Counts events that are not tap records: popup long-press, key repeat, space/backspace swipe. */
    @JvmStatic fun counted(name: String) { try { VbCollect.countOnly(name) } catch (_: Throwable) {} }

    @JvmStatic fun mapKey(code: Int): Int = when {
        code > 0 && Character.isLetter(code) -> Character.toLowerCase(code)
        Keys.isDigit(code) -> code // number-row keys are taps like letters, with the digit as code
        code == ' '.code -> Keys.SPACE
        code == '\''.code -> Keys.APOSTROPHE
        code == ','.code -> Keys.COMMA
        code == '.'.code -> Keys.PERIOD
        code == KeyCode.DELETE -> Keys.BACKSPACE
        code == '\n'.code || code == KeyCode.SHIFT_ENTER -> Keys.ENTER // the same key: on the manually shifted page of a multi-line field the action key sends Shift+Enter
        code == KeyCode.SHIFT -> Keys.SHIFT
        code == KeyCode.SYMBOL_ALPHA -> Keys.SYMBOLS
        else -> Keys.OTHER
    }

    /** the geometry of [kb] without touching the one-keyboard cache of [geometryFor] (any thread) */
    @JvmStatic fun geometryUncached(kb: Keyboard): KeyGeometry? = try { buildGeometry(kb) } catch (_: Throwable) { null }

    /** a keyboard and whether it is the normal one (cached for the last keyboard) */
    private class Std(val keyboard: Keyboard, val ok: Boolean)
    @Volatile private var std: Std? = null
    /** tests: force the answer for every keyboard (null: the real one) */
    @Volatile @JvmField var standardForTest: Boolean? = null

    /**
     * Whether [kb] is the normal keyboard that the learned key positions belong to: portrait, full width, not one-handed, split or floating ([isStandard]). Everything that moves or learns key
     * positions (priors, learned targets, posture, function-key targets, shapes, labels, lit regions, the personal hit regions, the learners) asks this, so every other geometry keeps its printed
     * cells and teaches nothing, and a mode added later is covered by default (its width or its profile differs).
     */
    @JvmStatic fun standardGeometry(kb: Keyboard?): Boolean {
        standardForTest?.let { return it }
        if (kb == null) return false
        // asked afresh every time (every learning write asks again): the orientation is read now, from the keyboard view's own configuration and the keyboard's own shape, never from what was
        // true when the geometry was built or from the application context alone (a stale one called landscape episodes portrait)
        return try {
            val p = geometryFor(kb)?.profile
            if (p == null) true else isStandard(p, kb.mOccupiedWidth, kb.mOccupiedHeight, appContext?.resources?.displayMetrics?.widthPixels ?: 0, landscapeNow(kb))
        } catch (_: Throwable) { true }
    }

    /** whether the keyboard is in landscape now: the view's configuration (fresh), else the application context's, or a keyboard that is more than three times as wide as it is high whatever they say */
    @JvmStatic fun landscapeNow(kb: Keyboard): Boolean = isLandscape(
        try { viewRef?.get()?.resources?.configuration?.orientation } catch (_: Throwable) { null },
        try { appContext?.resources?.configuration?.orientation } catch (_: Throwable) { null }, kb.mOccupiedWidth, kb.mOccupiedHeight, displayShortSide())

    /** the display's shorter side in px: the same in portrait and landscape, so a stale configuration cannot change it (0 when unknown) */
    private fun displayShortSide(): Int = try {
        val m = (viewRef?.get()?.resources ?: appContext?.resources)?.displayMetrics
        if (m == null) 0 else minOf(m.widthPixels, m.heightPixels)
    } catch (_: Throwable) { 0 }

    /**
     * The shape rule (wider than three times its height) backs up a stale configuration, but a portrait keyboard can be that flat too: the height setting goes down to 30 percent, and a
     * tablet's default keyboard is already 2.5 times as wide as high. A portrait keyboard is never wider than the display's shorter side ([shortSide], 0 = unknown), so the shape
     * only says landscape when the keyboard is wider than that.
     */
    @JvmStatic @JvmOverloads fun isLandscape(viewOrientation: Int?, appOrientation: Int?, keyboardWidth: Int, keyboardHeight: Int, shortSide: Int = 0): Boolean =
        (keyboardWidth > 3 * keyboardHeight && (shortSide <= 0 || keyboardWidth > shortSide * 1.05)) || viewOrientation == Configuration.ORIENTATION_LANDSCAPE ||
            (viewOrientation == null && appOrientation == Configuration.ORIENTATION_LANDSCAPE)

    /** the rule: portrait now ([landscapeNow]; [p].landscape too), not one-handed, split or floating, and the keyboard is at least 80 % of the display's width (a narrower one is another mode) */
    @JvmStatic fun isStandard(p: Profile, keyboardWidth: Int, keyboardHeight: Int, displayWidth: Int, landscapeNow: Boolean = isLandscape(null, null, keyboardWidth, keyboardHeight)): Boolean =
        !landscapeNow && !p.landscape && p.oneHanded == 0 && !p.split && !p.floating && (displayWidth <= 0 || keyboardWidth >= displayWidth * 0.8)

    @JvmStatic fun geometryFor(kb: Keyboard): KeyGeometry? {
        val c = cached
        if (kb === c.keyboard) return c.geometry
        val g = buildGeometry(kb)
        cached = Cached(kb, g)
        return g
    }

    private fun median(v: List<Float>): Float = v.sorted().let { it[it.size / 2] }

    /** Cell centers (full cell including the gaps) of every key of the layout, and the profile they belong to. */
    private fun buildGeometry(kb: Keyboard): KeyGeometry? {
        val keys = kb.sortedKeys
        val letters = keys.filter { it.code > 0 && Character.isLetter(it.code) }
        if (letters.size < 10) return null // not a letter layout
        val pitch = median(letters.map { (it.width + it.horizontalGap).toFloat() })
        val rowH = median(letters.map { (it.height + kb.mVerticalGap).toFloat() })
        val centres = HashMap<Int, FloatArray>()
        for (k in keys) {
            val code = mapKey(k.code)
            if (code == Keys.OTHER) continue
            // key x is the left edge of the visible key, the gap is split evenly; key y is the top of the cell
            centres.putIfAbsent(code, floatArrayOf(k.x + k.width / 2f, k.y + (k.height + kb.mVerticalGap) / 2f,
                (k.width + k.horizontalGap).toFloat(), (k.height + kb.mVerticalGap).toFloat()))
        }
        // the signature names the keys by CELL (the letter the layout file has there, dev.vibeboard.layout.CellMap): a changed letter is the same geometry, so what was learned still applies
        val layoutName = kb.mId.subtype.mainLayoutName
        val signature = GeometrySignature.of(centres.map { (code, c) -> KeyCell(dev.vibeboard.layout.CellMap.toCell(layoutName, code), c[0], c[1], c[2], c[3]) })
        val ctx = appContext
        val landscape = landscapeNow(kb)
        val floating = try { ctx != null && isFloatingKeyboardEnabled(ctx) } catch (_: Throwable) { false }
        val profile = Profile.of(landscape, kb.mOccupiedWidth, kb.mOccupiedHeight, pitch, rowH, kb.mId.subtype.mainLayoutName,
            if (kb.mId.oneHandedModeEnabled) 1 else 0, kb.mId.isSplitLayout, floating, kb.mId.numberRowEnabled, signature)
        return KeyGeometry(profile, centres)
    }
}
