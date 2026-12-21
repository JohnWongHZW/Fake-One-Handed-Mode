package com.johnwong.onehandedmode;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings tile controlling Lubenwei Mode directly via system_server. */
public final class LubenweiTileService extends TileService {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean listening;
    private boolean pending;
    private boolean queuedToggle;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (listening) {
                query("status");
                handler.postDelayed(this, 1400);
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
        if (isLocked()) unlockAndRun(() -> query("toggle"));
        else query("toggle");
    }

    private void query(String op) {
        if (pending) {
            if ("toggle".equals(op)) queuedToggle = true;
            return;
        }
        pending = true;
        Intent req = new Intent().putExtra("op", op);
        if ("toggle".equals(op)) {
            ModuleConfig cfg = ModuleConfig.fromPreferences(((ModuleApp) getApplication()).getActivePreferences());
            req.putExtras(cfg.toBundle());
        }
        ControlBridge.requestSystem(this, req, state -> {
            pending = false;
            update(state);
            if (queuedToggle) {
                queuedToggle = false;
                query("toggle");
            }
        });
    }

    private void update(Bundle b) {
        Tile t = getQsTile();
        if (t == null) return;
        boolean connected = b.getBoolean("systemConnected");
        boolean active = connected && b.getBoolean("active");
        boolean available = connected && (b.getBoolean("ready") || active);
        t.setLabel("卢本伟模式");
        t.setState(available ? (active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE) : Tile.STATE_UNAVAILABLE);
        t.setSubtitle(available
                ? (active ? "运行中 · 点击恢复" : "左侧 1/3 横屏")
                : "请勾选系统框架作用域");
        t.setContentDescription("卢本伟模式，" + (active ? "已开启" : "未开启"));
        t.updateTile();
    }
}
