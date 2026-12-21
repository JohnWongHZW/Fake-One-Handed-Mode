package com.johnwong.onehandedmode;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Display;
import android.view.InputEvent;
import android.view.MotionEvent;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Shared viewport coordinate mapper used by system_server top-swipe adaptation and Oplus input hooks.
 * Adapted from wushidia/OnehandedMode OplusHandySpace.
 */
final class OplusHandySpace {
    private static final class Viewport {
        final float scale;
        final Matrix forward = new Matrix();
        final Matrix inverse = new Matrix();
        final Matrix windowCompensation = new Matrix();

        Viewport() {
            this(1f, 0f, 0f);
        }

        Viewport(float scale, float left, float top) {
            this.scale = scale;
            forward.setValues(new float[] {scale, 0f, left, 0f, scale, top, 0f, 0f, 1f});
            inverse.setValues(new float[] {1f / scale, 0f, -left / scale, 0f, 1f / scale, -top / scale, 0f, 0f, 1f});
            windowCompensation.setScale(scale, scale);
        }
    }

    interface PercentSource {
        int getPercent();
    }

    private final Context context;
    private final SharedPreferences preferences;
    private final Method applyTransform;
    private final Method getDisplayId;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final SharedPreferences.OnSharedPreferenceChangeListener prefListener = (p, k) -> {
        if (Protocol.KEY_PERCENT.equals(k) || Protocol.KEY_SIDE.equals(k)) {
            refresh();
        }
    };
    private volatile PercentSource percentOverride;
    private volatile Viewport viewport;

    OplusHandySpace(Context context, SharedPreferences preferences) {
        this.context = context;
        this.preferences = preferences;
        this.applyTransform = Reflect.findMethodExact(MotionEvent.class, "applyTransform", Matrix.class);
        this.getDisplayId = Reflect.findMethodExact(InputEvent.class, "getDisplayId");
        this.viewport = readViewport();

        ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override public void onChange(boolean selfChange) {
                refresh();
            }
        };
        try {
            context.getContentResolver().registerContentObserver(Settings.Global.getUriFor("handy_mode"), false, observer);
            context.getContentResolver().registerContentObserver(Settings.Secure.getUriFor("one_handed_mode_activated"), false, observer);
        } catch (Throwable ignored) {}
        if (preferences != null) {
            try {
                preferences.registerOnSharedPreferenceChangeListener(prefListener);
            } catch (Throwable ignored) {}
        }
    }

    void setPercentSource(PercentSource source) {
        this.percentOverride = source;
        refresh();
    }

    void refresh() {
        viewport = readViewport();
        for (Runnable r : listeners) r.run();
    }

    boolean isActive() {
        return viewport.scale != 1f;
    }

    void onChanged(Runnable action) {
        listeners.add(action);
    }

    RectF toDisplay(RectF rect) {
        RectF copy = new RectF(rect);
        if (!copy.isEmpty()) viewport.forward.mapRect(copy);
        return copy;
    }

    void mapGlobalInput(MotionEvent event) {
        try {
            if (!Integer.valueOf(Display.DEFAULT_DISPLAY).equals(getDisplayId.invoke(event))) return;
            applyTransform.invoke(event, viewport.inverse);
        } catch (Throwable ignored) {}
    }

    void mapWindowInput(MotionEvent event) {
        try {
            if (!Integer.valueOf(Display.DEFAULT_DISPLAY).equals(getDisplayId.invoke(event))) return;
            Viewport vp = viewport;
            float localX = event.getX();
            float localY = event.getY();
            applyTransform.invoke(event, vp.inverse);
            event.transform(vp.windowCompensation);
            event.setLocation(localX, localY);
        } catch (Throwable ignored) {}
    }

    private Viewport readViewport() {
        try {
            int mode = Settings.Global.getInt(context.getContentResolver(), "handy_mode", 0);
            int activated = Settings.Secure.getInt(context.getContentResolver(), "one_handed_mode_activated", 0);
            if (mode == 0 || activated != 1) return new Viewport();
            Display display = context.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            if (display == null) return new Viewport();
            ScreenSpec screen = ScreenSpec.read(display, context.getResources().getDisplayMetrics().density);
            PercentSource src = percentOverride;
            int pct = src != null ? Geometry.clampPercent(src.getPercent())
                    : ModuleConfig.fromPreferences(preferences).percent;
            float scaleSetting = pct / 100f;
            float top = Math.round(screen.height * (1f - scaleSetting));
            float scale = 1f - top / screen.height;
            float left = (mode == 2) ? screen.width * (1f - scale) : 0f;
            return new Viewport(scale, left, top);
        } catch (Throwable ignored) {
            return new Viewport();
        }
    }
}
