package com.ltpo165.app;

import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

public class LtpoTileService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        syncTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        boolean enabled = Prefs.isEnabled(this);
        LtpoEngineService svc = LtpoEngineService.getInstance();
        boolean running = svc != null && !svc.isStopping();
        switch (TileRecovery.choose(enabled, running, LtpoEngineService.isReleasePending())) {
            case RETRY_RUNNING:
                svc.onConfigChanged();
                break;
            case START_RECOVERY:
                LtpoEngineService.start(this);
                break;
            case DISABLE_RUNNING:
                Prefs.setEnabled(this, false);
                svc.onConfigChanged();
                break;
            case ENABLE_RUNNING:
                Prefs.setEnabled(this, true);
                svc.onConfigChanged();
                break;
            case START_ENABLED:
                // Service was killed by OEM or blocked at boot: recover without wiping Master ON.
                LtpoEngineService.start(this);
                break;
            case ENABLE_AND_START:
                Prefs.setEnabled(this, true);
                if (!LtpoEngineService.start(this)) Prefs.setEnabled(this, false);
                break;
        }
        syncTile();
    }

    private void syncTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean enabled = Prefs.isEnabled(this);
        LtpoEngineService svc = LtpoEngineService.getInstance();
        boolean running = svc != null && !svc.isStopping();
        int peakHz = Prefs.rateIdToHz(Prefs.getPeakRateId(this));

        tile.setLabel("LTPO " + peakHz);
        if (LtpoEngineService.isReleasePending()) {
            tile.setState(Tile.STATE_INACTIVE);
            tile.setSubtitle("Release unconfirmed · Tap to retry");
        } else if (enabled && running) {
            tile.setState(Tile.STATE_ACTIVE);
            if (Build.VERSION.SDK_INT >= 29) {
                tile.setSubtitle(peakHz + " Hz peak");
            }
        } else if (enabled) {
            tile.setState(Tile.STATE_INACTIVE);
            if (Build.VERSION.SDK_INT >= 29) {
                tile.setSubtitle("Paused \u00B7 Tap to start");
            }
        } else {
            tile.setState(Tile.STATE_INACTIVE);
            if (Build.VERSION.SDK_INT >= 29) {
                tile.setSubtitle(svc != null ? "Stopping…" : "System refresh");
            }
        }
        tile.updateTile();
    }
}
