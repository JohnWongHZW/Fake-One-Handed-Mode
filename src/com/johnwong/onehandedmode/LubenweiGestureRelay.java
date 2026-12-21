package com.johnwong.onehandedmode;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.Handler;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

/**
 * Full-screen edge gesture & black-region touch shield for Lubenwei camera-side landscape mode.
 *
 * Runs on SystemUI's highest-priority [Gesture Monitor] onehanded-touch InputMonitor so it can:
 *   1. Pilfer & absorb accidental touches in the right 2/3 pure-black area (preventing portrait
 *      swipe-up / palm touches from reaching Launcher or apps).
 *   2. Deliver crisp, phone-proportioned Back (left/right edges) and Home / Recents (bottom edge)
 *      gestures while calling pilferPointers() once a gesture commits so underlying apps cleanly
 *      receive ACTION_CANCEL with zero double-triggering.
 *   3. Stand down on bottom swipe-up whenever NotificationShade / Control Center / Keyguard is
 *      handling the touch, letting SystemUI's transformed MotionEvent natively close or unlock.
 *
 * Top-edge Control Center & Notification Shade pull-down are handled 100% natively by SystemUI
 * through View.dispatchPointerEvent coordinate mapping (true finger-tracking expansion).
 */
final class LubenweiGestureRelay {
    interface Callback {
        void pilferPointers();
        boolean isShadeHandlingTouch(long downTime);
    }

    private static final int EDGE_NONE = 0;
    private static final int EDGE_BOTTOM = 1;
    private static final int EDGE_LEFT = 2;
    private static final int EDGE_RIGHT = 3;

    private static final long RECENTS_HOLD_MS = 240L;

    private final Context context;
    private final Handler handler;
    private final Callback callback;
    private final float density;

    private int activeEdge = EDGE_NONE;
    private boolean pilfered;
    private boolean fired;
    private boolean recentsScheduled;
    private boolean inBlackShield;
    private long downTime;
    private float downU;
    private float downV;
    private float lastU;
    private float lastV;
    private float holdAnchorU;
    private float holdAnchorV;

    private final Runnable recentsHoldTask = new Runnable() {
        @Override public void run() {
            recentsScheduled = false;
            if (activeEdge != EDGE_BOTTOM || fired) return;
            if (isShadeOrKeyguardBlocking(downTime)) {
                reset();
                return;
            }
            float du = lastU - downU;
            float dv = lastV - downV;
            float minUp = 72f * density;
            if (dv <= -minUp && Math.abs(dv) > Math.abs(du) * 1.4f) {
                fired = true;
                claimPilfer();
                vibrateLight();
                injectKey(KeyEvent.KEYCODE_APP_SWITCH);
            }
        }
    };

    LubenweiGestureRelay(Context context, Handler handler, Callback callback) {
        this.context = context;
        this.handler = handler;
        this.callback = callback;
        this.density = context.getResources().getDisplayMetrics().density;
    }

    void reset() {
        handler.removeCallbacks(recentsHoldTask);
        activeEdge = EDGE_NONE;
        pilfered = false;
        fired = false;
        recentsScheduled = false;
        inBlackShield = false;
    }

    void onMotionEvent(MotionEvent event, int width, int height) {
        if (width < 320 || height <= width) return;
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

        float s = Geometry.lubenweiScale(width, height);
        float targetX = Geometry.lubenweiTargetX(width, height);
        float physX = event.getRawX();
        float physY = event.getRawY();
        float u = physY / s;
        float v = (targetX - physX) / s;

        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                reset();
                downTime = event.getDownTime();
                // Shield the right 2/3 pure-black area (leaving a comfortable 28dp physical margin
                // past the viewport's right edge so right-edge inward Back swipes stay effortless).
                float blackShieldPhysY = s * width + 28f * density;
                if (physY > blackShieldPhysY) {
                    inBlackShield = true;
                    claimPilfer();
                    return;
                }
                // Also ignore touches outside left/top/bottom physical borders beyond small tolerance
                float outerTol = 32f * density;
                if (u < -outerTol || v < -outerTol || v > height + outerTol) {
                    return;
                }

                // Never intercept gestures while lockscreen is active; let transformed NotificationShade handle unlock
                if (isKeyguardLocked()) {
                    return;
                }

                downU = lastU = holdAnchorU = u;
                downV = lastV = holdAnchorV = v;

                // True phone-proportioned edge bands (in logical portrait pixels):
                // - Status bar top zone: 48dp (144px on 3x) -> untouched here, handled natively by StatusBarWindowView
                // - Bottom nav gesture zone: 34dp (102px) -> below app bottom tabs, zero mis-taps
                // - Left/Right back zones: 26dp (78px) inward, plus comfortable right-side outer margin into black border
                float topSafe = 48f * density;
                float bottomBand = 34f * density;
                float sideBand = 26f * density;

                if (v >= height - bottomBand && u >= 0f && u <= width) {
                    activeEdge = EDGE_BOTTOM;
                } else if (u <= sideBand && v > topSafe && v < height - bottomBand) {
                    activeEdge = EDGE_LEFT;
                } else if (u >= width - sideBand && v > topSafe && v < height - bottomBand) {
                    activeEdge = EDGE_RIGHT;
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                if (inBlackShield || activeEdge == EDGE_NONE || fired) return;
                lastU = u;
                lastV = v;
                float du = u - downU;
                float dv = v - downV;

                if (activeEdge == EDGE_LEFT) {
                    // Cancel if user is clearly scrolling vertically along the edge
                    if (Math.abs(dv) > 36f * density && Math.abs(dv) > Math.abs(du) * 1.2f) {
                        reset();
                        return;
                    }
                    if (du >= 64f * density && Math.abs(du) > Math.abs(dv) * 1.55f) {
                        fired = true;
                        claimPilfer();
                        vibrateLight();
                        injectKey(KeyEvent.KEYCODE_BACK);
                    }
                } else if (activeEdge == EDGE_RIGHT) {
                    if (Math.abs(dv) > 36f * density && Math.abs(dv) > Math.abs(du) * 1.2f) {
                        reset();
                        return;
                    }
                    if (du <= -64f * density && Math.abs(du) > Math.abs(dv) * 1.55f) {
                        fired = true;
                        claimPilfer();
                        vibrateLight();
                        injectKey(KeyEvent.KEYCODE_BACK);
                    }
                } else if (activeEdge == EDGE_BOTTOM) {
                    // If Control Center / Notification Shade is expanded, let native swipe-up dismiss it
                    if (isShadeOrKeyguardBlocking(downTime)) {
                        reset();
                        return;
                    }
                    // Cancel if user swipes horizontally or downward
                    if (dv > 24f * density || (Math.abs(du) > 48f * density && Math.abs(du) >= Math.abs(dv))) {
                        reset();
                        return;
                    }
                    // Once clearly dragging upward from the bottom edge, pilfer so underlying app doesn't scroll
                    if (!pilfered && dv <= -44f * density && Math.abs(dv) > Math.abs(du) * 1.6f) {
                        claimPilfer();
                    }
                    float minUp = 76f * density;
                    if (dv <= -minUp && Math.abs(dv) > Math.abs(du) * 1.4f) {
                        float moveFromHold = (float) Math.hypot(u - holdAnchorU, v - holdAnchorV);
                        if (!recentsScheduled || moveFromHold > 22f * density) {
                            holdAnchorU = u;
                            holdAnchorV = v;
                            handler.removeCallbacks(recentsHoldTask);
                            recentsScheduled = true;
                            handler.postDelayed(recentsHoldTask, RECENTS_HOLD_MS);
                        }
                    } else if (recentsScheduled) {
                        handler.removeCallbacks(recentsHoldTask);
                        recentsScheduled = false;
                    }
                }
                break;
            }
            case MotionEvent.ACTION_UP: {
                if (activeEdge == EDGE_BOTTOM && !fired && !isShadeOrKeyguardBlocking(downTime)) {
                    float du = u - downU;
                    float dv = v - downV;
                    if (dv <= -76f * density && Math.abs(dv) > Math.abs(du) * 1.4f) {
                        fired = true;
                        claimPilfer();
                        vibrateLight();
                        injectKey(KeyEvent.KEYCODE_HOME);
                    }
                }
                reset();
                break;
            }
            default:
                break;
        }
    }

    private void claimPilfer() {
        if (pilfered) return;
        pilfered = true;
        if (callback != null) {
            try {
                callback.pilferPointers();
            } catch (Throwable ignored) {}
        }
    }

    private boolean isKeyguardLocked() {
        try {
            KeyguardManager km = context.getSystemService(KeyguardManager.class);
            return km != null && km.isKeyguardLocked();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isShadeOrKeyguardBlocking(long downTimeMs) {
        if (isKeyguardLocked()) return true;
        return callback != null && callback.isShadeHandlingTouch(downTimeMs);
    }

    private void injectKey(int keyCode) {
        handler.post(() -> InputKeyInjector.injectWithSystemFallback(context, keyCode));
    }

    private void vibrateLight() {
        InputKeyInjector.vibrateConfirm(context);
    }
}
