package com.johnwong.onehandedmode;

import android.content.Context;
import android.content.res.Resources;
import android.os.Handler;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

/**
 * Bottom-edge horizontal swipe-and-hold gesture: swipe along the bottom edge and pause to shrink the
 * screen into the corresponding bottom-left or bottom-right corner.
 *
 * Regular fast horizontal swipes finish with ACTION_UP before the hold timer fires, so native
 * quick-switch-app gestures remain completely untouched.
 */
final class BottomSwipeHoldGesture {
    interface Callback {
        boolean canStart();
        boolean isEnabled();
        int getHoldDurationMs();
        void pilferPointers();
        void startOneHanded(boolean anchorRight);
    }

    private final Context context;
    private final Handler handler;
    private final Callback callback;
    private final boolean vibrateOnTrigger;
    private final float density;
    private final float touchSlop;
    private final float minSwipeDistance;
    private final float holdJitterRadiusSq;
    private final float maxUpwardCancelPx;
    private final float edgeExcludePx;
    private final int navGestureHeightRes;

    private boolean tracking;
    private boolean horizontalEngaged;
    private boolean triggered;
    private boolean targetRight;
    private volatile long lastTriggerAt;
    private float downX;
    private float downY;
    private float holdAnchorX;
    private float holdAnchorY;

    private final Runnable holdRunnable = new Runnable() {
        @Override public void run() {
            if (!tracking || !horizontalEngaged || triggered) return;
            if (!callback.isEnabled() || !callback.canStart()) {
                reset();
                return;
            }
            triggered = true;
            lastTriggerAt = SystemClock.elapsedRealtime();
            tracking = false;
            horizontalEngaged = false;
            try {
                callback.pilferPointers();
            } catch (Throwable t) {
                Diagnostics.add("横滑停顿 pilferPointers 失败: " + Diagnostics.concise(t));
            }
            if (vibrateOnTrigger) vibrateConfirm();
            Diagnostics.add("底部横滑停顿触发单手模式: " + (targetRight ? "右下(右手)" : "左下(左手)"));
            callback.startOneHanded(targetRight);
        }
    };

    boolean wasTriggeredRecently(long windowMs) {
        long at = lastTriggerAt;
        return at > 0L && (SystemClock.elapsedRealtime() - at) <= windowMs;
    }

    BottomSwipeHoldGesture(Context context, Handler handler, Callback callback) {
        this(context, handler, callback, true);
    }

    BottomSwipeHoldGesture(Context context, Handler handler, Callback callback, boolean vibrateOnTrigger) {
        this.context = context;
        this.handler = handler;
        this.callback = callback;
        this.vibrateOnTrigger = vibrateOnTrigger;
        Resources res = context.getResources();
        this.density = res.getDisplayMetrics().density;
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        this.minSwipeDistance = Math.max(touchSlop * 1.5f, 22f * density);
        float jitter = Math.max(touchSlop * 0.5f, 8f * density);
        this.holdJitterRadiusSq = jitter * jitter;
        this.maxUpwardCancelPx = 56f * density;
        this.edgeExcludePx = 14f * density;
        this.navGestureHeightRes = res.getIdentifier("navigation_bar_gesture_height", "dimen", "android");
    }

    void onMotionEvent(MotionEvent event, int displayWidth, int displayHeight) {
        int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                reset();
                if (!callback.isEnabled()
                        || !event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                        || event.getPointerCount() != 1
                        || !callback.canStart()) {
                    return;
                }
                downX = event.getRawX();
                downY = event.getRawY();
                int bottomBand = Math.max(dimensionOrDefault(navGestureHeightRes, 32), Math.round(42f * density));
                boolean inBottomBand = downY >= Math.max(0, displayHeight - bottomBand) && downY <= displayHeight;
                boolean awayFromSideBack = downX >= edgeExcludePx && downX <= (displayWidth - edgeExcludePx);
                tracking = inBottomBand && awayFromSideBack;
                break;

            case MotionEvent.ACTION_MOVE:
                if (!tracking || triggered) return;
                if (!callback.isEnabled() || !callback.canStart()) {
                    reset();
                    return;
                }
                float x = event.getRawX();
                float y = event.getRawY();
                float dx = x - downX;
                float dy = y - downY;

                // If user drags clearly upward into Home/Recents gesture, immediately stand down.
                if (-dy > maxUpwardCancelPx) {
                    reset();
                    return;
                }

                if (!horizontalEngaged) {
                    float absDx = Math.abs(dx);
                    float absDy = Math.abs(dy);
                    if (absDy > touchSlop * 1.6f && absDy >= absDx) {
                        // Clearly vertical swipe (pull-down or swipe-up), do not interfere.
                        reset();
                        return;
                    }
                    if (absDx >= minSwipeDistance && absDx > absDy * 1.35f) {
                        horizontalEngaged = true;
                        targetRight = dx > 0f;
                        holdAnchorX = x;
                        holdAnchorY = y;
                        scheduleHoldTimer();
                    }
                } else {
                    // Allow user to reverse swipe direction before hold triggers.
                    if (Math.abs(dx) >= minSwipeDistance) {
                        targetRight = dx > 0f;
                    }
                    float moveX = x - holdAnchorX;
                    float moveY = y - holdAnchorY;
                    if (moveX * moveX + moveY * moveY > holdJitterRadiusSq) {
                        // Finger is still actively moving -> reset pause timer.
                        holdAnchorX = x;
                        holdAnchorY = y;
                        scheduleHoldTimer();
                    }
                }
                break;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_POINTER_DOWN:
                reset();
                break;
            default:
                break;
        }
    }

    private void scheduleHoldTimer() {
        handler.removeCallbacks(holdRunnable);
        int delay = Geometry.clampHoldMs(callback.getHoldDurationMs());
        handler.postDelayed(holdRunnable, delay);
    }

    void vibrateConfirm() {
        try {
            Vibrator v = context.getSystemService(Vibrator.class);
            if (v != null && v.hasVibrator()) {
                v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK));
            }
        } catch (Throwable ignored) {}
    }

    private int dimensionOrDefault(int resId, int defaultDp) {
        int px = 0;
        if (resId != 0) {
            try {
                px = context.getResources().getDimensionPixelSize(resId);
            } catch (Throwable ignored) {}
        }
        return px > 0 ? px : Math.round(defaultDp * density);
    }

    void reset() {
        handler.removeCallbacks(holdRunnable);
        tracking = false;
        horizontalEngaged = false;
        triggered = false;
    }
}
