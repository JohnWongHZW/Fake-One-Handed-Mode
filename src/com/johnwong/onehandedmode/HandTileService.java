package com.johnwong.onehandedmode;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings tile controlling the WMShell One-Handed Mode engine directly in SystemUI. */
public final class HandTileService extends TileService {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean listening;
    private boolean pending;
    private boolean queuedToggle;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (listening) {
                query("status");
                handler.postDelayed(this, 1200);
            }
        }
    };

    @Override public void onStartListening() {
        super.onStartListening();
        listening = true;
        handler.removeCallbacks(poll);
        handler.post(poll);
    }

    @Override public void onStopListening() {
        listening = false;
        handler.removeCallbacks(poll);
        super.onStopListening();
    }

    @Override public void onClick() {
        super.onClick();
        if (isLocked()) unlockAndRun(() -> query("hand_toggle"));
        else query("hand_toggle");
    }

    private void query(String op) {
        if (pending) {
            if ("hand_toggle".equals(op)) queuedToggle = true;
            return;
        }
        pending = true;
        Intent req = new Intent().putExtra("op", op);
        if ("hand_toggle".equals(op)) {
            ModuleConfig cfg = ModuleConfig.fromPreferences(((ModuleApp) getApplication()).getActivePreferences());
            req.putExtras(cfg.toBundle());
        }
        ControlBridge.requestSysUi(this, req, state -> {
            pending = false;
            update(state);
            if (queuedToggle) {
                queuedToggle = false;
                query("hand_toggle");
            }
        });
    }

    private void update(Bundle b) {
        Tile t = getQsTile();
        if (t == null) return;
        boolean available = b.getBoolean("sysuiConnected") && b.getBoolean("handReady");
        boolean active = b.getBoolean("handActive");
        t.setLabel("伪单手模式");
        t.setState(available ? (active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE) : Tile.STATE_UNAVAILABLE);
        t.setSubtitle(available
                ? (("left".equals(b.getString("side")) ? "左手" : "右手") + " · " + b.getInt("percent", Protocol.DEFAULT_PERCENT) + "%")
                : "请勾选系统界面作用域");
        t.setContentDescription("伪单手模式，" + (active ? "已开启" : "未开启"));
        t.updateTile();
    }
}
