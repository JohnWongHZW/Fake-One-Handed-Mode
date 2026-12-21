package com.johnwong.onehandedmode;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Matrix;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.view.View;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import io.github.libxposed.api.XposedModule;

/** Syncs AOSP/Pixel Launcher3 phone taskbar handle with one-handed viewport (adapted from wushidia/OnehandedMode). */
final class AospTaskbarNavigation {
    static final Set<String> PACKAGES = new HashSet<>(Arrays.asList(
            "com.android.launcher3",
            "com.google.android.apps.nexuslauncher"));
    private static final int UPDATE = IBinder.FIRST_CALL_TRANSACTION;
    private static final long ONE_HANDED_ACTIVE = 1L << 16;

    static final class Server {
        private volatile IBinder peer;
        private volatile float scale = 1f;
        private volatile float offsetX = 0f;

        void attach(Context context) {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context ctx, Intent intent) {
                    Bundle ctrl = intent.getBundleExtra("controller");
                    if (ctrl != null) {
                        peer = ctrl.getBinder("binder");
                        update(scale, offsetX);
                    }
                }
            };
            IntentFilter filter = new IntentFilter(Protocol.ACTION_TASKBAR_OFFER);
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                context.registerReceiver(receiver, filter);
            }
            for (String pkg : PACKAGES) {
                context.sendBroadcast(new Intent(Protocol.ACTION_TASKBAR_REQUEST).setPackage(pkg));
            }
        }

        void update(float visualScale, float x) {
            scale = visualScale;
            offsetX = x;
            IBinder target = peer;
            if (target == null) return;
            Parcel data = Parcel.obtain();
            try {
                data.writeInterfaceToken(Protocol.TASKBAR_DESCRIPTOR);
                data.writeFloat(visualScale);
                data.writeFloat(x);
                target.transact(UPDATE, data, null, IBinder.FLAG_ONEWAY);
            } catch (RemoteException ignored) {
                if (peer == target) peer = null;
            } finally {
                data.recycle();
            }
        }
    }

    private final XposedModule module;
    private final ClassLoader loader;

    AospTaskbarNavigation(XposedModule module, ClassLoader loader) {
        this.module = module;
        this.loader = loader;
    }

    void install() throws Exception {
        Class<?> dragLayer = Reflect.findClassOrNull("com.android.launcher3.taskbar.TaskbarDragLayer", loader);
        if (dragLayer == null) return;
        Class<?> manager = Class.forName("com.android.launcher3.taskbar.TaskbarManager", false, loader);
        Class<?> impl = manager.isInterface()
                ? Class.forName("com.android.launcher3.taskbar.TaskbarManagerImpl", false, loader)
                : manager;
        for (Method m : impl.getDeclaredMethods()) {
            module.deoptimize(m);
        }
        Method flagsChanged = null;
        for (Method m : impl.getDeclaredMethods()) {
            if ("onSystemUiFlagsChanged".equals(m.getName())) {
                flagsChanged = m;
                break;
            }
        }
        if (flagsChanged != null) {
            final Method target = flagsChanged;
            int idx = 0;
            Class<?>[] pts = target.getParameterTypes();
            for (int i = 0; i < pts.length; i++) {
                if (pts[i] == long.class) {
                    idx = i;
                    break;
                }
            }
            final int flagsIndex = idx;
            final boolean isLong = pts[flagsIndex] == long.class;
            module.hook(target).intercept(chain -> {
                Object[] args = new Object[target.getParameterCount()];
                for (int i = 0; i < args.length; i++) args[i] = chain.getArg(i);
                long visibleFlags = ((Number) args[flagsIndex]).longValue() & ~ONE_HANDED_ACTIVE;
                args[flagsIndex] = isLong ? visibleFlags : (int) visibleFlags;
                return chain.proceed(args);
            });
        }
        Method attached = dragLayer.getDeclaredMethod("onAttachedToWindow");
        module.deoptimize(attached);
        module.hook(attached).intercept(chain -> {
            Object res = chain.proceed();
            View v = (View) chain.getThisObject();
            if (v.getDisplay() != null && v.getDisplay().getDisplayId() == 0) {
                new Client(v).attach();
            }
            return res;
        });
    }

    private static void offer(View view, IBinder controller) {
        Bundle b = new Bundle();
        b.putBinder("binder", controller);
        view.getContext().sendBroadcast(new Intent(Protocol.ACTION_TASKBAR_OFFER)
                .setPackage("com.android.systemui")
                .putExtra("controller", b));
    }

    private static final class Client {
        private final View view;
        private final Handler handler;
        private final Matrix matrix = new Matrix();
        private volatile float scale = 1f;
        private volatile float x = 0f;
        private volatile boolean posted;

        private final Runnable applyGeometry = new Runnable() {
            @Override public void run() {
                posted = false;
                if (!view.isAttachedToWindow()) return;
                if (scale == 1f && x == 0f) {
                    view.setAnimationMatrix(null);
                    view.setLayerType(View.LAYER_TYPE_NONE, null);
                } else {
                    if (view.getLayerType() != View.LAYER_TYPE_HARDWARE) {
                        view.setLayerType(View.LAYER_TYPE_HARDWARE, null);
                    }
                    matrix.setScale(scale, scale);
                    matrix.postTranslate(x, view.getHeight() * (1f - scale));
                    view.setAnimationMatrix(matrix);
                }
            }
        };

        private final Binder controller = new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
                if (code != UPDATE) return super.onTransact(code, data, reply, flags);
                data.enforceInterface(Protocol.TASKBAR_DESCRIPTOR);
                scale = data.readFloat();
                x = data.readFloat();
                if (!posted) {
                    posted = true;
                    handler.post(applyGeometry);
                }
                return true;
            }
        };

        private final BroadcastReceiver requests = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                offer(view, controller);
            }
        };

        Client(View view) {
            this.view = view;
            this.handler = new Handler(view.getContext().getMainLooper());
        }

        void attach() {
            Context ctx = view.getContext();
            IntentFilter filter = new IntentFilter(Protocol.ACTION_TASKBAR_REQUEST);
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(requests, filter, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(requests, filter);
            }
            view.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> applyGeometry.run());
            view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) {}
                @Override public void onViewDetachedFromWindow(View v) {
                    try { ctx.unregisterReceiver(requests); } catch (Throwable ignored) {}
                    v.removeOnAttachStateChangeListener(this);
                }
            });
            offer(view, controller);
        }
    }
}
