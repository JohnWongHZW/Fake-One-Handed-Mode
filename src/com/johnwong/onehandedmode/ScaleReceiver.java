package com.johnwong.onehandedmode;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import java.util.UUID;

/** Receives dragged scale updates from SystemUI (protected by STATUS_BAR permission) and persists them. */
public final class ScaleReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (!Protocol.ACTION_SAVE_SCALE.equals(intent.getAction())) return;
        PendingResult pending = goAsync();
        int percent = intent.getIntExtra(Protocol.KEY_PERCENT, Protocol.DEFAULT_PERCENT);
        String changeId = intent.getStringExtra(Protocol.KEY_SCALE_CHANGE_ID);
        if (changeId == null) changeId = UUID.randomUUID().toString();
        ScaleMemory.WriteStamp stamp = new ScaleMemory.WriteStamp(
                intent.getIntExtra(Protocol.KEY_SCALE_CHANGE_BOOT, -1),
                intent.getLongExtra(Protocol.KEY_SCALE_CHANGE_TIME, 0L));
        ((ModuleApp) context.getApplicationContext()).saveDraggedScale(percent, changeId, stamp, pending::finish);
    }
}
