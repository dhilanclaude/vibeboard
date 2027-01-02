/*
 * Copyright (C) 2010 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.keyboard;

import static java.lang.Math.abs;

import android.content.res.Resources;
import android.content.res.TypedArray;
import android.os.SystemClock;
import android.view.MotionEvent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import dev.vibeboard.collect.Counter; // vibeboard
import dev.vibeboard.collect.VbTouch; // vibeboard
import dev.vibeboard.start.SlideOpensPopup; // vibeboard
import dev.vibeboard.typing.VbSpaceSwipe; // vibeboard
import dev.vibeboard.typing.SpaceSwipeMode; // vibeboard
import helium314.keyboard.event.HapticEvent;
import helium314.keyboard.keyboard.internal.BatchInputArbiter;
import helium314.keyboard.keyboard.internal.BatchInputArbiter.BatchInputArbiterListener;
import helium314.keyboard.keyboard.internal.BogusMoveEventDetector;
import helium314.keyboard.keyboard.internal.DrawingProxy;
import helium314.keyboard.keyboard.internal.GestureEnabler;
import helium314.keyboard.keyboard.internal.GestureStrokeDrawingParams;
import helium314.keyboard.keyboard.internal.GestureStrokeDrawingPoints;
import helium314.keyboard.keyboard.internal.GestureStrokeRecognitionParams;
import helium314.keyboard.keyboard.internal.PointerTrackerQueue;
import helium314.keyboard.keyboard.internal.TimerProxy;
import helium314.keyboard.keyboard.internal.TypingTimeRecorder;
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode;
import helium314.keyboard.latin.R;
import helium314.keyboard.latin.common.Constants;
import helium314.keyboard.latin.common.CoordinateUtils;
import helium314.keyboard.latin.common.InputPointers;
import helium314.keyboard.latin.define.DebugFlags;
import helium314.keyboard.latin.settings.Settings;
import helium314.keyboard.latin.settings.SettingsValues;
import helium314.keyboard.latin.utils.KtxKt;
import helium314.keyboard.latin.utils.Log;

import java.util.ArrayList;
import java.util.Locale;
import java.util.WeakHashMap;

public final class PointerTracker implements PointerTrackerQueue.Element,
        BatchInputArbiterListener {
    private static final String TAG = PointerTracker.class.getSimpleName();
    private static final boolean DEBUG_EVENT = false;
    private static final boolean DEBUG_MOVE_EVENT = false;
    private static final boolean DEBUG_LISTENER = false;
    private static final boolean DEBUG_MODE = DebugFlags.DEBUG_ENABLED || DEBUG_EVENT;

    static final class PointerTrackerParams {
        public final boolean mKeySelectionByDraggingFinger;
        public final int mTouchNoiseThresholdTime;
        public final int mTouchNoiseThresholdDistance;
        public final int mSuppressKeyPreviewAfterBatchInputDuration;
        public final int mKeyRepeatStartTimeout;
        public final int mKeyRepeatInterval;

        public PointerTrackerParams(final TypedArray mainKeyboardViewAttr) {
            mKeySelectionByDraggingFinger = mainKeyboardViewAttr.getBoolean(
                    R.styleable.MainKeyboardView_keySelectionByDraggingFinger, false);
            mTouchNoiseThresholdTime = mainKeyboardViewAttr.getInt(
                    R.styleable.MainKeyboardView_touchNoiseThresholdTime, 0);
            mTouchNoiseThresholdDistance = mainKeyboardViewAttr.getDimensionPixelSize(
                    R.styleable.MainKeyboardView_touchNoiseThresholdDistance, 0);
            mSuppressKeyPreviewAfterBatchInputDuration = mainKeyboardViewAttr.getInt(
                    R.styleable.MainKeyboardView_suppressKeyPreviewAfterBatchInputDuration, 0);
            mKeyRepeatStartTimeout = mainKeyboardViewAttr.getInt(
                    R.styleable.MainKeyboardView_keyRepeatStartTimeout, 0);
            mKeyRepeatInterval = mainKeyboardViewAttr.getInt(
                    R.styleable.MainKeyboardView_keyRepeatInterval, 0);
        }
    }

    // map to store static objects that should be unique for each DrawingProxy (i.e. MainKeyboardView as of now)
    // this is a workaround, so we can have a MainKeyboardView in emoji and clipboard views too
    // but it will not allow two simultaneously displayed MainKeyboardViews
    private static final WeakHashMap<DrawingProxy, Object[]> sProxyMap = new WeakHashMap<>(4);

    // called when creating a new InputView
    // not sure why this is necessary... maybe misunderstanding regarding WeakHashMap?
    public static void clearOldViewData() {
        sProxyMap.clear();
    }

    public static void switchTo(DrawingProxy drawingProxy) {
        sDrawingProxy = drawingProxy;
        final Object[] thatArray = sProxyMap.get(drawingProxy); // if it's null, the view we're switching to should not exist
        sParams = (PointerTrackerParams) thatArray[0];
        sGestureStrokeRecognitionParams = (GestureStrokeRecognitionParams) thatArray[1];
        sGestureStrokeDrawingParams = (GestureStrokeDrawingParams) thatArray[2];
        sTypingTimeRecorder = (TypingTimeRecorder) thatArray[3];
        sTimerProxy = (TimerProxy) thatArray[4];
        //noinspection unchecked
        sTrackers = (ArrayList<PointerTracker>) thatArray[5];
    }

    private static final GestureEnabler sGestureEnabler = new GestureEnabler();

    // Parameters for pointer handling.
    private static PointerTrackerParams sParams;
    private static final int sPointerStep = KtxKt.dpToPx(10, Resources.getSystem());
    private static GestureStrokeRecognitionParams sGestureStrokeRecognitionParams;
    private static GestureStrokeDrawingParams sGestureStrokeDrawingParams;

    private static ArrayList<PointerTracker> sTrackers = new ArrayList<>();
    private static final PointerTrackerQueue sPointerTrackerQueue = new PointerTrackerQueue();

    public final int mPointerId;

    private static DrawingProxy sDrawingProxy;
    private static TimerProxy sTimerProxy;
    private static KeyboardActionListener sListener = KeyboardActionListener.EMPTY_LISTENER;

    // The {@link KeyDetector} is set whenever the down event is processed. Also this is updated
    // when new {@link Keyboard} is set by {@link #setKeyDetector(KeyDetector)}.
    private KeyDetector mKeyDetector = new KeyDetector();
    private Keyboard mKeyboard;
    private final BogusMoveEventDetector mBogusMoveEventDetector = new BogusMoveEventDetector();

    private boolean mIsDetectingGesture = false; // per PointerTracker.
    private static boolean sInGesture = false;
    private static TypingTimeRecorder sTypingTimeRecorder;

    // The position and time at which first down event occurred.
    private long mDownTime;
    @NonNull
    private final int[] mDownCoordinates = CoordinateUtils.newInstance();
    private long mUpTime;

    // The current key where this pointer is.
    private Key mCurrentKey = null;
    // The position where the current key was recognized for the first time.
    private int mKeyX;
    private int mKeyY;

    // Last pointer position.
    private int mLastX;
    private int mLastY;
    private int mStartX;
    private int mStartY;
    private long mStartTime;
    private boolean mInHorizontalSwipe = false;
    private boolean mInVerticalSwipe = false;

    // true if keyboard layout has been changed.
    private boolean mKeyboardLayoutHasBeenChanged;
    private int keyboardChangeOccupiedHeightDifference;

    // true if this pointer is no longer triggering any action because it has been canceled.
    private boolean mIsTrackingForActionDisabled;

    // the popup keys panel currently being shown. equals null if no panel is active.
    private PopupKeysPanel mPopupKeysPanel;

    // true if this pointer is in the dragging finger mode.
    private boolean mIsInDraggingFinger = false;
    // true if this pointer is sliding from a modifier key and in the sliding key input mode,
    // so that further modifier keys should be ignored.
    private boolean mIsInSlidingKeyInput = false;
    private static boolean sIsShiftLongPressSuppressed = false;
    // if not a NOT_A_CODE, the key of this code is repeating
    private int mCurrentRepeatingKeyCode = Constants.NOT_A_CODE;

    // true if dragging finger is allowed.
    private boolean mIsAllowedDraggingFinger;
    // true if a keyswipe gesture is enabled and warranted.
    private boolean mKeySwipeAllowed = false;
    private boolean mVbSlideCandidate = false; // vibeboard: a slide may still open the popup, see SlideOpensPopup
    private boolean mVbLedgerNoise = false; // vibeboard: the tap ledger (TapLedger): the noise filter ate this touch
    private boolean mVbLedgerSlide = false; // vibeboard: the tap ledger: the popup of this touch was opened by sliding
    private final dev.vibeboard.swipe.GestureGuard mVbGuard = new dev.vibeboard.swipe.GestureGuard(); // vibeboard: long press or word swipe, never both
    private Key mVbSlideKey = null; // vibeboard: the key the touch went down on
    private boolean mVbBackspaceSent = false; // vibeboard: this touch already sent Backspace at touch-down (vb_backspace_on_press)
    private boolean mVbForgiveKept = false; // vibeboard: this touch left every key but the space bar stayed its key (vb_space_forgiving)
    private boolean mVbRollShadow = false; // vibeboard: this touch went down on the space bar and left every key within the limit (what the forgiving space bar saves; counted for "Let the keyboard choose")
    private int mVbTapDownY, mVbTapMinY; private long mVbTapDownEvt; // vibeboard: where and when the touch went down and how high it went (the tap test)
    private boolean mVbStaticDown = false; // vibeboard: this touch began while the key targets were held still for one press (KeyPriors.PauseState.ONE_SHOT): its completion ends that
    private static boolean sInKeySwipe = false;

    // Touchpad mode for cursor control
    private final TouchpadHandler mTouchpadHandler = new TouchpadHandler();

    private final BatchInputArbiter mBatchInputArbiter;
    private final GestureStrokeDrawingPoints mGestureStrokeDrawingPoints;

    // TODO: Add PointerTrackerFactory singleton and move some class static methods into it.
    public static void init(final TypedArray mainKeyboardViewAttr, final TimerProxy timerProxy,
            final DrawingProxy drawingProxy) {
        sParams = new PointerTrackerParams(mainKeyboardViewAttr);
        sGestureStrokeRecognitionParams = new GestureStrokeRecognitionParams(mainKeyboardViewAttr);
        sGestureStrokeDrawingParams = new GestureStrokeDrawingParams(mainKeyboardViewAttr);
        sTypingTimeRecorder = new TypingTimeRecorder(
                sGestureStrokeRecognitionParams.mStaticTimeThresholdAfterFastTyping,
                sParams.mSuppressKeyPreviewAfterBatchInputDuration);

        final Resources res = mainKeyboardViewAttr.getResources();
        BogusMoveEventDetector.init(res);

        sTimerProxy = timerProxy;
        sDrawingProxy = drawingProxy;
        sTrackers = new ArrayList<>();

        sProxyMap.put(drawingProxy, new Object[] {
                sParams,
                sGestureStrokeRecognitionParams,
                sGestureStrokeDrawingParams,
                sTypingTimeRecorder,
                sTimerProxy,
                sTrackers
        });
    }

    // Note that this method is called from a non-UI thread.
    public static void setMainDictionaryAvailability(final boolean mainDictionaryAvailable) {
        sGestureEnabler.setMainDictionaryAvailability(mainDictionaryAvailable);
    }

    public static void setGestureHandlingEnabledByUser(final boolean gestureHandlingEnabledByUser) {
        sGestureEnabler.setGestureHandlingEnabledByUser(gestureHandlingEnabledByUser);
    }

    public static PointerTracker getPointerTracker(final int id) {
        final ArrayList<PointerTracker> trackers = sTrackers;

        // Create pointer trackers until we can get 'id+1'-th tracker, if needed.
        for (int i = trackers.size(); i <= id; i++) {
            final PointerTracker tracker = new PointerTracker(i);
            trackers.add(tracker);
        }

        return trackers.get(id);
    }

    public static boolean isAnyInDraggingFinger() {
        return sPointerTrackerQueue.isAnyInDraggingFinger();
    }

    public static void cancelAllPointerTrackers() {
        dev.vibeboard.collect.TapLedger.cancelAll(); // vibeboard: open touches end as cancelled
        sPointerTrackerQueue.cancelAllPointerTrackers();
    }

    public static void suppressShiftLongPress() {
        sIsShiftLongPressSuppressed = true;
    }

    public static void setKeyboardActionListener(final KeyboardActionListener listener) {
        sListener = listener;
    }

    public static void setKeyDetector(final KeyDetector keyDetector) {
        final Keyboard keyboard = keyDetector.getKeyboard();
        if (keyboard == null) {
            return;
        }
        final int trackersSize = sTrackers.size();
        for (int i = 0; i < trackersSize; ++i) {
            final PointerTracker tracker = sTrackers.get(i);
            tracker.setKeyDetectorInner(keyDetector);
        }
        sGestureEnabler.setPasswordMode(keyboard.mId.isPasswordInput());
    }

    public static void setReleasedKeyGraphicsToAllKeys() {
        final int trackersSize = sTrackers.size();
        for (int i = 0; i < trackersSize; ++i) {
            final PointerTracker tracker = sTrackers.get(i);
            tracker.setReleasedKeyGraphics(tracker.getKey(), true);
        }
    }

    // vibeboard: the long-press picture ends for every finger (the view is closed or recreated: no lift or cancel may come to end it)
    public static void vbHoldEndAll() {
        for (int i = 0; i < sTrackers.size(); ++i) sTrackers.get(i).vbHoldEnd();
    }

    public static void dismissAllPopupKeysPanels() {
        final int trackersSize = sTrackers.size();
        for (int i = 0; i < trackersSize; ++i) {
            final PointerTracker tracker = sTrackers.get(i);
            tracker.dismissPopupKeysPanel();
        }
    }

    private PointerTracker(final int id) {
        mPointerId = id;
        mBatchInputArbiter = new BatchInputArbiter(id, sGestureStrokeRecognitionParams);
        mGestureStrokeDrawingPoints = new GestureStrokeDrawingPoints(sGestureStrokeDrawingParams);
    }

    // Returns true if keyboard has been changed by this callback.
    private boolean callListenerOnPressAndCheckKeyboardLayoutChange(@NonNull final Key key, final int repeatCount) {
        // While gesture input is going on, this method should be a no-operation. But when gesture
        // input has been canceled, <code>sInGesture</code> and <code>mIsDetectingGesture</code>
        // are set to false. To keep this method is a no-operation,
        // <code>mIsTrackingForActionDisabled</code> should also be taken account of.
        if (sInGesture || mIsDetectingGesture || mIsTrackingForActionDisabled) {
            return false;
        }
        final boolean ignoreModifierKey = mIsInDraggingFinger && key.isModifier();
        if (DEBUG_LISTENER) {
            Log.d(TAG, String.format(Locale.US, "[%d] onPress    : %s%s%s%s", mPointerId,
                Constants.printableCode(key.getCode()),
                ignoreModifierKey ? " ignoreModifier" : "",
                key.isEnabled() ? "" : " disabled",
                repeatCount > 0 ? " repeatCount=" + repeatCount : "")
            );
        }
        if (ignoreModifierKey) {
            return false;
        }
        if (key.isEnabled()) {
            final HapticEvent hapticEvent = repeatCount == 0 ? HapticEvent.KEY_PRESS : HapticEvent.KEY_REPEAT;
            sListener.onPressKey(key.getCode(), repeatCount, getActivePointerTrackerCount(), hapticEvent);
            final boolean keyboardLayoutHasBeenChanged = mKeyboardLayoutHasBeenChanged;
            mKeyboardLayoutHasBeenChanged = false;
            sTimerProxy.startTypingStateTimer(key);
            return keyboardLayoutHasBeenChanged;
        }
        return false;
    }

    // Note that we need primaryCode argument because the keyboard may in shifted state and the
    // primaryCode is different from {@link Key#mKeyCode}.
    private void callListenerOnCodeInput(final Key key, final int primaryCode, final int x,
            final int y, final long eventTime, final boolean isKeyRepeat) {
        int keyCode = key.getCode();
        final boolean ignoreModifierKey = mIsInDraggingFinger && key.isModifier()
                && keyCode != KeyCode.NUMPAD && keyCode != KeyCode.DPAD; // we allow these to be activated from sliding input
        final boolean altersCode = key.altCodeWhileTyping() && sTimerProxy.isTypingState() && !isClearlyInsideKey(key, x, y);
        final int code = altersCode ? key.getAltCode() : primaryCode;
        if (DEBUG_LISTENER) {
            final String output = code == KeyCode.MULTIPLE_CODE_POINTS
                    ? key.getOutputText() : Constants.printableCode(code);
            Log.d(TAG, String.format(Locale.US, "[%d] onCodeInput: %4d %4d %s%s%s%s", mPointerId, x, y,
                    output, ignoreModifierKey ? " ignoreModifier" : "",
                    altersCode ? " altersCode" : "", key.isEnabled() ? "" : " disabled"));
        }
        if (ignoreModifierKey) {
            return;
        }
        // Even if the key is disabled, it should respond if it is in the altCodeWhileTyping state.
        if (key.isEnabled() || altersCode) {
            sTypingTimeRecorder.onCodeInput(code, eventTime);
            if (code == KeyCode.MULTIPLE_CODE_POINTS) {
                sListener.onTextInput(key.getOutputText());
            } else if (code != KeyCode.NOT_SPECIFIED) {
                if (mKeyboard.hasProximityCharsCorrection(code)) {
                    sListener.onCodeInput(code, x, y, isKeyRepeat);
                } else {
                    sListener.onCodeInput(code, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, isKeyRepeat);
                }
            }
        }
    }

    // Note that we need primaryCode argument because the keyboard may be in shifted state and the
    // primaryCode is different from {@link Key#mKeyCode}.
    private void callListenerOnRelease(final Key key, final int primaryCode, final boolean withSliding) {
        // See the comment at {@link #callListenerOnPressAndCheckKeyboardLayoutChange(Key}}.
        if (sInGesture || mIsDetectingGesture || mIsTrackingForActionDisabled) {
            return;
        }
        final boolean ignoreModifierKey = mIsInDraggingFinger && key.isModifier();
        if (DEBUG_LISTENER) {
            Log.d(TAG, String.format(Locale.US, "[%d] onRelease  : %s%s%s%s", mPointerId,
                    Constants.printableCode(primaryCode),
                    withSliding ? " sliding" : "", ignoreModifierKey ? " ignoreModifier" : "",
                    key.isEnabled() ?  "": " disabled"));
        }
        if (ignoreModifierKey) {
            return;
        }
        if (key.isEnabled()) {
            sListener.onReleaseKey(primaryCode, withSliding);
        }
    }

    private void callListenerOnFinishSlidingInput() {
        if (DEBUG_LISTENER) {
            Log.d(TAG, String.format(Locale.US, "[%d] onFinishSlidingInput", mPointerId));
        }
        sListener.onFinishSlidingInput();
    }

    private void callListenerOnCancelInput() {
        if (DEBUG_LISTENER) {
            Log.d(TAG, String.format(Locale.US, "[%d] onCancelInput", mPointerId));
        }
        sListener.onCancelInput();
    }

    private void setKeyDetectorInner(final KeyDetector keyDetector) {
        final Keyboard keyboard = keyDetector.getKeyboard();
        if (keyboard == null) {
            return;
        }
        if (keyDetector == mKeyDetector && keyboard == mKeyboard) {
            return;
        }
        if (mKeyboard != null) {
            // changing keyboards may change height
            // since y is measured from top of view, this change needs to be considered in some places
            keyboardChangeOccupiedHeightDifference = keyboard.mOccupiedHeight - mKeyboard.mOccupiedHeight;
        }
        mKeyDetector = keyDetector;
        mKeyboard = keyboard;
        // Mark that keyboard layout has been changed.
        mKeyboardLayoutHasBeenChanged = true;
        final int keyWidth = mKeyboard.mMostCommonKeyWidth;
        final int keyHeight = mKeyboard.mMostCommonKeyHeight;
        mBatchInputArbiter.setKeyboardGeometry(keyWidth, mKeyboard.mOccupiedHeight);
        // Keep {@link #mCurrentKey} that comes from previous keyboard. The key preview of
        // {@link #mCurrentKey} will be dismissed by {@setReleasedKeyGraphics(Key)} via
        // {@link onMoveEventInternal(int,int,long)} or {@link #onUpEventInternal(int,int,long)}.
        mBogusMoveEventDetector.setKeyboardGeometry(keyWidth, keyHeight);
    }

    @Override
    public boolean isInDraggingFinger() {
        return mIsInDraggingFinger;
    }

    @Nullable
    public Key getKey() {
        return mCurrentKey;
    }

    @Override
    public boolean isModifier() {
        return mCurrentKey != null && mCurrentKey.isModifier();
    }

    public Key getKeyOn(final int x, final int y) {
        mKeyDetector.vbPointer(mPointerId); // vibeboard: the key prior of this finger
        return mKeyDetector.detectHitKey(x, y);
    }

    private void setReleasedKeyGraphics(@Nullable final Key key, final boolean withAnimation) {
        if (key == null) {
            return;
        }

        sDrawingProxy.onKeyReleased(key, withAnimation);

        if (key.isShift()) {
            for (final Key shiftKey : mKeyboard.mShiftKeys) {
                if (shiftKey != key) {
                    sDrawingProxy.onKeyReleased(shiftKey, false);
                }
            }
        }

        if (key.altCodeWhileTyping()) {
            final int altCode = key.getAltCode();
            final Key altKey = mKeyboard.getKey(altCode);
            if (altKey != null) {
                sDrawingProxy.onKeyReleased(altKey, false);
            }
            for (final Key k : mKeyboard.mAltCodeKeysWhileTyping) {
                if (k != key && k.getAltCode() == altCode) {
                    sDrawingProxy.onKeyReleased(k, false);
                }
            }
        }
    }

    private static boolean needsToSuppressKeyPreviewPopup(final long eventTime) {
        if (!sGestureEnabler.shouldHandleGesture()) return false;
        return sTypingTimeRecorder.needsToSuppressKeyPreviewPopup(eventTime);
    }

    private void setPressedKeyGraphics(@Nullable final Key key, final long eventTime) {
        if (key == null) {
            return;
        }

        // Even if the key is disabled, it should respond if it is in the altCodeWhileTyping state.
        final boolean altersCode = key.altCodeWhileTyping() && sTimerProxy.isTypingState();
        final boolean needsToUpdateGraphics = key.isEnabled() || altersCode;
        if (!needsToUpdateGraphics) {
            return;
        }

        final boolean noKeyPreview = sInGesture || needsToSuppressKeyPreviewPopup(eventTime);
        sDrawingProxy.onKeyPressed(key, !noKeyPreview);

        if (key.isShift()) {
            for (final Key shiftKey : mKeyboard.mShiftKeys) {
                if (shiftKey != key) {
                    sDrawingProxy.onKeyPressed(shiftKey, false);
                }
            }
        }

        if (altersCode) {
            final int altCode = key.getAltCode();
            final Key altKey = mKeyboard.getKey(altCode);
            if (altKey != null) {
                sDrawingProxy.onKeyPressed(altKey, false);
            }
            for (final Key k : mKeyboard.mAltCodeKeysWhileTyping) {
                if (k != key && k.getAltCode() == altCode) {
                    sDrawingProxy.onKeyPressed(k, false);
                }
            }
        }
    }

    public GestureStrokeDrawingPoints getGestureStrokeDrawingPoints() {
        return mGestureStrokeDrawingPoints;
    }

    public void getLastCoordinates(@NonNull final int[] outCoords) {
        CoordinateUtils.set(outCoords, mLastX, mLastY);
    }

    public long getDownTime() {
        return mDownTime;
    }

    public void getDownCoordinates(@NonNull final int[] outCoords) {
        CoordinateUtils.copy(outCoords, mDownCoordinates);
    }

    private Key onDownKey(final int x, final int y, final long eventTime) {
        mDownTime = eventTime;
        CoordinateUtils.set(mDownCoordinates, x, y);
        mBogusMoveEventDetector.onDownKey();
        return onMoveToNewKey(onMoveKeyInternal(x, y), x, y);
    }

    private static int getDistance(final int x1, final int y1, final int x2, final int y2) {
        return (int)Math.hypot(x1 - x2, y1 - y2);
    }

    private Key onMoveKeyInternal(final int x, final int y) {
        mBogusMoveEventDetector.onMoveKey(getDistance(x, y, mLastX, mLastY));
        mLastX = x;
        mLastY = y;
        mKeyDetector.vbPointer(mPointerId); // vibeboard: the key prior of this finger
        return mKeyDetector.detectHitKey(x, y);
    }

    private Key onMoveKey(final int x, final int y) {
        return onMoveKeyInternal(x, y);
    }

    private Key onMoveToNewKey(final Key newKey, final int x, final int y) {
        mCurrentKey = newKey;
        mKeyX = x;
        mKeyY = y;
        return newKey;
    }

    /* package */ static int getActivePointerTrackerCount() {
        return sPointerTrackerQueue.size();
    }

    private boolean isOldestTrackerInQueue() {
        return sPointerTrackerQueue.getOldestElement() == this;
    }

    // Implements {@link BatchInputArbiterListener}.
    @Override
    public void onStartBatchInput() {
        if (DEBUG_LISTENER) {
            Log.d(TAG, String.format(Locale.US, "[%d] onStartBatchInput", mPointerId));
        }
        sListener.onStartBatchInput();
        dismissAllPopupKeysPanels();
        sTimerProxy.cancelLongPressTimersOf(this);
    }

    private void showGestureTrail() {
        if (mIsTrackingForActionDisabled) {
            return;
        }
        // A gesture floating preview text will be shown at the oldest pointer/finger on the screen.
        sDrawingProxy.showGestureTrail(this, isOldestTrackerInQueue());
    }

    public void updateBatchInputByTimer(final long syntheticMoveEventTime) {
        mBatchInputArbiter.updateBatchInputByTimer(syntheticMoveEventTime, this);
    }

    // Implements {@link BatchInputArbiterListener}.
    @Override
    public void onUpdateBatchInput(final InputPointers aggregatedPointers, final long eventTime) {
        if (DEBUG_LISTENER) {
            Log.d(TAG, String.format(Locale.US, "[%d] onUpdateBatchInput: batchPoints=%d", mPointerId,
                    aggregatedPointers.getPointerSize()));
        }
        sListener.onUpdateBatchInput(aggregatedPointers);
    }

    // Implements {@link BatchInputArbiterListener}.
    @Override
    public void onStartUpdateBatchInputTimer() {
        sTimerProxy.startUpdateBatchInputTimer(this);
    }

    // Implements {@link BatchInputArbiterListener}.
    @Override
    public void onEndBatchInput(final InputPointers aggregatedPointers, final long eventTime) {
        sTypingTimeRecorder.onEndBatchInput(eventTime);
        sTimerProxy.cancelAllUpdateBatchInputTimers();
        if (mIsTrackingForActionDisabled) {
            return;
        }
        if (DEBUG_LISTENER) {
            Log.d(TAG, String.format(Locale.US, "[%d] onEndBatchInput   : batchPoints=%d",
                    mPointerId, aggregatedPointers.getPointerSize()));
        }
        sListener.onEndBatchInput(aggregatedPointers);
    }

    private void cancelBatchInput() {
        cancelAllPointerTrackers();
        mIsDetectingGesture = false;
        if (!sInGesture) {
            return;
        }
        sInGesture = false;
        if (DEBUG_LISTENER) {
            Log.d(TAG, String.format(Locale.US, "[%d] onCancelBatchInput", mPointerId));
        }
        sListener.onCancelBatchInput();
    }

    public void processMotionEvent(final MotionEvent me, final KeyDetector keyDetector) {
        final int action = me.getActionMasked();
        final long eventTime = me.getEventTime();
        if (action == MotionEvent.ACTION_MOVE) {
            // When this pointer is the only active pointer and is showing a popup keys panel,
            // we should ignore other pointers' motion event.
            final boolean shouldIgnoreOtherPointers =
                    isShowingPopupKeysPanel() && getActivePointerTrackerCount() == 1;
            final int pointerCount = me.getPointerCount();
            for (int index = 0; index < pointerCount; index++) {
                final int id = me.getPointerId(index);
                if (shouldIgnoreOtherPointers && id != mPointerId) {
                    continue;
                }
                final int x = (int)me.getX(index);
                final int y = (int)me.getY(index);
                final PointerTracker tracker = getPointerTracker(id);
                tracker.onMoveEvent(x, y, eventTime, me);
            }
            return;
        }
        final int index = me.getActionIndex();
        final int x = (int)me.getX(index);
        final int y = (int)me.getY(index);
        dev.vibeboard.typing.InputDelay.event(me, action); // vibeboard: how long the event waited for the main thread (timing feel_input_delay_down / _up)
        final long vbT0 = System.nanoTime(); // vibeboard: main-thread time of a touch event (timing touch_main_down / touch_main_up)
        final long vbC0 = dev.vibeboard.engine.HitGuard.cpuNow(); // vibeboard: and the thread's CPU time for it (touch_main_up_cpu)
        final int vbLedgerPrev = dev.vibeboard.collect.TapLedger.enter(mPointerId); // vibeboard: what the input logic gets meanwhile belongs to this finger
        switch (action) {
            case MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                VbTouch.down(mPointerId, me, index); // vibeboard
                mVbLedgerNoise = false; mVbLedgerSlide = false; // vibeboard
                dev.vibeboard.collect.TapLedger.down(mPointerId, action == MotionEvent.ACTION_POINTER_DOWN); // vibeboard: the tap ledger
                keyDetector.vbPointer(mPointerId); // vibeboard: the key prior of this finger
                if (action == MotionEvent.ACTION_DOWN) keyDetector.vbRefresh(); // vibeboard: the first finger: take over a rebuilt table
                else keyDetector.vbOtherFinger(); // vibeboard: no key prior for a second finger
                mVbStaticDown = dev.vibeboard.engine.KeyPriors.isOneShot(); // vibeboard: this press is static, and its completion ends the one-shot
                onDownEvent(x, y, eventTime, keyDetector);
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> onUpEvent(x, y, eventTime);
            case MotionEvent.ACTION_CANCEL -> onCancelEvent(x, y, eventTime);
        }
        dev.vibeboard.collect.TapLedger.leave(vbLedgerPrev); // vibeboard
        dev.vibeboard.engine.HitGuard.touchMainTime(action, System.nanoTime() - vbT0, vbC0); // vibeboard
        dev.vibeboard.typing.InputDelay.done(action); // vibeboard: a finger-up handler that has ended no longer holds up the next event
    }

    private void onDownEvent(final int x, final int y, final long eventTime,
            final KeyDetector keyDetector) {
        setKeyDetectorInner(keyDetector);
        if (DEBUG_EVENT) {
            printTouchEvent("onDownEvent:", x, y, eventTime);
        }
        // Naive up-to-down noise filter.
        final long deltaT = eventTime - mUpTime;
        if (deltaT < sParams.mTouchNoiseThresholdTime) {
            final int distance = getDistance(x, y, mLastX, mLastY);
            if (distance < sParams.mTouchNoiseThresholdDistance) {
                if (DEBUG_MODE)
                    Log.w(TAG, String.format(Locale.US, "[%d] onDownEvent:"
                            + " ignore potential noise: time=%d distance=%d",
                            mPointerId, deltaT, distance));
                mVbLedgerNoise = true; // vibeboard: the tap ledger
                cancelTrackingForAction();
                return;
            }
        }

        final Key key = getKeyOn(x, y);
        mBogusMoveEventDetector.onActualDownEvent(x, y);
        if (key != null && key.isModifier()) {
            if (sInGesture) {
                // Make sure not to interrupt an active gesture
                return;
            } else {
                // Before processing a down event of modifier key, all pointers
                // already being tracked should be released.
                sPointerTrackerQueue.releaseAllPointers(eventTime);
            }
        }
        sPointerTrackerQueue.add(this);
        onDownEventInternal(x, y, eventTime);
        if (!sGestureEnabler.shouldHandleGesture()) {
            return;
        }
        // A gesture should start only from a non-modifier key. Note that the gesture detection is
        // disabled when the key is repeating.
        mIsDetectingGesture = (mKeyboard != null) && mKeyboard.mId.getElement().isAlphabet()
                && key != null && !key.isModifier() && !mKeySwipeAllowed && !sInKeySwipe;
        if (mIsDetectingGesture) {
            mBatchInputArbiter.addDownEventPoint(x, y, eventTime,
                    sTypingTimeRecorder.getLastLetterTypingTime(), getActivePointerTrackerCount());
            mGestureStrokeDrawingPoints.onDownEvent(
                    x, y, mBatchInputArbiter.getElapsedTimeSinceFirstDown(eventTime));
        }
    }

    /* package */ boolean isShowingPopupKeysPanel() {
        return (mPopupKeysPanel != null);
    }

    // vibeboard: "Light up keys while pressed": the key whose long-press menu opened stays lit while the finger is in the menu (the key the menu belongs to: the tap's key, or the
    // other key a long press on moved keys chose, see SymbolPos); the lit shape switches to it at the long-press moment because the keyboard moves the press to it first
    private Key mVbMenuKey = null;
    private void vbMenuLitBegin(final Key key) {
        if (!Settings.getValues().mVbTyping.getLightUpPressed()) return;
        mVbMenuKey = key;
        key.vbSetMenuLit(true);
        sDrawingProxy.onKeyReleased(key, false); // only to redraw the key (it is not pressed in the keyboard's own sense)
    }
    private void vbMenuLitEnd() {
        final Key k = mVbMenuKey;
        if (k == null) return;
        mVbMenuKey = null;
        k.vbSetMenuLit(false);
        sDrawingProxy.onKeyReleased(k, false);
    }

    private void dismissPopupKeysPanel() {
        vbMenuLitEnd(); // vibeboard
        if (isShowingPopupKeysPanel()) {
            mPopupKeysPanel.dismissPopupKeysPanel();
            mPopupKeysPanel = null;
        }
    }

    private void onDownEventInternal(final int x, final int y, final long eventTime) {
        mVbBackspaceSent = false; // vibeboard
        mVbForgiveKept = false; // vibeboard
        mVbDownKey = null; mVbSymbolKey = null; // vibeboard
        mVbArmedX = false; mVbArmedY = false; mVbDownX = x; mVbTravel = 0; mVbCursorMoved = false; // vibeboard
        Key key = onDownKey(x, y, eventTime);
        mVbGuard.down(x, y, key != null ? key.getCode() : 0, eventTime, key != null && key.getPopupKeys() != null, vbSwipeStartPercent()); // vibeboard
        // Key selection by dragging finger is allowed when 1) key selection by dragging finger is
        // enabled by configuration, 2) this pointer starts dragging from modifier key, or 3) this
        // pointer's KeyDetector always allows key selection by dragging finger, such as
        // {@link PopupKeysKeyboard}.
        mIsAllowedDraggingFinger = sParams.mKeySelectionByDraggingFinger
                || (key != null && key.isModifier())
                || mKeyDetector.alwaysAllowsKeySelectionByDraggingFinger();
        if (key != null && isSwiper(key.getCode()) && !sInGesture) {
            mKeySwipeAllowed = true;
            sInKeySwipe = true;
        }
        mKeyboardLayoutHasBeenChanged = false;
        mIsTrackingForActionDisabled = false;
        resetKeySelectionByDraggingFinger();
        mVbSlideCandidate = false; // vibeboard
        if (key != null) {
            // This onPress call may have changed keyboard layout. Those cases are detected at
            // {@link #setKeyboard}. In those cases, we should update key according to the new
            // keyboard layout.
            // Also height difference between keyboards needs to be considered.
            int vbSymY = y;
            if (callListenerOnPressAndCheckKeyboardLayoutChange(key, 0)) {
                final int yOffset = keyboardChangeOccupiedHeightDifference;
                keyboardChangeOccupiedHeightDifference = 0;
                CoordinateUtils.set(mDownCoordinates, x, y + yOffset);
                mKeyDetector.vbRelayout(mPointerId); // vibeboard: the key kept from the old layout must not be typed (see PriorTouch.relayout)
                key = onDownKey(x, y + yOffset, eventTime);
                vbSymY = y + yOffset;
            }
            mVbDownKey = key; mVbSymbolKey = null; mVbSymCounted = false; mVbSymX = x; mVbSymY = vbSymY; // vibeboard: where the tap decision went down
            startRepeatKey(key);
            startLongPressTimer(key);
            setPressedKeyGraphics(key, eventTime);
            mStartX = x;
            mStartY = y;
            mStartTime = SystemClock.elapsedRealtime();
            mVbSlideKey = key; // vibeboard
            mVbSlideCandidate = SlideOpensPopup.eligible(key, mKeyboard, SlideOpensPopup.inputModeFree(key.getCode(), sGestureEnabler.shouldHandleGesture(), mKeySwipeAllowed)); // vibeboard
        }
        VbTouch.downKey(mPointerId, key, mKeyDetector.vbStockKey(x, y)); // vibeboard
        vbSpaceAutoDown(key, x, y, eventTime); // vibeboard: space taps and their landing, counted for "Let the keyboard choose"
        if (key != null) dev.vibeboard.collect.TapLedger.downKey(mPointerId, key.getCode()); // vibeboard: the tap ledger
        if (key != null && vbSendBackspaceAtPress(key, x, y, eventTime)) mVbBackspaceSent = true; // vibeboard
    }

    private void startKeySelectionByDraggingFinger(Key key) {
        if (!mIsInDraggingFinger) {
            // the meta lock keys stay enabled after sliding input, but should not
            // (even without sliding input they actually behave the same... this is just about the graphics)
            int code = key.getCode();
            if (key.isModifier() && code != KeyCode.CTRL_LOCK && code != KeyCode.ALT_LOCK && code != KeyCode.FN_LOCK && code != KeyCode.META_LOCK) {
                KeyboardElement element = mKeyboard.mId.getElement();
                mIsInSlidingKeyInput = !(code == KeyCode.SHIFT && (element == KeyboardElement.ALPHABET_SHIFT_LOCKED || element == KeyboardElement.DPAD));
            } else {
                mIsInSlidingKeyInput = false;
            }
        }
        mIsInDraggingFinger = true;
    }

    private void resetKeySelectionByDraggingFinger() {
        mIsInDraggingFinger = false;
        mIsInSlidingKeyInput = false;
        sDrawingProxy.showSlidingKeyInputPreview(null);
    }

    private boolean isSwiper(final int code) {
        final SettingsValues sv = Settings.getValues();
        return switch (code) {
            case Constants.CODE_SPACE -> sv.mSpaceSwipeHorizontal != KeyboardActionListener.SwipeAction.NONE
                    || sv.mSpaceSwipeVertical != KeyboardActionListener.SwipeAction.NONE;
            case KeyCode.DELETE -> sv.mDeleteSwipe > 0;
            default -> false;
        };
    }

    private void onGestureMoveEvent(final int x, final int y, final long eventTime,
            final boolean isMajorEvent, final Key key) {
        if (!mIsDetectingGesture || sInKeySwipe) {
            return;
        }
        final boolean onValidArea = mBatchInputArbiter.addMoveEventPoint(
                x, y, eventTime, isMajorEvent, this);
        // If the move event goes out from valid batch input area, cancel batch input.
        if (!onValidArea) {
            cancelBatchInput();
            return;
        }
        mGestureStrokeDrawingPoints.onMoveEvent(
                x, y, mBatchInputArbiter.getElapsedTimeSinceFirstDown(eventTime));
        // If the PopupKeysPanel is showing then do not attempt to enter gesture mode. However,
        // the gestured touch points are still being recorded in case the panel is dismissed.
        if (isShowingPopupKeysPanel()) {
            return;
        }
        if (!sInGesture && key != null && Character.isLetter(key.getCode()) && mVbGuard.mayStartSwipe()) { // vibeboard: never after a long press
            final boolean detected = mVbGuard.distanceMet(mKeyboard != null ? mKeyboard.mMostCommonKeyWidth : 0) && mBatchInputArbiter.mayStartBatchInput(this);
            if (detected || (mVbGuard.forceStart(key.getCode(), mKeyboard != null ? mKeyboard.mMostCommonKeyWidth : 0) && mBatchInputArbiter.forceStartBatchInput(this))) { // vibeboard: a slow but clear swipe
                mVbGuard.swipeBegan(eventTime, !detected, Settings.getValues().mKeyLongpressTimeout); // vibeboard: how it started (SwipeLog)
                sListener.resetMetaState(); // avoid metaState getting stuck, doesn't work with gesture typing anyway
                sInGesture = true;
            }
        }
        if (sInGesture) {
            if (key != null) {
                mBatchInputArbiter.updateBatchInput(eventTime, this);
            }
            showGestureTrail();
        }
    }

    private void onMoveEvent(final int x, final int y, final long eventTime, final MotionEvent me) {
        if (DEBUG_MOVE_EVENT) {
            printTouchEvent("onMoveEvent:", x, y, eventTime);
        }
        if (mIsTrackingForActionDisabled) {
            return;
        }

        if (sGestureEnabler.shouldHandleGesture() && me != null) {
            // Add historical points to gesture path.
            final int pointerIndex = me.findPointerIndex(mPointerId);
            final int historicalSize = me.getHistorySize();
            for (int h = 0; h < historicalSize; h++) {
                final int historicalX = (int)me.getHistoricalX(pointerIndex, h);
                final int historicalY = (int)me.getHistoricalY(pointerIndex, h);
                final long historicalTime = me.getHistoricalEventTime(h);
                onGestureMoveEvent(historicalX, historicalY, historicalTime, false, null);
            }
        }

        if (isShowingPopupKeysPanel()) {
            // vibeboard: swipe start allowance: while the long press is not final, a finger that moves the way a swipe starts (and not toward a popup key)
            // closes the popup without typing and goes on as a word swipe from where it went down; the trace is kept meanwhile
            if (mVbGuard.getTentative() && sGestureEnabler.shouldHandleGesture() && mIsDetectingGesture) {
                if (vbPopupMovedToSwipe(x, y, eventTime)) {
                    dismissPopupKeysPanel();
                    onMoveEventInternal(x, y, eventTime);
                    return;
                }
                onGestureMoveEvent(x, y, eventTime, true, null);
            } else {
                mVbGuard.movedOnPopup(x, y, eventTime); // vibeboard: where the finger goes after a long press (counted at the lift)
            }
            final int translatedX = mPopupKeysPanel.translateX(x);
            final int translatedY = mPopupKeysPanel.translateY(y);
            mPopupKeysPanel.onMoveEvent(translatedX, translatedY, mPointerId, eventTime);
            onMoveKey(x, y);
            if (mIsInSlidingKeyInput) {
                sDrawingProxy.showSlidingKeyInputPreview(this);
            }
            return;
        }
        onMoveEventInternal(x, y, eventTime);
    }

    /** vibeboard: the swipe start distance, percent of a key width (setting vb_swipe_start_distance) */
    private static int vbSwipeStartPercent() {
        final SettingsValues sv = Settings.getValues();
        return sv != null && sv.mVbTyping != null ? sv.mVbTyping.getSwipeStartDistancePercent() : dev.vibeboard.typing.VbTypingSettings.DEFAULT_SWIPE_START_DISTANCE;
    }

    /** vibeboard: the swipe start allowance in ms (0: off, or gestures are not handled for this finger) */
    private int vbSwipeStartMs() {
        return sGestureEnabler.shouldHandleGesture() && mIsDetectingGesture && !sInGesture
                ? Settings.getValues().mVbTyping.getSwipeStartMs() : 0;
    }

    private boolean vbPopupMovedToSwipe(final int x, final int y, final long eventTime) {
        final PopupKeysPanel panel = mPopupKeysPanel;
        final int keyWidth = mKeyboard != null ? mKeyboard.mMostCommonKeyWidth : 0;
        final boolean heading = mVbGuard.headingToPopup(panel.translateX(mVbGuard.getPressX()), panel.translateY(mVbGuard.getPressY()),
                panel.translateX(x), panel.translateY(y), panel.getVbKeyRects(), keyWidth);
        return mVbGuard.popupMoved(x, y, eventTime, keyWidth, heading);
    }

    private void processDraggingFingerInToNewKey(final Key newKey, final int x, final int y, final long eventTime) {
        // This onPress call may have changed keyboard layout. Those cases are detected
        // at {@link #setKeyboard}. In those cases, we should update key according
        // to the new keyboard layout.
        Key key = newKey;
        if (callListenerOnPressAndCheckKeyboardLayoutChange(key, 0)) {
            mKeyDetector.vbRelayout(mPointerId); // vibeboard: as at touch-down
            key = onMoveKey(x, y);
        }
        onMoveToNewKey(key, x, y);
        if (mIsTrackingForActionDisabled) {
            return;
        }
        startLongPressTimer(key);
        setPressedKeyGraphics(key, eventTime);
    }

    private void processProximateBogusDownMoveUpEventHack(final Key key, final int x, final int y,
            final long eventTime, final Key oldKey, final int lastX, final int lastY) {
        if (DEBUG_MODE) {
            final float keyDiagonal = (float)Math.hypot(
                    mKeyboard.mMostCommonKeyWidth, mKeyboard.mMostCommonKeyHeight);
            final float radiusRatio =
                    mBogusMoveEventDetector.getDistanceFromDownEvent(x, y)
                    / keyDiagonal;
            Log.w(TAG, String.format(Locale.US, "[%d] onMoveEvent:"
                    + " bogus down-move-up event (raidus=%.2f key diagonal) is "
                    + " translated to up[%d,%d,%s]/down[%d,%d,%s] events",
                    mPointerId, radiusRatio,
                    lastX, lastY, Constants.printableCode(oldKey.getCode()),
                    x, y, Constants.printableCode(key.getCode())));
        }
        onUpEventInternal(x, y, eventTime);
        onDownEventInternal(x, y, eventTime);
    }

    private void processDraggingFingerOutFromOldKey(final Key oldKey) {
        setReleasedKeyGraphics(oldKey, true);
        callListenerOnRelease(oldKey, oldKey.getCode(), true);
        startKeySelectionByDraggingFinger(oldKey);
        sTimerProxy.cancelKeyTimersOf(this);
    }

    private void dragFingerFromOldKeyToNewKey(final Key key, final int x, final int y,
            final long eventTime, final Key oldKey, final int lastX, final int lastY) {
        // The pointer has been slid in to the new key from the previous key, we must call
        // onRelease() first to notify that the previous key has been released, then call
        // onPress() to notify that the new key is being pressed.
        processDraggingFingerOutFromOldKey(oldKey);
        startRepeatKey(key);
        if (mIsAllowedDraggingFinger) {
            processDraggingFingerInToNewKey(key, x, y, eventTime);
        }
        // HACK: On some devices, quick successive proximate touches may be reported as a bogus
        // down-move-up event by touch panel firmware. This hack detects such cases and breaks
        // these events into separate up and down events.
        else if (sTypingTimeRecorder.isInFastTyping(eventTime)
                && mBogusMoveEventDetector.isCloseToActualDownEvent(x, y)) {
            processProximateBogusDownMoveUpEventHack(key, x, y, eventTime, oldKey, lastX, lastY);
        }
        // HACK: If there are currently multiple touches, register the key even if the finger
        // slides off the key. This defends against noise from some touch panels when there are
        // close multiple touches.
        // Caveat: When in chording input mode with a modifier key, we don't use this hack.
        else if (getActivePointerTrackerCount() > 1
                && !sPointerTrackerQueue.hasModifierKeyOlderThan(this)) {
            if (DEBUG_MODE) {
                Log.w(TAG, String.format(Locale.US, "[%d] onMoveEvent:"
                        + " detected sliding finger while multi touching", mPointerId));
            }
            onUpEvent(x, y, eventTime);
            cancelTrackingForAction();
            setReleasedKeyGraphics(oldKey, true);
        } else {
            if (!mIsDetectingGesture) {
                cancelTrackingForAction();
            }
            setReleasedKeyGraphics(oldKey, true);
        }
    }

    private void dragFingerOutFromOldKey(final Key oldKey, final int x, final int y) {
        // The pointer has been slid out from the previous key, we must call onRelease() to
        // notify that the previous key has been released.
        processDraggingFingerOutFromOldKey(oldKey);
        if (mIsAllowedDraggingFinger) {
            onMoveToNewKey(null, x, y);
        } else {
            if (!mIsDetectingGesture) {
                cancelTrackingForAction();
            }
        }
    }

    private boolean oneShotSwipe(KeyboardActionListener.SwipeAction swipeSetting) {
        return switch (swipeSetting) {
            case NONE, TOGGLE_NUMPAD, TOGGLE_DPAD, HIDE_KEYBOARD -> true;
            default -> false;
        };
    }

    // vibeboard: the space bar cursor swipe in two dimensions (see VbSpaceSwipe.plan): both axes are decided on their own, each by a distance
    private boolean mVbArmedX = false, mVbArmedY = false;
    private static final int VB_DEAD_Y = KtxKt.dpToPx(36, Resources.getSystem()); // vertical dead zone before the first line move
    private static final int VB_STEP_Y = KtxKt.dpToPx(28, Resources.getSystem()); // one line per this much vertical travel after that

    private int mVbDownX, mVbTravel; // horizontal travel of a touch on the space bar (counter space_slide_typed_space)
    // vibeboard: "Long-press symbols use" (dev.vibeboard.engine.SymbolPos): the key the tap decision picked at touch-down, where the touch went down, the key the press was moved to at the long-press timeout, whether the pick was counted, whether this finger started the long-press picture
    private Key mVbDownKey = null, mVbSymbolKey = null;
    private int mVbSymX, mVbSymY;
    private boolean mVbSymCounted = false, mVbHold = false;
    private boolean mVbCursorMoved; // the cursor really moved during this touch (counter space_swipe_cursor_moved)

    // the sensitivity mode of the space bar swipe; the horizontal action None (cursor movement off) turns all of Vibeboard's handling off
    private SpaceSwipeMode vbSwipeMode(final SettingsValues sv) {
        return sv.mSpaceSwipeHorizontal == KeyboardActionListener.SwipeAction.NONE ? SpaceSwipeMode.OFF : sv.mVbTyping.getSpaceSwipeMode();
    }

    /**
     * The distance per step of the horizontal space bar swipe, px: the slider vb_space_swipe_step when the action is Move cursor; any other action
     * (language switch, numpad, d-pad) keeps HeliBoard's own 10 dp, so the language switch swipe is not made more sensitive (it has its own distance setting).
     */
    private int vbHorizontalStep(final SettingsValues sv) {
        if (sv.mSpaceSwipeHorizontal != KeyboardActionListener.SwipeAction.MOVE_CURSOR) return sPointerStep;
        return VbSpaceSwipe.INSTANCE.stepPxFor(sv.mVbTyping.getSpaceSwipeStep(), Resources.getSystem().getDisplayMetrics().density);
    }

    private void vbSwipe2D(final int x, final int y, final SpaceSwipeMode mode, final int stepX) {
        // the distance per line is a setting; the first line starts 1.3 steps away (so a drifting sideways slide moves no lines)
        final int stepY = VbSpaceSwipe.INSTANCE.stepPxFor(Settings.getValues().mVbTyping.getSpaceSwipeLineStep(), Resources.getSystem().getDisplayMetrics().density);
        final int deadY = stepY * 13 / 10;
        final VbSpaceSwipe.Plan p = VbSpaceSwipe.INSTANCE.plan(mode, mVbArmedX, mVbArmedY, x - mStartX, y - mStartY,
                mKeyboard.mMostCommonKeyWidth, stepX, deadY, stepY, SystemClock.elapsedRealtime() - mStartTime);
        if (!p.getArmedX() && !p.getArmedY()) return; // still a tap
        if (!mVbArmedX && !mVbArmedY) sTimerProxy.cancelKeyTimersOf(this); // the swipe starts: no long press, no key repeat
        mVbArmedX = p.getArmedX();
        mVbArmedY = p.getArmedY();
        mInHorizontalSwipe = true; // "a swipe is running": the release types no space (both flags are only read together)
        if (p.getStepsX() != 0 && sListener.onHorizontalSpaceSwipe(p.getStepsX())) { mStartX += p.getStepsX() * stepX; mVbCursorMoved = true; }
        if (p.getStepsY() != 0) {
            if (sListener.onVbCursorLines(p.getStepsY())) mVbCursorMoved = true;
            mStartY += p.getStepsY() * stepY; // used up whether or not the field could move (single line, first or last line)
        }
    }

    private void onKeySwipe(final int code, final int x, final int y, final long eventTime) {
        final SettingsValues sv = Settings.getValues();
        final SpaceSwipeMode vbMode = vbSwipeMode(sv);
        if (code == Constants.CODE_SPACE) mVbTravel = Math.max(mVbTravel, abs(x - mVbDownX));
        if (code == Constants.CODE_SPACE && VbSpaceSwipe.INSTANCE.twoDimensional(sv.mVbTyping.getSpaceSwipeVertical(),
                vbMode, sv.mSpaceSwipeHorizontal == KeyboardActionListener.SwipeAction.MOVE_CURSOR,
                sv.mSpaceSwipeVertical == KeyboardActionListener.SwipeAction.NONE || sv.mSpaceSwipeVertical == KeyboardActionListener.SwipeAction.MOVE_CURSOR)) {
            vbSwipe2D(x, y, vbMode, vbHorizontalStep(sv));
            return;
        }
        final int stepX = code == Constants.CODE_SPACE ? vbHorizontalStep(sv) : sPointerStep; // vibeboard: the cursor swipe's own distance per step
        final int fastTypingTimeout = 2 * sv.mKeyLongpressTimeout / 3;
        // we don't want keyswipes to start immediately if the user is fast-typing,
        // see https://github.com/openboard-team/openboard/issues/411
        // delete swipe is excluded because it already has a distance threshold,
        // see https://github.com/openboard-team/openboard/pull/566
        // vibeboard: with vb_space_swipe_immediate the horizontal space swipe has no timing at all: it waits for a distance (one key width) instead of
        // the fast-typing delay below, see VbSpaceSwipe
        final VbSpaceSwipe.Decision vbDecision = code != Constants.CODE_SPACE ? VbSpaceSwipe.Decision.STOCK : VbSpaceSwipe.INSTANCE.decide(
                vbMode, mInHorizontalSwipe || mInVerticalSwipe, x - mStartX, y - mStartY, mKeyboard.mMostCommonKeyWidth, stepX,
                SystemClock.elapsedRealtime() - mStartTime);
        if (vbDecision == VbSpaceSwipe.Decision.WAIT) return;
        if (vbDecision == VbSpaceSwipe.Decision.STOCK && code != KeyCode.DELETE && SystemClock.elapsedRealtime() < mStartTime + fastTypingTimeout && sTypingTimeRecorder.isInFastTyping(eventTime))
            return;
        if (code == Constants.CODE_SPACE) {
            int dX = x - mStartX;
            int dY = y - mStartY;

            // Touchpad mode
            mTouchpadHandler.enableTouchpadMove(x, y, sListener);

            // Vertical movement
            int stepsY = dY / sPointerStep;
            if (stepsY != 0 && abs(dX) < abs(dY) && !mInHorizontalSwipe) {
                if (!mInVerticalSwipe) {
                    sTimerProxy.cancelKeyTimersOf(this);
                    mInVerticalSwipe = true;
                } else if (oneShotSwipe(sv.mSpaceSwipeVertical)) return;
                if (sListener.onVerticalSpaceSwipe(stepsY)) {
                    mVbCursorMoved = true; // vibeboard
                    mStartY += stepsY * sPointerStep;
                }
                return;
            }

            // Horizontal movement
            int stepsX = dX / stepX;
            if (stepsX != 0 && !mInVerticalSwipe) {
                if (!mInHorizontalSwipe) {
                    sTimerProxy.cancelKeyTimersOf(this);
                    mInHorizontalSwipe = true;
                } else if (oneShotSwipe(sv.mSpaceSwipeHorizontal)) return;
                if (sListener.onHorizontalSpaceSwipe(stepsX)) {
                    mVbCursorMoved = true; // vibeboard
                    mStartX += stepsX * stepX;
                }
            }
        } else if (code == KeyCode.DELETE) {
            // Delete slider
            int steps = (x - mStartX) / (sPointerStep * sv.mDeleteSwipe); // half speed for word delete
            if (steps != 0) {
                if (!mInHorizontalSwipe) {
                    sTimerProxy.cancelKeyTimersOf(this);
                    mInHorizontalSwipe = true;
                }
                mStartX += steps * sPointerStep;
                sListener.onMoveDeletePointer(steps);
            }
        }
    }

    private void onMoveEventInternal(final int x, final int y, final long eventTime) {
        if (y < mVbTapMinY) mVbTapMinY = y; // vibeboard: the tap test (how high the touch went)
        if (mVbSlideCandidate && vbSlideMove(x, y)) return; // vibeboard
        final Key oldKey = mCurrentKey;

        // todo (later): move key swipe stuff to KeyboardActionListener (and finally extend it)
        if (mKeySwipeAllowed) {
            onKeySwipe(oldKey.getCode(), x, y, eventTime);
            return;
        }

        final Key newKey = onMoveKey(x, y);
        final int lastX = mLastX;
        final int lastY = mLastY;

        // vibeboard: a finger that went half a key from where it went down has started a word swipe: no long press from here on (GestureGuard)
        if (mVbGuard.moved(x, y, mKeyboard != null ? mKeyboard.mMostCommonKeyWidth : 0,
                sGestureEnabler.shouldHandleGesture() && mIsDetectingGesture && !sInGesture && !isShowingPopupKeysPanel(), eventTime)) {
            sTimerProxy.cancelLongPressTimersOf(this);
        }
        if (sGestureEnabler.shouldHandleGesture()) {
            // Register move event on gesture tracker.
            onGestureMoveEvent(x, y, eventTime, true, newKey);
            if (sInGesture) {
                mCurrentKey = null;
                setReleasedKeyGraphics(oldKey, true);
                return;
            }
        }

        if (newKey != null) {
            if (oldKey != null && isMajorEnoughMoveToBeOnNewKey(x, y, eventTime, newKey)) {
                dragFingerFromOldKeyToNewKey(newKey, x, y, eventTime, oldKey, lastX, lastY);
            } else if (oldKey == null) {
                // The pointer has been slid in to the new key, but the finger was not on any keys.
                // In this case, we must call onPress() to notify that the new key is being pressed.
                processDraggingFingerInToNewKey(newKey, x, y, eventTime);
            }
        } else { // newKey == null
            if (oldKey != null && isMajorEnoughMoveToBeOnNewKey(x, y, eventTime, newKey)) {
                if (vbSpaceRoll(oldKey, x, y)) mVbForgiveKept = true; // vibeboard: the space bar stays the key of this touch (vb_space_forgiving)
                else dragFingerOutFromOldKey(oldKey, x, y);
            }
        }
        if (mIsInSlidingKeyInput) {
            sDrawingProxy.showSlidingKeyInputPreview(this);
        }
    }

    /**
     * key while the finger is within 1.5 key heights of where it went down, so that the lift types the space if the touch was a tap (dev.vibeboard.typing.SpaceForgive, SpaceTap).
     * Returns whether the setting is in effect; whether it is or not, a touch that fits is marked for the count of "Let the keyboard choose" (mVbRollShadow).
     */
    private boolean vbSpaceRoll(final Key oldKey, final int x, final int y) {
        try {
            if (oldKey.getCode() != Constants.CODE_SPACE || mVbDownKey == null || mVbDownKey.getCode() != Constants.CODE_SPACE) return false;
            if (mKeySwipeAllowed || mIsTrackingForActionDisabled || sInGesture || isShowingPopupKeysPanel() || mKeyboard == null) return false;
            if (!dev.vibeboard.typing.SpaceForgive.keeps(x - mStartX, y - mStartY, mKeyboard.mMostCommonKeyHeight)) return false;
            mVbRollShadow = dev.vibeboard.auto.AutoSpace.wanted;
            return dev.vibeboard.typing.SpaceForgive.effective(Settings.getValues().mVbTyping);
        } catch (Throwable t) {
            dev.vibeboard.typing.SpaceForgive.count(dev.vibeboard.typing.SpaceForgive.C_ERROR);
            return false;
        }
    }

    /** vibeboard: whether the touch that is lifting at ([x], [y]) was a tap: short, small, no motion upward (dev.vibeboard.typing.SpaceTap) */
    private boolean vbRollTap(final int x, final int y, final long eventTime) {
        final int kh = mKeyboard != null ? mKeyboard.mMostCommonKeyHeight : 0;
        return dev.vibeboard.typing.SpaceTap.rollTap(eventTime - mVbTapDownEvt, mVbTapDownY - mVbTapMinY, kh)
                && dev.vibeboard.typing.SpaceForgive.keeps(x - mStartX, y - mStartY, kh);
    }

    /** vibeboard: every key that goes down (not a touch the strip handed on, that one was counted there): the space bar's landing, for "Let the keyboard choose" */
    private void vbSpaceAutoDown(final Key key, final int x, final int y, final long eventTime) {
        mVbRollShadow = false; mVbTapDownY = y; mVbTapMinY = y; mVbTapDownEvt = eventTime;
        if (key == null || mKeyboard == null || dev.vibeboard.typing.SpaceForgive.forwarding) return;
        try {
            dev.vibeboard.auto.AutoSpace.keyDown(key.getCode(), y, key.getY() + key.getHeight() / 2, mKeyboard.mMostCommonKeyHeight, eventTime);
        } catch (Throwable t) {
            dev.vibeboard.typing.SpaceForgive.count(dev.vibeboard.typing.SpaceForgive.C_ERROR);
        }
    }

    /** vibeboard: a touch that rolled off the space bar while the setting is off (or its tracking was disabled): the lift types nothing; it counts as a saved touch if it was a tap and nothing else was hit */
    private void vbRollShadowUp(final int x, final int y, final long eventTime) {
        mVbRollShadow = false;
        try {
            if (mCurrentKey != null && !mIsTrackingForActionDisabled) return; // the lift types a key: nothing was lost
            if (vbRollTap(x, y, eventTime)) dev.vibeboard.auto.AutoSpace.rescued(false, mVbTapDownEvt, eventTime);
            else dev.vibeboard.auto.AutoSpace.rejected(false);
        } catch (Throwable t) {
            dev.vibeboard.typing.SpaceForgive.count(dev.vibeboard.typing.SpaceForgive.C_ERROR);
        }
    }

    private void onUpEvent(final int x, final int y, final long eventTime) {
        if (DEBUG_EVENT) {
            printTouchEvent("onUpEvent  :", x, y, eventTime);
        }

        sTimerProxy.cancelUpdateBatchInputTimer(this);
        if (!sInGesture) {
            if (mCurrentKey != null && mCurrentKey.isModifier()) {
                // Before processing an up event of modifier key, all pointers already being
                // tracked should be released.
                sPointerTrackerQueue.releaseAllPointersExcept(this, eventTime);
            } else {
                sPointerTrackerQueue.releaseAllPointersOlderThan(this, eventTime);
            }
        }
        onUpEventInternal(x, y, eventTime);
        sPointerTrackerQueue.remove(this);
    }

    // Let this pointer tracker know that one of newer-than-this pointer trackers got an up event.
    // This pointer tracker needs to keep the key top graphics "pressed", but needs to get a
    // "virtual" up event.
    @Override
    public void onPhantomUpEvent(final long eventTime) {
        if (DEBUG_EVENT) {
            printTouchEvent("onPhntEvent:", mLastX, mLastY, eventTime);
        }
        onUpEventInternal(mLastX, mLastY, eventTime);
        cancelTrackingForAction();
    }

    private void onUpEventInternal(final int x, final int y, final long eventTime) {
        // vibeboard: the tap ledger (TapLedger): what this touch ended as, from what the tracker was in when the lift came
        final int vbPrev = dev.vibeboard.collect.TapLedger.enter(mPointerId);
        final boolean wGesture = sInGesture, wKeySwipe = mKeySwipeAllowed, wPopup = isShowingPopupKeysPanel(), wDisabled = mIsTrackingForActionDisabled, wGuard = mVbGuard.getLongPressed();
        final Key wKey = mCurrentKey;
        try {
            onUpEventInternalBody(x, y, eventTime);
        } finally {
            dev.vibeboard.collect.TapLedger.leave(vbPrev);
            dev.vibeboard.collect.TapLedger.end(mPointerId, dev.vibeboard.collect.TapLedger.reasonOf(wGesture, wKeySwipe, wPopup, mVbLedgerSlide, mVbLedgerNoise, wDisabled, wGuard, wKey == null, wKey != null && !wKey.isEnabled()));
        }
    }

    private void onUpEventInternalBody(final int x, final int y, final long eventTime) {
        if (mVbRollShadow && !mVbForgiveKept) vbRollShadowUp(x, y, eventTime); // vibeboard: the setting is off: what it would have saved, counted
        // vibeboard: a lift while a deferred long press waits for the allowance is that long press (a deliberate rest of at least the timeout)
        if (mVbGuard.takeDeferPending() && !isShowingPopupKeysPanel() && !mIsTrackingForActionDisabled) onLongPressed();
        vbHoldEnd(); // vibeboard: the long-press picture ends with the finger
        sTimerProxy.cancelKeyTimersOf(this);
        mVbGuard.lifted(mKeyboard != null ? mKeyboard.mMostCommonKeyWidth : 0); // vibeboard: what followed a long press on a letter (counters)
        final boolean isInDraggingFinger = mIsInDraggingFinger;
        final boolean isInSlidingKeyInput = mIsInSlidingKeyInput;
        resetKeySelectionByDraggingFinger();
        mIsDetectingGesture = false;
        final Key currentKey = mCurrentKey;
        // vibeboard: the press that began with the key targets held still for one press is completed (a long press and a symbol hint included; not a modifier or a layout switch)
        if (mVbStaticDown) { mVbStaticDown = false; if (currentKey != null && !currentKey.isModifier()) dev.vibeboard.engine.KeyPriors.oneShotUsed(); }
        mCurrentKey = null;
        final int currentRepeatingKeyCode = mCurrentRepeatingKeyCode;
        mCurrentRepeatingKeyCode = Constants.NOT_A_CODE;
        // Release the last pressed key.
        setReleasedKeyGraphics(currentKey, true);

        if (mInHorizontalSwipe && currentKey.getCode() == KeyCode.DELETE) {
            sListener.onUpWithDeletePointerActive();
        }

        if (isShowingPopupKeysPanel()) {
            if (!mIsTrackingForActionDisabled) {
                // For KeyCode.TOGGLE_FLOATING_KEYBOARD, mPopupKeysPanel.onUpEvent will trigger a cancel MoveEvent, which will result
                // in PointerTrackerQueue.releaseAllPointersOlderThan, which calls onUpEventInternal, thus dispatching the key twice.
                // To prevent the duplicate input, we set mPopupKeysPanel null before calling onUpEvent, so isShowingPopupKeysPanel returns false
                PopupKeysPanel panel = mPopupKeysPanel;
                mPopupKeysPanel = null;
                vbMenuLitEnd(); // vibeboard
                int translatedX = panel.translateX(x);
                int translatedY = panel.translateY(y);
                panel.onUpEvent(translatedX, translatedY, mPointerId, eventTime);
                panel.dismissPopupKeysPanel();
            }
            dismissPopupKeysPanel();
            if (isInSlidingKeyInput)
                callListenerOnFinishSlidingInput();
            return;
        }

        if (mKeySwipeAllowed) {
            // vibeboard: the lift position is the last point of the travel (the touch-up event is not a move): the cursor ends where the travel says
            if (currentKey != null && currentKey.getCode() == Constants.CODE_SPACE && vbSwipeMode(Settings.getValues()) != SpaceSwipeMode.OFF) onKeySwipe(Constants.CODE_SPACE, x, y, eventTime);
            mKeySwipeAllowed = false;
            sInKeySwipe = false;

            // Touchpad mode
            mTouchpadHandler.disableTouchpadMode();

            if (mInHorizontalSwipe || mInVerticalSwipe) {
                mInHorizontalSwipe = false;
                mInVerticalSwipe = false;
                VbTouch.counted(currentKey != null && currentKey.getCode() == KeyCode.DELETE ? Counter.SWIPE_BACKSPACE : Counter.SWIPE_SPACE); // vibeboard
                if (currentKey != null && currentKey.getCode() == Constants.CODE_SPACE && VbSpaceSwipe.INSTANCE.swipeMovedCursor(true, mVbCursorMoved)) VbTouch.counted(Counter.SPACE_SWIPE_CURSOR_MOVED); // vibeboard
                sListener.onEndSpaceSwipe();
                return;
            }
            // vibeboard: a touch that slid at least one step on the space bar and still types a space (how often Instant would have swallowed it)
            if (currentKey != null && currentKey.getCode() == Constants.CODE_SPACE && VbSpaceSwipe.INSTANCE.slideEndedAsSpace(mVbTravel, vbHorizontalStep(Settings.getValues()), false)) VbTouch.counted(Counter.SPACE_SLIDE_TYPED_SPACE);
        }

        if (sInGesture) {
            if (currentKey != null) {
                callListenerOnRelease(currentKey, currentKey.getCode(), true);
            }
            if (mBatchInputArbiter.mayEndBatchInput(
                    eventTime, getActivePointerTrackerCount(), this)) {
                sInGesture = false;
            }
            showGestureTrail();
            return;
        }

        if (mIsTrackingForActionDisabled) {
            return;
        }
        if (currentKey != null && currentKey.isRepeatable()
                && (currentKey.getCode() == currentRepeatingKeyCode) && !isInDraggingFinger) {
            if (currentKey.getCode() == KeyCode.DELETE) callListenerOnRelease(currentKey, KeyCode.DELETE, false); // vibeboard: the held key goes up
            return;
        }
        // vibeboard: the gesture stayed a long press (GestureGuard) and its popup is gone: the lift types nothing (not the key that happens to be under the finger)
        if (mVbGuard.getLongPressed() && sGestureEnabler.shouldHandleGesture()) {
            if (currentKey != null) callListenerOnRelease(currentKey, currentKey.getCode(), true);
            return;
        }
        if (mVbForgiveKept) { // vibeboard: a touch that left every key and still types the space (vb_space_forgiving), if it was a tap
            mVbForgiveKept = false; mVbRollShadow = false;
            if (currentKey != null && currentKey.getCode() == Constants.CODE_SPACE) {
                if (!vbRollTap(x, y, eventTime)) { // a long rest, a motion upward or too far: not a tap, the lift types nothing
                    dev.vibeboard.auto.AutoSpace.rejected(false);
                    callListenerOnRelease(currentKey, currentKey.getCode(), true);
                    return;
                }
                dev.vibeboard.typing.SpaceForgive.count(dev.vibeboard.typing.SpaceForgive.C_KEPT);
                dev.vibeboard.auto.AutoSpace.rescued(false, mVbTapDownEvt, eventTime);
            }
        }
        detectAndSendKey(currentKey, mKeyX, mKeyY, eventTime);
        if (isInSlidingKeyInput) {
            callListenerOnFinishSlidingInput();
        }
    }

    @Override
    public void cancelTrackingForAction() {
        if (isShowingPopupKeysPanel()) {
            return;
        }
        mIsTrackingForActionDisabled = true;
    }

    public boolean isInOperation() {
        return !mIsTrackingForActionDisabled;
    }

    // vibeboard: "Long-press symbols use" (dev.vibeboard.engine.SymbolPos). The pick of a long press on [key] (the tap key, or the key the press was already moved to): where the choice is
    // not in play, or the finger has left the key it went down on, null. Counted once per press.
    private dev.vibeboard.engine.SymbolPos.Pick vbSymbolPick(final Key key) {
        if (key == null || mVbDownKey == null || (key != mVbDownKey && key != mVbSymbolKey)) return null;
        final dev.vibeboard.engine.SymbolPos.Pick pick = mKeyDetector.vbSymbolPick(mVbSymX, mVbSymY, mVbDownKey);
        if (pick != null && !mVbSymCounted) { mVbSymCounted = true; dev.vibeboard.engine.SymbolPos.count(pick, mVbDownKey); }
        return pick;
    }

    // vibeboard: the key whose symbol the long-press timer of a press on [key] is about: the other key, when the choice gives one that has a symbol (the timer must start for it)
    private Key vbSymbolKeyForTimer(final Key key) {
        // a key with no long-press action (the space bar, a digit without popups) is asked under every choice: the long press may be that of a key the press began on (SymbolPos)
        if (key == null || key != mVbDownKey || (dev.vibeboard.engine.SymbolPos.INSTANCE.effective() == dev.vibeboard.engine.SymbolKeys.MOVING && key.getCode() != Constants.CODE_SPACE && key.getPopupKeys() != null)) return key;
        final dev.vibeboard.engine.SymbolPos.Pick pick = mKeyDetector.vbSymbolPick(mVbSymX, mVbSymY, key);
        return pick != null && pick.applied != key && (pick.applied.getPopupKeys() != null || (pick.applied.getCode() == Constants.CODE_SPACE && Settings.getValues().mVbTyping.getSpaceLongPressPicker())) ? pick.applied : key;
    }

    // vibeboard: the long-press picture ends with the finger (the moved letters and key shapes return to the moving picture)
    private void vbHoldEnd() {
        if (!mVbHold) return;
        mVbHold = false;
        dev.vibeboard.engine.SymbolPos.holdEnd();
    }

    public void onLongPressed() {
        final int vbPrev = dev.vibeboard.collect.TapLedger.enter(mPointerId); // vibeboard: the tap ledger
        try {
            onLongPressedBody();
        } finally {
            dev.vibeboard.collect.TapLedger.leave(vbPrev);
        }
    }

    private void onLongPressedBody() {
        sTimerProxy.cancelLongPressTimersOf(this);
        if (isShowingPopupKeysPanel()) {
            return;
        }
        Key key = getKey();
        if (key == null) {
            return;
        }
        // vibeboard: at the timeout (whatever the user set) a finger that is not resting is a word swipe starting: no popup, and no long press for this finger (GestureGuard)
        if (!mVbGuard.restingAt(SystemClock.uptimeMillis(), mKeyboard != null ? mKeyboard.mMostCommonKeyWidth : 0,
                sGestureEnabler.shouldHandleGesture() && mIsDetectingGesture && !sInGesture)) {
            return;
        }
        // vibeboard: "Long-press symbols use": the key whose symbol / popup this long press uses is chosen from the touch-down point by the rule (the tap itself was decided as always).
        // Another key than the tap's: the highlight moves to it, nothing of the tap's key is typed; one that has no symbol: no popup opens, the press stays a tap of its own key.
        final dev.vibeboard.engine.SymbolPos.Pick vbPick = vbSymbolPick(key);
        if (vbPick != null && vbPick.decides()) {
            final Key lp = vbPick.applied;
            if (lp != key) {
                if (lp.getPopupKeys() == null && !(lp.getCode() == Constants.CODE_SPACE && Settings.getValues().mVbTyping.getSpaceLongPressPicker())) return;
                setReleasedKeyGraphics(key, false);
                mCurrentKey = lp;
                mVbSymbolKey = lp;
                key = lp;
                setPressedKeyGraphics(key, SystemClock.uptimeMillis());
            }
        }
        // vibeboard: swipe start allowance: a key that types its single popup character at once waits for the allowance (the timer starts again)
        final int vbAllowance = vbSwipeStartMs();
        if (vbAllowance > 0 && key.hasNoPanelAutoPopupKey()) {
            final int wait = mVbGuard.deferLongPress(SystemClock.uptimeMillis(), Settings.getValues().mKeyLongpressTimeout, vbAllowance);
            if (wait > 0) {
                sTimerProxy.startLongPressTimerOf(this, wait);
                return;
            }
        }
        // vibeboard: the long press is going to happen: what is drawn switches to the rule's picture for as long as it lasts (the moved letters, the key shapes)
        if (vbPick != null && vbPick.choice != dev.vibeboard.engine.SymbolKeys.MOVING && !mVbHold && key.getPopupKeys() != null) { mVbHold = true; dev.vibeboard.engine.SymbolPos.holdStart(vbPick.choice); }
        final int code = key.getCode();
        // vibeboard: holding the space bar does nothing (the finger may go on to slide: the cursor swipe takes over without a jump, and a release
        // types one space, as for a tap). The input method picker only with vb_space_long_press = picker. A space bar with popup keys keeps them.
        if (code == Constants.CODE_SPACE && key.getPopupKeys() == null && !Settings.getValues().mVbTyping.getSpaceLongPressPicker()) return;
        sListener.onLongPressKey(code);
        VbTouch.counted(Counter.POPUP_LONGPRESS); // vibeboard
        if (key.hasNoPanelAutoPopupKey()) {
            cancelKeyTracking();
            final int popupKeyCode = key.getPopupKeys()[0].mCode;
            if (dev.vibeboard.layout.VbLayout.isNumberSymbolKey(key)) dev.vibeboard.layout.VbLayout.numberSymbolPending = true; // vibeboard
            sListener.onPressKey(popupKeyCode, 0, 1, HapticEvent.NO_HAPTICS);
            sListener.onCodeInput(popupKeyCode, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false);
            sListener.onReleaseKey(popupKeyCode, false);
            mVbGuard.longPressFired(); // vibeboard: the gesture stays a long press
            return;
        }
        if (code == KeyCode.LANGUAGE_SWITCH
                || (code == Constants.CODE_SPACE && key.getPopupKeys() == null && Settings.getValues().mSpaceForLangChange && Settings.getValues().mVbTyping.getSpaceLongPressPicker())
        ) {
            // Long pressing the space key invokes IME switcher dialog.
            if (sListener.onCustomRequest(KeyboardActionListener.CustomAction.SHOW_INPUT_METHOD_PICKER)) {
                cancelKeyTracking();
                sListener.onReleaseKey(code, false);
                return;
            }
        }
        if (code == KeyCode.SYMBOL_ALPHA) {
            sListener.onLongPressAlphaSymbolForNumpad();
            return;
        }

        setReleasedKeyGraphics(key, false);
        final PopupKeysPanel popupKeysPanel = sDrawingProxy.showPopupKeysKeyboard(key, this);
        if (popupKeysPanel == null) {
            return;
        }
        final int translatedX = popupKeysPanel.translateX(mLastX);
        final int translatedY = popupKeysPanel.translateY(mLastY);
        popupKeysPanel.onDownEvent(translatedX, translatedY, mPointerId, SystemClock.uptimeMillis());
        mPopupKeysPanel = popupKeysPanel;
        vbMenuLitBegin(key); // vibeboard
        mVbGuard.longPressFired(Settings.getValues().mKeyLongpressTimeout, vbAllowance); // vibeboard: the gesture stays a long press (sliding selects among the popup's entries), final after the allowance
        dev.vibeboard.layout.VbLayout.popupOpened(key); // vibeboard
        if (mKeySwipeAllowed) {
            mKeySwipeAllowed = false;
            sInKeySwipe = false;
        }
    }

    private void cancelKeyTracking() {
        resetKeySelectionByDraggingFinger();
        cancelTrackingForAction();
        setReleasedKeyGraphics(mCurrentKey, true);
        sPointerTrackerQueue.remove(this);
    }

    private void onCancelEvent(final int x, final int y, final long eventTime) {
        if (DEBUG_EVENT) {
            printTouchEvent("onCancelEvt:", x, y, eventTime);
        }

        dev.vibeboard.collect.TapLedger.cancelAll(); // vibeboard: the tap ledger
        dismissAllPopupKeysPanels(); // vibeboard: a canceled touch types nothing: close every menu before the trackers are released (a menu that is still open takes the phantom lift as a choice)
        vbHoldEndAll(); // vibeboard
        cancelBatchInput();
        cancelAllPointerTrackers();
        sPointerTrackerQueue.releaseAllPointers(eventTime);
        onCancelEventInternal();
    }

    private void onCancelEventInternal() {
        vbHoldEnd(); // vibeboard
        mVbStaticDown = false; // vibeboard: a canceled touch is no completed press
        sTimerProxy.cancelKeyTimersOf(this);
        setReleasedKeyGraphics(mCurrentKey, true);
        resetKeySelectionByDraggingFinger();
        dismissPopupKeysPanel();
    }

    private boolean isMajorEnoughMoveToBeOnNewKey(final int x, final int y, final long eventTime,
            final Key newKey) {
        final Key curKey = mCurrentKey;
        if (newKey == curKey) {
            return false;
        }
        if (curKey == null /* && newKey != null */) {
            return true;
        }
        // Here curKey points to the different key from newKey.
        final int keyHysteresisDistanceSquared = mKeyDetector.getKeyHysteresisDistanceSquared(mIsInSlidingKeyInput);
        final int distanceFromKeyEdgeSquared = mKeyDetector.vbSquaredDistanceToEdge(curKey, newKey, x, y); // vibeboard: the edge of the key as the hit regions see it
        if (distanceFromKeyEdgeSquared >= keyHysteresisDistanceSquared) {
            if (DEBUG_MODE) {
                final float distanceToEdgeRatio = (float)Math.sqrt(distanceFromKeyEdgeSquared) / mKeyboard.mMostCommonKeyWidth;
                Log.d(TAG, String.format(Locale.US, "[%d] isMajorEnoughMoveToBeOnNewKey:"
                        +" %.2f key width from key edge", mPointerId, distanceToEdgeRatio));
            }
            return true;
        }
        if (!mIsAllowedDraggingFinger && sTypingTimeRecorder.isInFastTyping(eventTime)
                && mBogusMoveEventDetector.hasTraveledLongDistance(x, y)) {
            if (DEBUG_MODE) {
                final float keyDiagonal = (float)Math.hypot(mKeyboard.mMostCommonKeyWidth, mKeyboard.mMostCommonKeyHeight);
                final float lengthFromDownRatio = mBogusMoveEventDetector.getAccumulatedDistanceFromDownKey() / keyDiagonal;
                Log.d(TAG, String.format(Locale.US, "[%d] isMajorEnoughMoveToBeOnNewKey:"
                        + " %.2f key diagonal from virtual down point", mPointerId, lengthFromDownRatio));
            }
            return true;
        }
        return false;
    }

    private void startLongPressTimer(Key key) {
        key = vbSymbolKeyForTimer(key); // vibeboard: the key whose symbol the long press is about (SymbolPos)
        // Note that we need to cancel all active long press shift and symbol key timers if
        // any whenever we start a new long press timer for both non-shift and shift keys.
        sTimerProxy.cancelLongPressShiftKeyTimer();
        sTimerProxy.cancelLongPressAlphaSymbolKeyTimer();
        if (sInGesture) return;
        if (!mVbGuard.mayLongPress()) return; // vibeboard: a word swipe that has started never turns into a long press
        if (key == null) return;
        if (!key.isLongPressEnabled()) return;
        // Caveat: Please note that isLongPressEnabled() can be true even if the current key
        // doesn't have its popup keys. (e.g. spacebar, globe key) If we are in the dragging finger
        // mode, we will disable long press timer of such key.
        // We always need to start the long press timer if the key has its popup keys regardless of
        // whether or not we are in the dragging finger mode.
        int code = key.getCode();
        if (mIsInDraggingFinger && (code == KeyCode.SHIFT || key.getPopupKeys() == null)) return;
        if (code == KeyCode.SHIFT && sIsShiftLongPressSuppressed) {
            sIsShiftLongPressSuppressed = false;
            return;
        }
        if (code == KeyCode.SYMBOL_ALPHA
            && (!Settings.getValues().mLongPressSymbolsForNumpad
                || mKeyboard.mId.getElement() != KeyboardElement.SYMBOLS
            )
        ) {
            return;
        }

        int delay = getLongPressTimeout(code);
        if (delay <= 0) return;
        sTimerProxy.startLongPressTimerOf(this, delay);
    }

    private int getLongPressTimeout(int code) {
        int longpressTimeout = Settings.getValues().mKeyLongpressTimeout;
        return switch (code) {
            case Constants.CODE_SPACE, KeyCode.SHIFT, KeyCode.SYMBOL_ALPHA
                // We use slightly longer timeout for space, shift-lock, and the numpad long-press.
                -> longpressTimeout * 3 / 2
            ;
            default -> mIsInSlidingKeyInput
                // We use longer timeout for sliding finger input started from a modifier key.
                ? longpressTimeout * 3
                : longpressTimeout
            ;
        };
    }

    private boolean isClearlyInsideKey(final Key key, final int x, final int y) {
        // less than 15% of width from edge
        return x > key.getX() + key.getWidth() * 0.15 && x < key.getX() + key.getWidth() * 0.85
                && y > key.getY() + key.getHeight() * 0.15 && y < key.getY() + key.getHeight() * 0.85;
    }

    // vibeboard: slide opens popup (see SlideOpensPopup). Opens the popup keys panel as if the long-press timer had fired at
    // the finger's position. The counter and haptic of a long press are those of onLongPressed, so the data collection sees a
    // popup use and no key tap (the panel's release path never reaches VbTouch.keyUp). Returns true if the move was consumed.
    private boolean vbSlideMove(final int x, final int y) {
        final Key key = mCurrentKey;
        if (key == null || key != mVbSlideKey || isShowingPopupKeysPanel() || mIsTrackingForActionDisabled) {
            mVbSlideCandidate = false; // the finger already left the key, or the popup is open
            return false;
        }
        if (!SlideOpensPopup.movedFarEnough(x - mStartX, y - mStartY, key.getWidth(), Settings.getValues().mVbStart.getSlideOpensPopupPercent())) return false;
        mVbSlideCandidate = false;
        onMoveKey(x, y); // updates mLastX / mLastY, which the panel is positioned at
        onLongPressed();
        mVbLedgerSlide = isShowingPopupKeysPanel(); // vibeboard: the tap ledger
        return isShowingPopupKeysPanel();
    }

    // vibeboard: Backspace goes at touch-down, so a tap feels immediate and a hold does not wait for the repeat delay. The press haptic
    // is the one tick (onPressKey, as for any key); lifting before the repeat starts sends nothing more (detectAndSendKey), a held key
    // goes on with the repeats as before, and a touch that turns into a delete swipe leaves the character deleted.
    private boolean vbSendBackspaceAtPress(final Key key, final int x, final int y, final long eventTime) {
        if (key.getCode() != KeyCode.DELETE || !key.isEnabled() || sInGesture || mIsTrackingForActionDisabled || mIsInDraggingFinger) return false;
        if (!Settings.getValues().mVbTyping.getBackspaceOnPress()) return false;
        callListenerOnCodeInput(key, KeyCode.DELETE, x, y, eventTime, false);
        return true;
    }

    private void detectAndSendKey(final Key key, final int x, final int y, final long eventTime) {
        if (key == null) {
            callListenerOnCancelInput();
            return;
        }

        final int code = key.getCode();
        VbTouch.keyUp(mPointerId, key, eventTime, mKeyboard); // vibeboard
        if (!(mVbBackspaceSent && code == KeyCode.DELETE)) // vibeboard: already sent at touch-down
            callListenerOnCodeInput(key, code, x, y, eventTime, false);
        callListenerOnRelease(key, code, false);
        if (key.isEnabled()) { // vibeboard: key-release haptic; not reached for repeats, popups, swipes or canceled touches
            helium314.keyboard.latin.AudioAndHapticFeedbackManager.getInstance().performReleaseHaptic();
        }
    }

    private void startRepeatKey(final Key key) {
        if (sInGesture) return;
        if (key == null) return;
        if (!key.isRepeatable()) return;
        // Don't start key repeat when we are in the dragging finger mode.
        if (mIsInDraggingFinger) return;
        final int startRepeatCount = 1;
        // vibeboard: held Backspace turns to words after the key long-press delay (the setting that opens the popups), not the repeat start delay
        final boolean vbWords = key.getCode() == KeyCode.DELETE && Settings.getValues().mVbTyping.getHoldBackspaceWords();
        startKeyRepeatTimer(startRepeatCount, vbWords && Settings.getValues().mKeyLongpressTimeout > 0 ? Settings.getValues().mKeyLongpressTimeout : sParams.mKeyRepeatStartTimeout);
    }

    public void onKeyRepeat(final int code, final int repeatCount) {
        final int vbPrev = dev.vibeboard.collect.TapLedger.enter(mPointerId); // vibeboard: the tap ledger
        try {
            onKeyRepeatBody(code, repeatCount);
        } finally {
            dev.vibeboard.collect.TapLedger.leave(vbPrev);
        }
    }

    private void onKeyRepeatBody(final int code, final int repeatCount) {
        final Key key = getKey();
        if (key == null || key.getCode() != code) {
            mCurrentRepeatingKeyCode = Constants.NOT_A_CODE;
            return;
        }
        mCurrentRepeatingKeyCode = code;
        if (mKeySwipeAllowed) {
            mKeySwipeAllowed = false;
            sInKeySwipe = false;
        }
        mIsDetectingGesture = false;
        final int nextRepeatCount = repeatCount + 1;
        startKeyRepeatTimer(nextRepeatCount, sParams.mKeyRepeatStartTimeout);
        callListenerOnPressAndCheckKeyboardLayoutChange(key, repeatCount);
        VbTouch.counted(Counter.KEY_REPEAT); // vibeboard
        callListenerOnCodeInput(key, code, mKeyX, mKeyY, SystemClock.uptimeMillis(), true);
    }

    private void startKeyRepeatTimer(final int repeatCount, final int startDelay) {
        final int delay = (repeatCount == 1) ? startDelay : sParams.mKeyRepeatInterval;
        sTimerProxy.startKeyRepeatTimerOf(this, repeatCount, delay);
    }

    private void printTouchEvent(final String title, final int x, final int y,
            final long eventTime) {
        final Key key = mKeyDetector.detectHitKey(x, y);
        final String code = (key == null ? "none" : Constants.printableCode(key.getCode()));
        Log.d(TAG, String.format(Locale.US, "[%d]%s%s %4d %4d %5d %s", mPointerId,
                (mIsTrackingForActionDisabled ? "-" : " "), title, x, y, eventTime, code));
    }
}
