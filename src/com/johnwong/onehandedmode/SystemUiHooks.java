package com.johnwong.onehandedmode;

import android.animation.Animator;
import android.animation.ValueAnimator;
import android.content.ContentResolver;
import android.content.SharedPreferences;
import android.graphics.PointF;
import android.os.Bundle;
import android.os.Handler;
import android.os.Process;
import android.provider.Settings;
import android.util.Log;
import android.view.InputEvent;
import android.view.MotionEvent;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewParent;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import io.github.libxposed.api.XposedModule;

/**
 * Installs all SystemUI hooks: native WMShell OneHandedController adaptation (shared by both
 * One-Handed Mode and Top Window Mode), RootDisplayAreaOrganizer background parent, navigation bar
 * scaling, multitasking coexistence, and temporary keyguard bypass hook.
 */
final class SystemUiHooks {
    private static final class AnimationSurface {
        SurfaceControl leash;
        float offsetBias;
    }

    private static final int ROOT_NORMAL = 0;
    private static final int ROOT_SKIP_NAV = 1;
    private static final int ROOT_SHADE = 2;

    static final ThreadLocal<Boolean> BYPASS_SET_POSITION_HOOK = new ThreadLocal<>();

    private static volatile boolean installed;
    private static volatile boolean freeformCoexistEnabled;
    private static volatile SurfaceControl screenshotBackgroundParent;
    private static volatile HandyRuntime runtime;
    private static final ConcurrentHashMap<Class<?>, Integer> ROOT_VIEW_KIND = new ConcurrentHashMap<>();

    private SystemUiHooks() {}

    static boolean isFreeformCoexistEnabled() {
        return freeformCoexistEnabled;
    }

    static synchronized void install(XposedModule module, ClassLoader loader) {
        if (installed) return;
        installed = true;
        Diagnostics.setProcessTag("com.android.systemui");

        try {
            HandyNavigation navigation = new HandyNavigation();
            NavigationGestureMode navGestureMode = new NavigationGestureMode(module, loader);
            SharedPreferences prefs = null;
            try {
                prefs = module.getRemotePreferences(Protocol.PREF_GROUP);
            } catch (Throwable t) {
                Diagnostics.add("RemotePreferences 暂不可用，将依赖广播同步配置: " + Diagnostics.concise(t));
            }
            final SharedPreferences finalPrefs = prefs;

            // Keep native one-handed infrastructure awake in SystemUI without mutating Settings DB
            Method secureGetInt = Settings.Secure.class.getDeclaredMethod(
                    "getIntForUser", ContentResolver.class, String.class, int.class, int.class);
            module.hook(secureGetInt).intercept(chain -> {
                String key = (String) chain.getArg(1);
                if ("one_handed_mode_enabled".equals(key)) return 1;
                if ("one_handed_mode_timeout".equals(key)
                        || "taps_app_to_exit".equals(key)
                        || "swipe_bottom_to_notification_enabled".equals(key)) {
                    return 0;
                }
                return chain.proceed();
            });

            String prefix = "com.android.wm.shell.onehanded.";
            Class<?> controllerClass = Class.forName(prefix + "OneHandedController", false, loader);
            for (Method m : controllerClass.getDeclaredMethods()) module.deoptimize(m);
            Class<?> settingsUtilClass = Reflect.findClassOrNull(prefix + "OneHandedSettingsUtil", loader);
            if (settingsUtilClass != null) {
                for (Method m : settingsUtilClass.getDeclaredMethods()) module.deoptimize(m);
            }

            for (Constructor<?> ctor : controllerClass.getDeclaredConstructors()) {
                module.deoptimize(ctor);
                module.hook(ctor).intercept(chain -> {
                    Object res = chain.proceed();
                    Object instance = chain.getThisObject();
                    try {
                        HandyRuntime rt = new HandyRuntime(
                                instance, finalPrefs, navigation, navGestureMode, () -> screenshotBackgroundParent);
                        runtime = rt;
                        rt.attach();
                        Handler shellHandler = (Handler) Reflect.getObjectField(instance, "mMainHandler");
                        shellHandler.post(() -> probeOptionalAdapters(module, loader, instance, shellHandler));
                        module.log(Log.INFO, "伪单手模式", "OneHandedController attached");
                    } catch (Throwable t) {
                        Diagnostics.add("HandyRuntime 初始化失败: " + Diagnostics.concise(t));
                        module.log(Log.ERROR, "伪单手模式", "HandyRuntime init failed", t);
                    }
                    return res;
                });
            }

            Method startOneHanded = controllerClass.getDeclaredMethod("startOneHanded");
            module.hook(startOneHanded).intercept(chain -> {
                HandyRuntime rt = runtime;
                if (rt != null && !rt.prepareEntry()) return null;
                return chain.proceed();
            });

            Method stopOneHanded = controllerClass.getDeclaredMethod("stopOneHanded", int.class);
            module.hook(stopOneHanded).intercept(chain -> {
                HandyRuntime rt = runtime;
                if (rt == null) return chain.proceed();
                // During Top Window Mode, block ALL implicit exits (screen-off, lockscreen, app switch, blank tap, IME)
                if (rt.isTopWindowSession() && !rt.isTopWindowExitAllowed()) {
                    return null;
                }
                int reason = (Integer) chain.getArg(0);
                boolean shouldStop;
                if (reason == 2 || reason == 3 || reason == 6) {
                    shouldStop = false;
                } else if (reason == 5) {
                    shouldStop = !rt.keepNavGestures() && !freeformCoexistEnabled && rt.hasVisibleFreeformTask();
                } else {
                    shouldStop = true;
                }
                if (!shouldStop || rt.deferExit()) return null;
                return chain.proceed();
            });

            Class<?> stateClass = Class.forName(prefix + "OneHandedState", false, loader);
            Method setState = stateClass.getDeclaredMethod("setState", int.class);
            module.hook(setState).intercept(chain -> {
                Object res = chain.proceed();
                int state = (Integer) chain.getArg(0);
                HandyRuntime rt = runtime;
                if (rt != null && (state == 1 || state == 3)) {
                    rt.onStateChanged(state);
                }
                return res;
            });

            Class<?> touchReceiverClass = Class.forName(prefix + "OneHandedTouchHandler$EventReceiver", false, loader);
            Method onInputEvent = touchReceiverClass.getDeclaredMethod("onInputEvent", InputEvent.class);
            module.hook(onInputEvent).intercept(chain -> {
                Object ev = chain.getArg(0);
                HandyRuntime rt = runtime;
                if (ev instanceof MotionEvent && rt != null) {
                    rt.onMotionEvent((MotionEvent) ev);
                }
                return chain.proceed();
            });

            // Keep native OneHandedTouchHandler from misinterpreting Top Window viewport touches as outside-area exits
            try {
                Class<?> touchHandlerClass = Class.forName(prefix + "OneHandedTouchHandler", false, loader);
                Method onMotionEvent = Reflect.findMethodOrNull(touchHandlerClass, "onMotionEvent", MotionEvent.class);
                if (onMotionEvent != null) {
                    module.deoptimize(onMotionEvent);
                    module.hook(onMotionEvent).intercept(chain -> {
                        HandyRuntime rt = runtime;
                        if (rt != null && rt.isTopWindowSession()) {
                            return Boolean.TRUE;
                        }
                        return chain.proceed();
                    });
                }
            } catch (Throwable t) {
                Diagnostics.add("OneHandedTouchHandler.onMotionEvent Hook 跳过: " + Diagnostics.concise(t));
            }

            // Transform raw coordinates for all SurfaceFlinger-transformed SystemUI root windows
            // during both Top Window Mode (90-deg rotated left 1/3) and One-Handed Mode (proportional shrink),
            // so StatusBar / NotificationShade / ControlCenter pull-down side detection (left=Shade vs
            // right=Control Center), drag distance, panel switching, sliders, swipe-up dismiss, and
            // lockscreen unlock behave 1:1 identically to full screen at every scale.
            try {
                Method dispatchPointer = View.class.getDeclaredMethod("dispatchPointerEvent", MotionEvent.class);
                module.hook(dispatchPointer).intercept(chain -> {
                    HandyRuntime rt = runtime;
                    if (rt == null) return chain.proceed();
                    boolean topWin = rt.isTopWindowSession();
                    boolean oh = !topWin && rt.isOneHandedActive();
                    if (!topWin && !oh) {
                        return chain.proceed();
                    }
                    Object target = chain.getThisObject();
                    Object evObj = chain.getArg(0);
                    if (!(target instanceof View) || !(evObj instanceof MotionEvent)) {
                        return chain.proceed();
                    }
                    View v = (View) target;
                    ViewParent parent = v.getParent();
                    // Only transform once at each window's root view (parent is ViewRootImpl, never a View)
                    if (parent == null || parent instanceof View) {
                        return chain.proceed();
                    }
                    if (rt.isSurroundRootView(v)) {
                        return chain.proceed();
                    }
                    int kind = classifyRootView(v.getClass());
                    if (kind == ROOT_SKIP_NAV) {
                        return chain.proceed();
                    }
                    MotionEvent orig = (MotionEvent) evObj;
                    if (kind == ROOT_SHADE && orig.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        rt.noteShadeWindowEvent(orig);
                    }
                    MotionEvent mapped = MotionEvent.obtain(orig);
                    try {
                        boolean transformed = topWin
                                ? rt.mapTopWindowWindowMotionEvent(mapped)
                                : rt.mapOneHandedWindowMotionEvent(mapped);
                        if (transformed) {
                            return chain.proceed(new Object[] {mapped});
                        }
                        return chain.proceed();
                    } finally {
                        mapped.recycle();
                    }
                });
                Diagnostics.add("SystemUI 窗口原生触控坐标映射已安装（单手 + 顶窗双模式）");
            } catch (Throwable t) {
                Diagnostics.add("SystemUI 窗口坐标映射安装失败: " + Diagnostics.concise(t));
            }

            Class<?> interpolatorClass = Class.forName(
                    prefix + "OneHandedAnimationController$OneHandedInterpolator", false, loader);
            Method getInterpolation = interpolatorClass.getDeclaredMethod("getInterpolation", float.class);
            module.hook(getInterpolation).intercept(chain -> Geometry.circularEaseOut((Float) chain.getArg(0)));

            Class<?> animatorClass = Class.forName(
                    prefix + "OneHandedAnimationController$OneHandedTransitionAnimator", false, loader);
            Field leashField = Reflect.findField(animatorClass, "mLeash");
            ThreadLocal<AnimationSurface> currentSurface = ThreadLocal.withInitial(AnimationSurface::new);

            hookAnimatorMethod(module, animatorClass, "onAnimationUpdate", ValueAnimator.class, leashField, currentSurface, 0.5f);
            hookAnimatorMethod(module, animatorClass, "onAnimationStart", Animator.class, leashField, currentSurface, 0f);
            hookAnimatorMethod(module, animatorClass, "onAnimationEnd", Animator.class, leashField, currentSurface, 0f);

            Method setPosition = SurfaceControl.Transaction.class.getDeclaredMethod(
                    "setPosition", SurfaceControl.class, float.class, float.class);
            module.hook(setPosition).intercept(chain -> {
                AnimationSurface surface = currentSurface.get();
                SurfaceControl activeLeash = surface.leash;
                if (activeLeash == null || activeLeash != chain.getArg(0)) {
                    return chain.proceed();
                }
                if (Boolean.TRUE.equals(BYPASS_SET_POSITION_HOOK.get())) {
                    return chain.proceed();
                }
                HandyRuntime rt = runtime;
                if (rt == null) {
                    return chain.proceed();
                }
                PointF pos = rt.transform(
                        (SurfaceControl.Transaction) chain.getThisObject(),
                        activeLeash,
                        (Float) chain.getArg(2) - surface.offsetBias);
                return chain.proceed(new Object[] {activeLeash, pos.x, pos.y});
            });

            Class<?> organizerClass = Class.forName(prefix + "OneHandedDisplayAreaOrganizer", false, loader);
            Method resetWindowsOffset = organizerClass.getDeclaredMethod("resetWindowsOffset");
            Method setMatrix = SurfaceControl.Transaction.class.getDeclaredMethod(
                    "setMatrix", SurfaceControl.class, float.class, float.class, float.class, float.class);
            module.hook(resetWindowsOffset).intercept(chain -> {
                HandyRuntime rt = runtime;
                if (rt != null && rt.isTopWindowSession() && !rt.isTopWindowExitAllowed()) {
                    rt.reassertTopWindowGeometry();
                    return null;
                }
                Object res = chain.proceed();
                try {
                    Map<?, ?> leashes = (Map<?, ?>) Reflect.getObjectField(chain.getThisObject(), "mDisplayAreaTokenMap");
                    try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
                        for (Object val : leashes.values()) {
                            setMatrix.invoke(tx, val, 1f, 0f, 0f, 1f);
                        }
                        tx.apply();
                    }
                } catch (Throwable ignored) {}
                return res;
            });

            Class<?> rootClass = Class.forName("com.android.wm.shell.RootDisplayAreaOrganizer", false, loader);
            Class<?> infoClass = Class.forName("android.window.DisplayAreaInfo", false, loader);
            Field displayIdField = infoClass.getField("displayId");
            for (Constructor<?> c : rootClass.getDeclaredConstructors()) module.deoptimize(c);
            for (Method m : rootClass.getDeclaredMethods()) module.deoptimize(m);
            Method appeared = rootClass.getDeclaredMethod("onDisplayAreaAppeared", infoClass, SurfaceControl.class);
            module.hook(appeared).intercept(chain -> {
                Object res = chain.proceed();
                if (displayIdField.getInt(chain.getArg(0)) == 0) {
                    screenshotBackgroundParent = (SurfaceControl) chain.getArg(1);
                }
                return res;
            });

            try {
                navigation.install(module, loader);
                Diagnostics.add("导航栏缩放适配器已安装");
            } catch (Throwable t) {
                Diagnostics.add("导航栏缩放适配器跳过: " + Diagnostics.concise(t));
            }

            try {
                navGestureMode.install();
            } catch (Throwable t) {
                Diagnostics.add("保留导航手势适配器跳过: " + Diagnostics.concise(t));
            }

            KeyguardBypassHook.install(module, loader);
            Diagnostics.add("SystemUI 核心单手与顶窗统一引擎 Hook 全部安装完成");
        } catch (Throwable t) {
            Diagnostics.add("SystemUI Hook 安装失败: " + Diagnostics.concise(t));
            module.log(Log.ERROR, "伪单手模式", "SystemUI hook setup failed", t);
        }
    }

    private static int classifyRootView(Class<?> cls) {
        Integer cached = ROOT_VIEW_KIND.get(cls);
        if (cached != null) return cached;
        String name = cls.getName();
        int kind;
        if (name.contains("NavigationBar")) {
            kind = ROOT_SKIP_NAV;
        } else if (name.contains("NotificationShade") || name.contains("ControlCenter")) {
            kind = ROOT_SHADE;
        } else {
            kind = ROOT_NORMAL;
        }
        ROOT_VIEW_KIND.putIfAbsent(cls, kind);
        return kind;
    }

    private static void hookAnimatorMethod(
            XposedModule module,
            Class<?> animatorClass,
            String name,
            Class<?> paramType,
            Field leashField,
            ThreadLocal<AnimationSurface> currentSurface,
            float bias) throws Exception {
        Method m = animatorClass.getDeclaredMethod(name, paramType);
        module.deoptimize(m);
        module.hook(m).intercept(chain -> {
            AnimationSurface slot = currentSurface.get();
            SurfaceControl prevLeash = slot.leash;
            float prevBias = slot.offsetBias;
            slot.leash = (SurfaceControl) leashField.get(chain.getThisObject());
            slot.offsetBias = bias;
            try {
                return chain.proceed();
            } finally {
                slot.leash = prevLeash;
                slot.offsetBias = prevBias;
            }
        });
    }

    private static void probeOptionalAdapters(
            XposedModule module, ClassLoader loader, Object controllerInstance, Handler shellHandler) {
        Thread t = new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            boolean hasOplus = OplusFreeformCoexist.isSystemUiAvailable(loader);
            boolean hasXiaomi = XiaomiFreeformCoexist.isAvailable(loader);
            shellHandler.post(() -> {
                if (hasXiaomi) {
                    try {
                        new XiaomiFreeformCoexist(module, loader, () -> runtime).install();
                        freeformCoexistEnabled = true;
                    } catch (Throwable e) {
                        Diagnostics.add("小米小窗适配器安装失败: " + Diagnostics.concise(e));
                    }
                }
                if (hasOplus) {
                    try {
                        Object taskCb = Reflect.getObjectFieldOrNull(controllerInstance, "mTaskStackListenerCallback");
                        if (taskCb != null) {
                            for (Method m : taskCb.getClass().getDeclaredMethods()) module.deoptimize(m);
                        }
                        new OplusFreeformCoexist(module, loader).installSystemUi();
                        freeformCoexistEnabled = true;

                        Class<?> splitObs = Reflect.findClassOrNull(
                                controllerInstance.getClass().getName() + "$SplitScreenStateObserver", loader);
                        if (splitObs != null) {
                            Method onState = splitObs.getDeclaredMethod("onStateChanged", String.class, Bundle.class);
                            module.hook(onState).intercept(chain -> {
                                Bundle split = (Bundle) chain.getArg(1);
                                HandyRuntime rt = runtime;
                                if ("splitScreenModeChange".equals(chain.getArg(0))
                                        && split != null && rt != null && rt.keepNavGestures()) {
                                    boolean active = split.getBoolean("isInSplitScreenMode");
                                    shellHandler.post(() -> Reflect.setField(controllerInstance, "mIsInSplitScreenMode", active));
                                    return null;
                                }
                                return chain.proceed();
                            });
                        }
                    } catch (Throwable e) {
                        Diagnostics.add("一加小窗适配器安装失败: " + Diagnostics.concise(e));
                    }
                }
            });
        }, "OneHanded-Adapters");
        t.start();
    }
}
