package com.ltpo165.app;

import android.content.Intent;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;

public class AppsActivity extends Ui {
    private LinearLayout setup;
    private Choices scope;
    private TextView count, hint, listTitle;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        page("App rules");
        scroll();
        setup = panel();
        link(setup, R.drawable.ic_overlay, "Allow usage access",
                "App rules need this to identify the active app. You can edit your rules now.",
                v -> Controller.usageSettings(this));
        gap(body, 12);
        scope = new Choices(new String[]{"All apps", "Selected only"}, Prefs.isAllApps(this) ? 0 : 1,
                index -> {
                    if (index == 1 && !Controller.usage(this)) {
                        scope.select(0);
                        Controller.usageSettings(this);
                        return;
                    }
                    Prefs.setAllApps(this, index == 0);
                    Controller.changed(this);
                    update();
                });
        body.addView(scope, full());
        hint = label("", 14, palette.secondary, false);
        hint.setPadding(dp(8), dp(14), dp(8), dp(18));
        body.addView(hint, full());
        LinearLayout list = panel();
        LinearLayout r = row();
        r.setPadding(dp(20), dp(18), dp(18), dp(18));
        r.setMinimumHeight(dp(70));
        r.addView(icon(R.drawable.ic_apps, palette.ink), dp(22), dp(22));
        listTitle = label("", 16, palette.ink, true);
        listTitle.setPadding(dp(16), 0, dp(8), 0);
        r.addView(listTitle, weight());
        count = label("", 15, palette.accent, true);
        count.setPadding(0, 0, dp(8), 0);
        r.addView(count);
        r.addView(icon(R.drawable.ic_chevron, palette.secondary), dp(18), dp(18));
        action(r, 0, 0, v -> startActivity(new Intent(this, PickerActivity.class)));
        list.addView(r, full());
        gap(body, 16);
        LinearLayout rules = panel();
        toggle(rules, R.drawable.ic_game, "Hold peak in games", "Keep boosting while a game is open",
                Prefs.isNeverParkGames(this), value -> {
                    Prefs.setNeverParkGames(this, value);
                    Controller.changed(this);
                });
        divider(rules, 58);
        toggle(rules, R.drawable.ic_camera, "Skip camera", "Always use system refresh in camera apps",
                Prefs.isSkipCamera(this), value -> {
                    Prefs.setSkipCamera(this, value);
                    Controller.changed(this);
                });
    }

    @Override protected void onResume() {
        super.onResume();
        Controller.refreshPermissions();
        update();
    }

    private void update() {
        setup.setVisibility(Controller.usage(this) ? android.view.View.GONE : android.view.View.VISIBLE);
        boolean all = Prefs.isAllApps(this);
        hint.setText(all ? "Boost across the system, except in apps you exclude."
                : "Boost only in the apps you choose and in LTPO 165 for testing.");
        listTitle.setText(all ? "Excluded apps" : "Selected apps");
        count.setText(String.valueOf((all ? Prefs.getExcludedApps(this) : Prefs.getArmedApps(this)).size()));
    }
}
