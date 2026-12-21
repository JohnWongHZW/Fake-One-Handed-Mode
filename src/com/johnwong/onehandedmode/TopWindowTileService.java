package com.johnwong.onehandedmode;

import android.content.Intent;
import android.os.Bundle;
import android.service.quicksettings.Tile;

/** Quick Settings tile controlling Top Window Mode directly via system_server. */
public final class TopWindowTileService extends BaseControlTileService {
    @Override protected String toggleOp() {
        return "toggle";
    }

    @Override protected long pollIntervalMs() {
        return 1400L;
    }

    @Override protected void dispatchRequest(Intent req, ControlBridge.Reply callback) {
        ControlBridge.requestSystem(this, req, callback);
    }

    @Override protected void renderTile(Tile t, Bundle b) {
        boolean connected = b.getBoolean("systemConnected");
        boolean active = connected && b.getBoolean("active");
        boolean available = connected && (b.getBoolean("ready") || active);
        t.setLabel("顶窗模式");
        t.setState(available ? (active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE) : Tile.STATE_UNAVAILABLE);
        t.setSubtitle(available
                ? (active ? "运行中 · 点击恢复" : "左侧 1/3 横屏")
                : "请勾选系统框架作用域");
        t.setContentDescription("顶窗模式，" + (active ? "已开启" : "未开启"));
        t.updateTile();
    }
}
