package com.johnwong.onehandedmode;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceControl;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import io.github.libxposed.api.XposedModule;

/**
 * Unified libxposed API 102 module entry point dispatching cleanly across:
 * - system_server (Top Window hardware guard & portrait lock, global 3x Vol-Down emergency,
 *   DO_NOT_PILFER pointer gestures for both modes, Xiaomi/Oplus WM adapters)
 * - com.android.systemui (Unified WMShell One-Handed & Top Window renderer, gestures,
 *   freeform/split coexistence, temporary keyguard bypass)
 * - optional launcher / sidebar packages (AOSP taskbar, ColorOS sidebar & canvas)
 */
public final class Entry extends XposedModule {
    static volatile SystemServerController controller;
    static volatile boolean hooksReady;
    static volatile String hookFailure = "系统 Hook 尚未就绪";

    private static volatile Entry instance;
    private volatile OplusHandySpace handySpace;
    private boolean systemServerInstalled;
    private boolean platformSupportInstalled;

    static void logError(Throwable t) {
        Diagnostics.add(Diagnostics.concise(t));
        Entry e = instance;
        if (e != null) e.log(Log.ERROR, "伪单手模式", Diagnostics.concise(t), t);
        else Log.e("伪单手模式", Diagnostics.concise(t), t);
    }

    @Override public void onModuleLoaded(ModuleLoadedParam p) {
        instance = this;
        Diagnostics.setProcessTag(p.getProcessName());
        Diagnostics.add("Framework: " + getFrameworkName() + " " + getFrameworkVersion()
                + " (" + getFrameworkVersionCode() + ") API " + getApiVersion()
                + "; process=" + p.getProcessName());
        if (p.isSystemServer() || "com.android.systemui".equals(p.getProcessName())) {
            enablePlatformSupport();
        }
    }

    private void enablePlatformSupport() {
        if (platformSupportInstalled) return;
        platformSupportInstalled = true;
        try {
            Class<?> props = Class.forName("android.os.SystemProperties");
            Method getBool = props.getDeclaredMethod("getBoolean", String.class, boolean.class);
            hook(getBool).intercept(chain ->
                    "ro.support_one_handed_mode".equals(chain.getArg(0)) ? Boolean.TRUE : chain.proceed());
        } catch (Throwable t) {
            Diagnostics.add("ro.support_one_handed_mode 覆盖失败: " + Diagnostics.concise(t));
        }
    }

    @Override public synchronized void onSystemServerStarting(SystemServerStartingParam p) {
        if (systemServerInstalled) return;
        systemServerInstalled = true;
        Diagnostics.setProcessTag("system");
        ClassLoader loader = p.getClassLoader();
        startSystemBootstrap(loader);

        // 1. Install minimal, stable portrait-lock (for Top Window) & global 3x Vol-Down emergency hooks
        List<HookHandle> behaviorHooks = new ArrayList<>();
        try {
            Class<?> rotationClass = Reflect.findClass("com.android.server.wm.DisplayRotation", loader);
            Class<?> policyClass = Reflect.findClass("com.android.server.policy.PhoneWindowManager", loader);
            Method rotation = Reflect.findMethodExact(rotationClass, "rotationForOrientation", int.class, int.class);
            Method keys = Reflect.findMethodExact(policyClass, "interceptKeyBeforeQueueing", KeyEvent.class, int.class);

            behaviorHooks.add(hook(rotation).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                SystemServerController c = controller;
                if (c != null && c.active) {
                    try {
                        Object dc = Reflect.getObjectField(chain.getThisObject(), "mDisplayContent");
                        if (Integer.valueOf(0).equals(Reflect.callMethod(dc, "getDisplayId"))) return 0;
                    } catch (Throwable ignored) {}
                }
                return chain.proceed();
            }));

            behaviorHooks.add(hook(keys).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                SystemServerController c = controller;
                if (c != null) {
                    KeyEvent e = (KeyEvent) chain.getArg(0);
                    if (e != null && e.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN
                            && e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                        c.emergencyKey();
                    }
                }
                return chain.proceed();
            }));

            hooksReady = true;
            hookFailure = "";
            Diagnostics.add("system_server 方向锁定与应急按键 Hook 已就绪");
        } catch (Throwable t) {
            hooksReady = false;
            hookFailure = Diagnostics.concise(t);
            for (HookHandle h : behaviorHooks) {
                try { h.unhook(); } catch (Throwable ignored) {}
            }
            logError(t);
        }

        // 2. Install pointer event hook & Xiaomi/Oplus system_server adapters after services start
        try {
            Class<?> server = Class.forName("com.android.server.SystemServer", false, loader);
            Method startOther = null;
            for (Method m : server.getDeclaredMethods()) {
                if ("startOtherServices".equals(m.getName())) {
                    startOther = m;
                    break;
                }
            }
            if (startOther != null) {
                deoptimize(startOther);
                hook(startOther).intercept(chain -> {
                    Object res = chain.proceed();
                    Context sysCtx = (Context) Reflect.getObjectField(chain.getThisObject(), "mSystemContext");
                    Thread t = new Thread(() -> {
                        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                        installVendorSystemServerAdapters(sysCtx, loader);
                    }, "OneHanded-SysAdapters");
                    t.start();
                    return res;
                });
            }
        } catch (Throwable t) {
            Diagnostics.add("可选厂商 system_server 适配入口跳过: " + Diagnostics.concise(t));
        }
    }

    private void installVendorSystemServerAdapters(Context context, ClassLoader loader) {
        boolean isXiaomi = "Xiaomi".equalsIgnoreCase(Build.MANUFACTURER) || "Redmi".equalsIgnoreCase(Build.MANUFACTURER);
        try {
            installSystemPointerEventHook(context, loader, isXiaomi);
            Diagnostics.add(isXiaomi
                    ? "系统底边横滑停顿、顶窗边缘手势与小米顶边下拉映射已安装"
                    : "系统底边横滑停顿与顶窗边缘手势监听已安装");
        } catch (Throwable t) {
            Diagnostics.add("系统指针手势适配跳过: " + Diagnostics.concise(t));
        }
        if (isXiaomi) {
            try {
                installXiaomiSplitFinish(context, loader);
                Diagnostics.add("小米分屏圆角同步已安装");
            } catch (Throwable t) {
                Diagnostics.add("小米分屏圆角适配跳过: " + Diagnostics.concise(t));
            }
        }
        if (OplusFreeformCoexist.isSystemServerAvailable(loader)) {
            try {
                new OplusFreeformCoexist(this, loader).installSystemServer(context);
            } catch (Throwable t) {
                Diagnostics.add("Oplus system_server 适配跳过: " + Diagnostics.concise(t));
            }
        }
    }

    private void installXiaomiSplitFinish(Context context, ClassLoader loader) throws Exception {
        Class<?> owner = Reflect.findClassOrNull("com.android.server.wm.MiuiSoScManagerImpl", loader);
        if (owner == null) return;
        Class<?> container = Class.forName("com.android.server.wm.WindowContainer", false, loader);
        Method finish = owner.getDeclaredMethod("buildFinishTransaction", SurfaceControl.Transaction.class, container);
        Method isSplitRoot = Reflect.findMethodOrNull(owner, "isSoScRootTask", container);
        if (isSplitRoot == null) isSplitRoot = Reflect.findMethodOrNull(owner, "isInSoScMode", container);
        if (isSplitRoot == null) return;
        final Method checkSplit = isSplitRoot;
        Method getLeash = container.getDeclaredMethod("getSurfaceControl");
        getLeash.setAccessible(true);
        Method setRadius = SurfaceControl.Transaction.class.getDeclaredMethod(
                "setCornerRadius", SurfaceControl.class, float.class);
        deoptimize(finish);
        hook(finish).intercept(chain -> {
            Object res = chain.proceed();
            Object target = chain.getArg(1);
            if (Boolean.TRUE.equals(checkSplit.invoke(chain.getThisObject(), target))
                    && Settings.Global.getInt(context.getContentResolver(), "handy_mode", 0) != 0) {
                Object sc = getLeash.invoke(target);
                if (sc instanceof SurfaceControl) {
                    setRadius.invoke(chain.getArg(0), sc, 0f);
                }
            }
            return res;
        });
    }

    private void installSystemPointerEventHook(Context context, ClassLoader loader, boolean mapXiaomiTopSwipe) throws Exception {
        Class<?> listener = Class.forName("com.android.server.wm.SystemGesturesPointerEventListener", false, loader);
        Method receive = listener.getDeclaredMethod("onPointerEvent", MotionEvent.class);
        final OplusHandySpace space = mapXiaomiTopSwipe
                ? new OplusHandySpace(context, getRemotePreferences(Protocol.PREF_GROUP))
                : null;
        this.handySpace = space;
        bindHandySpaceToController();
        int statusBarRes = context.getResources().getIdentifier("status_bar_height", "dimen", "android");
        final int topInset = statusBarRes != 0 ? context.getResources().getDimensionPixelSize(statusBarRes) : 96;
        final boolean[] fromViewportTop = new boolean[1];
        final boolean[] inTopWindowViewport = new boolean[1];
        deoptimize(receive);
        hook(receive).intercept(chain -> {
            MotionEvent event = (MotionEvent) chain.getArg(0);
            if (event != null) {
                SystemServerController c = controller;
                if (c != null && c.active) {
                    // Map Top Window viewport touches into logical portrait space for system-edge gestures
                    // (e.g., immersive transient bars) and suppress raw touches in the right 2/3 black area.
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        inTopWindowViewport[0] = c.isInsideTopWindowViewport(event);
                    }
                    if (!inTopWindowViewport[0]) {
                        return null;
                    }
                    MotionEvent logicalTopWindow = MotionEvent.obtain(event);
                    try {
                        if (c.mapTopWindowGlobalInput(logicalTopWindow)) {
                            return chain.proceed(new Object[] {logicalTopWindow});
                        }
                        return null;
                    } finally {
                        logicalTopWindow.recycle();
                    }
                }
                boolean ohActive = space != null && space.isActive();
                if (!ohActive) {
                    if (c != null) {
                        try { c.onSystemPointerEvent(event); } catch (Throwable ignored) {}
                    }
                    return chain.proceed();
                }
                MotionEvent logical = MotionEvent.obtain(event);
                try {
                    space.mapGlobalInput(logical);
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        float w = context.getResources().getDisplayMetrics().widthPixels;
                        fromViewportTop[0] = logical.getY() >= 0f && logical.getY() <= topInset
                                && logical.getX() >= 0f && logical.getX() <= w;
                    }
                    return fromViewportTop[0] ? chain.proceed(new Object[] {logical}) : chain.proceed();
                } finally {
                    logical.recycle();
                }
            }
            return chain.proceed();
        });
    }

    private void startSystemBootstrap(ClassLoader loader) {
        HandlerThread thread = new HandlerThread("OneHandedBootstrap");
        thread.start();
        Handler handler = new Handler(thread.getLooper());
        handler.post(new Runnable() {
            int errors;

            @Override public void run() {
                try {
                    String boot = (String) Reflect.callStaticMethod(
                            Reflect.findClass("android.os.SystemProperties", loader), "get", "sys.boot_completed", "0");
                    if (!"1".equals(boot)) {
                        handler.postDelayed(this, 1500);
                        return;
                    }
                    Object at = Reflect.callStaticMethod(
                            Reflect.findClass("android.app.ActivityThread", loader), "currentActivityThread");
                    Context ctx = (Context) Reflect.callMethod(at, "getSystemContext");
                    SystemServerController c = controller;
                    if (c == null) {
                        try {
                            android.content.SharedPreferences prefs = null;
                            try { prefs = getRemotePreferences(Protocol.PREF_GROUP); } catch (Throwable ignored) {}
                            c = new SystemServerController(ctx, loader, prefs);
                            controller = c;
                            bindHandySpaceToController();
                            c.start();
                        } catch (Throwable t) {
                            hookFailure = Diagnostics.concise(t);
                            logError(t);
                        }
                    }
                    Handler rxHandler = c != null ? c.handler : handler;
                    ctx.registerReceiver(new BroadcastReceiver() {
                        @Override public void onReceive(Context c2, Intent intent) {
                            boolean clearLogs = "clear_logs".equals(intent.getStringExtra("op"));
                            if (clearLogs) Diagnostics.clear();
                            SystemServerController cur = controller;
                            Bundle state;
                            if (cur != null) {
                                state = cur.command(intent);
                            } else {
                                state = new Bundle();
                                state.putInt("versionCode", Protocol.VERSION_CODE);
                                state.putString("versionName", Protocol.VERSION_NAME);
                                state.putBoolean("active", false);
                                state.putBoolean("ready", false);
                                state.putString("message", "系统框架模块已加载，初始化异常：" + hookFailure);
                            }
                            state.putBoolean("logsCleared", clearLogs);
                            state.putString("diagnostics", Diagnostics.report("System hooks ready: " + hooksReady));
                            setResultCode(1);
                            setResultExtras(state);
                        }
                    }, new IntentFilter(Protocol.ACTION_SYSTEM), Protocol.PERMISSION, rxHandler, Context.RECEIVER_EXPORTED);
                    ctx.registerReceiver(new BroadcastReceiver() {
                        @Override public void onReceive(Context c2, Intent intent) {
                            SystemServerController cur = controller;
                            if (cur == null) return;
                            String syncOp = intent.getStringExtra("op");
                            if ("stop".equals(syncOp)) {
                                boolean skipSysUi = intent.getBooleanExtra("skipSysUiSync", false);
                                cur.stop(skipSysUi ? "已切换至单手模式并恢复顶窗设置" : "已退出顶窗模式并恢复系统设置",
                                        false, !skipSysUi);
                            } else if ("inject_key".equals(syncOp)) {
                                int keyCode = intent.getIntExtra("keyCode", 0);
                                if (keyCode > 0) cur.injectKeyFallback(keyCode);
                            } else if ("sync_scale".equals(syncOp)) {
                                int pct = intent.getIntExtra(Protocol.KEY_PERCENT, 0);
                                if (pct >= Protocol.MIN_PERCENT && pct <= Protocol.MAX_PERCENT) {
                                    cur.onScaleSynced(pct);
                                }
                            }
                        }
                    }, new IntentFilter(Protocol.ACTION_INTERNAL_SYSTEM_SYNC),
                            "android.permission.STATUS_BAR_SERVICE", rxHandler, Context.RECEIVER_EXPORTED);
                    Diagnostics.add("system_server 控制与诊断通道已注册");
                } catch (Throwable t) {
                    if (errors++ < 3) logError(t);
                    if (errors < 40) handler.postDelayed(this, 1500);
                }
            }
        });
    }

    @Override public void onPackageReady(PackageReadyParam p) {
        String pkg = p.getPackageName();
        if (p.isFirstPackage() && "com.oplus.pscanvas".equals(pkg)) {
            try { new OplusFreeformCoexist(this, p.getClassLoader()).installCanvasInput(); } catch (Throwable ignored) {}
            return;
        }
        if (p.isFirstPackage() && AospTaskbarNavigation.PACKAGES.contains(pkg)
                && pkg.equals(Application.getProcessName())) {
            try { new AospTaskbarNavigation(this, p.getClassLoader()).install(); } catch (Throwable ignored) {}
            return;
        }
        if (p.isFirstPackage() && "com.coloros.smartsidebar".equals(pkg)
                && OplusFreeformCoexist.isSidebarAvailable(p.getClassLoader())) {
            try { new OplusFreeformCoexist(this, p.getClassLoader()).installSidebar(); } catch (Throwable ignored) {}
            return;
        }
        if ("com.android.systemui".equals(pkg) && "com.android.systemui".equals(Application.getProcessName())) {
            enablePlatformSupport();
            SystemUiHooks.install(this, p.getClassLoader());
        }
    }

    private void bindHandySpaceToController() {
        OplusHandySpace space = handySpace;
        SystemServerController c = controller;
        if (space != null && c != null) {
            space.setPercentSource(c::getCurrentPercent);
            c.setOnPercentChanged(space::refresh);
        }
    }
}
