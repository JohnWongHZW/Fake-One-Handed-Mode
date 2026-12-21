package com.johnwong.onehandedmode;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Matrix;
import android.graphics.PointF;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Choreographer;
import android.view.Display;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.View;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;

/**
 * Unified WMShell One-Handed & Lubenwei display runtime running inside SystemUI.
 *
 * Both One-Handed Mode (portrait bottom-left/right proportional shrink) and Lubenwei Mode
 * (landscape camera-side left-1/3 90-degree rotated shrink with pure-black OLED surround)
 * share the exact same OneHandedDisplayAreaOrganizer + HandyBackground pipeline so SystemUI
 * blurs (Notification Shade, Control Center, Recents) always render at full physical resolution
 * with zero misalignment and zero black borders.
 */
final class HandyRuntime implements DisplayManager.DisplayListener {
    interface SplitViewportListener {
        void onSplitViewportChanged(boolean entered);
    }

    private static final long MAX_SESSION_MS = 2L * 60L * 60L * 1000L;
    private static final float LUBENWEI_OFFSET_FRACTION = 0.5f;

    private final Object controller;
    private final SharedPreferences preferences;
    private final HandyNavigation navigation;
    private final NavigationGestureMode navGestureMode;
    private final BackgroundParentProvider backgroundParentProvider;

    private final Context context;
    private final Handler handler;
    private final Object organizer;
    private final Display display;
    private final Field stateField;
    private final HandySurround overlay;
    private final HandyBackground background = new HandyBackground();
    private final ScaleMemory scaleMemory;

    private final Method setMatrixMethod;
    private final Method setCornerRadiusMethod;
    private final Method setWindowCropMethod;
    private final Method setFrameTimelineMethod;
    private final Method getVsyncIdMethod;
    private final Method applyTransformMethod;
    private final Method eventGetDisplayIdMethod;

    private final Matrix lbwForwardMatrix = new Matrix();
    private final Matrix lbwInverseMatrix = new Matrix();
    private volatile int lbwMatrixW;
    private volatile int lbwMatrixH;
    private final Matrix ohForwardMatrix = new Matrix();
    private final Matrix ohInverseMatrix = new Matrix();
    private volatile int ohMatrixW;
    private volatile int ohMatrixH;
    private volatile float ohMatrixTop = Float.NaN;
    private volatile float ohMatrixAnchor = Float.NaN;
    private volatile long lastShadeTouchDownTime = Long.MIN_VALUE;

    private volatile ModuleConfig config;
    private ScreenSpec screen;
    private boolean right = true;
    private float downX;
    private float anchor = 1f;
    private float pendingScale;
    private boolean exitPending;
    private boolean resizePending;
    private long restartAt;
    private long entryTime;
    private volatile long lastBroadcastConfigAt;
    private volatile float lastSurroundOffset = Float.NaN;
    private volatile float lastSurroundX = Float.NaN;
    private ValueAnimator sideAnimator;
    private boolean resizeFramePosted;
    private boolean resizing;
    private int activeBgStyle;
    private Boolean explicitSideRequest;
    private boolean explicitTriggerBypass;

    // Unified Lubenwei session state (reuses OneHandedDisplayAreaOrganizer without HandySurround)
    private volatile boolean lubenweiActive;
    private volatile boolean lubenweiSession;
    private volatile boolean pendingLubenweiEntry;
    private volatile boolean lubenweiExitAllowed;

    private SplitViewportListener splitViewportListener;

    private XiaomiHiddenBarGesture hiddenBarGesture;
    private BottomSwipeHoldGesture swipeHoldGesture;
    private LubenweiGestureRelay lubenweiGestureRelay;
    private OneHandedInnerBackGesture innerBackGesture;

    interface BackgroundParentProvider {
        SurfaceControl get();
    }

    private final Choreographer.FrameCallback resizeFrameCallback = frameTimeNanos -> applyResize();

    private final Runnable sessionTimeoutRunnable = () -> {
        if (getState() == 2 && !lubenweiSession) {
            Diagnostics.add("单手模式已达 2 小时保护上限，自动退出");
            requestExit();
        }
    };

    private final SharedPreferences.OnSharedPreferenceChangeListener prefListener =
            new SharedPreferences.OnSharedPreferenceChangeListener() {
                @Override public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
                    handler.post(() -> {
                        if (hasNonEmptyPrefs(prefs)) {
                            applyConfig(ModuleConfig.fromPreferences(prefs), true);
                        }
                    });
                }
            };

    private final BroadcastReceiver screenStateReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                // Lubenwei mode MUST stay active across screen-off; only normal one-handed exits.
                if (lubenweiSession || lubenweiActive) {
                    return;
                }
                resizePending = false;
                requestExit();
            } else if (Intent.ACTION_SCREEN_ON.equals(action) || Intent.ACTION_USER_PRESENT.equals(action)) {
                if (lubenweiSession) {
                    handler.postDelayed(() -> {
                        if (lubenweiSession && getState() == 2) {
                            reassertLubenweiGeometry();
                        } else if (lubenweiActive && getState() == 0) {
                            enterLubenweiSession();
                        }
                    }, 80L);
                }
            }
        }
    };

    private final BroadcastReceiver externalStartReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent intent) {
            if (lubenweiSession || lubenweiActive) return;
            String side = intent.getStringExtra("side");
            boolean anchorRight = side == null ? !config.left : !"left".equals(side);
            if (getState() == 0) {
                triggerStart(anchorRight);
            } else if (getState() == 2 && right != anchorRight) {
                switchSide();
            }
        }
    };

    private final BroadcastReceiver externalStopReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent intent) {
            if (!lubenweiSession) requestExit();
        }
    };

    private final BroadcastReceiver internalSyncReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent intent) {
            boolean lbwHandled = false;
            if (intent.hasExtra(Protocol.EXTRA_LBW_ACTIVE)) {
                boolean active = intent.getBooleanExtra(Protocol.EXTRA_LBW_ACTIVE, false);
                boolean bypass = intent.getBooleanExtra(Protocol.EXTRA_LBW_BYPASS_KEYGUARD, false);
                lubenweiActive = active;
                KeyguardBypassHook.setActive(active && bypass);
                Diagnostics.add("收到 system_server 同步: lbw=" + active + ", bypassKeyguard=" + (active && bypass));
                if (active) {
                    lbwHandled = enterLubenweiSession();
                } else {
                    exitLubenweiSession();
                    lbwHandled = true;
                }
            }
            if (intent.getBooleanExtra(Protocol.EXTRA_FORCE_EXIT_HAND, false)) {
                Diagnostics.add("收到系统强制退出缩放模式指令");
                if (lubenweiSession) {
                    exitLubenweiSession();
                } else {
                    requestExit();
                }
            }
            String startSide = intent.getStringExtra(Protocol.EXTRA_START_HAND_SIDE);
            if (startSide != null && !lubenweiSession && !lubenweiActive
                    && getState() == 0 && config.gestureSwipeHold
                    && (swipeHoldGesture == null || !swipeHoldGesture.wasTriggeredRecently(650L))) {
                boolean anchorRight = "right".equals(startSide);
                if (swipeHoldGesture != null) swipeHoldGesture.vibrateConfirm();
                Diagnostics.add("系统底边指针通道触发横滑停顿单手模式: " + (anchorRight ? "右下(右手)" : "左下(左手)"));
                triggerStart(anchorRight);
            }
            if (isOrderedBroadcast()) {
                Bundle ack = new Bundle();
                ack.putBoolean("sysuiOk", true);
                ack.putBoolean("lbwSession", lubenweiSession || pendingLubenweiEntry);
                ack.putBoolean("lbwHandled", lbwHandled);
                setResultCode(1);
                setResultExtras(ack);
            }
        }
    };

    private final BroadcastReceiver controlReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent intent) {
            String op = intent.getStringExtra("op");
            boolean clearLogs = "clear_logs".equals(op);
            if (clearLogs) Diagnostics.clear();
            String msg = "";
            boolean configSaved = false;
            try {
                if ("save_config".equals(op)) {
                    ModuleConfig next = ModuleConfig.fromBundle(intent.getExtras(), config);
                    applyConfig(next, false);
                    configSaved = true;
                    msg = isOneHandedActive() ? "配置已更新并即时生效" : "单手配置已同步";
                } else if ("hand_toggle".equals(op)) {
                    if (lubenweiSession || isOneHandedActive() || getState() == 1) {
                        if (lubenweiSession) {
                            exitLubenweiSession();
                            notifySystemStopLubenwei();
                            msg = "正在退出卢本伟模式";
                        } else {
                            requestExit();
                            msg = "正在退出单手模式";
                        }
                    } else {
                        String side = intent.getStringExtra("side");
                        if (intent.hasExtra(Protocol.KEY_PERCENT)) {
                            ModuleConfig next = ModuleConfig.fromBundle(intent.getExtras(), config);
                            applyConfig(next, false);
                        }
                        boolean anchorRight = side != null ? !"left".equals(side) : !config.left;
                        if (triggerStart(anchorRight)) {
                            msg = "单手模式已开启";
                        } else {
                            msg = !canEnter() ? "请先解锁并保持竖屏后再开启" : "当前状态无法开启单手模式";
                        }
                    }
                } else if ("hand_start".equals(op)) {
                    if (intent.hasExtra(Protocol.KEY_PERCENT)) {
                        ModuleConfig next = ModuleConfig.fromBundle(intent.getExtras(), config);
                        applyConfig(next, false);
                    }
                    String side = intent.getStringExtra("side");
                    boolean anchorRight = side != null ? !"left".equals(side) : !config.left;
                    if (isOneHandedActive()) {
                        if (right != anchorRight) switchSide();
                        msg = "已切换至" + (anchorRight ? "右手" : "左手");
                    } else if (triggerStart(anchorRight)) {
                        msg = "单手模式已开启";
                    } else {
                        msg = "请先解锁并保持竖屏后再开启";
                    }
                } else if ("hand_switch_side".equals(op)) {
                    if (isOneHandedActive()) {
                        switchSide();
                        msg = "已切换至" + (right ? "右手" : "左手");
                    } else {
                        msg = "当前未开启单手模式";
                    }
                } else if ("hand_stop".equals(op) || "stop".equals(op)) {
                    if (lubenweiSession) {
                        exitLubenweiSession();
                        notifySystemStopLubenwei();
                    } else {
                        requestExit();
                    }
                    msg = "单手模式已退出";
                } else {
                    if (lubenweiSession) {
                        msg = "卢本伟模式渲染运行中 · 原生零黑边管线";
                    } else if (isOneHandedActive()) {
                        msg = "单手模式运行中 · " + (right ? "右手" : "左手") + " " + Math.round(getScale() * 100f) + "%";
                    } else {
                        msg = "SystemUI 引擎已就绪";
                    }
                }
            } catch (Throwable t) {
                msg = "操作异常: " + Diagnostics.concise(t);
                Diagnostics.add(msg);
            }

            Bundle reply = new Bundle();
            reply.putInt("versionCode", Protocol.VERSION_CODE);
            reply.putString("versionName", Protocol.VERSION_NAME);
            reply.putBoolean("sysuiConnected", true);
            reply.putBoolean("handReady", true);
            reply.putBoolean("handActive", !lubenweiSession && (getState() == 1 || getState() == 2));
            reply.putBoolean("lubenweiSession", lubenweiSession);
            reply.putInt("handState", getState());
            reply.putString("side", right ? "right" : "left");
            reply.putInt("percent", Math.round(getScale() * 100f));
            reply.putBoolean("configSaved", configSaved);
            reply.putBoolean("logsCleared", clearLogs);
            reply.putBoolean("freeformCoexist", SystemUiHooks.isFreeformCoexistEnabled());
            reply.putBoolean("keyguardHookReady", KeyguardBypassHook.isInstalled());
            reply.putBoolean("keyguardBypassActive", KeyguardBypassHook.isActive());
            reply.putString("message", msg);
            reply.putString("diagnostics", Diagnostics.report(
                    "SystemUI hooks ready: true; freeformCoexist=" + SystemUiHooks.isFreeformCoexistEnabled()
                            + "; keyguardHook=" + KeyguardBypassHook.isInstalled()
                            + "; state=" + getState() + "; lbwSession=" + lubenweiSession));
            setResultCode(1);
            setResultExtras(reply);
        }
    };

    HandyRuntime(
            Object controller,
            SharedPreferences preferences,
            HandyNavigation navigation,
            NavigationGestureMode navGestureMode,
            BackgroundParentProvider backgroundParentProvider) throws Exception {
        this.controller = controller;
        this.preferences = preferences;
        this.navigation = navigation;
        this.navGestureMode = navGestureMode;
        this.backgroundParentProvider = backgroundParentProvider;

        this.context = (Context) Reflect.getObjectField(controller, "mContext");
        this.handler = (Handler) Reflect.getObjectField(controller, "mMainHandler");
        this.organizer = Reflect.getObjectField(controller, "mDisplayAreaOrganizer");
        DisplayManager dm = context.getSystemService(DisplayManager.class);
        this.display = dm.getDisplay(Display.DEFAULT_DISPLAY);
        this.screen = ScreenSpec.read(display, context.getResources().getDisplayMetrics().density);
        this.downX = screen.width / 2f;

        Object stateObj = Reflect.getObjectField(controller, "mState");
        this.stateField = Reflect.findField(stateObj.getClass(), "sCurrentState");

        this.config = ModuleConfig.fromPreferences(preferences);
        this.right = !config.left;
        this.anchor = right ? 1f : 0f;
        this.activeBgStyle = config.bgStyle;
        this.scaleMemory = new ScaleMemory(config.toScaleSelection());
        this.pendingScale = scaleMemory.getScale();

        this.setMatrixMethod = Reflect.findMethodExact(
                SurfaceControl.Transaction.class, "setMatrix",
                SurfaceControl.class, float.class, float.class, float.class, float.class);
        this.setCornerRadiusMethod = Reflect.findMethodExact(
                SurfaceControl.Transaction.class, "setCornerRadius",
                SurfaceControl.class, float.class);
        this.setWindowCropMethod = Reflect.findMethodExact(
                SurfaceControl.Transaction.class, "setWindowCrop",
                SurfaceControl.class, int.class, int.class);
        this.setFrameTimelineMethod = Reflect.findMethodOrNull(
                SurfaceControl.Transaction.class, "setFrameTimelineVsync", long.class);
        this.getVsyncIdMethod = Reflect.findMethodOrNull(Choreographer.class, "getVsyncId");
        this.applyTransformMethod = Reflect.findMethodOrNull(MotionEvent.class, "applyTransform", Matrix.class);
        this.eventGetDisplayIdMethod = Reflect.findMethodOrNull(android.view.InputEvent.class, "getDisplayId");
        refreshLubenweiMatrices();

        this.overlay = new HandySurround(context, handler, new HandySurround.Listener() {
            @Override public void onExit() { if (!lubenweiSession) requestExit(); }
            @Override public void onSettings() { if (!lubenweiSession) openSettings(); }
            @Override public void onSwitchSide() { if (!lubenweiSession) switchSide(); }
            @Override public void onResize(float scale, boolean finished) { if (!lubenweiSession) resize(scale, finished); }
        });
        this.overlay.configure(config);
    }

    void setSplitViewportListener(SplitViewportListener listener) {
        this.splitViewportListener = listener;
    }

    int getState() {
        try {
            return stateField.getInt(null);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    float getScale() {
        return scaleMemory.getScale();
    }

    boolean isOneHandedActive() {
        return !lubenweiSession && getState() == 2;
    }

    boolean isLubenweiSession() {
        return lubenweiSession;
    }

    boolean isLubenweiExitAllowed() {
        return lubenweiExitAllowed;
    }

    boolean keepNavGestures() {
        return config.keepNavGestures;
    }

    private static boolean hasNonEmptyPrefs(SharedPreferences prefs) {
        if (prefs == null) return false;
        try {
            Map<String, ?> all = prefs.getAll();
            return all != null && !all.isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    void attach() throws Exception {
        navigation.attach(context);
        if (navGestureMode != null) navGestureMode.setKeepGestures(config.keepNavGestures);
        Reflect.setField(organizer, "mEnterExitAnimationDurationMs", 200);

        Class<?> cbType = Class.forName(
                "com.android.wm.shell.onehanded.OneHandedTransitionCallback",
                false, controller.getClass().getClassLoader());
        Object callback = Proxy.newProxyInstance(cbType.getClassLoader(), new Class<?>[] {cbType}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "onStartFinished":
                    onStateChanged(2);
                    return null;
                case "onStopFinished":
                    onStateChanged(0);
                    return null;
                case "onStartTransition":
                    return null;
                case "toString":
                    return "OneHandedMode transition callback";
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return args != null && args.length > 0 && proxy == args[0];
                default:
                    return null;
            }
        });
        @SuppressWarnings("unchecked")
        List<Object> callbacks = (List<Object>) Reflect.getObjectField(organizer, "mTransitionCallbacks");
        callbacks.add(callback);

        if (preferences != null) {
            try {
                preferences.registerOnSharedPreferenceChangeListener(prefListener);
            } catch (Throwable ignored) {}
        }

        DisplayManager dm = context.getSystemService(DisplayManager.class);
        dm.registerDisplayListener(this, handler);

        IntentFilter screenFilter = new IntentFilter();
        screenFilter.addAction(Intent.ACTION_SCREEN_OFF);
        screenFilter.addAction(Intent.ACTION_SCREEN_ON);
        screenFilter.addAction(Intent.ACTION_USER_PRESENT);
        context.registerReceiver(screenStateReceiver, screenFilter, null, handler);

        registerReceiverCompat(externalStartReceiver, new IntentFilter(Protocol.ACTION_EXTERNAL_START), null);
        registerReceiverCompat(externalStopReceiver, new IntentFilter(Protocol.ACTION_EXTERNAL_STOP), null);
        registerReceiverCompat(internalSyncReceiver, new IntentFilter(Protocol.ACTION_INTERNAL_SYSUI_SYNC), Protocol.PERMISSION);
        registerReceiverCompat(controlReceiver, new IntentFilter(Protocol.ACTION_SYSUI), Protocol.PERMISSION);

        final Method pilferMethod = Reflect.findMethodExact(Class.forName("android.view.InputMonitor"), "pilferPointers");
        Runnable doPilfer = () -> {
            try {
                Object touchHandler = Reflect.getObjectField(controller, "mTouchHandler");
                Object monitor = Reflect.getObjectFieldOrNull(touchHandler, "mInputMonitor");
                if (monitor != null) pilferMethod.invoke(monitor);
            } catch (Throwable t) {
                Diagnostics.add("pilferPointers 失败: " + Diagnostics.concise(t));
            }
        };

        this.hiddenBarGesture = new XiaomiHiddenBarGesture(context, handler, new XiaomiHiddenBarGesture.Callback() {
            @Override public boolean canStart() { return !lubenweiSession && !lubenweiActive && getState() == 0 && canEnter(); }
            @Override public boolean isEnabled() { return config.gesturePullDown; }
            @Override public void pilferPointers() { doPilfer.run(); }
            @Override public void startOneHanded(boolean anchorRight) { triggerStart(anchorRight); }
        });

        this.swipeHoldGesture = new BottomSwipeHoldGesture(context, handler, new BottomSwipeHoldGesture.Callback() {
            @Override public boolean canStart() { return !lubenweiSession && !lubenweiActive && getState() == 0 && canEnter(); }
            @Override public boolean isEnabled() { return config.gestureSwipeHold; }
            @Override public int getHoldDurationMs() { return config.swipeHoldMs; }
            @Override public void pilferPointers() { doPilfer.run(); }
            @Override public void startOneHanded(boolean anchorRight) { triggerStart(anchorRight); }
        });

        this.lubenweiGestureRelay = new LubenweiGestureRelay(context, handler, new LubenweiGestureRelay.Callback() {
            @Override public void pilferPointers() { doPilfer.run(); }
            @Override public boolean isShadeHandlingTouch(long downTime) { return isShadeHandlingGesture(downTime); }
        });

        this.innerBackGesture = new OneHandedInnerBackGesture(context, handler, new OneHandedInnerBackGesture.Callback() {
            @Override public void pilferPointers() { doPilfer.run(); }
            @Override public boolean isShadeHandlingTouch(long downTime) { return isShadeHandlingGesture(downTime); }
        });

        handler.post(() -> {
            if (hasNonEmptyPrefs(preferences)) {
                applyConfig(ModuleConfig.fromPreferences(preferences), true);
            } else {
                ensureControllerEnabled();
            }
        });
        Diagnostics.add("HandyRuntime 已挂载到 OneHandedController（统一单手/卢本伟双模式管线）");
    }

    private void registerReceiverCompat(BroadcastReceiver r, IntentFilter filter, String perm) {
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(r, filter, perm, handler, Context.RECEIVER_EXPORTED);
        } else {
            context.registerReceiver(r, filter, perm, handler);
        }
    }

    private void notifySystemStopLubenwei() {
        try {
            context.sendBroadcast(new Intent(Protocol.ACTION_INTERNAL_SYSTEM_SYNC)
                    .setPackage("android")
                    .putExtra("op", "stop"), null);
        } catch (Throwable ignored) {}
    }

    /** Enters Lubenwei camera-side left-1/3 landscape mode on the native OneHanded display pipeline. */
    boolean enterLubenweiSession() {
        ensureControllerEnabled();
        screen = ScreenSpec.read(display, context.getResources().getDisplayMetrics().density);
        if (screen.width < 320 || screen.height <= screen.width) {
            Diagnostics.add("卢本伟模式需要竖屏物理尺寸，当前屏幕不满足");
            return false;
        }
        int st = getState();
        if (st == 2) {
            // Seamlessly morph from normal One-Handed Mode into Lubenwei Mode without flicker
            lubenweiSession = true;
            pendingLubenweiEntry = false;
            lubenweiExitAllowed = false;
            handler.removeCallbacks(sessionTimeoutRunnable);
            if (sideAnimator != null) sideAnimator.cancel();
            overlay.hide();
            background.hide();
            background.prepare(context, screen, Protocol.BG_BLACK, backgroundParentProvider.get());
            navigation.setHiddenForLubenwei(true);
            if (navGestureMode != null) navGestureMode.setLubenweiActive(true);
            if (lubenweiGestureRelay != null) lubenweiGestureRelay.reset();
            refreshLubenweiMatrices();
            Reflect.setField(controller, "mOffSetFraction", LUBENWEI_OFFSET_FRACTION);
            reassertLubenweiGeometry();
            handler.post(this::reassertLubenweiGeometry);
            publishMode(0);
            Diagnostics.add("已从单手模式无缝切换至卢本伟零黑边渲染管线");
            return true;
        }
        if (st == 1 || st == 3) {
            handler.postDelayed(() -> {
                if (lubenweiActive && !lubenweiSession) enterLubenweiSession();
            }, 240L);
            return true;
        }

        // State == 0: start native OneHandedDisplayAreaOrganizer in Lubenwei mode
        pendingLubenweiEntry = true;
        lubenweiExitAllowed = false;
        explicitTriggerBypass = true;
        try {
            Reflect.callMethod(controller, "startOneHanded");
            handler.postDelayed(() -> {
                if (lubenweiActive && getState() == 0) {
                    Diagnostics.add("卢本伟首轮进入未切入状态，尝试解锁控制器标志并重试");
                    ensureControllerEnabled();
                    pendingLubenweiEntry = true;
                    explicitTriggerBypass = true;
                    try {
                        Reflect.callMethod(controller, "startOneHanded");
                    } catch (Throwable ignored) {}
                    handler.postDelayed(() -> {
                        if (lubenweiActive && getState() == 0) {
                            Diagnostics.add("卢本伟重试仍未进入(state=0, lockedDisabled="
                                    + Reflect.getObjectFieldOrNull(controller, "mLockedDisabled")
                                    + ", enabled=" + Reflect.getObjectFieldOrNull(controller, "mIsOneHandedEnabled")
                                    + ")，通知回滚");
                            forceClearLubenweiState();
                            lubenweiActive = false;
                            notifySystemStopLubenwei();
                        }
                    }, 350L);
                }
            }, 260L);
            return true;
        } catch (Throwable t) {
            pendingLubenweiEntry = false;
            explicitTriggerBypass = false;
            Diagnostics.add("卢本伟模式启动 OneHanded 管线失败: " + Diagnostics.concise(t));
            return false;
        }
    }

    /** Cleanly exits Lubenwei session and smoothly animates back to full portrait screen. */
    void exitLubenweiSession() {
        pendingLubenweiEntry = false;
        if (!lubenweiSession && getState() == 0) {
            navigation.setHiddenForLubenwei(false);
            return;
        }
        lubenweiExitAllowed = true;
        int st = getState();
        if (st == 1) {
            exitPending = true;
        } else if (st == 2) {
            try {
                Reflect.callMethod(controller, "stopOneHanded");
            } catch (Throwable t) {
                Diagnostics.add("卢本伟模式退出 stopOneHanded 异常: " + Diagnostics.concise(t));
                forceClearLubenweiState();
            }
        } else {
            forceClearLubenweiState();
        }
    }

    private void forceClearLubenweiState() {
        lubenweiSession = false;
        pendingLubenweiEntry = false;
        lubenweiExitAllowed = false;
        if (lubenweiGestureRelay != null) lubenweiGestureRelay.reset();
        if (navGestureMode != null) navGestureMode.setLubenweiActive(false);
        background.hide();
        navigation.reset();
        Reflect.setField(controller, "mOffSetFraction", 1f - getScale());
    }

    void reassertLubenweiGeometry() {
        if (!lubenweiSession) return;
        refreshLubenweiMatrices();
        float offset = screen.height * LUBENWEI_OFFSET_FRACTION;
        Map<?, ?> leashes = (Map<?, ?>) Reflect.getObjectField(organizer, "mDisplayAreaTokenMap");
        SystemUiHooks.BYPASS_SET_POSITION_HOOK.set(Boolean.TRUE);
        try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
            background.apply(tx);
            for (Object val : leashes.values()) {
                SurfaceControl leash = (SurfaceControl) val;
                PointF point = transform(tx, leash, offset);
                tx.setPosition(leash, point.x, point.y);
            }
            tx.apply();
        } catch (Throwable t) {
            Diagnostics.add("reassertLubenweiGeometry 异常: " + Diagnostics.concise(t));
        } finally {
            SystemUiHooks.BYPASS_SET_POSITION_HOOK.remove();
        }
        try {
            Reflect.setField(organizer, "mLastVisualOffset", offset);
            Rect bounds = (Rect) Reflect.getObjectField(organizer, "mLastVisualDisplayBounds");
            bounds.set(0, 0, screen.width, screen.height);
            Object touchHandler = Reflect.getObjectField(controller, "mTouchHandler");
            Rect touchBounds = (Rect) Reflect.getObjectField(touchHandler, "mLastUpdatedBounds");
            touchBounds.set(0, 0, screen.width, screen.height);
        } catch (Throwable ignored) {}
    }

    private void refreshLubenweiMatrices() {
        ScreenSpec s = screen;
        if (s == null || s.width < 320 || s.height <= s.width) return;
        if (lbwMatrixW == s.width && lbwMatrixH == s.height) return;
        synchronized (lbwForwardMatrix) {
            lbwForwardMatrix.setValues(Geometry.lubenweiForwardMatrixValues(s.width, s.height));
            lbwInverseMatrix.setValues(Geometry.lubenweiInverseMatrixValues(s.width, s.height));
            lbwMatrixW = s.width;
            lbwMatrixH = s.height;
        }
    }

    void noteShadeWindowEvent(MotionEvent event) {
        if (event != null && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            lastShadeTouchDownTime = event.getDownTime();
        }
    }

    boolean isShadeHandlingGesture(long downTime) {
        return downTime != Long.MIN_VALUE && lastShadeTouchDownTime == downTime;
    }

    boolean isSurroundRootView(View v) {
        return overlay != null && overlay.isOwnRootView(v);
    }

    /**
     * Maps a MotionEvent delivered to a SurfaceFlinger-scaled SystemUI root window
     * (StatusBar, NotificationShade, ControlCenter, VolumeDialog) during One-Handed Mode so that
     * getRawX()/getRawY() and historical raw coordinates match logical portrait [0..W, 0..H]
     * while preserving exact window-local getX()/getY() for all pointers.
     */
    boolean mapOneHandedWindowMotionEvent(MotionEvent event) {
        if (!isOneHandedActive() || applyTransformMethod == null || event == null) return false;
        try {
            if (eventGetDisplayIdMethod != null
                    && !Integer.valueOf(Display.DEFAULT_DISPLAY).equals(eventGetDisplayIdMethod.invoke(event))) {
                return false;
            }
            ScreenSpec s = screen;
            if (s == null || s.width < 320 || s.height <= s.width) return false;
            float top = safeVisualOffset();
            float scale = Math.max(0.1f, 1f - top / s.height);
            if (scale >= 0.995f) return false;
            float anc = anchor;
            float left = s.width * (1f - scale) * anc;
            float origX = event.getX();
            float origY = event.getY();
            synchronized (ohForwardMatrix) {
                if (ohMatrixW != s.width || ohMatrixH != s.height
                        || Math.abs(ohMatrixTop - top) > 0.25f
                        || Math.abs(ohMatrixAnchor - anc) > 0.001f) {
                    ohForwardMatrix.setValues(Geometry.oneHandedForwardMatrixValues(scale, left, top));
                    ohInverseMatrix.setValues(Geometry.oneHandedInverseMatrixValues(scale, left, top));
                    ohMatrixW = s.width;
                    ohMatrixH = s.height;
                    ohMatrixTop = top;
                    ohMatrixAnchor = anc;
                }
                applyTransformMethod.invoke(event, ohInverseMatrix);
                event.transform(ohForwardMatrix);
            }
            event.setLocation(origX, origY);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void syncScaleToSystemServer(int percent) {
        try {
            context.sendBroadcast(new Intent(Protocol.ACTION_INTERNAL_SYSTEM_SYNC)
                    .setPackage("android")
                    .putExtra("op", "sync_scale")
                    .putExtra(Protocol.KEY_PERCENT, percent), null);
        } catch (Throwable ignored) {}
    }

    /**
     * Maps a MotionEvent delivered to a SurfaceFlinger-rotated SystemUI root window
     * (StatusBar, NotificationShade, ControlCenter, Lockscreen, VolumeDialog) so that
     * getRawX()/getRawY() and historical raw coordinates match rotated logical portrait space
     * while preserving exact window-local getX()/getY() for all pointers.
     */
    boolean mapLubenweiWindowMotionEvent(MotionEvent event) {
        if (!lubenweiSession || applyTransformMethod == null || event == null) return false;
        try {
            if (eventGetDisplayIdMethod != null
                    && !Integer.valueOf(Display.DEFAULT_DISPLAY).equals(eventGetDisplayIdMethod.invoke(event))) {
                return false;
            }
            refreshLubenweiMatrices();
            if (lbwMatrixW < 320 || lbwMatrixH <= lbwMatrixW) return false;
            float origX = event.getX();
            float origY = event.getY();
            synchronized (lbwForwardMatrix) {
                applyTransformMethod.invoke(event, lbwInverseMatrix);
                event.transform(lbwForwardMatrix);
            }
            event.setLocation(origX, origY);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    boolean triggerStart(boolean anchorRight) {
        if (lubenweiActive || lubenweiSession) {
            exitLubenweiSession();
            notifySystemStopLubenwei();
            return false;
        }
        if (getState() != 0 || !canEnter()) return false;
        explicitSideRequest = anchorRight;
        explicitTriggerBypass = true;
        downX = anchorRight ? screen.width : 0f;
        try {
            Reflect.callMethod(controller, "startOneHanded");
            return true;
        } catch (Throwable t) {
            explicitSideRequest = null;
            explicitTriggerBypass = false;
            Diagnostics.add("startOneHanded 调用异常: " + Diagnostics.concise(t));
            return false;
        }
    }

    private void applyConfig(ModuleConfig next, boolean fromPrefs) {
        ModuleConfig prev = this.config;
        this.config = next;
        overlay.configure(next);
        if (navGestureMode != null) navGestureMode.setKeepGestures(next.keepNavGestures);

        ScaleMemory.Selection sel = next.toScaleSelection();
        if (!fromPrefs) {
            lastBroadcastConfigAt = SystemClock.uptimeMillis();
            sel = new ScaleMemory.Selection(
                    next.percent,
                    sel.changeId.isEmpty() ? "app:" + SystemClock.elapsedRealtime() : sel.changeId,
                    ModuleConfig.createWriteStamp(context));
        }
        boolean scaleChanged = scaleMemory.synchronize(sel, resizing);
        if (scaleChanged) {
            pendingScale = getScale();
            syncScaleToSystemServer(Math.round(pendingScale * 100f));
            if (!lubenweiSession) {
                int st = getState();
                if (st == 2) {
                    applyGeometry(null);
                    overlay.update(getScale(), right);
                } else if (st == 1) {
                    resizePending = true;
                    restartAt = SystemClock.uptimeMillis() + 300L;
                    requestExit();
                }
            }
        }
        if (!lubenweiSession) {
            Reflect.setField(controller, "mOffSetFraction", 1f - getScale());
        }

        if (!fromPrefs && !lubenweiSession && prev != null && prev.left != next.left
                && getState() == 2 && right == next.left) {
            switchSide();
        }

        if (next.bgStyle != activeBgStyle) {
            activeBgStyle = next.bgStyle;
            if (isOneHandedActive()) {
                background.hide();
                prepareBackground();
                try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
                    background.apply(tx);
                    tx.apply();
                } catch (Throwable ignored) {}
            }
        }

        ensureControllerEnabled();
    }

    private void ensureControllerEnabled() {
        try {
            Object enabledObj = Reflect.getObjectFieldOrNull(controller, "mIsOneHandedEnabled");
            if (!Boolean.TRUE.equals(enabledObj)) {
                Reflect.setField(controller, "mIsOneHandedEnabled", true);
                Reflect.callMethod(controller, "updateOneHandedEnabled");
            }
            if (display.getRotation() == Surface.ROTATION_0
                    && Boolean.TRUE.equals(Reflect.getObjectFieldOrNull(controller, "mLockedDisabled"))) {
                try {
                    Reflect.callMethod(controller, "setLockedDisabled", false, false);
                } catch (Throwable ignored) {
                    Reflect.setField(controller, "mLockedDisabled", false);
                }
            }
        } catch (Throwable ignored) {}
    }

    boolean prepareEntry() {
        boolean enteringLbw = pendingLubenweiEntry;
        if (!enteringLbw && !canEnter()) {
            explicitSideRequest = null;
            explicitTriggerBypass = false;
            return false;
        }
        int st = getState();
        if (st == 2) {
            explicitSideRequest = null;
            explicitTriggerBypass = false;
            pendingLubenweiEntry = false;
            if (!lubenweiSession) requestExit();
            return false;
        }
        if (st != 0) {
            explicitSideRequest = null;
            explicitTriggerBypass = false;
            pendingLubenweiEntry = false;
            return false;
        }
        if (!enteringLbw && !explicitTriggerBypass && !config.gesturePullDown) {
            return false;
        }
        explicitTriggerBypass = false;

        try {
            Object stateObj = Reflect.getObjectField(controller, "mState");
            List<?> listeners = (List<?>) Reflect.getObjectField(stateObj, "mStateChangeListeners");
            Object tutorial = Reflect.getObjectFieldOrNull(controller, "mTutorialHandler");
            if (tutorial != null) listeners.remove(tutorial);
        } catch (Throwable ignored) {}

        screen = ScreenSpec.read(display, context.getResources().getDisplayMetrics().density);

        if (enteringLbw) {
            pendingLubenweiEntry = false;
            lubenweiSession = true;
            lubenweiExitAllowed = false;
            Reflect.setField(controller, "mOffSetFraction", LUBENWEI_OFFSET_FRACTION);
            return true;
        }

        // Only pull from RemotePreferences if non-empty and not overridden by a recent signed broadcast
        boolean recentBroadcast = (SystemClock.uptimeMillis() - lastBroadcastConfigAt) < 5000L;
        if (!recentBroadcast && hasNonEmptyPrefs(preferences)) {
            ModuleConfig latest = ModuleConfig.fromPreferences(preferences);
            this.config = latest;
            overlay.configure(latest);
            scaleMemory.synchronize(latest.toScaleSelection(), false);
            activeBgStyle = latest.bgStyle;
        }
        pendingScale = getScale();
        Reflect.setField(controller, "mOffSetFraction", 1f - getScale());

        if (explicitSideRequest != null) {
            right = explicitSideRequest;
            explicitSideRequest = null;
        } else {
            right = downX >= screen.width / 2f;
        }
        anchor = right ? 1f : 0f;
        return true;
    }

    private boolean canEnter() {
        try {
            KeyguardManager km = context.getSystemService(KeyguardManager.class);
            boolean provisioned = Settings.Global.getInt(
                    context.getContentResolver(), Settings.Global.DEVICE_PROVISIONED, 1) != 0;
            return display.getRotation() == Surface.ROTATION_0
                    && (km == null || !km.isKeyguardLocked())
                    && provisioned;
        } catch (Throwable ignored) {
            return false;
        }
    }

    boolean deferExit() {
        if (getState() == 1) {
            exitPending = true;
            return true;
        }
        return false;
    }

    Matrix displayToTaskMatrix() {
        float offset = safeVisualOffset();
        float visualScale = Math.max(0.1f, 1f - offset / screen.height);
        float x = screen.width * (1f - visualScale) * anchor;
        Matrix m = new Matrix();
        m.setValues(new float[] {
            1f / visualScale, 0f, -x / visualScale,
            0f, 1f / visualScale, -offset / visualScale,
            0f, 0f, 1f
        });
        return m;
    }

    PointF freeformPointToDisplay(float x, float y) {
        float offset = safeVisualOffset();
        float visualScale = Math.max(0.1f, 1f - offset / screen.height);
        float ox = screen.width * (1f - visualScale) * anchor;
        return new PointF(x * visualScale + ox, y * visualScale + offset);
    }

    private float safeVisualOffset() {
        float off = lastSurroundOffset;
        if (Float.isNaN(off) || off < 0f || off >= screen.height) {
            return screen.height * (1f - getScale());
        }
        return off;
    }

    @SuppressWarnings("deprecation")
    boolean hasVisibleFreeformTask() {
        try {
            Class<?> taskInfoClass = Class.forName("android.app.TaskInfo");
            Field cfgField = taskInfoClass.getField("configuration");
            Field visField = taskInfoClass.getField("isVisible");
            Field winCfgField = Configuration.class.getField("windowConfiguration");
            Method getMode = Class.forName("android.app.WindowConfiguration").getDeclaredMethod("getWindowingMode");
            ActivityManager am = context.getSystemService(ActivityManager.class);
            List<ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(Integer.MAX_VALUE);
            for (ActivityManager.RunningTaskInfo task : tasks) {
                if (visField.getBoolean(task)) {
                    Object wc = winCfgField.get(cfgField.get(task));
                    if (Integer.valueOf(5).equals(getMode.invoke(wc))) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    void requestExit() {
        if (lubenweiSession && !lubenweiExitAllowed) return;
        int st = getState();
        if (st == 1) {
            exitPending = true;
        } else if (st == 2) {
            try {
                Reflect.callMethod(controller, "stopOneHanded");
            } catch (Throwable t) {
                Diagnostics.add("stopOneHanded 调用异常: " + Diagnostics.concise(t));
            }
        }
    }

    void onStateChanged(int newState) {
        switch (newState) {
            case 1:
                lastSurroundOffset = Float.NaN;
                entryTime = SystemClock.elapsedRealtime();
                if (lubenweiSession) {
                    // Pure black background, NO HandySurround (never exit on blank tap), hide portrait nav bar
                    refreshLubenweiMatrices();
                    background.prepare(context, screen, Protocol.BG_BLACK, backgroundParentProvider.get());
                    navigation.setHiddenForLubenwei(true);
                    if (navGestureMode != null) navGestureMode.setLubenweiActive(true);
                    if (lubenweiGestureRelay != null) lubenweiGestureRelay.reset();
                } else {
                    prepareBackground();
                    overlay.show(screen, getScale(), right);
                    publishMode(right ? 2 : 1);
                }
                break;

            case 2:
                if (lubenweiSession) {
                    reassertLubenweiGeometry();
                    // Re-apply after all transition callbacks (including OneHandedTouchHandler) settle
                    handler.post(this::reassertLubenweiGeometry);
                    handler.postDelayed(this::reassertLubenweiGeometry, 120L);
                    if (exitPending) {
                        exitPending = false;
                        handler.post(this::exitLubenweiSession);
                    }
                } else {
                    overlay.onEntryFinished();
                    handler.removeCallbacks(sessionTimeoutRunnable);
                    handler.postDelayed(sessionTimeoutRunnable, MAX_SESSION_MS);
                    if (splitViewportListener != null) splitViewportListener.onSplitViewportChanged(true);
                    if (exitPending) {
                        exitPending = false;
                        handler.post(this::requestExit);
                    }
                }
                break;

            case 3:
                handler.removeCallbacks(sessionTimeoutRunnable);
                if (innerBackGesture != null) innerBackGesture.reset();
                if (sideAnimator != null) sideAnimator.cancel();
                if (resizing) finishResize(false);
                else cancelResizeFrame();
                if (!lubenweiSession) {
                    overlay.onExitStarted();
                }
                break;

            case 0:
                handler.removeCallbacks(sessionTimeoutRunnable);
                if (resizing) finishResize(false);
                else cancelResizeFrame();
                exitPending = false;
                boolean wasLbw = lubenweiSession;
                lubenweiSession = false;
                lubenweiExitAllowed = false;
                if (lubenweiGestureRelay != null) lubenweiGestureRelay.reset();
                if (innerBackGesture != null) innerBackGesture.reset();
                if (navGestureMode != null) navGestureMode.setLubenweiActive(false);
                background.hide();
                overlay.hide();
                navigation.reset();
                Reflect.setField(controller, "mOffSetFraction", 1f - getScale());
                if (!wasLbw) {
                    if (splitViewportListener != null) splitViewportListener.onSplitViewportChanged(false);
                    publishMode(0);
                    if (resizePending) {
                        resizePending = false;
                        long delay = Math.max(0L, restartAt - SystemClock.uptimeMillis());
                        boolean keepRight = right;
                        handler.postDelayed(() -> triggerStart(keepRight), delay);
                    }
                }
                break;

            default:
                break;
        }
    }

    private void prepareBackground() {
        background.prepare(context, screen, activeBgStyle, backgroundParentProvider.get());
    }

    private void switchSide() {
        if (!isOneHandedActive() || (sideAnimator != null && sideAnimator.isRunning())) return;
        right = !right;
        sideAnimator = ValueAnimator.ofFloat(anchor, right ? 1f : 0f);
        sideAnimator.setDuration(200L);
        sideAnimator.setInterpolator(Geometry::circularEaseOut);
        sideAnimator.addUpdateListener(anim -> {
            anchor = (Float) anim.getAnimatedValue();
            applyGeometry(null);
        });
        sideAnimator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (isOneHandedActive()) {
                    overlay.update(getScale(), right);
                    publishMode(right ? 2 : 1);
                }
            }
        });
        sideAnimator.start();
    }

    private void resize(float newScale, boolean finished) {
        if (!isOneHandedActive() || (sideAnimator != null && sideAnimator.isRunning())) return;
        pendingScale = newScale;
        resizing = true;
        if (finished) {
            finishResize(true);
        } else if (!resizeFramePosted) {
            resizeFramePosted = true;
            Choreographer.getInstance().postFrameCallback(resizeFrameCallback);
        }
    }

    private void applyResize() {
        resizeFramePosted = false;
        if (!isOneHandedActive()) return;
        if (Math.abs(pendingScale - getScale()) > 0.0001f) {
            scaleMemory.preview(pendingScale);
            Reflect.setField(controller, "mOffSetFraction", 1f - getScale());
            Long vsync = null;
            if (getVsyncIdMethod != null) {
                try {
                    vsync = (Long) getVsyncIdMethod.invoke(Choreographer.getInstance());
                } catch (Throwable ignored) {}
            }
            applyGeometry(vsync);
        }
    }

    private void cancelResizeFrame() {
        if (resizeFramePosted) {
            Choreographer.getInstance().removeFrameCallback(resizeFrameCallback);
            resizeFramePosted = false;
        }
    }

    private void finishResize(boolean updateWindow) {
        cancelResizeFrame();
        resizing = false;
        int percent = Geometry.clampPercent(Math.round(pendingScale * 100f));
        float newScale = percent / 100f;
        if (Math.abs(newScale - getScale()) > 0.0001f) {
            scaleMemory.preview(newScale);
            if (!lubenweiSession) Reflect.setField(controller, "mOffSetFraction", 1f - getScale());
            if (updateWindow && !lubenweiSession) applyGeometry(null);
        }
        ScaleMemory.SaveResult saved = scaleMemory.finishDrag(percent, ModuleConfig.createWriteStamp(context));
        syncScaleToSystemServer(saved.percent);
        if (updateWindow && !lubenweiSession) {
            overlay.update(getScale(), right);
        }
        Intent saveIntent = new Intent(Protocol.ACTION_SAVE_SCALE)
                .setClassName(Protocol.PACKAGE, Protocol.PACKAGE + ".ScaleReceiver")
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                .putExtra(Protocol.KEY_PERCENT, saved.percent)
                .putExtra(Protocol.KEY_SCALE_CHANGE_ID, saved.changeId)
                .putExtra(Protocol.KEY_SCALE_CHANGE_BOOT, saved.stamp.boot)
                .putExtra(Protocol.KEY_SCALE_CHANGE_TIME, saved.stamp.time);
        try {
            context.sendBroadcast(saveIntent);
        } catch (Throwable ignored) {}
    }

    private void applyGeometry(Long vsync) {
        if (lubenweiSession) {
            reassertLubenweiGeometry();
            return;
        }
        float offset = Math.round(screen.height * (1f - getScale()));
        Map<?, ?> leashes = (Map<?, ?>) Reflect.getObjectField(organizer, "mDisplayAreaTokenMap");
        SystemUiHooks.BYPASS_SET_POSITION_HOOK.set(Boolean.TRUE);
        try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
            if (vsync != null && setFrameTimelineMethod != null) {
                try { setFrameTimelineMethod.invoke(tx, vsync); } catch (Throwable ignored) {}
            }
            for (Object val : leashes.values()) {
                SurfaceControl leash = (SurfaceControl) val;
                PointF point = transform(tx, leash, offset);
                tx.setPosition(leash, point.x, point.y);
            }
            tx.apply();
        } catch (Throwable t) {
            Diagnostics.add("applyGeometry 异常: " + Diagnostics.concise(t));
        } finally {
            SystemUiHooks.BYPASS_SET_POSITION_HOOK.remove();
        }
        try {
            Reflect.setField(organizer, "mLastVisualOffset", offset);
            Rect bounds = (Rect) Reflect.getObjectField(organizer, "mLastVisualDisplayBounds");
            bounds.offsetTo(0, (int) offset);
            Object touchHandler = Reflect.getObjectField(controller, "mTouchHandler");
            Rect touchBounds = (Rect) Reflect.getObjectField(touchHandler, "mLastUpdatedBounds");
            touchBounds.set(bounds);
        } catch (Throwable ignored) {}
    }

    private void publishMode(int mode) {
        try {
            Settings.Global.putInt(context.getContentResolver(), "handy_mode", mode);
            Intent intent = new Intent("miui.action.handymode_change").putExtra("handymode", mode);
            if (mode == 0) intent.putExtra("handymodetime", SystemClock.elapsedRealtime() - entryTime);
            context.sendBroadcast(intent);
        } catch (Throwable ignored) {}
    }

    void onMotionEvent(MotionEvent event) {
        if (lubenweiSession) {
            if (lubenweiGestureRelay != null) {
                lubenweiGestureRelay.onMotionEvent(event, screen.width, screen.height);
            }
            return;
        }
        if (lubenweiActive) return;
        if (isOneHandedActive()) {
            if (innerBackGesture != null) {
                innerBackGesture.onMotionEvent(event, screen.width, screen.height, getScale(), right);
            }
            return;
        }
        if (getState() == 0 && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            downX = event.getRawX();
        }
        if (swipeHoldGesture != null) {
            swipeHoldGesture.onMotionEvent(event, screen.width, screen.height);
        }
        if (hiddenBarGesture != null) {
            hiddenBarGesture.onMotionEvent(event, screen.width, screen.height);
        }
    }

    PointF transform(SurfaceControl.Transaction tx, SurfaceControl leash, float offset) {
        background.apply(tx);
        if (lubenweiSession) {
            float targetOffset = Math.max(1f, screen.height * LUBENWEI_OFFSET_FRACTION);
            float p = Math.max(0f, Math.min(1f, offset / targetOffset));
            float lbwScale = Geometry.lubenweiScale(screen.width, screen.height);
            float targetX = (screen.width + lbwScale * screen.height) / 2f;

            float dsdx, dtdx, dtdy, dsdy, px, py;
            if (p >= 0.995f) {
                // Exact 90-degree clockwise matrix placing portrait UI upright on the camera-side left 1/3
                dsdx = 0f;
                dtdx = lbwScale;
                dtdy = -lbwScale;
                dsdy = 0f;
                px = targetX;
                py = 0f;
            } else {
                double theta = p * (Math.PI / 2.0);
                float cos = (float) Math.cos(theta);
                float sin = (float) Math.sin(theta);
                float sc = 1f + (lbwScale - 1f) * p;
                dsdx = sc * cos;
                dtdx = sc * sin;
                dtdy = -sc * sin;
                dsdy = sc * cos;
                px = targetX * p;
                py = 0f;
            }
            try {
                setMatrixMethod.invoke(tx, leash, dsdx, dtdx, dtdy, dsdy);
                setWindowCropMethod.invoke(tx, leash, screen.width, screen.height);
                setCornerRadiusMethod.invoke(tx, leash, screen.cornerRadius * p);
            } catch (Throwable ignored) {}
            return new PointF(px, py);
        }

        float y = offset;
        float currentScale = Math.max(0.05f, 1f - y / screen.height);
        float x = screen.width * (1f - currentScale) * anchor;
        try {
            setMatrixMethod.invoke(tx, leash, currentScale, 0f, 0f, currentScale);
            setWindowCropMethod.invoke(tx, leash, screen.width, screen.height);
            setCornerRadiusMethod.invoke(tx, leash, screen.cornerRadius);
        } catch (Throwable ignored) {}

        if (y != lastSurroundOffset || x != lastSurroundX) {
            lastSurroundOffset = y;
            lastSurroundX = x;
            navigation.update(currentScale, x);
            int st = getState();
            if (st == 1 || st == 2) {
                float gap = screen.width * (1f - currentScale);
                overlay.moveSettings(
                        screen.width * (1f - anchor) + gap * (anchor - 0.5f),
                        screen.height - gap / 2f);
            }
        }
        return new PointF(x, y);
    }

    private void openSettings() {
        try {
            Intent intent = new Intent(Intent.ACTION_MAIN)
                    .setClassName(Protocol.PACKAGE, Protocol.PACKAGE + ".MainActivity")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            context.startActivity(intent);
        } catch (Throwable t) {
            Diagnostics.add("打开模块设置失败: " + Diagnostics.concise(t));
        }
    }

    @Override public void onDisplayChanged(int displayId) {
        if (displayId != Display.DEFAULT_DISPLAY) return;
        ScreenSpec changed = ScreenSpec.read(display, context.getResources().getDisplayMetrics().density);
        if (lubenweiSession) {
            if (changed.width >= 320 && changed.height > changed.width) {
                screen = changed;
                handler.post(this::reassertLubenweiGeometry);
            }
            return;
        }
        if (getState() != 0 && (display.getRotation() != Surface.ROTATION_0 || !changed.sameSize(screen))) {
            resizePending = false;
            exitPending = false;
            try {
                Reflect.callMethod(organizer, "finishOffset", 0, 2);
            } catch (Throwable ignored) {}
        }
        screen = changed;
    }

    @Override public void onDisplayAdded(int displayId) {}
    @Override public void onDisplayRemoved(int displayId) {}
}
