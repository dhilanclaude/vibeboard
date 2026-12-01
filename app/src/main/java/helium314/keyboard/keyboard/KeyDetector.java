/*
 * Copyright (C) 2010 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.keyboard;

import dev.vibeboard.engine.HitEngine; // vibeboard
import dev.vibeboard.engine.KeyHit; // vibeboard

/**
 * This class handles key detection.
 */
public class KeyDetector {
    private final int mKeyHysteresisDistanceSquared;
    private final int mKeyHysteresisDistanceForSlidingModifierSquared;

    private Keyboard mKeyboard;
    private int mCorrectionX;
    private int mCorrectionY;
    private KeyHit mVbHit; // vibeboard: personal hit regions for this keyboard, null for the stock detection
    private final dev.vibeboard.engine.PriorTouch mVbPrior0 = new dev.vibeboard.engine.PriorTouch();
    private dev.vibeboard.engine.PriorTouch mVbPrior = mVbPrior0; // vibeboard: the key prior of the current touch (vb_key_priors)
    private final dev.vibeboard.engine.PriorTouch[] mVbPriors = new dev.vibeboard.engine.PriorTouch[16]; // vibeboard: one per finger (pointer id)

    // vibeboard: the touches that follow are those of finger [pointerId]: each finger keeps its own key prior (with two fingers down, the second has the
    // prior of the state after the first finger's key, the first keeps its own)
    public void vbPointer(final int pointerId) {
        final int i = pointerId & 15;
        if (mVbPriors[i] == null) mVbPriors[i] = i == 0 ? mVbPrior0 : new dev.vibeboard.engine.PriorTouch();
        mVbPrior = mVbPriors[i];
    }

    public KeyDetector() {
        this(0.0f /* keyHysteresisDistance */, 0.0f /* keyHysteresisDistanceForSlidingModifier */);
    }

    /**
     * Key detection object constructor with key hysteresis distances.
     *
     * @param keyHysteresisDistance if the pointer movement distance is smaller than this, the
     * movement will not be handled as meaningful movement. The unit is pixel.
     * @param keyHysteresisDistanceForSlidingModifier the same parameter for sliding input that
     * starts from a modifier key such as shift and symbols key.
     */
    public KeyDetector(final float keyHysteresisDistance,
            final float keyHysteresisDistanceForSlidingModifier) {
        mKeyHysteresisDistanceSquared = (int)(keyHysteresisDistance * keyHysteresisDistance);
        mKeyHysteresisDistanceForSlidingModifierSquared = (int)(
                keyHysteresisDistanceForSlidingModifier * keyHysteresisDistanceForSlidingModifier);
    }

    public void setKeyboard(final Keyboard keyboard, final float correctionX,
            final float correctionY) {
        if (keyboard == null) {
            throw new NullPointerException();
        }
        mCorrectionX = (int)correctionX;
        mCorrectionY = (int)correctionY;
        mKeyboard = keyboard;
        mVbHit = dev.vibeboard.engine.HitGuard.keyHitFor(keyboard); // vibeboard (an exception there means the stock detection)
    }

    // vibeboard: called when a touch begins with no other finger down; a table that was rebuilt meanwhile is taken over here and
    // kept for the whole touch, so that press, move and release agree
    public void vbRefresh() {
        mVbHit = mKeyboard == null ? null : dev.vibeboard.engine.HitGuard.keyHitFor(mKeyboard);
        dev.vibeboard.engine.HitGuard.priorBegin(mVbPrior, mKeyboard); // vibeboard: the key prior is taken here, for this touch only
    }

    // vibeboard: another finger went down: the key prior is not used for it (the state it was computed for is about to change)
    public void vbOtherFinger() {
        if (dev.vibeboard.engine.KeyPriors.legacy) for (final dev.vibeboard.engine.PriorTouch t : mVbPriors) if (t != null) t.otherFinger(); // the earlier rule: no prior for any finger
        dev.vibeboard.engine.HitGuard.priorSecond(mVbPrior, mKeyboard);
    }

    // vibeboard: the keyboard changed under finger [pointerId] while it is down (its own press ended a one-shot or automatic Shift because another finger
    // is down, or switched the layout): its next decision is made on the new keyboard, not taken from the old one
    public void vbRelayout(final int pointerId) {
        vbPointer(pointerId);
        dev.vibeboard.engine.HitGuard.priorRelayout(mVbPrior, mKeyboard);
    }

    // vibeboard: the stock decision at a touch point if the personal hit regions are in use (null otherwise), to see where they differ
    public Key vbStockKey(final int x, final int y) {
        return (mVbHit == null && !mVbPrior.getActive()) ? null : detectStockHitKey(x, y);
    }

    // vibeboard: the distance to the edge of a key for the hysteresis of a move from [key] to [newKey], as the hit regions see it
    // (the stock one if they are not in use, or if either key is a function or punctuation key)
    public int vbSquaredDistanceToEdge(final Key key, final Key newKey, final int x, final int y) {
        final KeyHit hit = mVbHit;
        return hit == null ? key.squaredDistanceToEdge(x, y) : dev.vibeboard.engine.HitGuard.squaredDistanceToEdge(hit, key, newKey, x, y);
    }

    public int getKeyHysteresisDistanceSquared(final boolean isSlidingFromModifier) {
        return isSlidingFromModifier
                ? mKeyHysteresisDistanceForSlidingModifierSquared : mKeyHysteresisDistanceSquared;
    }

    public int getTouchX(final int x) {
        return x + mCorrectionX;
    }

    // TODO: Remove vertical correction.
    public int getTouchY(final int y) {
        return y + mCorrectionY;
    }

    public Keyboard getKeyboard() {
        return mKeyboard;
    }

    public boolean alwaysAllowsKeySelectionByDraggingFinger() {
        return false;
    }

    /**
     * Detect the key whose hitbox the touch point is in.
     *
     * @param x The x-coordinate of a touch point
     * @param y The y-coordinate of a touch point
     * @return the key that the touch point hits.
     */
    public Key detectHitKey(final int x, final int y) {
        final Key stock = detectStockHitKey(x, y);
        final KeyHit hit = mVbHit; // vibeboard
        if (stock == null) return null; // vibeboard
        final Key decided = hit == null ? stock : dev.vibeboard.engine.HitGuard.detect(hit, getTouchX(x), getTouchY(y), stock); // vibeboard
        return dev.vibeboard.engine.HitGuard.prior(mVbPrior, mKeyboard, getTouchX(x), getTouchY(y), decided, stock); // vibeboard: the key prior (vb_key_priors) or the decision as it is
    }

    // vibeboard: "Long-press symbols use" (dev.vibeboard.engine.SymbolPos): what a long press that began with a touch going down at (x, y) (view coordinates) on the tap key [tap]
    // decides; null where the choice is not in play. Not on the touch path: called when a press becomes a long press.
    public dev.vibeboard.engine.SymbolPos.Pick vbSymbolPick(final int x, final int y, final Key tap) {
        if (mKeyboard == null) return null;
        return dev.vibeboard.engine.SymbolPos.pick(mKeyboard, mVbHit, getTouchX(x), getTouchY(y), tap);
    }

    // vibeboard: the key the FIRST decision of a touch going down at (touchX, touchY) (keyboard coordinates) gets, with the regions [hit] (null: stock)
    // and the prior snapshot [prior] (null: none in play): the same three steps as detectHitKey for a new touch (stock cell, HitGuard.detect, then
    // PriorTouch.detect -> KeyPriors.decide), from the same functions, without the counters. Any thread (the keyboard, the regions and the snapshot are
    // immutable). Used by the key-target view (dev.vibeboard.engine.KeyViz), so that what it draws is what a tap gets.
    // [why] (null or size >= 2): what the prior's rule weighed there (dev.vibeboard.engine.decode.PriorRule.decide), -1 -1 if it did not weigh
    public static Key vbDecideAt(final Keyboard keyboard, final KeyHit hit, final dev.vibeboard.engine.KeyPriors.Snapshot prior,
            final int touchX, final int touchY, final int[] why) {
        return vbDecideAt(keyboard, hit, prior, prior == null ? dev.vibeboard.engine.KeyPriors.zeroFor(keyboard) : null, touchX, touchY, why);
    }

    // vibeboard: [zero] = the decision function without context the touch would use when [prior] is null (KeyPriors.zeroFor; null with the setting
    // off: the hit regions), passed in so that a caller asking for every pixel looks it up once
    public static Key vbDecideAt(final Keyboard keyboard, final KeyHit hit, final dev.vibeboard.engine.KeyPriors.Snapshot prior,
            final dev.vibeboard.engine.decode.TapField zero, final int touchX, final int touchY, final int[] why) {
        if (why != null) { why[0] = -1; why[1] = -1; }
        final Key stock = stockKeyAt(keyboard, touchX, touchY);
        if (stock == null) return null;
        final Key decided = hit == null ? stock : dev.vibeboard.engine.HitGuard.detectQuiet(hit, touchX, touchY, stock);
        if (prior == null) return zero == null ? decided : dev.vibeboard.engine.HitGuard.zeroQuiet(zero, keyboard, touchX, touchY, decided, stock, why);
        return dev.vibeboard.engine.HitGuard.priorQuiet(prior, keyboard, touchX, touchY, decided, stock, why);
    }

    /** The stock detection: the key whose hitbox the touch point is in. */
    public Key detectStockHitKey(final int x, final int y) {
        if (mKeyboard == null) {
            return null;
        }
        return stockKeyAt(mKeyboard, getTouchX(x), getTouchY(y)); // vibeboard: the body moved to stockKeyAt, unchanged
    }

    // vibeboard: the stock detection in keyboard coordinates (any thread: the keyboard's geometry does not change)
    public static Key stockKeyAt(final Keyboard keyboard, final int touchX, final int touchY) {
        int minDistance = Integer.MAX_VALUE;
        Key primaryKey = null;
        for (final Key key: keyboard.getNearestKeys(touchX, touchY)) {
            // An edge key always has its enlarged hitbox to respond to an event that occurred in
            // the empty area around the key. (@see Key#markAsLeftEdge(KeyboardParams)} etc.)
            if (!key.isOnKey(touchX, touchY)) {
                continue;
            }
            final int distance = key.squaredDistanceToEdge(touchX, touchY);
            if (distance > minDistance) {
                continue;
            }
            // To take care of hitbox overlaps, we compare key's code here too.
            if (primaryKey == null || distance < minDistance
                    || key.getCode() > primaryKey.getCode()) {
                minDistance = distance;
                primaryKey = key;
            }
        }
        return primaryKey;
    }
}
