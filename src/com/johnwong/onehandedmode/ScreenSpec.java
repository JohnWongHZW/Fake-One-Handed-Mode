package com.johnwong.onehandedmode;

import android.view.Display;
import android.view.RoundedCorner;

/** Display logical geometry and physical rounded-corner helper. */
final class ScreenSpec {
    final int width;
    final int height;
    final float cornerRadius;

    ScreenSpec(int width, int height, float cornerRadius) {
        this.width = width;
        this.height = height;
        this.cornerRadius = cornerRadius;
    }

    static ScreenSpec read(Display display, float density) {
        int w = 0;
        int h = 0;
        try {
            Class<?> infoClass = Class.forName("android.view.DisplayInfo");
            Object info = infoClass.getDeclaredConstructor().newInstance();
            Display.class.getDeclaredMethod("getDisplayInfo", infoClass).invoke(display, info);
            w = infoClass.getField("logicalWidth").getInt(info);
            h = infoClass.getField("logicalHeight").getInt(info);
        } catch (Throwable ignored) {}
        if (w <= 0 || h <= 0) {
            android.graphics.Point p = new android.graphics.Point();
            display.getRealSize(p);
            w = p.x;
            h = p.y;
        }
        int bestCorner = 0;
        int[] positions = {
            RoundedCorner.POSITION_TOP_LEFT,
            RoundedCorner.POSITION_TOP_RIGHT,
            RoundedCorner.POSITION_BOTTOM_LEFT,
            RoundedCorner.POSITION_BOTTOM_RIGHT
        };
        for (int pos : positions) {
            try {
                RoundedCorner rc = display.getRoundedCorner(pos);
                if (rc != null && rc.getRadius() > bestCorner) {
                    bestCorner = rc.getRadius();
                }
            } catch (Throwable ignored) {}
        }
        float radius = bestCorner > 0 ? bestCorner : Math.round(22f * density);
        return new ScreenSpec(w, h, radius);
    }

    boolean sameSize(ScreenSpec other) {
        return other != null && width == other.width && height == other.height;
    }
}
