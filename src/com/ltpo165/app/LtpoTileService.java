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
        if (LtpoEngineService.isReleasePending()) {
            if (svc == null) LtpoEngineService.start(this);
            else svc.onConfigChanged();
        } else if (svc != null) {
            boolean next = !enabled;
            Prefs.setEnabled(this, next);
            svc.onConfigChanged();
        } else if (enabled) {
            // Service was killed by OEM or blocked at boot: recover in 1 tap instead of disabling.
            if (!LtpoEngineService.start(this)) {
                Prefs.setEnabled(this, false);
            }
        } else {
            Prefs.setEnabled(this, true);
            if (!LtpoEngineService.start(this)) {
                Prefs.setEnabled(this, false);
            }
        }
        syncTile();
    }

    private void syncTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean enabled = Prefs.isEnabled(this);
        boolean running = LtpoEngineService.getInstance() != null;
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
                tile.setSubtitle(running ? "Stopping…" : "System refresh");
            }
        }
        tile.updateTile();
    }
}
