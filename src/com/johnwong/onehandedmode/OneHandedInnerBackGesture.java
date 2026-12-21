package com.johnwong.onehandedmode;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.Handler;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

/**
 * Restores inner-edge inward Back gesture on the shrunk One-Handed viewport.
 *
 * On ROMs such as HyperOS / MIUI, GestureStubLeft / GestureStubRight validate touches against
 * full-screen physical edge rects ([0..63] / [W-63..W]). Consequently, the outer edge anchored
 * against the physical bezel keeps working natively (with the stock Back arrow animation), while
 * the shrunk viewport's inner edge (e.g. left edge of right-handed mode, right edge of left-handed
 * mode) is rejected as "outside valid region". This detector complements ONLY that inner edge,
 * pilfering pointers on commit so underlying apps cancel cleanly with zero double-triggering.
 */
final class OneHandedInnerBackGesture {
    interface Callback {
        void pilferPointers();
        boolean isShadeHandlingTouch(long downTime);
    }

    private final Context context;
    private final KeyguardManager keyguardManager;
    private final Handler handler;
    private final Callback callback;
    private final float density;

    private boolean tracking;
    private boolean inwardRight; // true: swipe left->right (right-handed inner left edge); false: right->left
    private boolean fired;
    private long downTime;
    private float downX;
    private float downY;
    private float scaleAtDown;

    OneHandedInnerBackGesture(Context context, Handler handler, Callback callback) {
        this.context = context;
        this.keyguardManager = context.getSystemService(KeyguardManager.class);
        this.handler = handler;
        this.callback = callback;
        this.density = context.getResources().getDisplayMetrics().density;
    }

    void reset() {
        tracking = false;
        fired = false;
    }

    void onMotionEvent(MotionEvent event, int screenW, int screenH, float scale, boolean anchorRight) {
        if (screenW < 320 || screenH <= screenW || scale <= 0.1f || scale >= 0.99f) return;
        if (!event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) return;
        if (event.getPointerCount() > 1) {
            reset();
            return;
        }

        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL) {
            reset();
            return;
        }

        float rx = event.getRawX();
        float ry = event.getRawY();

        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                reset();
                downTime = event.getDownTime();
                if (isKeyguardLocked()) return;

                float top = Math.round(screenH * (1f - scale));
                float effScale = 1f - top / screenH;
                float left = anchorRight ? screenW * (1f - effScale) : 0f;
                float right = left + screenW * effScale;

                // Stay clear of shrunk StatusBar (top 48dp) and bottom nav zone (bottom 34dp)
                float minY = top + 48f * density * effScale;
                float maxY = screenH - 34f * density * effScale;
                if (ry < minY || ry > maxY) return;

                // Inner edge hit band: slightly spills 6dp into blank side for thumb forgiveness,
                // and extends 24dp*effScale inside the shrunk viewport edge.
                float outerPad = 6f * density;
                float innerBand = 24f * density * effScale;
                if (anchorRight) {
                    if (rx >= left - outerPad && rx <= left + innerBand) {
                        tracking = true;
                        inwardRight = true;
                    }
                } else {
                    if (rx >= right - innerBand && rx <= right + outerPad) {
                        tracking = true;
                        inwardRight = false;
                    }
                }
                if (tracking) {
                    downX = rx;
                    downY = ry;
                    scaleAtDown = effScale;
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                if (!tracking || fired) return;
                if (callback != null && callback.isShadeHandlingTouch(downTime)) {
                    reset();
                    return;
                }
                float dx = rx - downX;
                float dy = ry - downY;
                float cancelY = Math.max(18f * density, 32f * density * scaleAtDown);
                if (Math.abs(dy) > cancelY && Math.abs(dy) > Math.abs(dx) * 1.15f) {
                    reset();
                    return;
                }
                float triggerX = Math.max(26f * density, 52f * density * scaleAtDown);
                boolean hit = inwardRight ? (dx >= triggerX) : (dx <= -triggerX);
                if (hit && Math.abs(dx) > Math.abs(dy) * 1.55f) {
                    fired = true;
                    if (callback != null) {
                        try { callback.pilferPointers(); } catch (Throwable ignored) {}
                    }
                    InputKeyInjector.vibrateConfirm(context);
                    handler.post(() -> InputKeyInjector.injectWithSystemFallback(context, KeyEvent.KEYCODE_BACK));
                }
                break;
            }
            case MotionEvent.ACTION_UP:
                reset();
                break;
            default:
                break;
        }
    }

    private boolean isKeyguardLocked() {
        try {
            return keyguardManager != null && keyguardManager.isKeyguardLocked();
        } catch (Throwable ignored) {
            return false;
        }
    }
}
