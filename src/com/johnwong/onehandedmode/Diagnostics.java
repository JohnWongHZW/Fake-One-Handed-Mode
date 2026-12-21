package com.johnwong.onehandedmode;

import android.os.Build;

/** Thread-safe diagnostic ring buffer inside either SystemUI or system_server. */
public final class Diagnostics {
    private static final StringBuilder EVENTS = new StringBuilder();
    private static volatile String processTag = "unknown";

    private Diagnostics() {}

    public static void setProcessTag(String tag) {
        processTag = tag;
    }

    public static synchronized void add(String text) {
        if (EVENTS.length() > 16000) EVENTS.delete(0, 4000);
        EVENTS.append('[').append(processTag).append("] ").append(text).append('\n');
    }

    public static synchronized void clear() {
        EVENTS.setLength(0);
    }

    public static synchronized String report(String headerExtras) {
        StringBuilder sb = new StringBuilder();
        sb.append("伪单手模式 ").append(Protocol.VERSION_NAME).append(" (").append(Protocol.VERSION_CODE)
                .append(") / libxposed API 102\n");
        sb.append("Process: ").append(processTag).append('\n');
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" | Android ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("Build: ").append(Build.DISPLAY).append('\n');
        if (headerExtras != null && !headerExtras.isEmpty()) {
            sb.append(headerExtras).append('\n');
        }
        sb.append(EVENTS);
        return sb.toString();
    }

    public static String concise(Throwable t) {
        if (t == null) return "unknown error";
        Throwable cause = t;
        while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
        return cause.getClass().getSimpleName() + ": " + String.valueOf(cause.getMessage());
    }
}
