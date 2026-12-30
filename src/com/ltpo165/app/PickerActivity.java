package com.ltpo165.app;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class PickerActivity extends Ui {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final List<Entry> apps = new ArrayList<>(), visible = new ArrayList<>();
    private final LruCache<String, Drawable> icons = new LruCache<>(48);
    private final Adapter adapter = new Adapter();
    private AlertDialog clearDialog;
    private Set<String> chosen;
    private boolean exclusions, onlyChosen, loaded;
    private volatile boolean tornDown;
    private TextView filter, empty, all, clear;
    private EditText search;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        exclusions = Prefs.isAllApps(this);
        chosen = exclusions ? Prefs.getExcludedApps(this) : Prefs.getArmedApps(this);
        page(exclusions ? "Excluded apps" : "Selected apps");
        search = new EditText(this);
        search.setBackground(surface(palette.panel, 16));
        search.setTextSize(16);
        search.setSingleLine(true);
        search.setHint("Search apps or packages");
        if (saved != null) {
            onlyChosen = saved.getBoolean("onlyChosen");
            search.setText(saved.getString("query", ""));
        }
        search.setHintTextColor(palette.secondary);
        search.setTextColor(palette.ink);
        search.setPadding(dp(16), dp(14), dp(16), dp(14));
        search.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0);
        search.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(palette.icon));
        search.setCompoundDrawablePadding(dp(10));
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable s) { refresh(); }
        });
        root.setFocusableInTouchMode(true);
        root.requestFocus();
        root.addView(search, full());
        LinearLayout tools = row();
        filter = tool("", v -> { onlyChosen = !onlyChosen; refresh(); });
        tools.addView(filter, weight());
        all = tool("Select all", v -> {
            for (Entry entry : visible) chosen.add(entry.info.packageName);
            save();
        });
        tools.addView(all, weight());
        clear = tool("Clear all", v -> {
            if (clearDialog != null) clearDialog.dismiss();
            clearDialog = new AlertDialog.Builder(this)
                    .setTitle(exclusions ? "Clear all exclusions?" : "Clear all selections?")
                    .setNegativeButton("Cancel", null).setPositiveButton("Clear all", (d, i) -> {
                        chosen.clear();
                        save();
                    }).show();
        });
        tools.addView(clear, weight());
        root.addView(tools, full());
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, view, index, id) -> {
            String pkg = visible.get(index).info.packageName;
            if (!chosen.remove(pkg)) chosen.add(pkg);
            save();
        });
        empty = label("Loading apps…", 16, palette.secondary, false);
        empty.setGravity(Gravity.CENTER);
        root.addView(empty, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        root.addView(list, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        list.setEmptyView(empty);
        refresh();
        worker.execute(this::load);
    }

    private TextView tool(String title, View.OnClickListener click) {
        TextView button = label(title, 14, palette.accent, true);
        button.setPadding(dp(2), dp(10), dp(2), dp(10));
        button.setMinimumHeight(dp(52));
        button.setGravity(Gravity.CENTER);
        action(button, 0, 18, click);
        return button;
    }

    private void save() {
        if (exclusions) Prefs.setExcludedApps(this, chosen);
        else Prefs.setArmedApps(this, chosen);
        Controller.changed(this);
        refresh();
    }

    private void refresh() {
        String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        visible.clear();
        for (Entry app : apps) {
            if (onlyChosen && !chosen.contains(app.info.packageName)) continue;
            if (app.key.contains(query)) visible.add(app);
        }
        filter.setText(onlyChosen ? "Show all" : (exclusions ? "Excluded" : "Selected") + " (" + chosen.size() + ")");
        filter.setSelected(onlyChosen);
        clear.setVisibility(chosen.isEmpty() ? View.GONE : View.VISIBLE);
        all.setVisibility(exclusions || onlyChosen || visible.isEmpty() || !query.isEmpty() ? View.GONE : View.VISIBLE);
        if (loaded) empty.setText(!query.isEmpty() ? "No matching apps"
                : onlyChosen ? "No apps checked" : "No apps available");
        adapter.notifyDataSetChanged();
    }

    private static class Entry {
        final ApplicationInfo info;
        final String label, key;
        Entry(ApplicationInfo app, PackageManager pm) {
            info = app;
            label = app.loadLabel(pm).toString();
            key = (label + " " + app.packageName).toLowerCase(Locale.ROOT);
        }
    }

    private void load() {
        if (tornDown || Thread.currentThread().isInterrupted()) return;
        PackageManager pm = getApplicationContext().getPackageManager();
        List<Entry> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        for (ResolveInfo r : pm.queryIntentActivities(launcher, 0)) {
            if (tornDown || Thread.currentThread().isInterrupted()) return;
            ApplicationInfo app = r.activityInfo.applicationInfo;
            if (!seen.add(app.packageName)) continue;
            // The controller always allows its own test screen in selected-only mode.
            if (!exclusions && getPackageName().equals(app.packageName)) continue;
            if (!exclusions && (Prefs.isPaymentPackage(app.packageName) ||
                    (Prefs.isSkipCamera(getApplicationContext()) && Prefs.isCameraPackage(app.packageName)))) continue;
            result.add(new Entry(app, pm));
        }
        if (tornDown || Thread.currentThread().isInterrupted()) return;
        result.sort(Comparator.comparing(a -> a.key));
        runOnUiThread(() -> {
            if (tornDown || isDestroyed() || isFinishing()) return;
            apps.addAll(result);
            loaded = true;
            refresh();
        });
    }

    class Holder {
        final LinearLayout box = row();
        final ImageView image = new ImageView(PickerActivity.this);
        final TextView title = label("", 16, palette.ink, true), pkg = label("", 12, palette.secondary, false);
        final CheckBox check = new CheckBox(PickerActivity.this);
        volatile String boundPackage;
        Holder() {
            box.setPadding(dp(8), dp(11), dp(4), dp(11));
            box.addView(image, dp(40), dp(40));
            LinearLayout col = column();
            col.setPadding(dp(14), 0, dp(8), 0);
            for (TextView text : new TextView[]{title, pkg}) {
                text.setSingleLine();
                text.setEllipsize(TextUtils.TruncateAt.END);
                col.addView(text);
            }
            box.addView(col, weight());
            check.setFocusable(false);
            check.setClickable(false);
            box.addView(check);
            box.setTag(this);
        }

        void bind(Entry entry) {
            String key = entry.info.packageName;
            title.setText(entry.label);
            pkg.setText(key);
            check.setChecked(chosen.contains(key));
            if (key.equals(boundPackage)) return;
            boundPackage = key;
            Drawable cached = icons.get(key);
            image.setImageDrawable(cached);
            if (cached != null || tornDown || worker.isShutdown()) return;
            try {
                worker.execute(() -> {
                    if (tornDown || Thread.currentThread().isInterrupted() || !key.equals(boundPackage)) return;
                    Drawable icon = icons.get(key);
                    if (icon == null) {
                        try {
                            icon = entry.info.loadIcon(getApplicationContext().getPackageManager());
                        } catch (Throwable ignored) {}
                        if (icon == null || tornDown || Thread.currentThread().isInterrupted()) return;
                        icons.put(key, icon);
                    }
                    final Drawable loadedIcon = icon;
                    runOnUiThread(() -> {
                        if (!tornDown && !isDestroyed() && !isFinishing() && key.equals(boundPackage)) {
                            image.setImageDrawable(loadedIcon);
                        }
                    });
                });
            } catch (java.util.concurrent.RejectedExecutionException ignored) {}
        }
    }

    private class Adapter extends BaseAdapter {
        public int getCount() { return visible.size(); }
        public Entry getItem(int pos) { return visible.get(pos); }
        public long getItemId(int pos) { return pos; }
        public View getView(int pos, View view, ViewGroup parent) {
            Holder holder = view == null ? new Holder() : (Holder) view.getTag();
            holder.bind(getItem(pos));
            return holder.box;
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("onlyChosen", onlyChosen);
        state.putString("query", search.getText().toString());
        super.onSaveInstanceState(state);
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            icons.evictAll();
        }
    }

    @Override protected void onDestroy() {
        tornDown = true;
        if (clearDialog != null) {
            clearDialog.dismiss();
            clearDialog = null;
        }
        worker.shutdownNow();
        icons.evictAll();
        apps.clear();
        visible.clear();
        super.onDestroy();
    }
}
