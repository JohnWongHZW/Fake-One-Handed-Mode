package com.johnwong.onehandedmode;

import android.view.Display;
import android.view.RoundedCorner;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Display logical geometry and physical rounded-corner helper. */
final class ScreenSpec {
    private static final int[] CORNER_POSITIONS = {
        RoundedCorner.POSITION_TOP_LEFT,
        RoundedCorner.POSITION_TOP_RIGHT,
        RoundedCorner.POSITION_BOTTOM_LEFT,
        RoundedCorner.POSITION_BOTTOM_RIGHT
    };

    private static final Constructor<?> DISPLAY_INFO_CTOR;
    private static final Method GET_DISPLAY_INFO;
    private static final Field LOGICAL_WIDTH;
    private static final Field LOGICAL_HEIGHT;

    static {
        Constructor<?> ctor = null;
        Method getInfo = null;
        Field lw = null;
        Field lh = null;
        try {
            Class<?> infoClass = Class.forName("android.view.DisplayInfo");
            ctor = infoClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            getInfo = Display.class.getDeclaredMethod("getDisplayInfo", infoClass);
            getInfo.setAccessible(true);
            lw = infoClass.getField("logicalWidth");
            lh = infoClass.getField("logicalHeight");
        } catch (Throwable ignored) {}
        DISPLAY_INFO_CTOR = ctor;
        GET_DISPLAY_INFO = getInfo;
        LOGICAL_WIDTH = lw;
        LOGICAL_HEIGHT = lh;
    }

    final int width;
    final int height;
    final float cornerRadius;

    ScreenSpec(int width, int height, float cornerRadius) {
        this.width = width;
        this.height = height;
        this.cornerRadius = cornerRadius;
    }

    @SuppressWarnings("deprecation")
    static ScreenSpec read(Display display, float density) {
        int w = 0;
        int h = 0;
        if (DISPLAY_INFO_CTOR != null && GET_DISPLAY_INFO != null && LOGICAL_WIDTH != null && LOGICAL_HEIGHT != null) {
            try {
                Object info = DISPLAY_INFO_CTOR.newInstance();
                GET_DISPLAY_INFO.invoke(display, info);
                w = LOGICAL_WIDTH.getInt(info);
                h = LOGICAL_HEIGHT.getInt(info);
            } catch (Throwable ignored) {}
        }
        if (w <= 0 || h <= 0) {
            android.graphics.Point p = new android.graphics.Point();
            display.getRealSize(p);
            w = p.x;
            h = p.y;
        }
        int bestCorner = 0;
        for (int pos : CORNER_POSITIONS) {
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
