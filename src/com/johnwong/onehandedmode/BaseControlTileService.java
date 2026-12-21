package com.johnwong.onehandedmode;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Shared polling & re-entrancy guarded base class for One-Handed and Top Window Quick Settings tiles. */
abstract class BaseControlTileService extends TileService {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean listening;
    private boolean pending;
    private boolean queuedToggle;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (listening) {
                query("status");
                handler.postDelayed(this, pollIntervalMs());
            }
        }
    };

    protected abstract String toggleOp();
    protected abstract long pollIntervalMs();
    protected abstract void dispatchRequest(Intent req, ControlBridge.Reply callback);
    protected abstract void renderTile(Tile tile, Bundle state);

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

    @Override public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override public void onClick() {
        super.onClick();
        String op = toggleOp();
        if (isLocked()) unlockAndRun(() -> query(op));
        else query(op);
    }

    private void query(String op) {
        String toggle = toggleOp();
        if (pending) {
            if (toggle.equals(op)) queuedToggle = true;
            return;
        }
        pending = true;
        Intent req = new Intent().putExtra("op", op);
        if (toggle.equals(op)) {
            ModuleConfig cfg = ModuleConfig.fromPreferences(((ModuleApp) getApplication()).getActivePreferences());
            req.putExtras(cfg.toBundle());
        }
        dispatchRequest(req, state -> {
            pending = false;
            Tile t = getQsTile();
            if (t != null) renderTile(t, state);
            if (queuedToggle) {
                queuedToggle = false;
                query(toggle);
            }
        });
    }
}
