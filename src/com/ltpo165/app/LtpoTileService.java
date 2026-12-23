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
        boolean next = !Prefs.isEnabled(this);
        LtpoEngineService svc = LtpoEngineService.getInstance();
        if (svc != null) {
            Prefs.setEnabled(this, next);
            svc.onConfigChanged();
        } else if (next) {
            Prefs.setEnabled(this, true);
            if (!LtpoEngineService.start(this)) {
                Prefs.setEnabled(this, false);
            }
        } else {
            Prefs.setEnabled(this, false);
        }
        syncTile();
    }

    private void syncTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean enabled = Prefs.isEnabled(this);
        int peakHz = Prefs.rateIdToHz(Prefs.getPeakRateId(this));

        tile.setLabel("LTPO " + peakHz);
        if (enabled) {
            tile.setState(Tile.STATE_ACTIVE);
            if (Build.VERSION.SDK_INT >= 29) {
                tile.setSubtitle(peakHz + "Hz \u2194 1Hz");
            }
        } else {
            tile.setState(Tile.STATE_INACTIVE);
            if (Build.VERSION.SDK_INT >= 29) {
                tile.setSubtitle("Off (Stock)");
            }
        }
        tile.updateTile();
    }
}
