package com.johnwong.onehandedmode;

/** Shared IPC protocol and preference keys across App, SystemUI, and system_server. */
public final class Protocol {
    public static final String PACKAGE = "com.johnwong.onehandedmode";
    public static final String VERSION_NAME = "1.2.5";
    public static final int VERSION_CODE = 125;

    /** Signature-protected control channel to system_server (Lubenwei mode, emergency, hardware). */
    public static final String ACTION_SYSTEM = PACKAGE + ".CONTROL";
    /** Signature-protected control channel to SystemUI (One-handed mode, gestures, keyguard bypass). */
    public static final String ACTION_SYSUI = PACKAGE + ".SYSUI_CONTROL";
    /** SystemUI -> App scale drag persistence broadcast (protected by STATUS_BAR permission). */
    public static final String ACTION_SAVE_SCALE = PACKAGE + ".action.SAVE_SCALE";
    /** Public automation broadcast to enter one-handed mode (optional extra "side": "left"|"right"). */
    public static final String ACTION_EXTERNAL_START = PACKAGE + ".action.START";
    /** Public automation broadcast to exit one-handed mode. */
    public static final String ACTION_EXTERNAL_STOP = PACKAGE + ".action.STOP";
    /** Internal mutual-exclusion / emergency stop broadcast from system_server to SystemUI. */
    public static final String ACTION_INTERNAL_SYSUI_SYNC = PACKAGE + ".internal.SYSUI_SYNC";
    /** Internal Lubenwei stop callback broadcast from SystemUI to system_server. */
    public static final String ACTION_INTERNAL_SYSTEM_SYNC = PACKAGE + ".internal.SYSTEM_SYNC";
    /** AOSP Taskbar geometry IPC actions. */
    public static final String ACTION_TASKBAR_OFFER = PACKAGE + ".action.TASKBAR_CONTROLLER";
    public static final String ACTION_TASKBAR_REQUEST = PACKAGE + ".action.REQUEST_TASKBAR_CONTROLLER";
    public static final String TASKBAR_DESCRIPTOR = PACKAGE + ".TaskbarGeometry";

    public static final String PERMISSION = PACKAGE + ".permission.CONTROL";
    public static final String PREF_GROUP = "onehanded_mode";

    // One-handed mode settings
    public static final String KEY_PERCENT = "percent";
    public static final String KEY_SIDE = "side"; // "left" | "right"
    public static final String KEY_SCALE_CHANGE_ID = "scale_change_id";
    public static final String KEY_SCALE_CHANGE_BOOT = "scale_change_boot";
    public static final String KEY_SCALE_CHANGE_TIME = "scale_change_time";
    public static final String KEY_GESTURE_SWIPE_HOLD = "gesture_swipe_hold";
    public static final String KEY_SWIPE_HOLD_MS = "swipe_hold_ms";
    public static final String KEY_GESTURE_PULL_DOWN = "gesture_pull_down";
    public static final String KEY_SIDE_GESTURES = "side_gestures";
    public static final String KEY_EXIT_DOUBLE_TAP = "exit_double_tap";
    public static final String KEY_SHOW_SETTINGS_BTN = "show_settings_btn";
    public static final String KEY_KEEP_NAV_GESTURES = "keep_nav_gestures";
    public static final String KEY_BG_STYLE = "bg_style"; // 0=black, 2=blur_wallpaper

    // Lubenwei mode settings
    public static final String KEY_LBW_MUTE_MEDIA = "lbw_mute_media";
    public static final String KEY_LBW_DISABLE_AUTO_BRIGHTNESS = "lbw_disable_auto_brightness";
    public static final String KEY_LBW_DISABLE_WIFI = "lbw_disable_wifi";
    public static final String KEY_LBW_DISABLE_BLUETOOTH = "lbw_disable_bluetooth";
    public static final String KEY_LBW_DISABLE_LOCATION = "lbw_disable_location";
    public static final String KEY_LBW_BYPASS_KEYGUARD = "lbw_bypass_keyguard";
    public static final String KEY_LBW_BYPASS_WARNED = "lbw_bypass_warned";

    // Runtime-only cross-process state flag (in-memory only in SystemUI, reset on reboot)
    public static final String EXTRA_LBW_ACTIVE = "lbw_active";
    public static final String EXTRA_LBW_BYPASS_KEYGUARD = "lbw_bypass_keyguard";
    public static final String EXTRA_FORCE_EXIT_HAND = "force_exit_hand";
    public static final String EXTRA_START_HAND_SIDE = "start_hand_side";

    public static final int DEFAULT_PERCENT = 65;
    public static final int MIN_PERCENT = 40;
    public static final int MAX_PERCENT = 85;
    public static final int DEFAULT_HOLD_MS = 280;
    public static final int MIN_HOLD_MS = 160;
    public static final int MAX_HOLD_MS = 500;

    public static final int BG_BLACK = 0;
    public static final int BG_BLUR_WALLPAPER = 2;

    private Protocol() {}
}
