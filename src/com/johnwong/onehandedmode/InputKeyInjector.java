package com.johnwong.onehandedmode;

import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import java.lang.reflect.Method;

/**
 * Shared cached reflection helper for low-latency virtual key injection (Back/Home/Recents)
 * and lightweight haptic feedback across SystemUI and system_server.
 */
final class InputKeyInjector {
    private static volatile Object cachedInputManager;
    private static volatile Method cachedInjectMethod;

    private InputKeyInjector() {}

    /** Injects a system-flagged DOWN+UP key pair directly via InputManagerGlobal/InputManager. */
    static boolean injectLocal(int keyCode) {
        long token = Binder.clearCallingIdentity();
        try {
            Object im = cachedInputManager;
            Method inject = cachedInjectMethod;
            if (im == null || inject == null) {
                Class<?> imClass = Reflect.findClassOrNull("android.hardware.input.InputManagerGlobal", null);
                if (imClass == null) imClass = Class.forName("android.hardware.input.InputManager");
                im = Reflect.callStaticMethod(imClass, "getInstance");
                inject = Reflect.findMethodExact(im.getClass(), "injectInputEvent", InputEvent.class, int.class);
                cachedInputManager = im;
                cachedInjectMethod = inject;
            }
            long now = SystemClock.uptimeMillis();
            KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD);
            KeyEvent up = new KeyEvent(now, now + 15L, KeyEvent.ACTION_UP, keyCode, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD);
            Boolean okDown = (Boolean) inject.invoke(im, down, 0);
            Boolean okUp = (Boolean) inject.invoke(im, up, 0);
            return Boolean.TRUE.equals(okDown) && Boolean.TRUE.equals(okUp);
        } catch (Throwable ignored) {
            cachedInputManager = null;
            cachedInjectMethod = null;
            return false;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    /** Injects locally first; if unavailable in SystemUI, relays to system_server over STATUS_BAR_SERVICE. */
    static void injectWithSystemFallback(Context context, int keyCode) {
        if (injectLocal(keyCode)) return;
        try {
            context.sendBroadcast(new Intent(Protocol.ACTION_INTERNAL_SYSTEM_SYNC)
                    .setPackage("android")
                    .putExtra("op", "inject_key")
                    .putExtra("keyCode", keyCode), null);
        } catch (Throwable t) {
            Diagnostics.add("按键转发失败(" + keyCode + "): " + Diagnostics.concise(t));
        }
    }

    /** Crisp gesture-confirm haptic feedback (used for Back/Home/Recents/Side-Switch). */
    @SuppressWarnings("deprecation")
    static void vibrateConfirm(Context context) {
        try {
            Vibrator v = context.getSystemService(Vibrator.class);
            if (v != null && v.hasVibrator()) {
                v.vibrate(VibrationEffect.createOneShot(12L, 110));
            }
        } catch (Throwable ignored) {}
    }

    /** Ultra-subtle detent tick haptic feedback (used when crossing 60%/70%/80% presets during resize). */
    @SuppressWarnings("deprecation")
    static void vibrateTick(Context context) {
        try {
            Vibrator v = context.getSystemService(Vibrator.class);
            if (v != null && v.hasVibrator()) {
                try {
                    v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK));
                } catch (Throwable ignored) {
                    v.vibrate(VibrationEffect.createOneShot(7L, 70));
                }
            }
        } catch (Throwable ignored) {}
    }
}
