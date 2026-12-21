package com.johnwong.onehandedmode;

import android.app.PendingIntent;
import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.PointF;
import android.graphics.Rect;
import android.net.Uri;
import android.provider.Settings;
import android.view.Display;
import android.view.InputEvent;
import android.view.MotionEvent;
import android.view.SurfaceControl;
import android.view.View;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import io.github.libxposed.api.XposedModule;

/**
 * Xiaomi HyperOS 1–4 multitasking coexistence: freeform windows, split-screen rounded corners,
 * divider drag coordinate mapping, and sidebar freeform launch cover animation.
 * Adapted from wushidia/OnehandedMode XiaomiFreeformCoexist.
 */
final class XiaomiFreeformCoexist {
    enum ShellAbi {
        MULTITASKING(
                "com.android.wm.shell.multitasking.common.MultiTaskingSettingsObserver",
                "com.android.wm.shell.multitasking.common.MultiTaskingSettingsObserver$3",
                "com.android.wm.shell.multitasking.miuimultiwinswitch.miuiwindowdecor.MulWinSwitchEventController$EventReceiver",
                "com.android.wm.shell.multitasking.miuifreeform.MiuiFreeformModeGestureHandler",
                "com.android.wm.shell.multitasking.miuimultiwinswitch.miuiwindowdecor.MulWinSwitchEventHandler",
                Arrays.asList(
                        "com.android.wm.shell.multitasking.miuifreeform.MiuiFreeformModeGestureHandler",
                        "com.android.wm.shell.multitasking.miuimultiwinswitch.miuiwindowdecor.MulWinSwitchAnimStatus")),
        LEGACY(
                "com.android.wm.shell.miuifreeform.MiuiFreeformModeObserver",
                "com.android.wm.shell.miuifreeform.MiuiFreeformModeObserver$1",
                "com.android.wm.shell.miuimultiwinswitch.miuiwindowdecor.MiuiWindowDecorViewModel$EventReceiver",
                "com.android.wm.shell.miuifreeform.MiuiFreeformModeGestureHandler",
                "com.android.wm.shell.miuimultiwinswitch.miuiwindowdecor.MiuiWindowDecorViewModel",
                Arrays.asList(
                        "com.android.wm.shell.miuifreeform.MiuiFreeformModeGestureHandler",
                        "com.android.wm.shell.miuimultiwinswitch.miuiwindowdecor.MiuiWindowDecorViewModel"));

        final String settingsOwner;
        final String settingsCallbackOwner;
        final String receiverOwner;
        final String gestureOwner;
        final String inputHandlerOwner;
        final List<String> exclusionOwners;

        ShellAbi(String s, String sc, String r, String g, String ih, List<String> ex) {
            this.settingsOwner = s;
            this.settingsCallbackOwner = sc;
            this.receiverOwner = r;
            this.gestureOwner = g;
            this.inputHandlerOwner = ih;
            this.exclusionOwners = ex;
        }

        static ShellAbi detect(ClassLoader loader) {
            for (ShellAbi abi : values()) {
                if (Reflect.findClassOrNull(abi.settingsOwner, loader) != null) return abi;
            }
            return null;
        }
    }

    interface RuntimeProvider {
        HandyRuntime get();
    }

    private final XposedModule module;
    private final ClassLoader loader;
    private final RuntimeProvider runtimeProvider;
    private final ShellAbi abi;
    private final ThreadLocal<Boolean> multitaskingSettingsRead = new ThreadLocal<>();
    private final ThreadLocal<Boolean> logicalInputDispatch = new ThreadLocal<>();
    private final ThreadLocal<Boolean> sidebarCoverInit = new ThreadLocal<>();

    static boolean isAvailable(ClassLoader loader) {
        return ShellAbi.detect(loader) != null;
    }

    XiaomiFreeformCoexist(XposedModule module, ClassLoader loader, RuntimeProvider provider) {
        this.module = module;
        this.loader = loader;
        this.runtimeProvider = provider;
        this.abi = ShellAbi.detect(loader);
        if (this.abi == null) throw new IllegalStateException("Xiaomi shell ABI unavailable");
    }

    void install() throws Exception {
        Class<?> settings = Class.forName(abi.settingsOwner, false, loader);
        Class<?> cbOwner = Class.forName(abi.settingsCallbackOwner, false, loader);
        Method changed = (abi == ShellAbi.MULTITASKING)
                ? settings.getDeclaredMethod("onOneHandleModeChanged")
                : cbOwner.getDeclaredMethod("onChange", boolean.class, Uri.class);
        Method secureRead = Settings.Secure.class.getDeclaredMethod(
                "getIntForUser", ContentResolver.class, String.class, int.class, int.class);
        Class<?> receiver = Class.forName(abi.receiverOwner, false, loader);
        Method receive = receiver.getDeclaredMethod("onInputEvent", InputEvent.class);
        Method eventDisplay = InputEvent.class.getDeclaredMethod("getDisplayId");
        List<Method> exclusionQueries = new ArrayList<>();
        for (String name : abi.exclusionOwners) {
            Class<?> exCls = Reflect.findClassOrNull(name, loader);
            if (exCls != null) {
                Method m = Reflect.findMethodOrNull(exCls, "isInExcludeRegion", float.class, float.class);
                if (m != null) exclusionQueries.add(m);
            }
        }
        Class<?> gestureHandler = Class.forName(abi.gestureOwner, false, loader);
        Class<?> inputMonitor = Class.forName("android.view.InputMonitor");
        Method handleMotion = gestureHandler.getDeclaredMethod("handleMotionEvents", MotionEvent.class, inputMonitor);
        Method[] switchHandlerMethods = Class.forName(abi.inputHandlerOwner, false, loader).getDeclaredMethods();
        Method legacyTouch = (abi == ShellAbi.LEGACY)
                ? Class.forName("com.android.wm.shell.miuifreeform.MiuiFreeformModeController", false, loader)
                        .getDeclaredMethod("handleTouchEvent", MotionEvent.class, inputMonitor)
                : null;

        module.deoptimize(changed);
        for (Method m : cbOwner.getDeclaredMethods()) module.deoptimize(m);
        module.hook(changed).intercept(chain -> {
            multitaskingSettingsRead.set(Boolean.TRUE);
            try {
                return chain.proceed();
            } finally {
                multitaskingSettingsRead.remove();
            }
        });
        module.hook(secureRead).intercept(chain -> {
            if ("one_handed_mode_activated".equals(chain.getArg(1))
                    && Boolean.TRUE.equals(multitaskingSettingsRead.get())) {
                return 0;
            }
            return chain.proceed();
        });

        module.deoptimize(receive);
        module.hook(receive).intercept(chain -> {
            Object ev = chain.getArg(0);
            HandyRuntime rt = runtimeProvider.get();
            if (ev instanceof MotionEvent
                    && Integer.valueOf(Display.DEFAULT_DISPLAY).equals(eventDisplay.invoke(ev))
                    && rt != null && rt.isOneHandedActive()) {
                ((MotionEvent) ev).transform(rt.displayToTaskMatrix());
                logicalInputDispatch.set(Boolean.TRUE);
                try {
                    return chain.proceed();
                } finally {
                    logicalInputDispatch.remove();
                }
            }
            return chain.proceed();
        });

        for (Method query : exclusionQueries) {
            module.deoptimize(query);
            module.hook(query).intercept(chain -> {
                HandyRuntime rt = runtimeProvider.get();
                if (Boolean.TRUE.equals(logicalInputDispatch.get()) && rt != null) {
                    PointF pt = rt.freeformPointToDisplay((Float) chain.getArg(0), (Float) chain.getArg(1));
                    return chain.proceed(new Object[] {pt.x, pt.y});
                }
                return chain.proceed();
            });
        }
        module.deoptimize(handleMotion);
        for (Method m : switchHandlerMethods) module.deoptimize(m);
        if (legacyTouch != null) module.deoptimize(legacyTouch);

        boolean splitOk = false;
        if (abi == ShellAbi.MULTITASKING) {
            Class<?> sosc = Reflect.findClassOrNull("com.android.wm.shell.sosc.SoScUtilsImpl", loader);
            if (sosc != null) {
                try {
                    installSplitCorners(sosc);
                    installDividerResize();
                    splitOk = true;
                } catch (Throwable t) {
                    Diagnostics.add("小米分屏可选适配跳过: " + Diagnostics.concise(t));
                }
            }
        }
        boolean linkageOk = false;
        if (abi == ShellAbi.MULTITASKING
                && Reflect.findClassOrNull("com.android.wm.shell.multitasking.common.linkage.MultiTaskingLinkageTransition", loader) != null) {
            try {
                installSidebarAnimation();
                linkageOk = true;
            } catch (Throwable t) {
                Diagnostics.add("小米侧边栏小窗动画可选适配跳过: " + Diagnostics.concise(t));
            }
        }
        Diagnostics.add("小米多任务小窗共存已就绪: abi=" + abi + ", split=" + splitOk + ", linkage=" + linkageOk);
    }

    private void installSplitCorners(Class<?> owner) throws Exception {
        Object utils = owner.getDeclaredMethod("getInstance").invoke(null);
        Method isActive = owner.getDeclaredMethod("isSoScActive");
        Method reset = owner.getDeclaredMethod("resetSoScRadius");
        Method update = owner.getDeclaredMethod("updateSoScRadius");
        Class<?> coordinator = Class.forName("com.android.wm.shell.sosc.SoScStageCoordinator", false, loader);
        Method first = coordinator.getDeclaredMethod("getLeftOrTopRootTaskLeash");
        Method second = coordinator.getDeclaredMethod("getRightOrBottomRootTaskLeash");
        Method setRadius = SurfaceControl.Transaction.class.getDeclaredMethod(
                "setCornerRadius", SurfaceControl.class, float.class);

        Runnable inheritNow = () -> {
            try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
                Object stages = Reflect.getObjectFieldOrNull(utils, "mStageCoordinator");
                if (stages != null) {
                    Object l1 = first.invoke(stages);
                    Object l2 = second.invoke(stages);
                    if (l1 instanceof SurfaceControl) setRadius.invoke(tx, l1, 0f);
                    if (l2 instanceof SurfaceControl) setRadius.invoke(tx, l2, 0f);
                    tx.apply();
                }
            } catch (Throwable ignored) {}
        };

        HandyRuntime rt = runtimeProvider.get();
        if (rt != null) {
            rt.setSplitViewportListener(entered -> {
                try {
                    if (Boolean.TRUE.equals(isActive.invoke(utils))) {
                        if (entered) inheritNow.run();
                        else reset.invoke(utils);
                    }
                } catch (Throwable ignored) {}
            });
        }

        for (Method m : Arrays.asList(reset, update)) {
            module.deoptimize(m);
            module.hook(m).intercept(chain -> {
                HandyRuntime cur = runtimeProvider.get();
                if (cur != null && cur.isOneHandedActive() && Boolean.TRUE.equals(isActive.invoke(utils))) {
                    inheritNow.run();
                    return null;
                }
                return chain.proceed();
            });
        }

        for (Method m : coordinator.getDeclaredMethods()) {
            if ("updateSurfaceBounds".equals(m.getName())) {
                module.deoptimize(m);
                module.hook(m).intercept(chain -> {
                    Object res = chain.proceed();
                    HandyRuntime cur = runtimeProvider.get();
                    if (cur != null && cur.isOneHandedActive()) {
                        for (int i = 0; i < m.getParameterCount(); i++) {
                            Object arg = chain.getArg(i);
                            if (arg instanceof SurfaceControl.Transaction) {
                                Object stages = Reflect.getObjectFieldOrNull(utils, "mStageCoordinator");
                                if (stages != null) {
                                    Object l1 = first.invoke(stages);
                                    Object l2 = second.invoke(stages);
                                    if (l1 instanceof SurfaceControl) setRadius.invoke(arg, l1, 0f);
                                    if (l2 instanceof SurfaceControl) setRadius.invoke(arg, l2, 0f);
                                }
                                break;
                            }
                        }
                    }
                    return res;
                });
                break;
            }
        }
    }

    private void installDividerResize() throws Exception {
        Class<?> policy = Reflect.findClassOrNull("com.android.wm.shell.sosc.SoScResizingEffectPolicy", loader);
        Class<?> divider = Reflect.findClassOrNull("com.android.wm.shell.sosc.common.split.DividerView", loader);
        if (policy != null) {
            Method pos = Reflect.findMethodOrNull(policy, "applyDividerPosition", int.class);
            if (pos != null) module.deoptimize(pos);
            Method normalRatio = Reflect.findMethodOrNull(policy, "getNormalScaledRatio", boolean.class, Rect.class);
            Method edgeRatio = Reflect.findMethodOrNull(policy, "getMinimizedMinScaledRatio");
            for (Method m : Arrays.asList(normalRatio, edgeRatio)) {
                if (m != null) {
                    module.hook(m).intercept(chain -> {
                        HandyRuntime rt = runtimeProvider.get();
                        return (rt != null && rt.isOneHandedActive()) ? 1f : chain.proceed();
                    });
                }
            }
        }
        if (divider != null) {
            Method touch = Reflect.findMethodOrNull(divider, "onTouch", View.class, MotionEvent.class);
            Method applyTransform = MotionEvent.class.getDeclaredMethod("applyTransform", Matrix.class);
            if (touch != null) {
                module.hook(touch).intercept(chain -> {
                    HandyRuntime rt = runtimeProvider.get();
                    if (rt == null || !rt.isOneHandedActive()) return chain.proceed();
                    MotionEvent ev = MotionEvent.obtain((MotionEvent) chain.getArg(1));
                    try {
                        float x = ev.getX();
                        float y = ev.getY();
                        applyTransform.invoke(ev, rt.displayToTaskMatrix());
                        ev.setLocation(x, y);
                        return chain.proceed(new Object[] {chain.getArg(0), ev});
                    } finally {
                        ev.recycle();
                    }
                });
            }
        }
    }

    private void installSidebarAnimation() throws Exception {
        String p = "com.android.wm.shell.multitasking.";
        Class<?> transition = Class.forName(p + "common.linkage.MultiTaskingLinkageTransition", false, loader);
        Class<?> session = Class.forName(p + "common.linkage.MultiTaskingLinkageSession$LinkageSession", false, loader);
        Method initCover = transition.getDeclaredMethod(
                "initCoverLayerCommon", session, Bitmap.class, int.class, boolean.class, boolean.class);
        Class<?> parent = Class.forName(p + "common.cover.MultiTaskingCoverLayerParent", false, loader);
        Method taskParent = parent.getDeclaredMethod("getCoverLayerParent");
        Method taskTopParent = parent.getDeclaredMethod("getCoverLayerTopParent");
        Method initIconShape = Class.forName(p + "common.cover.MultiTaskingCoverLayerController", false, loader)
                .getDeclaredMethod("initIconShape",
                        Class.forName(p + "common.cover.MultiTaskingShapeAnimInfo", false, loader), float.class);
        Class<?> animCb = Class.forName(p + "common.IMultiTaskingAnimationStateCallback", false, loader);
        Method startSidebar = transition.getDeclaredMethod(
                "startSidebarLaunchFreeform", PendingIntent.class, int.class,
                String.class, String.class, Bitmap.class, Rect.class, float.class, int.class, int.class, animCb);

        module.deoptimize(initCover);
        module.hook(initCover).intercept(chain -> {
            Object linkage = chain.getArg(0);
            HandyRuntime rt = runtimeProvider.get();
            if (linkage != null && "SidebarFreeForm".equals(Reflect.getObjectFieldOrNull(linkage, "linkageWay"))
                    && rt != null && rt.isOneHandedActive()) {
                sidebarCoverInit.set(Boolean.TRUE);
                try {
                    return chain.proceed();
                } finally {
                    sidebarCoverInit.remove();
                }
            }
            return chain.proceed();
        });
        module.hook(taskTopParent).intercept(chain -> {
            if (Boolean.TRUE.equals(sidebarCoverInit.get())) {
                return taskParent.invoke(chain.getThisObject());
            }
            return chain.proceed();
        });
        module.deoptimize(initIconShape);
        module.deoptimize(startSidebar);
    }
}
