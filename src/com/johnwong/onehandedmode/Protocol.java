package com.johnwong.onehandedmode;

/** Shared IPC protocol and preference keys across App, SystemUI, and system_server. */
public final class Protocol {
    public static final String PACKAGE = "com.johnwong.onehandedmode";
    public static final String VERSION_NAME = "1.2.6";
    public static final int VERSION_CODE = 126;
    public static final String REPO_URL = "https://github.com/JohnWongHZW/Fake-One-Handed-Mode";
    public static final String RELEASES_PAGE_URL = REPO_URL + "/releases";
    public static final String RELEASES_API_URL = "https://api.github.com/repos/JohnWongHZW/Fake-One-Handed-Mode/releases/latest";

    /** Signature-protected control channel to system_server (Top Window mode, emergency, hardware). */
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
    /** Internal Top Window stop & helper callback broadcast from SystemUI to system_server. */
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

    // Top Window mode settings (all 6 toggles default to false)
    public static final String KEY_TOP_WINDOW_MUTE_MEDIA = "top_window_mute_media";
    public static final String KEY_TOP_WINDOW_DISABLE_AUTO_BRIGHTNESS = "top_window_disable_auto_brightness";
    public static final String KEY_TOP_WINDOW_DISABLE_WIFI = "top_window_disable_wifi";
    public static final String KEY_TOP_WINDOW_DISABLE_BLUETOOTH = "top_window_disable_bluetooth";
    public static final String KEY_TOP_WINDOW_DISABLE_LOCATION = "top_window_disable_location";
    public static final String KEY_TOP_WINDOW_BYPASS_KEYGUARD = "top_window_bypass_keyguard";
    public static final String KEY_TOP_WINDOW_BYPASS_WARNED = "top_window_bypass_warned";
    public static final boolean DEFAULT_TOP_WINDOW_GUARD = false;

    // Runtime-only cross-process state flag (in-memory only in SystemUI, reset on reboot)
    public static final String EXTRA_TOP_WINDOW_ACTIVE = "top_window_active";
    public static final String EXTRA_TOP_WINDOW_BYPASS_KEYGUARD = "top_window_bypass_keyguard";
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

    /** Strips leading "v"/"V" and whitespace from a release tag/version string. */
    public static String normalizeVersion(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        while (!s.isEmpty() && (s.charAt(0) == 'v' || s.charAt(0) == 'V')) {
            s = s.substring(1).trim();
        }
        return s;
    }

    /**
     * Compares two semantic version strings (e.g. "v1.2.10" vs "1.2.6").
     * Returns > 0 if a > b, < 0 if a < b, 0 if numerically equal.
     */
    public static int compareVersions(String a, String b) {
        int[] pa = parseVersionParts(a);
        int[] pb = parseVersionParts(b);
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int va = i < pa.length ? pa[i] : 0;
            int vb = i < pb.length ? pb[i] : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    private static int[] parseVersionParts(String raw) {
        String s = normalizeVersion(raw);
        if (s.isEmpty()) return new int[0];
        int cut = -1;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '-' || ch == '+') {
                cut = i;
                break;
            }
        }
        if (cut >= 0) s = s.substring(0, cut);
        String[] segs = s.split("\\.");
        int[] out = new int[segs.length];
        for (int i = 0; i < segs.length; i++) {
            String seg = segs[i].trim();
            int val = 0;
            for (int j = 0; j < seg.length(); j++) {
                char ch = seg.charAt(j);
                if (ch < '0' || ch > '9') break;
                val = val * 10 + (ch - '0');
            }
            out[i] = val;
        }
        return out;
    }

    private Protocol() {}
}
