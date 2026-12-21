package com.johnwong.onehandedmode;

import android.content.Context;
import android.graphics.Matrix;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewParent;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import io.github.libxposed.api.XposedModule;

/**
 * Keeps SystemUI navigation bar and gesture pill scaled and aligned under the shrunk screen,
 * and hides the vertical bar cleanly during Top Window landscape mode so the right 2/3 stays pure black.
 */
final class HandyNavigation {
    private final Set<View> bars = new HashSet<>();
    private final Map<View, View> handles = new HashMap<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Matrix animMatrix = new Matrix();
    private final AospTaskbarNavigation.Server taskbarServer = new AospTaskbarNavigation.Server();

    private volatile float scale = 1f;
    private volatile float offsetX = 0f;
    private volatile boolean hiddenForTopWindow;
    private volatile boolean updatePosted;

    private final Runnable applyAll = new Runnable() {
        @Override public void run() {
            updatePosted = false;
            for (View bar : bars) {
                apply(bar);
            }
        }
    };

    private final View.OnLayoutChangeListener layoutListener =
            (view, l, t, r, b, ol, ot, or, ob) -> apply(view);

    private final View.OnAttachStateChangeListener barAttachment = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View view) {}
        @Override public void onViewDetachedFromWindow(View view) {
            bars.remove(view);
            view.removeOnLayoutChangeListener(layoutListener);
            view.removeOnAttachStateChangeListener(this);
        }
    };

    void attach(Context context) {
        taskbarServer.attach(context);
    }

    void install(XposedModule module, ClassLoader loader) throws Exception {
        Class<?> handleClass = Class.forName("com.android.systemui.navigationbar.gestural.NavigationHandle", false, loader);
        String buttonPkg = null;
        for (Class<?> iface : handleClass.getInterfaces()) {
            if ("ButtonInterface".equals(iface.getSimpleName())) {
                buttonPkg = iface.getPackage().getName();
                break;
            }
        }
        if (buttonPkg == null) throw new IllegalStateException("NavigationHandle ButtonInterface missing");
        String barPkg = buttonPkg.endsWith(".buttons")
                ? buttonPkg.substring(0, buttonPkg.length() - ".buttons".length())
                : buttonPkg;
        Class<?> barType = Class.forName(barPkg + ".NavigationBarView", false, loader);
        Method attached = barType.getDeclaredMethod("onAttachedToWindow");
        module.deoptimize(attached);
        module.hook(attached).intercept(chain -> {
            Object result = chain.proceed();
            track((View) chain.getThisObject());
            return result;
        });

        Constructor<?> ctor = handleClass.getDeclaredConstructor(Context.class, AttributeSet.class);
        module.hook(ctor).intercept(chain -> {
            Object result = chain.proceed();
            View handle = (View) chain.getThisObject();
            handle.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View view) {
                    if (view.getDisplay() == null || view.getDisplay().getDisplayId() != 0) return;
                    ViewParent parent = view.getParent();
                    while (parent instanceof View) {
                        if (barType.isInstance(parent)) {
                            View bar = (View) parent;
                            handles.put(view, bar);
                            track(bar);
                            return;
                        }
                        parent = parent.getParent();
                    }
                }

                @Override public void onViewDetachedFromWindow(View view) {
                    handles.remove(view);
                }
            });
            return result;
        });
    }

    private void track(View view) {
        if (view.getDisplay() == null || view.getDisplay().getDisplayId() != 0 || !bars.add(view)) return;
        view.addOnLayoutChangeListener(layoutListener);
        view.addOnAttachStateChangeListener(barAttachment);
        apply(view);
    }

    void update(float visualScale, float x) {
        scale = visualScale;
        offsetX = x;
        taskbarServer.update(visualScale, x);
        scheduleApply();
    }

    void setHiddenForTopWindow(boolean hidden) {
        if (hiddenForTopWindow == hidden) return;
        hiddenForTopWindow = hidden;
        if (hidden) {
            taskbarServer.update(0.01f, -4000f);
        } else {
            taskbarServer.update(scale, offsetX);
        }
        scheduleApply();
    }

    void reset() {
        hiddenForTopWindow = false;
        update(1f, 0f);
    }

    private void scheduleApply() {
        if (!updatePosted) {
            updatePosted = true;
            mainHandler.post(applyAll);
        }
    }

    private void apply(View view) {
        if (hiddenForTopWindow) {
            view.setAlpha(0f);
            return;
        }
        if (view.getAlpha() == 0f) {
            view.setAlpha(1f);
        }
        if (scale == 1f && offsetX == 0f) {
            view.setAnimationMatrix(null);
            view.setLayerType(View.LAYER_TYPE_NONE, null);
        } else {
            if (view.getLayerType() != View.LAYER_TYPE_HARDWARE) {
                view.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            }
            animMatrix.setScale(scale, scale);
            animMatrix.postTranslate(offsetX, view.getHeight() * (1f - scale));
            view.setAnimationMatrix(animMatrix);
        }
    }
}
