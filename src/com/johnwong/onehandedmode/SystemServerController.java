package com.johnwong.onehandedmode;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Matrix;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.InputEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.WindowManager;
import java.lang.reflect.Method;

/**
 * system_server controller:
 * - Coordinates Top Window Mode optional hardware guard (media mute, auto-brightness, Wi-Fi,
 *   Bluetooth, Location) and relays rendering to SystemUI's native OneHanded display pipeline.
 * - Locks portrait rotation while Top Window Mode is active.
 * - Handles global 3x Volume-Down emergency recovery for both modes.
 * - Runs DO_NOT_PILFER pointer monitoring for bottom swipe-and-hold and Top Window edge mapping.
 */
final class SystemServerController {
    private static final long MAX_SESSION_MS = 2L * 60L * 60L * 1000L;

    private final Context context;
    private final ClassLoader loader;
    private final SharedPreferences preferences;
    final Handler handler;

    private AudioManager audio;
    private Object windowManager;
    private TopWindowHardwareGuard hardwareGuard;
    private volatile ModuleConfig config;
    private volatile BottomSwipeHoldGesture systemSwipeHold;
    private Display defaultDisplay;
    private volatile int cachedDisplayW;
    private volatile int cachedDisplayH;
    private volatile float cachedDensity = 3f;
    private final Matrix topWindowInverseMatrix = new Matrix();
    private volatile int topWindowMatrixW;
    private volatile int topWindowMatrixH;
    private Method applyTransformMethod;
    private Method getDisplayIdMethod;

    private boolean ready;
    private boolean failed;
    private boolean initialized;
    private boolean tickScheduled;
    private int sessionGeneration;
    private Runnable ackTimeoutTask;
    private volatile int syncedPercent;
    private volatile Runnable onPercentChanged;
    private String message = "等待系统启动";
    private long expires;
    private long keyStart;
    private int keys;

    volatile boolean active;

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int displayId) {}
        @Override public void onDisplayRemoved(int displayId) {}
        @Override public void onDisplayChanged(int displayId) {
            if (displayId == Display.DEFAULT_DISPLAY) refreshDisplayMetrics();
        }
    };

    SystemServerController(Context c, ClassLoader cl, SharedPreferences prefs) {
        this.context = c;
        this.loader = cl;
        this.preferences = prefs;
        this.config = ModuleConfig.fromPreferences(prefs);
        this.syncedPercent = this.config.percent;
        HandlerThread thread = new HandlerThread("OneHandedSystemController");
        thread.start();
        this.handler = new Handler(thread.getLooper());
    }

    void start() {
        handler.post(this::waitForBoot);
    }

    Bundle command(Intent intent) {
        String op = intent.getStringExtra("op");
        try {
            if ("save_config".equals(op)) {
                ModuleConfig next = ModuleConfig.fromBundle(intent.getExtras(), config);
                config = next;
                onScaleSynced(next.percent);
                if (active) syncSysUi(false, null);
            } else if ("toggle".equals(op)) {
                if (active) {
                    stop("顶窗模式已关闭并恢复", false);
                } else {
                    if (intent.getExtras() != null) {
                        config = ModuleConfig.fromBundle(intent.getExtras(), config);
                    }
                    enable();
                }
            } else if ("stop".equals(op) || "emergency_stop".equals(op)) {
                stop("已执行紧急恢复", true);
            }
        } catch (Throwable t) {
            stop("操作失败：" + Diagnostics.concise(t), false);
            Entry.logError(t);
        }
        return buildStateBundle();
    }

    private Bundle buildStateBundle() {
        Bundle state = new Bundle();
        state.putInt("versionCode", Protocol.VERSION_CODE);
        state.putString("versionName", Protocol.VERSION_NAME);
        state.putBoolean("active", active);
        boolean pendingAudio = !active && hardwareGuard != null && hardwareGuard.hasPendingRestore();
        state.putBoolean("ready", (ready && !failed && !pendingAudio) || active);
        state.putBoolean("pendingAudio", pendingAudio);
        state.putBoolean("bypassKeyguardActive", active && config.topWindowBypassKeyguard);
        state.putString("message", !Entry.hooksReady
                ? "系统框架适配失败：" + Entry.hookFailure + "。请查看日志。"
                : message);
        state.putString("runtime", "topWindowActive=" + active + "; pipeline=unified_onehanded");
        return state;
    }

    private void waitForBoot() {
        try {
            String boot = (String) Reflect.callStaticMethod(
                    Reflect.findClass("android.os.SystemProperties", loader), "get", "sys.boot_completed", "0");
            if (!"1".equals(boot)) {
                handler.postDelayed(this::waitForBoot, 2000);
                return;
            }
            initialize();
        } catch (Throwable t) {
            Entry.logError(t);
        }
    }

    private void initialize() {
        if (initialized) return;
        initialized = true;
        try {
            audio = context.getSystemService(AudioManager.class);
            windowManager = Reflect.callStaticMethod(
                    Reflect.findClass("android.view.WindowManagerGlobal", loader), "getWindowManagerService");
            hardwareGuard = new TopWindowHardwareGuard(context, audio);
            applyTransformMethod = Reflect.findMethodOrNull(MotionEvent.class, "applyTransform", Matrix.class);
            getDisplayIdMethod = Reflect.findMethodOrNull(InputEvent.class, "getDisplayId");
            ready = Entry.hooksReady;
            failed = !ready;
            message = ready ? "系统框架已连接" : "系统框架适配失败：" + Entry.hookFailure;

            if (preferences != null) {
                try {
                    preferences.registerOnSharedPreferenceChangeListener((p, k) -> handler.post(() -> {
                        if (!p.getAll().isEmpty()) {
                            config = ModuleConfig.fromPreferences(p);
                            onScaleSynced(config.percent);
                            if (active) syncSysUi(false, null);
                        }
                    }));
                } catch (Throwable ignored) {}
            }
            WindowManager wm = context.getSystemService(WindowManager.class);
            if (wm != null) defaultDisplay = wm.getDefaultDisplay();
            refreshDisplayMetrics();
            try {
                DisplayManager dm = context.getSystemService(DisplayManager.class);
                if (dm != null) dm.registerDisplayListener(displayListener, handler);
            } catch (Throwable ignored) {}

            systemSwipeHold = new BottomSwipeHoldGesture(context, handler, new BottomSwipeHoldGesture.Callback() {
                @Override public boolean canStart() {
                    try {
                        if (active) return false;
                        if (Settings.Global.getInt(context.getContentResolver(), "handy_mode", 0) != 0) return false;
                        KeyguardManager km = context.getSystemService(KeyguardManager.class);
                        if (km != null && km.isKeyguardLocked()) return false;
                        return defaultDisplay == null || defaultDisplay.getRotation() == Surface.ROTATION_0;
                    } catch (Throwable ignored) {
                        return false;
                    }
                }
                @Override public boolean isEnabled() { return config.gestureSwipeHold; }
                @Override public int getHoldDurationMs() { return config.swipeHoldMs; }
                @Override public void pilferPointers() {}
                @Override public void startOneHanded(boolean anchorRight) {
                    Intent syncIntent = new Intent(Protocol.ACTION_INTERNAL_SYSUI_SYNC)
                            .setPackage("com.android.systemui")
                            .putExtra(Protocol.EXTRA_START_HAND_SIDE, anchorRight ? "right" : "left");
                    try {
                        context.sendBroadcast(syncIntent, null);
                    } catch (Throwable ignored) {}
                }
            }, false);
        } catch (Throwable t) {
            failed = true;
            message = "系统接口不兼容：" + Diagnostics.concise(t);
            Entry.logError(t);
        }

        if (hardwareGuard != null) {
            try {
                hardwareGuard.loadExistingJournals();
                String note = hardwareGuard.restoreAll();
                if (!note.isEmpty()) message = note;
            } catch (Throwable t) {
                ready = false;
                message = "状态备份读取失败，请勿开启：" + t.getClass().getSimpleName();
                Entry.logError(t);
            }
        }

        try {
            IntentFilter safety = new IntentFilter();
            safety.addAction("android.intent.action.USER_SWITCHED");
            safety.addAction(Intent.ACTION_SHUTDOWN);
            context.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) {
                    String action = i.getAction();
                    if ("android.intent.action.USER_SWITCHED".equals(action)) {
                        stop("已切换用户，退出顶窗模式", true);
                    } else if (Intent.ACTION_SHUTDOWN.equals(action)) {
                        stop("正在关机，恢复系统状态", true);
                    }
                }
            }, safety, null, handler, Context.RECEIVER_EXPORTED);
            scheduleTickIfNeeded();
        } catch (Throwable t) {
            ready = false;
            Entry.logError(t);
        }
    }

    private void enable() throws Exception {
        if (!ready || failed) throw new IllegalStateException("系统框架未就绪或发生兼容错误");
        if (hardwareGuard.hasPendingRestore()) {
            String note = hardwareGuard.restoreAll();
            if (hardwareGuard.hasPendingRestore()) {
                throw new IllegalStateException(note.isEmpty() ? "请先切回之前的音频设备完成音量恢复" : note);
            }
        }
        PowerManager pm = context.getSystemService(PowerManager.class);
        KeyguardManager km = context.getSystemService(KeyguardManager.class);
        if (!pm.isInteractive() || km.isKeyguardLocked()) throw new IllegalStateException("请先解锁手机");

        refreshDisplayMetrics();
        Geometry.topWindowScale(cachedDisplayW, cachedDisplayH);

        hardwareGuard.applyAll(config);
        try {
            cancelAckTimeout();
            final int gen = ++sessionGeneration;
            expires = SystemClock.elapsedRealtime() + MAX_SESSION_MS;
            keys = 0;
            active = true;
            lockPortraitRotation();
            scheduleTickIfNeeded();

            // Verify SystemUI's unified renderer enters Top Window session; rollback if unresponsive
            final boolean[] sysUiAck = new boolean[1];
            syncSysUi(false, ok -> {
                if (gen != sessionGeneration) return;
                sysUiAck[0] = true;
                cancelAckTimeout();
                if (!ok && active) {
                    stop("请先在 LSPosed 勾选「系统界面 (com.android.systemui)」并重启", false);
                }
            });
            ackTimeoutTask = () -> {
                if (gen == sessionGeneration && active && !sysUiAck[0]) {
                    stop("SystemUI 渲染引擎未响应，已回滚设置", false);
                }
            };
            handler.postDelayed(ackTimeoutTask, 2200L);
            message = "顶窗模式已开启 · 再点关闭即可恢复原状";
        } catch (Throwable t) {
            stop("开启失败，已自动回退", false);
            throw new IllegalStateException(t);
        }
    }

    private void cancelAckTimeout() {
        if (ackTimeoutTask != null) {
            handler.removeCallbacks(ackTimeoutTask);
            ackTimeoutTask = null;
        }
    }

    private void lockPortraitRotation() {
        try {
            if (windowManager != null) {
                Reflect.callMethod(windowManager, "updateRotation", false, true);
            }
        } catch (Throwable ignored) {}
    }

    void stop(String reason, boolean alsoExitOneHanded) {
        stop(reason, alsoExitOneHanded, true);
    }

    void stop(String reason, boolean alsoExitOneHanded, boolean syncSysUi) {
        sessionGeneration++;
        cancelAckTimeout();
        boolean wasActive = active;
        active = false;
        keys = 0;
        message = reason;
        Diagnostics.add(reason);

        if (syncSysUi) {
            syncSysUiWithState(false, false, alsoExitOneHanded, null);
        }
        if (wasActive) {
            lockPortraitRotation();
        }
        if (hardwareGuard != null && hardwareGuard.hasPendingRestore()) {
            String note = hardwareGuard.restoreAll();
            if (!note.isEmpty()) message = reason + "；" + note;
        }
        scheduleTickIfNeeded();
    }

    int getCurrentPercent() {
        return syncedPercent > 0 ? syncedPercent : config.percent;
    }

    void setOnPercentChanged(Runnable listener) {
        this.onPercentChanged = listener;
    }

    void onScaleSynced(int percent) {
        int clamped = Geometry.clampPercent(percent);
        if (syncedPercent != clamped) {
            syncedPercent = clamped;
            Runnable r = onPercentChanged;
            if (r != null) {
                try { r.run(); } catch (Throwable ignored) {}
            }
        }
    }

    private void scheduleTickIfNeeded() {
        boolean need = active || (hardwareGuard != null && hardwareGuard.hasPendingRestore());
        if (need) {
            if (!tickScheduled) {
                tickScheduled = true;
                handler.postDelayed(tick, 1000L);
            }
        } else if (tickScheduled) {
            tickScheduled = false;
            handler.removeCallbacks(tick);
        }
    }

    private interface AckCallback {
        void onResult(boolean ok);
    }

    private void syncSysUi(boolean forceExitHand, AckCallback cb) {
        syncSysUiWithState(active, active && config.topWindowBypassKeyguard, forceExitHand, cb);
    }

    private void syncSysUiWithState(boolean topWindowActive, boolean bypassKeyguard, boolean forceExitHand, AckCallback cb) {
        try {
            Intent syncIntent = new Intent(Protocol.ACTION_INTERNAL_SYSUI_SYNC)
                    .setPackage("com.android.systemui")
                    .putExtra(Protocol.EXTRA_TOP_WINDOW_ACTIVE, topWindowActive)
                    .putExtra(Protocol.EXTRA_TOP_WINDOW_BYPASS_KEYGUARD, bypassKeyguard)
                    .putExtra(Protocol.EXTRA_FORCE_EXIT_HAND, forceExitHand);
            if (cb != null) {
                context.sendOrderedBroadcast(syncIntent, null, new BroadcastReceiver() {
                    @Override public void onReceive(Context c, Intent i) {
                        Bundle res = getResultExtras(false);
                        boolean ok = getResultCode() == 1 && res != null && res.getBoolean("topWindowHandled");
                        cb.onResult(ok);
                    }
                }, handler, 0, null, null);
            } else {
                context.sendBroadcast(syncIntent, null);
            }
        } catch (Throwable ignored) {
            if (cb != null) cb.onResult(false);
        }
    }

    @SuppressWarnings("deprecation")
    private void refreshDisplayMetrics() {
        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        int w = dm.widthPixels;
        int h = dm.heightPixels;
        float d = dm.density > 0f ? dm.density : 3f;
        if (defaultDisplay != null) {
            try {
                Point sz = new Point();
                defaultDisplay.getRealSize(sz);
                if (sz.x > 0 && sz.y > 0) {
                    w = sz.x;
                    h = sz.y;
                }
            } catch (Throwable ignored) {}
        }
        cachedDisplayW = w;
        cachedDisplayH = h;
        cachedDensity = d;
    }

    /** Checks whether a raw physical MotionEvent falls within the camera-side Top Window viewport. */
    boolean isInsideTopWindowViewport(MotionEvent event) {
        int w = cachedDisplayW;
        int h = cachedDisplayH;
        if (w < 320 || h <= w) {
            refreshDisplayMetrics();
            w = cachedDisplayW;
            h = cachedDisplayH;
            if (w < 320 || h <= w) return false;
        }
        float s = Geometry.topWindowScale(w, h);
        float marginPhys = 20f * cachedDensity;
        float px = event.getRawX();
        float py = event.getRawY();
        return py >= -marginPhys && py <= s * w + marginPhys
                && px >= -marginPhys && px <= w + marginPhys;
    }

    /** Maps a raw physical system_server MotionEvent into logical portrait coordinates during Top Window Mode. */
    boolean mapTopWindowGlobalInput(MotionEvent event) {
        if (applyTransformMethod == null || event == null) return false;
        try {
            if (getDisplayIdMethod != null
                    && !Integer.valueOf(Display.DEFAULT_DISPLAY).equals(getDisplayIdMethod.invoke(event))) {
                return false;
            }
            int w = cachedDisplayW;
            int h = cachedDisplayH;
            if (w < 320 || h <= w) return false;
            synchronized (topWindowInverseMatrix) {
                if (topWindowMatrixW != w || topWindowMatrixH != h) {
                    topWindowInverseMatrix.setValues(Geometry.topWindowInverseMatrixValues(w, h));
                    topWindowMatrixW = w;
                    topWindowMatrixH = h;
                }
                applyTransformMethod.invoke(event, topWindowInverseMatrix);
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Fallback key injection invoked if SystemUI cannot directly inject Back/Home/Recents. */
    void injectKeyFallback(int keyCode) {
        handler.post(() -> {
            if (!InputKeyInjector.injectLocal(keyCode)) {
                Diagnostics.add("system_server 按键兜底注入失败(" + keyCode + ")");
            }
        });
    }

    /**
     * Receives raw DO_NOT_PILFER pointer events from SystemGesturesPointerEventListener while fullscreen
     * and forwards to BottomSwipeHoldGesture for full-bottom-edge trigger.
     */
    void onSystemPointerEvent(MotionEvent event) {
        if (active) return;
        BottomSwipeHoldGesture g = systemSwipeHold;
        if (g == null || !config.gestureSwipeHold) return;
        int w = cachedDisplayW;
        int h = cachedDisplayH;
        if (w <= 0 || h <= 0) {
            refreshDisplayMetrics();
            w = cachedDisplayW;
            h = cachedDisplayH;
        }
        g.onMotionEvent(event, w, h);
    }

    /** Global 3x Volume-Down within 2s emergency exit for BOTH One-Handed and Top Window modes. */
    void emergencyKey() {
        handler.post(() -> {
            long now = SystemClock.elapsedRealtime();
            if (now - keyStart > 2000L) {
                keys = 0;
                keyStart = now;
            }
            if (++keys >= 3) {
                keys = 0;
                if (active) {
                    stop("已通过连按三次音量减紧急恢复", true);
                } else {
                    syncSysUiWithState(false, false, true, null);
                    Diagnostics.add("连按三次音量减触发：已通知退出单手模式");
                }
            }
        });
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            tickScheduled = false;
            try {
                if (active) {
                    long now = SystemClock.elapsedRealtime();
                    if (now >= expires) {
                        stop("已达两小时保护上限，自动恢复", false);
                    } else if (!hardwareGuard.isSameAudioRoute()) {
                        stop("音频输出设备已变化，自动退出", false);
                    } else {
                        hardwareGuard.enforceMuteIfNeeded();
                    }
                } else if (hardwareGuard != null && hardwareGuard.hasPendingRestore()) {
                    String note = hardwareGuard.restoreAll();
                    if (note.isEmpty() && message.contains("音频输出")) {
                        message = "画面、硬件开关与原音量均已恢复";
                    }
                }
            } catch (Throwable t) {
                if (active) stop("状态监测异常，已退出", false);
                Entry.logError(t);
            } finally {
                scheduleTickIfNeeded();
            }
        }
    };
}
