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
 * Durable snapshot & restore guard for Top Window Mode:
 * - Media volume & mute state (route-verified so headphone swaps never clobber another device)
 * - Auto-brightness mode
 * - Wi-Fi power state
 * - Bluetooth power state (with explicit Android 14-17 AttributionContext / AttributionSource)
 * - Location mode
 *
 * Uses AtomicFile journals in /data/system so even an unexpected reboot restores prior state.
 * When all hardware switches are disabled, applyAll() performs zero disk I/O and touches no radios.
 */
final class TopWindowHardwareGuard {
    private static final int MUSIC = AudioManager.STREAM_MUSIC;
    private static final String ATTRIBUTION_TAG = "onehanded_top_window";
    private static final AudioAttributes MEDIA_ATTRIBUTES = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build();

    private static final Method GET_CURRENT_USER = Reflect.findMethodOrNull(
            Reflect.findClassOrNull("android.app.ActivityManager", null), "getCurrentUser");
    private static final Method SYS_GET_INT_FOR_USER = Reflect.findMethodOrNull(
            Settings.System.class, "getIntForUser", ContentResolver.class, String.class, int.class, int.class);
    private static final Method SYS_PUT_INT_FOR_USER = Reflect.findMethodOrNull(
            Settings.System.class, "putIntForUser", ContentResolver.class, String.class, int.class, int.class);
    private static final Method SEC_GET_INT_FOR_USER = Reflect.findMethodOrNull(
            Settings.Secure.class, "getIntForUser", ContentResolver.class, String.class, int.class, int.class);
    private static final Method SEC_PUT_INT_FOR_USER = Reflect.findMethodOrNull(
            Settings.Secure.class, "putIntForUser", ContentResolver.class, String.class, int.class, int.class);
    private static final Method USER_HANDLE_OF = Reflect.findMethodOrNull(UserHandle.class, "of", int.class);

    private final Context context;
    private final Context attrContext;
    private final AudioManager audio;
    private final Method getDevicesForStreamMethod;
    private final Method getLastAudibleStreamVolumeMethod;
    private final Method getDevicesForAttributesMethod;
    private final AtomicFile stateJournal = new AtomicFile(new File("/data/system/onehandedmode-top-window-state.properties"));

    private Properties saved;

    TopWindowHardwareGuard(Context context, AudioManager audio) {
        this.context = context;
        this.attrContext = createAttributedContext(context);
        this.audio = audio;
        Class<?> audioCls = audio != null ? audio.getClass() : AudioManager.class;
        this.getDevicesForStreamMethod = Reflect.findMethodOrNull(audioCls, "getDevicesForStream", int.class);
        this.getLastAudibleStreamVolumeMethod = Reflect.findMethodOrNull(audioCls, "getLastAudibleStreamVolume", int.class);
        this.getDevicesForAttributesMethod = Reflect.findMethodOrNull(audioCls, "getDevicesForAttributes", AudioAttributes.class);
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
                throw new IllegalStateException("未知顶窗模式状态备份格式");
            }
            saved = p;
        }
    }

    void applyAll(ModuleConfig cfg) throws Exception {
        if (!cfg.hasAnyTopWindowHardwareGuard()) {
            Diagnostics.add("顶窗模式硬件管控均未启用，跳过硬件状态变更");
            return;
        }
        long token = Binder.clearCallingIdentity();
        try {
            Properties snap = new Properties();
            snap.setProperty("version", "2");

            // 1. Capture hardware states before mutating anything
            boolean wifiWasOn = false;
            if (cfg.topWindowDisableWifi) {
                wifiWasOn = isWifiEnabled();
                snap.setProperty("wifiSaved", "true");
                snap.setProperty("wifiWasOn", Boolean.toString(wifiWasOn));
            }

            boolean btWasOn = false;
            if (cfg.topWindowDisableBluetooth) {
                btWasOn = isBluetoothEnabled();
                snap.setProperty("btSaved", "true");
                snap.setProperty("btWasOn", Boolean.toString(btWasOn));
            }

            int prevBrightnessMode = -1;
            if (cfg.topWindowDisableAutoBrightness) {
                prevBrightnessMode = getBrightnessMode();
                snap.setProperty("brightnessSaved", "true");
                snap.setProperty("brightnessMode", Integer.toString(prevBrightnessMode));
            }

            int prevLocationMode = -1;
            if (cfg.topWindowDisableLocation) {
                prevLocationMode = getLocationMode();
                snap.setProperty("locationSaved", "true");
                snap.setProperty("locationMode", Integer.toString(prevLocationMode));
            }

            // Persist hardware snapshot first so a crash mid-apply can still restore cleanly
            saved = snap;
            writeJournal();

            // 2. Turn off Bluetooth before snapping audio route if BT was active,
            // avoiding immediate route-change exit when BT headphones disconnect.
            if (cfg.topWindowDisableBluetooth && btWasOn) {
                setBluetoothEnabled(false);
                try { Thread.sleep(280); } catch (InterruptedException ignored) {}
            }
            if (cfg.topWindowDisableWifi && wifiWasOn) {
                setWifiEnabled(false);
            }
            if (cfg.topWindowDisableAutoBrightness && prevBrightnessMode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC) {
                setBrightnessMode(Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            }
            if (cfg.topWindowDisableLocation && prevLocationMode != 0) {
                setLocationEnabled(false, 0);
            }

            // 3. Snapshot & mute media audio
            if (cfg.topWindowMuteMedia) {
                if (audio == null || getDevicesForStreamMethod == null
                        || getLastAudibleStreamVolumeMethod == null || getDevicesForAttributesMethod == null) {
                    Diagnostics.add("当前系统音频路由接口不可用，已跳过媒体静音保护");
                } else if (!audio.isVolumeFixed()) {
                    int route = route();
                    if (route != 0 && Integer.bitCount(route) == 1) {
                        snap.setProperty("audioSaved", "true");
                        snap.setProperty("route", Integer.toString(route));
                        snap.setProperty("routeIdentity", routeIdentity());
                        snap.setProperty("index", Integer.toString(
                                (Integer) getLastAudibleStreamVolumeMethod.invoke(audio, MUSIC)));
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
            Diagnostics.add("顶窗环境管控已应用: mute=" + cfg.topWindowMuteMedia
                    + ", noAutoBright=" + cfg.topWindowDisableAutoBrightness
                    + ", noWifi=" + cfg.topWindowDisableWifi
                    + ", noBt=" + cfg.topWindowDisableBluetooth
                    + ", noLoc=" + cfg.topWindowDisableLocation);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    void enforceMuteIfNeeded() {
        if (hasAudioSnapshot() && audio != null && audio.getStreamVolume(MUSIC) != 0) {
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
                Diagnostics.add("顶窗环境与原音量均已完整恢复");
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

    private static Context createAttributedContext(Context base) {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                return base.createAttributionContext(ATTRIBUTION_TAG);
            } catch (Throwable ignored) {}
        }
        return base;
    }

    private Context attributedContext() {
        return attrContext;
    }

    private int currentUserId() {
        try {
            if (GET_CURRENT_USER != null) {
                return (Integer) GET_CURRENT_USER.invoke(null);
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    private int getBrightnessMode() {
        try {
            if (SYS_GET_INT_FOR_USER != null) {
                return (Integer) SYS_GET_INT_FOR_USER.invoke(null, context.getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS_MODE, 0, currentUserId());
            }
        } catch (Throwable ignored) {}
        return Settings.System.getInt(context.getContentResolver(),
                Settings.System.SCREEN_BRIGHTNESS_MODE, 0);
    }

    private void setBrightnessMode(int mode) {
        try {
            if (SYS_PUT_INT_FOR_USER != null) {
                SYS_PUT_INT_FOR_USER.invoke(null, context.getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS_MODE, mode, currentUserId());
                return;
            }
        } catch (Throwable ignored) {}
        Settings.System.putInt(context.getContentResolver(),
                Settings.System.SCREEN_BRIGHTNESS_MODE, mode);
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
            if (SEC_GET_INT_FOR_USER != null) {
                return (Integer) SEC_GET_INT_FOR_USER.invoke(null, context.getContentResolver(),
                        "location_mode", 0, currentUserId());
            }
        } catch (Throwable ignored) {}
        return Settings.Secure.getInt(context.getContentResolver(), "location_mode", 0);
    }

    private void setLocationEnabled(boolean enable, int targetMode) {
        int userId = currentUserId();
        boolean done = false;
        try {
            LocationManager lm = attributedContext().getSystemService(LocationManager.class);
            if (lm != null && USER_HANDLE_OF != null) {
                Method setForUser = Reflect.findMethodOrNull(
                        lm.getClass(), "setLocationEnabledForUser", boolean.class, UserHandle.class);
                if (setForUser != null) {
                    setForUser.invoke(lm, enable, USER_HANDLE_OF.invoke(null, userId));
                    done = true;
                }
            }
        } catch (Throwable t) {
            Diagnostics.add("LocationManager 切换尝试失败，回退 Settings: " + Diagnostics.concise(t));
        }
        try {
            if (SEC_PUT_INT_FOR_USER != null) {
                SEC_PUT_INT_FOR_USER.invoke(null, context.getContentResolver(), "location_mode", enable ? targetMode : 0, userId);
            }
        } catch (Throwable t) {
            if (!done) Diagnostics.add("定位状态切换失败: " + Diagnostics.concise(t));
        }
    }

    private int route() throws Exception {
        return (Integer) getDevicesForStreamMethod.invoke(audio, MUSIC);
    }

    private String routeIdentity() throws Exception {
        List<?> devices = (List<?>) getDevicesForAttributesMethod.invoke(audio, MEDIA_ATTRIBUTES);
        if (devices == null || devices.size() != 1) throw new IllegalStateException("媒体输出设备无法唯一识别");
        Object d = devices.get(0);
        return Reflect.callMethod(d, "getType") + ":" + Reflect.callMethod(d, "getAddress");
    }

    private void writeJournal() throws Exception {
        FileOutputStream out = null;
        try {
            out = stateJournal.startWrite();
            saved.store(out, "Top Window Mode snapshot: media volume & hardware states");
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
