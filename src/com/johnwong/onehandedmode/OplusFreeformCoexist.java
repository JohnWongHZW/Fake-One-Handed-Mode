package com.johnwong.onehandedmode;

import android.app.ActivityManager;
import android.content.ContentResolver;
import android.content.Context;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.InputEvent;
import android.view.MotionEvent;
import android.view.WindowManager;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import io.github.libxposed.api.XposedModule;

/** Optional Oplus/OnePlus/ColorOS freeform and Smart Sidebar coexistence adapter (from wushidia/OnehandedMode). */
final class OplusFreeformCoexist {
    private final XposedModule module;
    private final ClassLoader loader;

    OplusFreeformCoexist(XposedModule module, ClassLoader loader) {
        this.module = module;
        this.loader = loader;
    }

    static boolean isSystemServerAvailable(ClassLoader loader) {
        return Reflect.findClassOrNull("com.android.server.wm.OplusZoomSettingsObserver", loader) != null
                && Reflect.findClassOrNull("com.android.server.wm.FlexibleTaskController", loader) != null;
    }

    static boolean isSystemUiAvailable(ClassLoader loader) {
        return Reflect.findClassOrNull("com.oplus.flexibletask.menu.FlexibleMenuManager", loader) != null
                && Reflect.findClassOrNull("com.oplus.onehanded.OneHandedHelper", loader) != null;
    }

    static boolean isSidebarAvailable(ClassLoader loader) {
        return Reflect.findClassOrNull("com.coloros.common.App", loader) != null
                && Reflect.findClassOrNull("com.coloros.common.settingsvalue.CommonSettingsValueProxy", loader) != null
                && Reflect.findClassOrNull("com.coloros.edgepanel.observers.SingleHandAndroidObserver", loader) != null
                && Reflect.findClassOrNull("com.coloros.edgepanel.scene.subjects.InputEventSubject", loader) != null
                && Reflect.findClassOrNull("android.os.OplusGestureMonitorManager", loader) != null;
    }

    void installSystemServer(Context context) throws Exception {
        Class<?> observer = Class.forName("com.android.server.wm.OplusZoomSettingsObserver", false, loader);
        Method update = observer.getDeclaredMethod("updateOneHandedMode");
        Field policy = observer.getDeclaredField("mOneHeadMode");
        policy.setAccessible(true);
        Method settingsChange = Class.forName("com.android.server.wm.OplusZoomSettingsObserver$SettingsObserver", false, loader)
                .getDeclaredMethod("onChange", boolean.class, Uri.class, int.class);
        Method receive = Class.forName("com.android.server.wm.floathandle.FloatHandleView$2", false, loader)
                .getDeclaredMethod("onInputEvent", InputEvent.class);
        Method touch = Class.forName("com.android.server.wm.FlexibleTaskController$TouchListener", false, loader)
                .getDeclaredMethod("onPointerEvent", MotionEvent.class);
        Class<?> pointer = Class.forName("com.android.server.wm.FlexiblePointerHandler", false, loader);
        Class<?> caption = Class.forName("com.android.server.wm.FlexibleCaptionView", false, loader);
        List<Method> windowHandlers = Arrays.asList(
                Class.forName("com.android.server.wm.floathandle.FloatHandleView", false, loader)
                        .getDeclaredMethod("processTouchEvent", MotionEvent.class),
                pointer.getDeclaredMethod("onInputEvent", MotionEvent.class, int.class, int.class, boolean.class, caption),
                pointer.getDeclaredMethod("handleScaleHandleEvent", MotionEvent.class, int.class, int.class, boolean.class, caption));

        OplusHandySpace space = new OplusHandySpace(context, module.getRemotePreferences(Protocol.PREF_GROUP));
        module.deoptimize(update);
        module.hook(update).intercept(chain -> {
            policy.setBoolean(chain.getThisObject(), false);
            return null;
        });
        module.deoptimize(settingsChange);

        module.deoptimize(receive);
        module.hook(receive).intercept(chain -> {
            Object ev = chain.getArg(0);
            if (ev instanceof MotionEvent && space.isActive()) space.mapGlobalInput((MotionEvent) ev);
            return chain.proceed();
        });

        module.deoptimize(touch);
        module.hook(touch).intercept(chain -> {
            if (!space.isActive()) return chain.proceed();
            MotionEvent ev = MotionEvent.obtain((MotionEvent) chain.getArg(0));
            space.mapGlobalInput(ev);
            try {
                return chain.proceed(new Object[] {ev});
            } finally {
                ev.recycle();
            }
        });

        for (Method method : windowHandlers) {
            module.deoptimize(method);
            module.hook(method).intercept(chain -> {
                if (!space.isActive()) return chain.proceed();
                MotionEvent ev = MotionEvent.obtain((MotionEvent) chain.getArg(0));
                space.mapWindowInput(ev);
                Object[] args = new Object[method.getParameterCount()];
                args[0] = ev;
                for (int i = 1; i < args.length; i++) args[i] = chain.getArg(i);
                try {
                    return chain.proceed(args);
                } finally {
                    ev.recycle();
                }
            });
        }
        Diagnostics.add("Oplus system_server 小窗适配器已安装");
    }

    void installSystemUi() throws Exception {
        ThreadLocal<Boolean> showingMenu = new ThreadLocal<>();
        Class<?> menu = Class.forName("com.oplus.flexibletask.menu.FlexibleMenuManager", false, loader);
        Method show = menu.getDeclaredMethod("showPopupWindowMenu", ActivityManager.RunningTaskInfo.class, boolean.class);
        Method isInOneHanded = Class.forName("com.oplus.onehanded.OneHandedHelper", false, loader)
                .getDeclaredMethod("isInOneHanded");
        Method getParams = menu.getDeclaredMethod("getWindowParams", int.class);
        for (Method m : menu.getDeclaredMethods()) module.deoptimize(m);
        module.hook(show).intercept(chain -> {
            showingMenu.set(Boolean.TRUE);
            try {
                return chain.proceed();
            } finally {
                showingMenu.remove();
            }
        });
        module.hook(isInOneHanded).intercept(chain ->
                Boolean.TRUE.equals(showingMenu.get()) ? Boolean.FALSE : chain.proceed());
        module.hook(getParams).intercept(chain -> {
            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) chain.proceed();
            lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
            return lp;
        });
        Diagnostics.add("Oplus SystemUI 小窗菜单适配器已安装");
    }

    void installCanvasInput() throws Exception {
        Class<?> canvas = Reflect.findClassOrNull("com.oplus.pscanvas.canvasmode.canvas.ContainerActivity", loader);
        if (canvas == null) return;
        Class<?> receiver = Reflect.findClassOrNull(canvas.getName() + "$e", loader);
        if (receiver == null) return;
        Method dispatch = Reflect.findMethodOrNull(receiver, "a", MotionEvent.class);
        if (dispatch == null) return;
        final OplusHandySpace[] holder = new OplusHandySpace[1];
        module.hook(canvas.getDeclaredMethod("onCreate", Bundle.class)).intercept(chain -> {
            if (holder[0] == null) {
                Context ctx = ((Context) chain.getThisObject()).getApplicationContext();
                holder[0] = new OplusHandySpace(ctx, module.getRemotePreferences(Protocol.PREF_GROUP));
            }
            return chain.proceed();
        });
        module.deoptimize(dispatch);
        module.hook(dispatch).intercept(chain -> {
            if (holder[0] != null && holder[0].isActive()) {
                holder[0].mapGlobalInput((MotionEvent) chain.getArg(0));
            }
            return chain.proceed();
        });
    }

    void installSidebar() throws Exception {
        Class<?> settings = Class.forName("com.coloros.common.settingsvalue.CommonSettingsValueProxy", false, loader);
        Method getState = settings.getDeclaredMethod("getSingleHandModeState", Context.class);
        module.hook(getState).intercept(chain -> 0);
        for (Method m : Class.forName("com.coloros.edgepanel.observers.SingleHandAndroidObserver", false, loader).getDeclaredMethods()) {
            module.deoptimize(m);
        }

        Class<?> app = Class.forName("com.coloros.common.App", false, loader);
        Method onCreate = app.getDeclaredMethod("onCreate");
        Method receive = Class.forName("com.coloros.edgepanel.scene.subjects.InputEventSubject", false, loader)
                .getDeclaredMethod("handleInputEvent", MotionEvent.class);
        Class<?> manager = Class.forName("android.os.OplusGestureMonitorManager", false, loader);
        Class<?> observer = Class.forName("android.os.OplusGestureMonitorManager$OnGestureRegionObserver", false, loader);
        Method registerRegion = manager.getDeclaredMethod("registerRegionInputEvent", observer, String.class, int.class, List.class);
        Method updateRegion = manager.getDeclaredMethod("updateRegionInputEvent", observer, String.class, int.class, List.class);
        Method unregisterRegion = manager.getDeclaredMethod("unregisterRegionInputEvent", observer);
        Method secureWrite = Settings.Secure.class.getDeclaredMethod(
                "putStringForUser", ContentResolver.class, String.class, String.class,
                String.class, boolean.class, int.class, boolean.class);

        final OplusHandySpace[] spaceRef = new OplusHandySpace[1];
        final ThreadLocal<Boolean> physicalDispatch = new ThreadLocal<>();
        final Object[] savedRegion = new Object[4]; // manager, observer, config, List<RectF>
        final Object[][] savedSetting = new Object[1][];
        final RectF[] savedSettingBounds = new RectF[1];

        Runnable refresh = () -> {
            OplusHandySpace space = spaceRef[0];
            if (space == null) return;
            physicalDispatch.set(Boolean.TRUE);
            try {
                if (savedSetting[0] != null && savedSettingBounds[0] != null) {
                    Object[] args = savedSetting[0].clone();
                    RectF mapped = space.toDisplay(savedSettingBounds[0]);
                    args[2] = Math.round(mapped.left) + " " + Math.round(mapped.top) + " "
                            + Math.round(mapped.right) + " " + Math.round(mapped.bottom);
                    secureWrite.invoke(null, args);
                }
                if (savedRegion[0] != null) {
                    @SuppressWarnings("unchecked")
                    List<RectF> orig = (List<RectF>) savedRegion[3];
                    List<RectF> mapped = new ArrayList<>(orig.size());
                    for (RectF r : orig) mapped.add(space.toDisplay(r));
                    updateRegion.invoke(savedRegion[0], savedRegion[1], "sidebar", savedRegion[2], mapped);
                }
            } catch (Throwable ignored) {
            } finally {
                physicalDispatch.remove();
            }
        };

        module.deoptimize(onCreate);
        module.hook(onCreate).intercept(chain -> {
            spaceRef[0] = new OplusHandySpace((Context) chain.getThisObject(), module.getRemotePreferences(Protocol.PREF_GROUP));
            spaceRef[0].onChanged(refresh);
            return chain.proceed();
        });
        module.deoptimize(receive);
        module.hook(receive).intercept(chain -> {
            if (spaceRef[0] != null && spaceRef[0].isActive()) {
                spaceRef[0].mapGlobalInput((MotionEvent) chain.getArg(0));
            }
            return chain.proceed();
        });
        for (Method rm : Arrays.asList(registerRegion, updateRegion)) {
            module.hook(rm).intercept(chain -> {
                if (!"sidebar".equals(chain.getArg(1)) || Boolean.TRUE.equals(physicalDispatch.get()) || spaceRef[0] == null) {
                    return chain.proceed();
                }
                @SuppressWarnings("unchecked")
                List<RectF> inBounds = (List<RectF>) chain.getArg(3);
                List<RectF> copy = new ArrayList<>(inBounds.size());
                List<RectF> mapped = new ArrayList<>(inBounds.size());
                for (RectF r : inBounds) {
                    copy.add(new RectF(r));
                    mapped.add(spaceRef[0].toDisplay(r));
                }
                Object res = chain.proceed(new Object[] {chain.getArg(0), "sidebar", chain.getArg(2), mapped});
                if (Boolean.TRUE.equals(res)) {
                    savedRegion[0] = chain.getThisObject();
                    savedRegion[1] = chain.getArg(0);
                    savedRegion[2] = chain.getArg(2);
                    savedRegion[3] = copy;
                }
                return res;
            });
        }
        module.hook(unregisterRegion).intercept(chain -> {
            Object res = chain.proceed();
            if (savedRegion[1] == chain.getArg(0)) savedRegion[0] = null;
            return res;
        });
        module.hook(secureWrite).intercept(chain -> {
            if (!"sidebar_scene_region".equals(chain.getArg(1)) || Boolean.TRUE.equals(physicalDispatch.get()) || spaceRef[0] == null) {
                return chain.proceed();
            }
            String raw = (String) chain.getArg(2);
            String[] parts = raw.split(" ");
            if (parts.length == 4) {
                RectF bounds = new RectF(
                        Float.parseFloat(parts[0]), Float.parseFloat(parts[1]),
                        Float.parseFloat(parts[2]), Float.parseFloat(parts[3]));
                Object[] orig = new Object[7];
                for (int i = 0; i < 7; i++) orig[i] = chain.getArg(i);
                savedSetting[0] = orig;
                savedSettingBounds[0] = bounds;
                Object[] args = orig.clone();
                RectF mapped = spaceRef[0].toDisplay(bounds);
                args[2] = Math.round(mapped.left) + " " + Math.round(mapped.top) + " "
                        + Math.round(mapped.right) + " " + Math.round(mapped.bottom);
                return chain.proceed(args);
            }
            return chain.proceed();
        });
    }
}
