package com.ltpo165.app;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.service.quicksettings.TileService;

public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        MonitorService.restore(context);
        if (Prefs.isEnabled(context)) {
            if (!LtpoEngineService.start(context)) {
                try {
                    TileService.requestListeningState(
                            context, new ComponentName(context, LtpoTileService.class));
                } catch (Throwable ignored) {}
            }
        }
    }
}
