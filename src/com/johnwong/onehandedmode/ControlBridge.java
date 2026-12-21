package com.johnwong.onehandedmode;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.atomic.AtomicBoolean;

/** Ordered signature-protected broadcast bridge to SystemUI and system_server. */
final class ControlBridge {
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    interface Reply {
        void accept(Bundle state);
    }

    private ControlBridge() {}

    static void requestSystem(Context context, Intent intent, Reply callback) {
        send(context, intent, Protocol.ACTION_SYSTEM, "android", "systemConnected",
                "系统框架未连接：请在 LSPosed 勾选「系统框架 (system)」并重启", callback);
    }

    static void requestSysUi(Context context, Intent intent, Reply callback) {
        send(context, intent, Protocol.ACTION_SYSUI, "com.android.systemui", "sysuiConnected",
                "系统界面未连接：请在 LSPosed 勾选「系统界面 (com.android.systemui)」并重启", callback);
    }

    static void requestSystem(Context context, String op, Reply callback) {
        requestSystem(context, new Intent().putExtra("op", op), callback);
    }

    static void requestSysUi(Context context, String op, Reply callback) {
        requestSysUi(context, new Intent().putExtra("op", op), callback);
    }

    private static void send(
            Context context, Intent intent, String action, String targetPkg,
            String connectedKey, String fallbackMsg, Reply callback) {
        AtomicBoolean delivered = new AtomicBoolean(false);
        Runnable timeout = () -> {
            if (delivered.compareAndSet(false, true)) {
                Bundle b = new Bundle();
                b.putBoolean(connectedKey, false);
                b.putString("message", fallbackMsg);
                callback.accept(b);
            }
        };
        if (android.os.Process.myUid() / 100000 != 0) {
            timeout.run();
            return;
        }
        MAIN_HANDLER.postDelayed(timeout, 2500);
        try {
            intent.setAction(action).setPackage(targetPkg);
            context.sendOrderedBroadcast(intent, null, new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) {
                    if (!delivered.compareAndSet(false, true)) return;
                    MAIN_HANDLER.removeCallbacks(timeout);
                    Bundle b = getResultExtras(false);
                    if (getResultCode() != 1 || b == null) {
                        b = new Bundle();
                        b.putBoolean(connectedKey, false);
                        b.putString("message", fallbackMsg);
                    } else {
                        b.putBoolean(connectedKey, true);
                    }
                    callback.accept(b);
                }
            }, MAIN_HANDLER, 0, null, null);
        } catch (RuntimeException e) {
            timeout.run();
        }
    }
}
