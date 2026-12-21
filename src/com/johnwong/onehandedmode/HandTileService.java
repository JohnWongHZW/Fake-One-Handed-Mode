package com.johnwong.onehandedmode;

import android.content.Intent;
import android.os.Bundle;
import android.service.quicksettings.Tile;

/** Quick Settings tile controlling the WMShell One-Handed Mode engine directly in SystemUI. */
public final class HandTileService extends BaseControlTileService {
    @Override protected String toggleOp() {
        return "hand_toggle";
    }

    @Override protected long pollIntervalMs() {
        return 1200L;
    }

    @Override protected void dispatchRequest(Intent req, ControlBridge.Reply callback) {
        ControlBridge.requestSysUi(this, req, callback);
    }

    @Override protected void renderTile(Tile t, Bundle b) {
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
