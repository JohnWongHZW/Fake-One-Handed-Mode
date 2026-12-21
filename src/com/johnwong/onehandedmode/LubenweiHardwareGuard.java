package com.johnwong.onehandedmode;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.AttributionSource;
import android.content.ContentResolver;
import android.content.Context;
import android.location.LocationManager;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.net.wifi.WifiManager;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Properties;

/**
 * Durable snapshot & restore guard for Lubenwei mode:
 * - Media volume & mute state (route-verified so headphone swaps never clobber another device)
 * - Auto-brightness mode
 * - Wi-Fi power state
 * - Bluetooth power state (with explicit Android 14-17 AttributionContext / AttributionSource)
 * - Location mode
 *
 * Uses AtomicFile journals in /data/system so even an unexpected reboot restores prior state.
 */
final class LubenweiHardwareGuard {
    private static final int MUSIC = AudioManager.STREAM_MUSIC;
    private static final String ATTRIBUTION_TAG = "onehanded_lubenwei";

    private final Context context;
    private final AudioManager audio;
    private final AtomicFile stateJournal = new AtomicFile(new File("/data/system/onehandedmode-lubenwei-state.properties"));

    private Properties saved;

    LubenweiHardwareGuard(Context context, AudioManager audio) {
        this.context = context;
        this.audio = audio;
    }

    boolean hasPendingRestore() {
        return saved != null;
    }

    boolean hasAudioSnapshot() {
        return saved != null && "true".equals(saved.getProperty("audioSaved"));
    }

    void loadExistingJournals() throws Exception {
        if (stateJournal.getBaseFile().exists() || new File(stateJournal.getBaseFile() + ".bak").exists()) {
            Properties p = new Properties();
            try (FileInputStream in = stateJournal.openRead()) {
                p.load(in);
            }
            if (!"2".equals(p.getProperty("version"))) {
                throw new IllegalStateException("未知卢本伟状态备份格式");
            }
            saved = p;
        }
    }

    void applyAll(ModuleConfig cfg) throws Exception {
        long token = Binder.clearCallingIdentity();
        try {
            Properties snap = new Properties();
            snap.setProperty("version", "2");

            // 1. Capture hardware states before mutating anything
            boolean wifiWasOn = false;
            if (cfg.lbwDisableWifi) {
                wifiWasOn = isWifiEnabled();
                snap.setProperty("wifiSaved", "true");
                snap.setProperty("wifiWasOn", Boolean.toString(wifiWasOn));
            }

            boolean btWasOn = false;
            if (cfg.lbwDisableBluetooth) {
                btWasOn = isBluetoothEnabled();
                snap.setProperty("btSaved", "true");
                snap.setProperty("btWasOn", Boolean.toString(btWasOn));
            }

            int prevBrightnessMode = -1;
            if (cfg.lbwDisableAutoBrightness) {
                prevBrightnessMode = getBrightnessMode();
                snap.setProperty("brightnessSaved", "true");
                snap.setProperty("brightnessMode", Integer.toString(prevBrightnessMode));
            }

            int prevLocationMode = -1;
            if (cfg.lbwDisableLocation) {
                prevLocationMode = getLocationMode();
                snap.setProperty("locationSaved", "true");
                snap.setProperty("locationMode", Integer.toString(prevLocationMode));
            }

            // Persist hardware snapshot first so crash mid-apply can still restore
            saved = snap;
            writeJournal();

            // 2. Turn off Bluetooth before snapping audio route if BT was active,
            // avoiding immediate route-change exit when BT headphones disconnect.
            if (cfg.lbwDisableBluetooth && btWasOn) {
                setBluetoothEnabled(false);
                try { Thread.sleep(280); } catch (InterruptedException ignored) {}
            }
            if (cfg.lbwDisableWifi && wifiWasOn) {
                setWifiEnabled(false);
            }
            if (cfg.lbwDisableAutoBrightness && prevBrightnessMode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC) {
                setBrightnessMode(Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            }
            if (cfg.lbwDisableLocation && prevLocationMode != 0) {
                setLocationEnabled(false, 0);
            }

            // 3. Snapshot & mute media audio
            if (cfg.lbwMuteMedia) {
                if (!audio.isVolumeFixed()) {
                    int route = route();
                    if (route != 0 && Integer.bitCount(route) == 1) {
                        snap.setProperty("audioSaved", "true");
                        snap.setProperty("route", Integer.toString(route));
                        snap.setProperty("routeIdentity", routeIdentity());
                        snap.setProperty("index", Integer.toString(
                                (Integer) Reflect.callMethod(audio, "getLastAudibleStreamVolume", MUSIC)));
                        snap.setProperty("muted", Boolean.toString(audio.isStreamMute(MUSIC)));
                        saved = snap;
                        writeJournal();
                        audio.setStreamVolume(MUSIC, 0, 0);
                        if (audio.getStreamVolume(MUSIC) != 0) {
                            throw new IllegalStateException("媒体音量未能归零");
                        }
                    } else {
                        Diagnostics.add("多设备音频输出跳过静音保护，其余开关已生效");
                    }
                }
            }
            Diagnostics.add("卢本伟环境已应用: mute=" + cfg.lbwMuteMedia
                    + ", noAutoBright=" + cfg.lbwDisableAutoBrightness
                    + ", noWifi=" + cfg.lbwDisableWifi
                    + ", noBt=" + cfg.lbwDisableBluetooth
                    + ", noLoc=" + cfg.lbwDisableLocation);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    void enforceMuteIfNeeded() {
        if (hasAudioSnapshot() && audio.getStreamVolume(MUSIC) != 0) {
            long token = Binder.clearCallingIdentity();
            try {
                audio.setStreamVolume(MUSIC, 0, 0);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
    }

    boolean isSameAudioRoute() {
        if (!hasAudioSnapshot()) return true;
        try {
            return route() == Integer.parseInt(saved.getProperty("route"))
                    && routeIdentity().equals(saved.getProperty("routeIdentity"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    String restoreAll() {
        if (saved == null) return "";
        long token = Binder.clearCallingIdentity();
        try {
            // 1. Restore media volume while on original audio route (before re-enabling Bluetooth)
            boolean audioDone = true;
            if (hasAudioSnapshot()) {
                if (!isSameAudioRoute()) {
                    audioDone = false;
                } else {
                    int index = Integer.parseInt(saved.getProperty("index"));
                    boolean muted = Boolean.parseBoolean(saved.getProperty("muted"));
                    audio.setStreamVolume(MUSIC, index, 0);
                    audio.adjustStreamVolume(MUSIC, muted ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
                    saved.remove("audioSaved");
                    saved.remove("route");
                    saved.remove("routeIdentity");
                    saved.remove("index");
                    saved.remove("muted");
                }
            }

            // 2. Restore brightness, Wi-Fi, Location, Bluetooth
            if ("true".equals(saved.getProperty("brightnessSaved"))) {
                int mode = Integer.parseInt(saved.getProperty("brightnessMode", "1"));
                if (mode >= 0) setBrightnessMode(mode);
                saved.remove("brightnessSaved");
            }
            if ("true".equals(saved.getProperty("wifiSaved"))) {
                if (Boolean.parseBoolean(saved.getProperty("wifiWasOn"))) {
                    setWifiEnabled(true);
                }
                saved.remove("wifiSaved");
            }
            if ("true".equals(saved.getProperty("locationSaved"))) {
                int mode = Integer.parseInt(saved.getProperty("locationMode", "0"));
                if (mode != 0) setLocationEnabled(true, mode);
                saved.remove("locationSaved");
            }
            if ("true".equals(saved.getProperty("btSaved"))) {
                if (Boolean.parseBoolean(saved.getProperty("btWasOn"))) {
                    setBluetoothEnabled(true);
                }
                saved.remove("btSaved");
            }

            if (audioDone) {
                stateJournal.delete();
                saved = null;
                Diagnostics.add("卢本伟环境与原音量均已完整恢复");
                return "";
            } else {
                writeJournal();
                return "硬件开关已恢复；请切回开启前的音频输出以自动恢复原音量";
            }
        } catch (Throwable t) {
            Diagnostics.add("环境恢复异常: " + Diagnostics.concise(t));
            return "部分状态恢复异常(" + t.getClass().getSimpleName() + ")，请点紧急恢复重试";
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private Context attributedContext() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                return context.createAttributionContext(ATTRIBUTION_TAG);
            } catch (Throwable ignored) {}
        }
        return context;
    }

    private int currentUserId() {
        try {
            return (Integer) Reflect.callStaticMethod(
                    Class.forName("android.app.ActivityManager"), "getCurrentUser");
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private int getBrightnessMode() {
        try {
            Method getInt = Settings.System.class.getDeclaredMethod(
                    "getIntForUser", ContentResolver.class, String.class, int.class, int.class);
            return (Integer) getInt.invoke(null, context.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE, 0, currentUserId());
        } catch (Throwable ignored) {
            return Settings.System.getInt(context.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE, 0);
        }
    }

    private void setBrightnessMode(int mode) {
        try {
            Method putInt = Settings.System.class.getDeclaredMethod(
                    "putIntForUser", ContentResolver.class, String.class, int.class, int.class);
            putInt.invoke(null, context.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE, mode, currentUserId());
        } catch (Throwable ignored) {
            Settings.System.putInt(context.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE, mode);
        }
    }

    @SuppressWarnings("deprecation")
    private boolean isWifiEnabled() {
        try {
            WifiManager wm = attributedContext().getSystemService(WifiManager.class);
            if (wm != null) return wm.isWifiEnabled();
        } catch (Throwable ignored) {}
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.WIFI_ON, 0) != 0;
    }

    @SuppressWarnings("deprecation")
    private void setWifiEnabled(boolean enable) {
        try {
            WifiManager wm = attributedContext().getSystemService(WifiManager.class);
            if (wm != null) wm.setWifiEnabled(enable);
        } catch (Throwable t) {
            Diagnostics.add("Wi-Fi 切换失败: " + Diagnostics.concise(t));
        }
    }

    private boolean isBluetoothEnabled() {
        try {
            Context btCtx = attributedContext();
            BluetoothManager bm = btCtx.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
            if (adapter != null) return adapter.isEnabled();
        } catch (Throwable ignored) {}
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BLUETOOTH_ON, 0) != 0;
    }

    @SuppressWarnings("deprecation")
    private void setBluetoothEnabled(boolean enable) {
        Context btCtx = attributedContext();
        // Strategy 1: BluetoothManager obtained from attributed Context (satisfies Android 14-17 Attribution tag check)
        try {
            BluetoothManager bm = btCtx.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = bm != null ? bm.getAdapter() : null;
            if (adapter != null) {
                boolean ok;
                if (enable) {
                    ok = adapter.enable();
                } else {
                    Method disablePersist = Reflect.findMethodOrNull(adapter.getClass(), "disable", boolean.class);
                    if (disablePersist != null) {
                        ok = Boolean.TRUE.equals(disablePersist.invoke(adapter, true));
                    } else {
                        ok = adapter.disable();
                    }
                }
                if (ok) return;
            }
        } catch (Throwable t) {
            Diagnostics.add("BluetoothManager 通道降级: " + Diagnostics.concise(t));
        }

        // Strategy 2: Direct IBluetoothManager Binder call with explicit AttributionSource
        try {
            Class<?> smClass = Class.forName("android.os.ServiceManager");
            IBinder binder = (IBinder) smClass.getDeclaredMethod("getService", String.class)
                    .invoke(null, "bluetooth_manager");
            if (binder != null) {
                Class<?> stub = Class.forName("android.bluetooth.IBluetoothManager$Stub");
                Object mgr = stub.getDeclaredMethod("asInterface", IBinder.class).invoke(null, binder);
                AttributionSource attr = btCtx.getAttributionSource();
                if (enable) {
                    Method m = Reflect.findMethodOrNull(mgr.getClass(), "enable", AttributionSource.class);
                    if (m != null) {
                        m.invoke(mgr, attr);
                        return;
                    }
                } else {
                    Method m2 = Reflect.findMethodOrNull(mgr.getClass(), "disable", AttributionSource.class, boolean.class);
                    if (m2 != null) {
                        m2.invoke(mgr, attr, true);
                        return;
                    }
                    Method m1 = Reflect.findMethodOrNull(mgr.getClass(), "disable", AttributionSource.class);
                    if (m1 != null) {
                        m1.invoke(mgr, attr);
                        return;
                    }
                }
            }
            Diagnostics.add("蓝牙切换失败: 未找到兼容的 IBluetoothManager 方法");
        } catch (Throwable t) {
            Diagnostics.add("蓝牙切换失败: " + Diagnostics.concise(t));
        }
    }

    private int getLocationMode() {
        try {
            Method getInt = Settings.Secure.class.getDeclaredMethod(
                    "getIntForUser", ContentResolver.class, String.class, int.class, int.class);
            return (Integer) getInt.invoke(null, context.getContentResolver(),
                    "location_mode", 0, currentUserId());
        } catch (Throwable ignored) {
            return Settings.Secure.getInt(context.getContentResolver(), "location_mode", 0);
        }
    }

    private void setLocationEnabled(boolean enable, int targetMode) {
        int userId = currentUserId();
        boolean done = false;
        try {
            LocationManager lm = attributedContext().getSystemService(LocationManager.class);
            if (lm != null) {
                Method setForUser = Reflect.findMethodOrNull(
                        lm.getClass(), "setLocationEnabledForUser", boolean.class, UserHandle.class);
                Method ofUser = Reflect.findMethodOrNull(UserHandle.class, "of", int.class);
                if (setForUser != null && ofUser != null) {
                    setForUser.invoke(lm, enable, ofUser.invoke(null, userId));
                    done = true;
                }
            }
        } catch (Throwable t) {
            Diagnostics.add("LocationManager 切换尝试失败，回退 Settings: " + Diagnostics.concise(t));
        }
        try {
            Method putInt = Settings.Secure.class.getDeclaredMethod(
                    "putIntForUser", ContentResolver.class, String.class, int.class, int.class);
            putInt.invoke(null, context.getContentResolver(), "location_mode", enable ? targetMode : 0, userId);
        } catch (Throwable t) {
            if (!done) Diagnostics.add("定位状态切换失败: " + Diagnostics.concise(t));
        }
    }

    private int route() {
        return (Integer) Reflect.callMethod(audio, "getDevicesForStream", MUSIC);
    }

    private String routeIdentity() {
        AudioAttributes a = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build();
        List<?> devices = (List<?>) Reflect.callMethod(audio, "getDevicesForAttributes", a);
        if (devices == null || devices.size() != 1) throw new IllegalStateException("媒体输出设备无法唯一识别");
        Object d = devices.get(0);
        return Reflect.callMethod(d, "getType") + ":" + Reflect.callMethod(d, "getAddress");
    }

    private void writeJournal() throws Exception {
        FileOutputStream out = null;
        try {
            out = stateJournal.startWrite();
            saved.store(out, "Lubenwei mode snapshot: media volume & hardware states");
            stateJournal.finishWrite(out);
            File f = stateJournal.getBaseFile();
            f.setReadable(false, false);
            f.setWritable(false, false);
            f.setReadable(true, true);
            f.setWritable(true, true);
        } catch (Exception e) {
            if (out != null) stateJournal.failWrite(out);
            throw e;
        }
    }
}
