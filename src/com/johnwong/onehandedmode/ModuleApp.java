package com.johnwong.onehandedmode;

import android.app.Application;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.List;
import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

/** App process singleton managing libxposed API 102 XposedService and RemotePreferences. */
public final class ModuleApp extends Application implements XposedServiceHelper.OnServiceListener {
    interface ServiceObserver {
        void onServiceChanged(XposedService service);
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<Runnable> pendingSaves = new ArrayList<>();
    private final List<ServiceObserver> observers = new ArrayList<>();
    private volatile XposedService xposedService;

    @Override public void onCreate() {
        super.onCreate();
        try {
            XposedServiceHelper.registerListener(this);
        } catch (Throwable ignored) {}
    }

    public XposedService getXposedService() {
        return xposedService;
    }

    public SharedPreferences getActivePreferences() {
        XposedService svc = xposedService;
        if (svc != null) {
            try {
                return svc.getRemotePreferences(Protocol.PREF_GROUP);
            } catch (Throwable ignored) {}
        }
        return getSharedPreferences(Protocol.PREF_GROUP, MODE_PRIVATE);
    }

    public SharedPreferences getLocalPreferences() {
        return getSharedPreferences(Protocol.PREF_GROUP, MODE_PRIVATE);
    }

    void addServiceObserver(ServiceObserver observer) {
        observers.add(observer);
        observer.onServiceChanged(xposedService);
    }

    void removeServiceObserver(ServiceObserver observer) {
        observers.remove(observer);
    }

    @Override public void onServiceBind(XposedService service) {
        mainHandler.post(() -> {
            this.xposedService = service;
            // Sync local settings to remote preferences if remote is still empty
            try {
                SharedPreferences remote = service.getRemotePreferences(Protocol.PREF_GROUP);
                SharedPreferences local = getLocalPreferences();
                if (remote.getAll().isEmpty() && !local.getAll().isEmpty()) {
                    copyPrefs(local, remote);
                } else if (!remote.getAll().isEmpty()) {
                    copyPrefs(remote, local);
                }
            } catch (Throwable ignored) {}
            for (Runnable task : pendingSaves) task.run();
            pendingSaves.clear();
            for (ServiceObserver obs : new ArrayList<>(observers)) {
                obs.onServiceChanged(service);
            }
        });
    }

    @Override public void onServiceDied(XposedService service) {
        mainHandler.post(() -> {
            this.xposedService = null;
            for (ServiceObserver obs : new ArrayList<>(observers)) {
                obs.onServiceChanged(null);
            }
        });
    }

    void saveDraggedScale(int percent, String changeId, ScaleMemory.WriteStamp stamp, Runnable onDone) {
        Runnable task = () -> {
            int clamped = Geometry.clampPercent(percent);
            SharedPreferences target = getActivePreferences();
            ModuleConfig existing = ModuleConfig.fromPreferences(target);
            ScaleMemory.WriteStamp currentStamp = new ScaleMemory.WriteStamp(
                    existing.scaleChangeBoot, existing.scaleChangeTime);
            if (stamp.canReplace(currentStamp)) {
                writeDraggedTo(target, clamped, changeId, stamp);
                SharedPreferences local = getLocalPreferences();
                if (local != target) writeDraggedTo(local, clamped, changeId, stamp);
            }
            onDone.run();
        };
        if (xposedService != null) {
            mainHandler.post(task);
        } else {
            mainHandler.post(() -> {
                // Persist locally immediately; if XposedService binds soon, sync again.
                writeDraggedTo(getLocalPreferences(), Geometry.clampPercent(percent), changeId, stamp);
                pendingSaves.add(task);
                onDone.run();
            });
        }
    }

    private static void writeDraggedTo(
            SharedPreferences prefs, int percent, String changeId, ScaleMemory.WriteStamp stamp) {
        try {
            prefs.edit()
                    .putInt(Protocol.KEY_PERCENT, percent)
                    .putString(Protocol.KEY_SCALE_CHANGE_ID, changeId)
                    .putInt(Protocol.KEY_SCALE_CHANGE_BOOT, stamp.boot)
                    .putLong(Protocol.KEY_SCALE_CHANGE_TIME, stamp.time)
                    .commit();
        } catch (Throwable ignored) {}
    }

    public static void copyPrefs(SharedPreferences from, SharedPreferences to) {
        SharedPreferences.Editor ed = to.edit();
        for (java.util.Map.Entry<String, ?> e : from.getAll().entrySet()) {
            Object v = e.getValue();
            if (v instanceof Boolean) ed.putBoolean(e.getKey(), (Boolean) v);
            else if (v instanceof Integer) ed.putInt(e.getKey(), (Integer) v);
            else if (v instanceof Long) ed.putLong(e.getKey(), (Long) v);
            else if (v instanceof Float) ed.putFloat(e.getKey(), (Float) v);
            else if (v instanceof String) ed.putString(e.getKey(), (String) v);
        }
        ed.commit();
    }
}
