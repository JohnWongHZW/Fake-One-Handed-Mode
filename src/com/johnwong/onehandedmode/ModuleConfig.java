package com.johnwong.onehandedmode;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import java.util.Map;
import java.util.UUID;

/** Unified configuration model for both One-Handed Mode and Top Window Mode. */
public final class ModuleConfig {
    public final int percent;
    public final boolean left;
    public final String scaleChangeId;
    public final int scaleChangeBoot;
    public final long scaleChangeTime;
    public final boolean gestureSwipeHold;
    public final int swipeHoldMs;
    public final boolean gesturePullDown;
    public final boolean sideGestures;
    public final boolean exitDoubleTap;
    public final boolean showSettingsBtn;
    public final boolean keepNavGestures;
    public final int bgStyle;

    public final boolean topWindowMuteMedia;
    public final boolean topWindowDisableAutoBrightness;
    public final boolean topWindowDisableWifi;
    public final boolean topWindowDisableBluetooth;
    public final boolean topWindowDisableLocation;
    public final boolean topWindowBypassKeyguard;

    private ModuleConfig(
            int percent, boolean left, String scaleChangeId, int scaleChangeBoot, long scaleChangeTime,
            boolean gestureSwipeHold, int swipeHoldMs, boolean gesturePullDown, boolean sideGestures,
            boolean exitDoubleTap, boolean showSettingsBtn, boolean keepNavGestures, int bgStyle,
            boolean topWindowMuteMedia, boolean topWindowDisableAutoBrightness, boolean topWindowDisableWifi,
            boolean topWindowDisableBluetooth, boolean topWindowDisableLocation, boolean topWindowBypassKeyguard) {
        this.percent = Geometry.clampPercent(percent);
        this.left = left;
        this.scaleChangeId = scaleChangeId == null ? "" : scaleChangeId;
        this.scaleChangeBoot = scaleChangeBoot;
        this.scaleChangeTime = scaleChangeTime;
        this.gestureSwipeHold = gestureSwipeHold;
        this.swipeHoldMs = Geometry.clampHoldMs(swipeHoldMs);
        this.gesturePullDown = gesturePullDown;
        this.sideGestures = sideGestures;
        this.exitDoubleTap = exitDoubleTap;
        this.showSettingsBtn = showSettingsBtn;
        this.keepNavGestures = keepNavGestures;
        this.bgStyle = (bgStyle == Protocol.BG_BLUR_WALLPAPER)
                ? Protocol.BG_BLUR_WALLPAPER : Protocol.BG_BLACK;
        this.topWindowMuteMedia = topWindowMuteMedia;
        this.topWindowDisableAutoBrightness = topWindowDisableAutoBrightness;
        this.topWindowDisableWifi = topWindowDisableWifi;
        this.topWindowDisableBluetooth = topWindowDisableBluetooth;
        this.topWindowDisableLocation = topWindowDisableLocation;
        this.topWindowBypassKeyguard = topWindowBypassKeyguard;
    }

    public boolean hasAnyTopWindowHardwareGuard() {
        return topWindowMuteMedia
                || topWindowDisableAutoBrightness
                || topWindowDisableWifi
                || topWindowDisableBluetooth
                || topWindowDisableLocation;
    }

    public ScaleMemory.Selection toScaleSelection() {
        return new ScaleMemory.Selection(
                percent,
                scaleChangeId,
                new ScaleMemory.WriteStamp(scaleChangeBoot, scaleChangeTime));
    }

    public static ModuleConfig defaults() {
        boolean guardDef = Protocol.DEFAULT_TOP_WINDOW_GUARD;
        return new ModuleConfig(
                Protocol.DEFAULT_PERCENT, false, "", -1, 0L,
                true, Protocol.DEFAULT_HOLD_MS, true, true,
                true, true, true, Protocol.BG_BLACK,
                guardDef, guardDef, guardDef, guardDef, guardDef, guardDef);
    }

    public static ModuleConfig fromPreferences(SharedPreferences prefs) {
        if (prefs == null) return defaults();
        Map<String, ?> map;
        try {
            map = prefs.getAll();
        } catch (Throwable ignored) {
            return defaults();
        }
        boolean guardDef = Protocol.DEFAULT_TOP_WINDOW_GUARD;
        return new ModuleConfig(
                intOf(map, Protocol.KEY_PERCENT, Protocol.DEFAULT_PERCENT),
                "left".equals(strOf(map, Protocol.KEY_SIDE, "right")),
                strOf(map, Protocol.KEY_SCALE_CHANGE_ID, ""),
                intOf(map, Protocol.KEY_SCALE_CHANGE_BOOT, -1),
                longOf(map, Protocol.KEY_SCALE_CHANGE_TIME, 0L),
                boolOf(map, Protocol.KEY_GESTURE_SWIPE_HOLD, true),
                intOf(map, Protocol.KEY_SWIPE_HOLD_MS, Protocol.DEFAULT_HOLD_MS),
                boolOf(map, Protocol.KEY_GESTURE_PULL_DOWN, true),
                boolOf(map, Protocol.KEY_SIDE_GESTURES, true),
                boolOf(map, Protocol.KEY_EXIT_DOUBLE_TAP, true),
                boolOf(map, Protocol.KEY_SHOW_SETTINGS_BTN, true),
                boolOf(map, Protocol.KEY_KEEP_NAV_GESTURES, true),
                intOf(map, Protocol.KEY_BG_STYLE, Protocol.BG_BLACK),
                boolOf(map, Protocol.KEY_TOP_WINDOW_MUTE_MEDIA, guardDef),
                boolOf(map, Protocol.KEY_TOP_WINDOW_DISABLE_AUTO_BRIGHTNESS, guardDef),
                boolOf(map, Protocol.KEY_TOP_WINDOW_DISABLE_WIFI, guardDef),
                boolOf(map, Protocol.KEY_TOP_WINDOW_DISABLE_BLUETOOTH, guardDef),
                boolOf(map, Protocol.KEY_TOP_WINDOW_DISABLE_LOCATION, guardDef),
                boolOf(map, Protocol.KEY_TOP_WINDOW_BYPASS_KEYGUARD, guardDef));
    }

    public static ModuleConfig fromBundle(Bundle b, ModuleConfig fallback) {
        if (b == null) return fallback;
        return new ModuleConfig(
                b.getInt(Protocol.KEY_PERCENT, fallback.percent),
                b.containsKey(Protocol.KEY_SIDE) ? "left".equals(b.getString(Protocol.KEY_SIDE)) : fallback.left,
                b.getString(Protocol.KEY_SCALE_CHANGE_ID, fallback.scaleChangeId),
                b.getInt(Protocol.KEY_SCALE_CHANGE_BOOT, fallback.scaleChangeBoot),
                b.getLong(Protocol.KEY_SCALE_CHANGE_TIME, fallback.scaleChangeTime),
                b.getBoolean(Protocol.KEY_GESTURE_SWIPE_HOLD, fallback.gestureSwipeHold),
                b.getInt(Protocol.KEY_SWIPE_HOLD_MS, fallback.swipeHoldMs),
                b.getBoolean(Protocol.KEY_GESTURE_PULL_DOWN, fallback.gesturePullDown),
                b.getBoolean(Protocol.KEY_SIDE_GESTURES, fallback.sideGestures),
                b.getBoolean(Protocol.KEY_EXIT_DOUBLE_TAP, fallback.exitDoubleTap),
                b.getBoolean(Protocol.KEY_SHOW_SETTINGS_BTN, fallback.showSettingsBtn),
                b.getBoolean(Protocol.KEY_KEEP_NAV_GESTURES, fallback.keepNavGestures),
                b.getInt(Protocol.KEY_BG_STYLE, fallback.bgStyle),
                b.getBoolean(Protocol.KEY_TOP_WINDOW_MUTE_MEDIA, fallback.topWindowMuteMedia),
                b.getBoolean(Protocol.KEY_TOP_WINDOW_DISABLE_AUTO_BRIGHTNESS, fallback.topWindowDisableAutoBrightness),
                b.getBoolean(Protocol.KEY_TOP_WINDOW_DISABLE_WIFI, fallback.topWindowDisableWifi),
                b.getBoolean(Protocol.KEY_TOP_WINDOW_DISABLE_BLUETOOTH, fallback.topWindowDisableBluetooth),
                b.getBoolean(Protocol.KEY_TOP_WINDOW_DISABLE_LOCATION, fallback.topWindowDisableLocation),
                b.getBoolean(Protocol.KEY_TOP_WINDOW_BYPASS_KEYGUARD, fallback.topWindowBypassKeyguard));
    }

    public Bundle toBundle() {
        Bundle b = new Bundle();
        b.putInt(Protocol.KEY_PERCENT, percent);
        b.putString(Protocol.KEY_SIDE, left ? "left" : "right");
        b.putString(Protocol.KEY_SCALE_CHANGE_ID, scaleChangeId);
        b.putInt(Protocol.KEY_SCALE_CHANGE_BOOT, scaleChangeBoot);
        b.putLong(Protocol.KEY_SCALE_CHANGE_TIME, scaleChangeTime);
        b.putBoolean(Protocol.KEY_GESTURE_SWIPE_HOLD, gestureSwipeHold);
        b.putInt(Protocol.KEY_SWIPE_HOLD_MS, swipeHoldMs);
        b.putBoolean(Protocol.KEY_GESTURE_PULL_DOWN, gesturePullDown);
        b.putBoolean(Protocol.KEY_SIDE_GESTURES, sideGestures);
        b.putBoolean(Protocol.KEY_EXIT_DOUBLE_TAP, exitDoubleTap);
        b.putBoolean(Protocol.KEY_SHOW_SETTINGS_BTN, showSettingsBtn);
        b.putBoolean(Protocol.KEY_KEEP_NAV_GESTURES, keepNavGestures);
        b.putInt(Protocol.KEY_BG_STYLE, bgStyle);
        b.putBoolean(Protocol.KEY_TOP_WINDOW_MUTE_MEDIA, topWindowMuteMedia);
        b.putBoolean(Protocol.KEY_TOP_WINDOW_DISABLE_AUTO_BRIGHTNESS, topWindowDisableAutoBrightness);
        b.putBoolean(Protocol.KEY_TOP_WINDOW_DISABLE_WIFI, topWindowDisableWifi);
        b.putBoolean(Protocol.KEY_TOP_WINDOW_DISABLE_BLUETOOTH, topWindowDisableBluetooth);
        b.putBoolean(Protocol.KEY_TOP_WINDOW_DISABLE_LOCATION, topWindowDisableLocation);
        b.putBoolean(Protocol.KEY_TOP_WINDOW_BYPASS_KEYGUARD, topWindowBypassKeyguard);
        return b;
    }

    public static ScaleMemory.WriteStamp createWriteStamp(Context context) {
        int boot = -1;
        try {
            boot = Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        } catch (Throwable ignored) {}
        return new ScaleMemory.WriteStamp(boot, SystemClock.elapsedRealtimeNanos());
    }

    public static void writeScale(Context context, SharedPreferences prefs, int percent) {
        if (prefs == null) return;
        ScaleMemory.WriteStamp stamp = createWriteStamp(context);
        prefs.edit()
                .putInt(Protocol.KEY_PERCENT, Geometry.clampPercent(percent))
                .putString(Protocol.KEY_SCALE_CHANGE_ID, UUID.randomUUID().toString())
                .putInt(Protocol.KEY_SCALE_CHANGE_BOOT, stamp.boot)
                .putLong(Protocol.KEY_SCALE_CHANGE_TIME, stamp.time)
                .commit();
    }

    private static int intOf(Map<String, ?> map, String key, int def) {
        Object v = map.get(key);
        return v instanceof Number ? ((Number) v).intValue() : def;
    }

    private static long longOf(Map<String, ?> map, String key, long def) {
        Object v = map.get(key);
        return v instanceof Number ? ((Number) v).longValue() : def;
    }

    private static boolean boolOf(Map<String, ?> map, String key, boolean def) {
        Object v = map.get(key);
        return v instanceof Boolean ? (Boolean) v : def;
    }

    private static String strOf(Map<String, ?> map, String key, String def) {
        Object v = map.get(key);
        return v instanceof String ? (String) v : def;
    }
}
