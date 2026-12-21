package com.johnwong.onehandedmode;

import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import android.os.Parcel;
import android.view.Display;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import io.github.libxposed.api.XposedModule;

/**
 * Filters ONE_HANDED_ACTIVE from SystemUI -> Launcher navigation state notifications so users
 * can keep Home / Recents / quick-switch gestures while in one-handed mode.
 * Adapted from wushidia/OnehandedMode NavigationGestureMode.
 */
final class NavigationGestureMode {
    private static final long ONE_HANDED_ACTIVE = 1L << 16;
    private static final int SYSTEM_UI_STATE_TRANSACTION = 17;

    private static final class Notification {
        final Object service;
        final Object[] arguments;

        Notification(Object service, Object[] arguments) {
            this.service = service;
            this.arguments = arguments;
        }
    }

    private final XposedModule module;
    private final ClassLoader loader;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ThreadLocal<Long> notifyingFlags = new ThreadLocal<>();
    private final ConcurrentHashMap<Integer, Notification> mirroredNotifications = new ConcurrentHashMap<>();
    private final Set<Class<?>> deoptimizedCallbackTypes = ConcurrentHashMap.newKeySet();

    private volatile boolean keepGestures = true;
    private volatile boolean topWindowActive;
    private volatile Notification lastNotification;
    private volatile Object proxyService;
    private Method notifyMethod;

    NavigationGestureMode(XposedModule module, ClassLoader loader) {
        this.module = module;
        this.loader = loader;
    }

    void setKeepGestures(boolean enabled) {
        if (this.keepGestures == enabled) return;
        this.keepGestures = enabled;
        replayNow();
    }

    /** While Top Window Mode is active, keep native ONE_HANDED_ACTIVE visible to Launcher so portrait swipe-up stays quiet. */
    void setTopWindowActive(boolean active) {
        if (this.topWindowActive == active) return;
        this.topWindowActive = active;
        replayNow();
    }

    private boolean shouldMaskOneHandedFlag() {
        return keepGestures && !topWindowActive;
    }

    void replayNow() {
        final Method m = notifyMethod;
        if (m == null) return;
        mainHandler.post(() -> {
            try {
                for (Notification n : new TreeMap<>(mirroredNotifications).values()) {
                    m.invoke(n.service, n.arguments);
                }
                Notification main = lastNotification;
                if (main != null) {
                    m.invoke(main.service, main.arguments);
                }
            } catch (Throwable ignored) {}
        });
    }

    void install() throws Exception {
        Class<?> recents = Class.forName("com.android.systemui.recents.OverviewProxyRecentsImpl", false, loader);
        Field bridge = null;
        for (Field f : recents.getDeclaredFields()) {
            if ("mOverviewProxyService".equals(f.getName()) || "mLauncherProxyService".equals(f.getName())) {
                bridge = f;
                break;
            }
        }
        if (bridge == null) throw new IllegalStateException("Launcher/OverviewProxyService field missing");
        Class<?> serviceType = bridge.getType();
        Method notify = null;
        for (Method m : serviceType.getDeclaredMethods()) {
            if ("notifySystemUiStateFlags".equals(m.getName())) {
                notify = m;
                break;
            }
        }
        if (notify == null) throw new IllegalStateException("notifySystemUiStateFlags missing");
        notify.setAccessible(true);
        this.notifyMethod = notify;

        Class<?>[] pTypes = notify.getParameterTypes();
        int idx = 0;
        if (pTypes.length > 1) {
            for (int i = 0; i < pTypes.length; i++) {
                if (pTypes[i] == long.class) {
                    idx = i;
                    break;
                }
            }
        }
        final int flagsIndex = idx;
        final boolean longFlags = pTypes[flagsIndex] == long.class;
        final int paramCount = pTypes.length;

        for (Method m : serviceType.getDeclaredMethods()) {
            module.deoptimize(m);
        }
        deoptimizeCallbacks(serviceType, null);
        for (Constructor<?> ctor : serviceType.getDeclaredConstructors()) {
            module.deoptimize(ctor);
            module.hook(ctor).intercept(chain -> {
                Object res = chain.proceed();
                Object svc = chain.getThisObject();
                proxyService = svc;
                deoptimizeCallbacks(serviceType, svc);
                return res;
            });
        }

        Class<?> sysUiState = Class.forName("com.android.systemui.model.SysUiState", false, loader);
        Class<?> impl = sysUiState.isInterface()
                ? Class.forName("com.android.systemui.model.SysUiStateImpl", false, loader)
                : sysUiState;
        for (Method m : impl.getDeclaredMethods()) {
            if (!Modifier.isAbstract(m.getModifiers())) module.deoptimize(m);
        }
        for (Constructor<?> c : impl.getDeclaredConstructors()) {
            module.deoptimize(c);
        }

        module.hook(notify).intercept(chain -> {
            if (paramCount == 2 && !Integer.valueOf(Display.DEFAULT_DISPLAY).equals(chain.getArg(1 - flagsIndex))) {
                return chain.proceed();
            }
            Object[] original = new Object[paramCount];
            for (int i = 0; i < paramCount; i++) original[i] = chain.getArg(i);
            lastNotification = new Notification(chain.getThisObject(), original);
            long rawFlags = ((Number) original[flagsIndex]).longValue();
            notifyingFlags.set(rawFlags);
            try {
                if (shouldMaskOneHandedFlag()) {
                    Object[] args = original.clone();
                    long masked = rawFlags & ~ONE_HANDED_ACTIVE;
                    args[flagsIndex] = longFlags ? masked : (int) masked;
                    return chain.proceed(args);
                }
                return chain.proceed();
            } finally {
                notifyingFlags.remove();
            }
        });

        installTransportHook(serviceType, notify, flagsIndex, longFlags);
        Diagnostics.add("保留导航手势适配器已安装: " + serviceType.getSimpleName());
    }

    private void installTransportHook(Class<?> serviceType, Method notify, int flagsIndex, boolean longFlags) throws Exception {
        Field proxyField = null;
        for (Field f : serviceType.getDeclaredFields()) {
            if ("mLauncherProxy".equals(f.getName()) || "mOverviewProxy".equals(f.getName())) {
                proxyField = f;
                break;
            }
        }
        if (proxyField == null) return;
        proxyField.setAccessible(true);
        final Field fProxy = proxyField;
        final String descriptor = proxyField.getType().getName();
        final boolean perDisplay = notify.getParameterCount() == 2;
        final int paramCount = notify.getParameterCount();

        Parcel header = Parcel.obtain();
        final int flagsOffset;
        try {
            header.writeInterfaceToken(descriptor);
            flagsOffset = header.dataPosition();
        } finally {
            header.recycle();
        }

        Method transact = Class.forName("android.os.BinderProxy").getDeclaredMethod(
                "transact", int.class, Parcel.class, Parcel.class, int.class);
        module.deoptimize(transact);
        module.hook(transact).intercept(chain -> {
            if (!Integer.valueOf(SYSTEM_UI_STATE_TRANSACTION).equals(chain.getArg(0))) {
                return chain.proceed();
            }
            IBinder binder = (IBinder) chain.getThisObject();
            String desc;
            try {
                desc = binder.getInterfaceDescriptor();
            } catch (Throwable ignored) {
                return chain.proceed();
            }
            if (!descriptor.equals(desc)) {
                return chain.proceed();
            }
            Parcel data = (Parcel) chain.getArg(1);
            int pos = data.dataPosition();
            data.setDataPosition(flagsOffset);
            long wireFlags = longFlags ? data.readLong() : (data.readInt() & 0xFFFFFFFFL);
            int displayId = perDisplay ? data.readInt() : Display.DEFAULT_DISPLAY;
            data.setDataPosition(pos);

            IBinder mainLauncher = null;
            Object svc = proxyService;
            if (svc != null) {
                try {
                    IInterface iface = (IInterface) fProxy.get(svc);
                    if (iface != null) mainLauncher = iface.asBinder();
                } catch (Throwable ignored) {}
            }
            if (displayId != Display.DEFAULT_DISPLAY && binder != mainLauncher) {
                return chain.proceed();
            }

            Long srcObj = notifyingFlags.get();
            long sourceFlags = srcObj != null ? srcObj : wireFlags;
            long originalFlags = (wireFlags & ~ONE_HANDED_ACTIVE) | (sourceFlags & ONE_HANDED_ACTIVE);
            if (svc != null) {
                Object[] args = new Object[paramCount];
                args[flagsIndex] = longFlags ? originalFlags : (int) originalFlags;
                if (perDisplay) args[1 - flagsIndex] = displayId;
                Notification notif = new Notification(svc, args);
                if (displayId == Display.DEFAULT_DISPLAY) lastNotification = notif;
                else mirroredNotifications.put(displayId, notif);
            }

            long sentFlags = shouldMaskOneHandedFlag() ? (originalFlags & ~ONE_HANDED_ACTIVE) : originalFlags;
            data.setDataPosition(flagsOffset);
            if (longFlags) data.writeLong(sentFlags);
            else data.writeInt((int) sentFlags);
            data.setDataPosition(pos);
            try {
                return chain.proceed();
            } finally {
                data.setDataPosition(flagsOffset);
                if (longFlags) data.writeLong(wireFlags);
                else data.writeInt((int) wireFlags);
                data.setDataPosition(pos);
            }
        });
    }

    private void deoptimizeCallbacks(Class<?> serviceType, Object service) {
        try {
            Set<Class<?>> types = new HashSet<>();
            Field cbField = Reflect.findFieldOrNull(serviceType, "mSysUiStateCallback");
            if (cbField != null) {
                if (!cbField.getType().isInterface()) types.add(cbField.getType());
                if (service != null) {
                    Object cb = cbField.get(service);
                    if (cb != null) types.add(cb.getClass());
                }
            }
            if (service != null) {
                Field stateField = Reflect.findFieldOrNull(serviceType, "mSysUiState");
                if (stateField == null) stateField = Reflect.findFieldOrNull(serviceType, "mDefaultDisplaySysUIState");
                if (stateField != null) {
                    Object st = stateField.get(service);
                    if (st != null) {
                        Field cbs = Reflect.findFieldOrNull(st.getClass(), "mCallbacks");
                        if (cbs != null) {
                            Object iterable = cbs.get(st);
                            if (iterable instanceof Iterable<?>) {
                                for (Object item : (Iterable<?>) iterable) {
                                    if (item != null) types.add(item.getClass());
                                }
                            }
                        }
                    }
                }
            }
            for (Class<?> c : types) {
                if (deoptimizedCallbackTypes.add(c)) {
                    for (Method m : c.getDeclaredMethods()) {
                        if (!Modifier.isAbstract(m.getModifiers())) module.deoptimize(m);
                    }
                }
            }
        } catch (Throwable ignored) {}
    }
}
