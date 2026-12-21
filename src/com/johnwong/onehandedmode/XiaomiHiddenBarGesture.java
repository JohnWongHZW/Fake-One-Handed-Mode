package com.johnwong.onehandedmode;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.os.Handler;
import android.provider.Settings;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

/**
 * Restores bottom pull-down entry when Xiaomi hides the gesture bar (hide_gesture_line=1),
 * adapted from wushidia/OnehandedMode XiaomiHiddenBarGesture.
 */
final class XiaomiHiddenBarGesture {
    interface Callback {
        boolean canStart();
        boolean isEnabled();
        void pilferPointers();
        void startOneHanded(boolean anchorRight);
    }

    private static final String HIDE_GESTURE_LINE = "hide_gesture_line";
    private static final String FORCE_FSG_NAV_BAR = "force_fsg_nav_bar";
    private static final float SQRT_3 = (float) Math.sqrt(3.0);

    private final ContentResolver resolver;
    private final Resources resources;
    private final Callback callback;
    private final int navModeRes;
    private final int navHeightRes;
    private final int largerNavHeightRes;
    private final float squaredSlop;

    private boolean hidden;
    private int forceFsgNavigation = -1;
    private boolean tracking;
    private boolean claimed;
    private float downX;
    private float downY;
    private float activationTop;

    XiaomiHiddenBarGesture(Context context, Handler handler, Callback callback) {
        this.resolver = context.getContentResolver();
        this.resources = context.getResources();
        this.callback = callback;
        this.navModeRes = resources.getIdentifier("config_navBarInteractionMode", "integer", "android");
        this.navHeightRes = resources.getIdentifier("navigation_bar_gesture_height", "dimen", "android");
        this.largerNavHeightRes = resources.getIdentifier("navigation_bar_gesture_larger_height", "dimen", "android");
        float slop = ViewConfiguration.get(context).getScaledTouchSlop();
        this.squaredSlop = slop * slop;

        ContentObserver observer = new ContentObserver(handler) {
            @Override public void onChange(boolean selfChange) {
                refreshSettings();
            }
        };
        try {
            resolver.registerContentObserver(Settings.Global.getUriFor(HIDE_GESTURE_LINE), false, observer);
            resolver.registerContentObserver(Settings.Global.getUriFor(FORCE_FSG_NAV_BAR), false, observer);
        } catch (Throwable ignored) {}
        refreshSettings();
    }

    void onMotionEvent(MotionEvent event, int displayWidth, int displayHeight) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                reset();
                if (!callback.isEnabled()
                        || !hidden
                        || !event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                        || event.getPointerCount() != 1
                        || !isGestureNavigation()
                        || !callback.canStart()) {
                    return;
                }
                downX = event.getRawX();
                downY = event.getRawY();
                int bottomHeight = dimensionOrDefault(navHeightRes, 24);
                int startHeight = Math.max(bottomHeight, dimensionOrDefault(largerNavHeightRes, 80));
                activationTop = Math.max(0, displayHeight - bottomHeight);
                tracking = downY >= Math.max(0, displayHeight - startHeight) && downY < displayHeight;
                break;

            case MotionEvent.ACTION_MOVE:
                if (!tracking) return;
                if (!callback.isEnabled() || !hidden || !isGestureNavigation() || !callback.canStart()) {
                    reset();
                    return;
                }
                if (!claimed) {
                    float dx = event.getRawX() - downX;
                    float dy = event.getRawY() - downY;
                    if (dx * dx + dy * dy > squaredSlop) {
                        if (dy <= 0f || Math.abs(dx) >= dy * SQRT_3) {
                            reset();
                        } else if (event.getRawY() >= activationTop) {
                            claimed = true;
                            try {
                                callback.pilferPointers();
                            } catch (Throwable ignored) {}
                        }
                    }
                }
                break;

            case MotionEvent.ACTION_UP:
                boolean start = tracking && claimed && callback.isEnabled() && hidden
                        && isGestureNavigation()
                        && event.getRawY() >= Math.max(downY, activationTop)
                        && callback.canStart();
                boolean anchorRight = downX >= displayWidth / 2f;
                reset();
                if (start) {
                    Diagnostics.add("隐藏小白条底部下拉触发单手模式: " + (anchorRight ? "右手" : "左手"));
                    callback.startOneHanded(anchorRight);
                }
                break;

            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_POINTER_DOWN:
                reset();
                break;
            default:
                break;
        }
    }

    private void refreshSettings() {
        try {
            hidden = Settings.Global.getInt(resolver, HIDE_GESTURE_LINE, 0) == 1;
            forceFsgNavigation = Settings.Global.getInt(resolver, FORCE_FSG_NAV_BAR, -1);
        } catch (Throwable ignored) {}
        reset();
    }

    private boolean isGestureNavigation() {
        if (forceFsgNavigation >= 0) return forceFsgNavigation == 1;
        return navModeRes != 0 && resources.getInteger(navModeRes) == 2;
    }

    private int dimensionOrDefault(int resId, int defaultDp) {
        int px = 0;
        if (resId != 0) {
            try {
                px = resources.getDimensionPixelSize(resId);
            } catch (Throwable ignored) {}
        }
        return px > 0 ? px : Math.round(defaultDp * resources.getDisplayMetrics().density);
    }

    void reset() {
        tracking = false;
        claimed = false;
    }
}
