package com.ltpo165.app;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements LtpoAccessibilityService.StateListener {

    private static final int BG_PAGE = 0xFF0A0C10;
    private static final int BG_CARD = 0xFF131720;
    private static final int BG_CHIP = 0xFF1C222E;
    private static final int STROKE_SUBTLE = 0x22FFFFFF;
    private static final int ACCENT_RED = 0xFFE5002B;
    private static final int ACCENT_GREEN = 0xFF22C55E;
    private static final int TEXT_PRIMARY = 0xFFF8FAFC;
    private static final int TEXT_SECONDARY = 0xFF94A3B8;

    private TextView heroStateText;
    private TextView heroSubText;
    private View heroDot;
    private Switch masterSwitch;
    private LinearLayout a11yBanner;
    private TextView telemetryText;

    private final List<Button> rateButtons = new ArrayList<>();
    private final List<Button> delayButtons = new ArrayList<>();
    private final List<Button> scopeButtons = new ArrayList<>();
    private LinearLayout perAppCard;
    private LinearLayout appListContainer;
    private TextView perAppTitleText;
    private TextView perAppHintText;
    private TextView appCountText;
    private Button bulkPrimaryBtn;
    private Button bulkClearBtn;
    private EditText searchBox;

    private final List<AppEntry> allApps = new ArrayList<>();
    private Set<String> armedApps = new HashSet<>();
    private Set<String> excludedApps = new HashSet<>();

    private static class AppEntry {
        final String pkg;
        final String label;
        AppEntry(String pkg, String label) {
            this.pkg = pkg;
            this.label = label;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        armedApps = Prefs.getArmedApps(this);
        excludedApps = Prefs.getExcludedApps(this);
        setContentView(buildUi());
        loadAppsAsync();
    }

    @Override
    protected void onResume() {
        super.onResume();
        LtpoAccessibilityService.setStateListener(this);
        refreshUi();
    }

    @Override
    protected void onPause() {
        LtpoAccessibilityService.setStateListener(null);
        super.onPause();
    }

    @Override
    public void onStateChanged() {
        refreshUi();
    }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG_PAGE);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(48), dp(16), dp(36));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = insets.getSystemWindowInsetTop();
            int bottom = insets.getSystemWindowInsetBottom();
            v.setPadding(dp(16), Math.max(dp(20), top + dp(12)), dp(16), Math.max(dp(28), bottom + dp(16)));
            return insets;
        });
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("LTPO 165");
        title.setTextColor(TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView badge = new TextView(this);
        badge.setText("OnePlus 15 \u00B7 ColorOS 17");
        badge.setTextColor(TEXT_SECONDARY);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        badge.setPadding(dp(10), dp(4), dp(10), dp(4));
        badge.setBackground(pillDrawable(BG_CHIP, STROKE_SUBTLE, 14));
        header.addView(badge);
        root.addView(header);

        root.addView(spacer(12));

        // Accessibility Service Setup Banner (shown when service is not enabled)
        a11yBanner = cardLayout();
        a11yBanner.setBackground(pillDrawable(0xFF241418, 0x66E5002B, 16));
        TextView bannerTitle = new TextView(this);
        bannerTitle.setText("Enable Accessibility Engine");
        bannerTitle.setTextColor(0xFFFF6B81);
        bannerTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        bannerTitle.setTypeface(Typeface.DEFAULT_BOLD);
        a11yBanner.addView(bannerTitle);

        TextView bannerDesc = new TextView(this);
        bannerDesc.setText("Needed to detect screen touches/scrolls instantly and drop back to 1 Hz LTPO when still.");
        bannerDesc.setTextColor(TEXT_SECONDARY);
        bannerDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        bannerDesc.setPadding(0, dp(4), 0, dp(10));
        a11yBanner.addView(bannerDesc);

        Button openA11y = actionButton("Open Accessibility Settings", ACCENT_RED);
        openA11y.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (Throwable t) {
                Toast.makeText(this, "Open Settings \u2192 Accessibility \u2192 LTPO 165", Toast.LENGTH_LONG).show();
            }
        });
        a11yBanner.addView(openA11y);
        root.addView(a11yBanner);
        root.addView(spacer(12));

        // Hero Master Control Card
        LinearLayout hero = cardLayout();
        LinearLayout heroRow = new LinearLayout(this);
        heroRow.setOrientation(LinearLayout.HORIZONTAL);
        heroRow.setGravity(Gravity.CENTER_VERTICAL);

        heroDot = new View(this);
        heroDot.setBackground(pillDrawable(ACCENT_GREEN, 0, 8));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(12), dp(12));
        dotLp.setMarginEnd(dp(10));
        heroRow.addView(heroDot, dotLp);

        LinearLayout heroTextCol = new LinearLayout(this);
        heroTextCol.setOrientation(LinearLayout.VERTICAL);
        heroStateText = new TextView(this);
        heroStateText.setTextColor(TEXT_PRIMARY);
        heroStateText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        heroStateText.setTypeface(Typeface.DEFAULT_BOLD);
        heroTextCol.addView(heroStateText);

        heroSubText = new TextView(this);
        heroSubText.setTextColor(TEXT_SECONDARY);
        heroSubText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        heroTextCol.addView(heroSubText);

        heroRow.addView(heroTextCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        masterSwitch = new Switch(this);
        masterSwitch.setChecked(Prefs.isEnabled(this));
        masterSwitch.setOnCheckedChangeListener((btn, checked) -> {
            Prefs.setEnabled(this, checked);
            notifyServiceConfig();
            refreshUi();
        });
        heroRow.addView(masterSwitch);
        hero.addView(heroRow);

        telemetryText = new TextView(this);
        telemetryText.setTextColor(TEXT_SECONDARY);
        telemetryText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        telemetryText.setTypeface(Typeface.MONOSPACE);
        telemetryText.setPadding(0, dp(10), 0, 0);
        hero.addView(telemetryText);

        root.addView(hero);
        root.addView(spacer(12));

        // Tuning Card: Peak Rate + Idle Delay + Scope
        LinearLayout tuning = cardLayout();
        tuning.addView(sectionLabel("PEAK REFRESH RATE"));
        LinearLayout rateRow = chipRow();
        addChoiceChip(rateRow, rateButtons, "165 Hz", Prefs.RATE_165, () -> {
            Prefs.setPeakRateId(this, Prefs.RATE_165);
            notifyServiceConfig();
            refreshUi();
        });
        addChoiceChip(rateRow, rateButtons, "144 Hz", Prefs.RATE_144, () -> {
            Prefs.setPeakRateId(this, Prefs.RATE_144);
            notifyServiceConfig();
            refreshUi();
        });
        tuning.addView(rateRow);

        tuning.addView(spacer(12));
        tuning.addView(sectionLabel("DROP TO 1 Hz LTPO AFTER IDLE"));
        LinearLayout delayRow = chipRow();
        long[] delays = {1000L, 1500L, 2000L, 3000L, 5000L};
        String[] labels = {"1.0s", "1.5s", "2.0s", "3.0s", "5.0s"};
        for (int i = 0; i < delays.length; i++) {
            final long ms = delays[i];
            addChoiceChip(delayRow, delayButtons, labels[i], (int) ms, () -> {
                Prefs.setIdleTimeoutMs(this, ms);
                notifyServiceConfig();
                refreshUi();
            });
        }
        tuning.addView(delayRow);

        tuning.addView(spacer(12));
        tuning.addView(sectionLabel("SCOPE"));
        LinearLayout scopeRow = chipRow();
        addChoiceChip(scopeRow, scopeButtons, "All Apps (System-Wide)", 1, () -> {
            Prefs.setAllApps(this, true);
            notifyServiceConfig();
            renderAppList(searchBox.getText().toString());
            refreshUi();
        });
        addChoiceChip(scopeRow, scopeButtons, "Selected Apps Only", 0, () -> {
            Prefs.setAllApps(this, false);
            notifyServiceConfig();
            renderAppList(searchBox.getText().toString());
            refreshUi();
        });
        tuning.addView(scopeRow);
        root.addView(tuning);
        root.addView(spacer(12));

        // Behavior Toggles Card
        LinearLayout toggles = cardLayout();
        toggles.addView(sectionLabel("SMART CONTROLS"));
        toggles.addView(toggleRow("Live Floating Pill", "Shows 165 Hz / LTPO 1Hz in top-right (zero idle redraws)",
                Prefs.isShowPill(this), v -> { Prefs.setShowPill(this, v); notifyServiceConfig(); }));
        toggles.addView(divider());
        toggles.addView(toggleRow("Never Park Games", "Keep games locked at peak Hz without idling",
                Prefs.isNeverParkGames(this), v -> { Prefs.setNeverParkGames(this, v); notifyServiceConfig(); }));
        toggles.addView(divider());
        toggles.addView(toggleRow("Skip Camera App", "Leave camera viewfinder at stock refresh rate",
                Prefs.isSkipCamera(this), v -> { Prefs.setSkipCamera(this, v); notifyServiceConfig(); }));
        toggles.addView(divider());
        toggles.addView(toggleRow("Low-Brightness Guard", "Skip 165 Hz when screen is very dim (prevents night gamma blip)",
                Prefs.isLowBrightGuard(this), v -> { Prefs.setLowBrightGuard(this, v); notifyServiceConfig(); }));
        root.addView(toggles);
        root.addView(spacer(12));

        // Built-in 165Hz Scroll Feel Tester
        LinearLayout tester = cardLayout();
        tester.addView(sectionLabel("LIVE 165 Hz \u2194 1 Hz FEEL TESTER"));
        TextView testHint = new TextView(this);
        testHint.setText("Swipe the cards below to feel 165 Hz, then lift your finger and watch the badge drop to LTPO 1Hz.");
        testHint.setTextColor(TEXT_SECONDARY);
        testHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        testHint.setPadding(0, 0, 0, dp(8));
        tester.addView(testHint);

        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 1; i <= 18; i++) {
            TextView card = new TextView(this);
            card.setText("165\n#" + i);
            card.setGravity(Gravity.CENTER);
            card.setTextColor(TEXT_PRIMARY);
            card.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            card.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            card.setBackground(pillDrawable(i % 2 == 0 ? 0xFF1D2432 : 0xFF24161D, STROKE_SUBTLE, 12));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(70), dp(54));
            clp.setMarginEnd(dp(8));
            strip.addView(card, clp);
        }
        hsv.addView(strip);
        tester.addView(hsv);
        root.addView(tester);
        root.addView(spacer(12));

        // Per-App Manager Card: acts as Exclusion List in All-Apps mode, Armed List in Selected-Apps mode
        perAppCard = cardLayout();
        LinearLayout perAppHeader = new LinearLayout(this);
        perAppHeader.setOrientation(LinearLayout.HORIZONTAL);
        perAppHeader.setGravity(Gravity.CENTER_VERTICAL);
        perAppTitleText = sectionLabel("EXCLUDED APPS (OPTIONAL)");
        perAppHeader.addView(perAppTitleText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        appCountText = new TextView(this);
        appCountText.setTextColor(TEXT_SECONDARY);
        appCountText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        perAppHeader.addView(appCountText);
        perAppCard.addView(perAppHeader);

        perAppHintText = new TextView(this);
        perAppHintText.setTextColor(TEXT_SECONDARY);
        perAppHintText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        perAppHintText.setPadding(0, 0, 0, dp(6));
        perAppCard.addView(perAppHintText);

        LinearLayout bulkRow = new LinearLayout(this);
        bulkRow.setOrientation(LinearLayout.HORIZONTAL);
        bulkRow.setPadding(0, dp(4), 0, dp(8));
        bulkPrimaryBtn = actionButton("Select All Apps", 0xFF1F2937);
        bulkPrimaryBtn.setOnClickListener(v -> {
            armedApps.clear();
            for (AppEntry e : allApps) {
                if (!Prefs.isCameraPackage(e.pkg)) armedApps.add(e.pkg);
            }
            Prefs.setArmedApps(this, armedApps);
            notifyServiceConfig();
            renderAppList(searchBox.getText().toString());
            refreshUi();
        });
        bulkClearBtn = actionButton("Clear Exclusions", 0xFF2A181D);
        bulkClearBtn.setOnClickListener(v -> {
            if (Prefs.isAllApps(this)) {
                excludedApps.clear();
                Prefs.setExcludedApps(this, excludedApps);
            } else {
                armedApps.clear();
                Prefs.setArmedApps(this, armedApps);
            }
            notifyServiceConfig();
            renderAppList(searchBox.getText().toString());
            refreshUi();
        });
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b1.setMarginEnd(dp(8));
        bulkRow.addView(bulkPrimaryBtn, b1);
        bulkRow.addView(bulkClearBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        perAppCard.addView(bulkRow);

        searchBox = new EditText(this);
        searchBox.setHint("Search apps...");
        searchBox.setHintTextColor(0xFF64748B);
        searchBox.setTextColor(TEXT_PRIMARY);
        searchBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        searchBox.setSingleLine(true);
        searchBox.setPadding(dp(12), dp(10), dp(12), dp(10));
        searchBox.setBackground(pillDrawable(BG_CHIP, STROKE_SUBTLE, 12));
        searchBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                renderAppList(s == null ? "" : s.toString());
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        perAppCard.addView(searchBox);

        appListContainer = new LinearLayout(this);
        appListContainer.setOrientation(LinearLayout.VERTICAL);
        appListContainer.setPadding(0, dp(6), 0, 0);
        perAppCard.addView(appListContainer);

        root.addView(perAppCard);
        return scroll;
    }

    private void refreshUi() {
        LtpoAccessibilityService svc = LtpoAccessibilityService.getInstance();
        boolean running = svc != null;
        boolean enabled = Prefs.isEnabled(this);
        int peakHz = Prefs.rateIdToHz(Prefs.getPeakRateId(this));

        a11yBanner.setVisibility(running ? View.GONE : View.VISIBLE);
        if (masterSwitch.isChecked() != enabled) {
            masterSwitch.setChecked(enabled);
        }

        if (!running) {
            heroDot.setBackground(pillDrawable(0xFFF59E0B, 0, 8));
            heroStateText.setText("Service Not Running");
            heroSubText.setText("Enable LTPO 165 in Accessibility above to start.");
            telemetryText.setText("oplusscreenmode: " + (OplusRateBridge.isServiceReachable() ? "READY" : "UNAVAILABLE"));
        } else if (!enabled) {
            heroDot.setBackground(pillDrawable(0xFF64748B, 0, 8));
            heroStateText.setText("Disabled (Stock LTPO)");
            heroSubText.setText("Display is running 100% stock ColorOS refresh rate.");
            telemetryText.setText("switches=" + svc.getSwitchCount() + "  touches=" + svc.getTouchEventCount());
        } else {
            LtpoAccessibilityService.State st = svc.getCurrentState();
            switch (st) {
                case BOOSTED:
                    heroDot.setBackground(pillDrawable(ACCENT_RED, 0, 8));
                    heroStateText.setText(peakHz + " Hz Active");
                    heroSubText.setText("Drops to 1 Hz LTPO after " + (Prefs.getIdleTimeoutMs(this) / 1000.0) + "s idle");
                    break;
                case GAME_HOLD:
                    heroDot.setBackground(pillDrawable(0xFFF59E0B, 0, 8));
                    heroStateText.setText(peakHz + " Hz Game Hold");
                    heroSubText.setText("Continuous peak refresh (no idle park)");
                    break;
                case PARKED_LTPO:
                    heroDot.setBackground(pillDrawable(ACCENT_GREEN, 0, 8));
                    heroStateText.setText("Parked \u00B7 1 Hz LTPO");
                    heroSubText.setText("Touch screen to boost to " + peakHz + " Hz (~35 ms)");
                    break;
                case SKIPPED_APP:
                    heroDot.setBackground(pillDrawable(0xFF94A3B8, 0, 8));
                    heroStateText.setText("Stock Rate (Skipped App)");
                    heroSubText.setText("App not armed or excluded");
                    break;
                case DIM_GUARD:
                    heroDot.setBackground(pillDrawable(0xFF60A5FA, 0, 8));
                    heroStateText.setText("Dim Guard Active");
                    heroSubText.setText("Low brightness detected \u2014 holding stock LTPO");
                    break;
                default:
                    heroDot.setBackground(pillDrawable(0xFF64748B, 0, 8));
                    heroStateText.setText("Idle");
                    heroSubText.setText("Ready");
                    break;
            }
            telemetryText.setText(String.format(Locale.US,
                    "switches=%d  touches=%d  last=%s\nfg=%s",
                    svc.getSwitchCount(), svc.getTouchEventCount(), svc.getLastTrigger(),
                    svc.getCurrentPkg().isEmpty() ? "(none)" : svc.getCurrentPkg()));
        }

        // Sync choice chip highlights
        int curRate = Prefs.getPeakRateId(this);
        for (Button b : rateButtons) styleChoiceChip(b, ((Integer) b.getTag()) == curRate);
        int curDelay = (int) Prefs.getIdleTimeoutMs(this);
        for (Button b : delayButtons) styleChoiceChip(b, ((Integer) b.getTag()) == curDelay);
        int curScope = Prefs.isAllApps(this) ? 1 : 0;
        for (Button b : scopeButtons) styleChoiceChip(b, ((Integer) b.getTag()) == curScope);

        boolean allMode = Prefs.isAllApps(this);
        perAppCard.setAlpha(1.0f);
        if (allMode) {
            perAppTitleText.setText("EXCLUDED APPS (SKIP LIST)");
            perAppHintText.setText("All apps + Launcher + System UI are already active. Check any app below to keep it at stock Hz.");
            bulkPrimaryBtn.setVisibility(View.GONE);
            bulkClearBtn.setText("Clear Exclusions");
            appCountText.setText(excludedApps.isEmpty() ? "None skipped" : excludedApps.size() + " skipped");
        } else {
            perAppTitleText.setText("SELECTED APPS (ARM LIST)");
            perAppHintText.setText("Only checked apps below boost to " + peakHz + " Hz (Launcher & System UI stay stock).");
            bulkPrimaryBtn.setVisibility(View.VISIBLE);
            bulkPrimaryBtn.setText("Select All Apps");
            bulkClearBtn.setText("Clear All");
            appCountText.setText(armedApps.size() + " armed");
        }
    }

    private void loadAppsAsync() {
        Executors.newSingleThreadExecutor().execute(() -> {
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> installed = pm.getInstalledApplications(0);
            List<AppEntry> entries = new ArrayList<>();
            for (ApplicationInfo ai : installed) {
                if (pm.getLaunchIntentForPackage(ai.packageName) == null) continue;
                CharSequence lbl = pm.getApplicationLabel(ai);
                String name = (lbl != null && lbl.length() > 0) ? lbl.toString() : ai.packageName;
                entries.add(new AppEntry(ai.packageName, name));
            }
            Collections.sort(entries, Comparator.comparing(a -> a.label.toLowerCase(Locale.US)));
            runOnUiThread(() -> {
                allApps.clear();
                allApps.addAll(entries);
                renderAppList(searchBox.getText().toString());
                refreshUi();
            });
        });
    }

    private void renderAppList(String query) {
        appListContainer.removeAllViews();
        String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
        int shown = 0;
        for (AppEntry e : allApps) {
            if (!q.isEmpty()
                    && !e.label.toLowerCase(Locale.US).contains(q)
                    && !e.pkg.toLowerCase(Locale.US).contains(q)) {
                continue;
            }
            if (q.isEmpty() && shown >= 60) {
                TextView more = new TextView(this);
                more.setText("Showing top 60 apps \u2014 type above to search all " + allApps.size() + " apps.");
                more.setTextColor(TEXT_SECONDARY);
                more.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                more.setPadding(dp(4), dp(8), dp(4), dp(4));
                appListContainer.addView(more);
                break;
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(4), dp(8), dp(4), dp(8));

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView nameTv = new TextView(this);
            nameTv.setText(e.label);
            nameTv.setTextColor(TEXT_PRIMARY);
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            col.addView(nameTv);

            TextView pkgTv = new TextView(this);
            pkgTv.setText(e.pkg);
            pkgTv.setTextColor(TEXT_SECONDARY);
            pkgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            col.addView(pkgTv);

            boolean allMode = Prefs.isAllApps(this);
            CheckBox cb = new CheckBox(this);
            cb.setChecked(allMode ? excludedApps.contains(e.pkg) : armedApps.contains(e.pkg));
            cb.setOnCheckedChangeListener((b, checked) -> {
                if (Prefs.isAllApps(this)) {
                    if (checked) excludedApps.add(e.pkg);
                    else excludedApps.remove(e.pkg);
                    Prefs.setExcludedApps(this, excludedApps);
                } else {
                    if (checked) armedApps.add(e.pkg);
                    else armedApps.remove(e.pkg);
                    Prefs.setArmedApps(this, armedApps);
                }
                notifyServiceConfig();
                refreshUi();
            });
            row.setOnClickListener(v -> cb.setChecked(!cb.isChecked()));

            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(cb);
            appListContainer.addView(row);
            shown++;
        }
    }

    private void notifyServiceConfig() {
        LtpoAccessibilityService svc = LtpoAccessibilityService.getInstance();
        if (svc != null) svc.onConfigChanged();
    }

    // --- UI Helpers ---

    private LinearLayout cardLayout() {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(dp(16), dp(14), dp(16), dp(14));
        ll.setBackground(pillDrawable(BG_CARD, STROKE_SUBTLE, 18));
        return ll;
    }

    private TextView sectionLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(TEXT_SECONDARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setLetterSpacing(0.08f);
        tv.setPadding(0, 0, 0, dp(8));
        return tv;
    }

    private LinearLayout chipRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        return row;
    }

    private void addChoiceChip(LinearLayout row, List<Button> group, String text, int tag, Runnable onClick) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTag(tag);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        b.setMinHeight(0);
        b.setMinimumHeight(dp(36));
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        b.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (!group.isEmpty()) lp.setMarginStart(dp(6));
        row.addView(b, lp);
        group.add(b);
    }

    private void styleChoiceChip(Button b, boolean selected) {
        b.setTextColor(selected ? TEXT_PRIMARY : TEXT_SECONDARY);
        b.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        b.setBackground(pillDrawable(selected ? 0x33E5002B : BG_CHIP,
                selected ? ACCENT_RED : STROKE_SUBTLE, 12));
    }

    private View toggleRow(String title, String subtitle, boolean initial, java.util.function.Consumer<Boolean> onChange) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(TEXT_PRIMARY);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        col.addView(t);

        TextView s = new TextView(this);
        s.setText(subtitle);
        s.setTextColor(TEXT_SECONDARY);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        col.addView(s);

        Switch sw = new Switch(this);
        sw.setChecked(initial);
        sw.setOnCheckedChangeListener((btn, checked) -> onChange.accept(checked));
        row.setOnClickListener(v -> sw.setChecked(!sw.isChecked()));

        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(sw);
        return row;
    }

    private Button actionButton(String text, int bgColor) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(TEXT_PRIMARY);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setMinHeight(0);
        b.setMinimumHeight(dp(40));
        b.setBackground(pillDrawable(bgColor, STROKE_SUBTLE, 12));
        return b;
    }

    private GradientDrawable pillDrawable(int fill, int stroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(0x16FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(4);
        v.setLayoutParams(lp);
        return v;
    }

    private View spacer(int heightDp) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp)));
        return v;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
