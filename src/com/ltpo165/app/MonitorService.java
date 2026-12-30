package com.ltpo165.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.ltpo165.app.MonitorStats.*;

/** Independent of the display engine so the same observer runs during stock periods. */
public final class MonitorService extends Service {
    private static final String OPT_IN = "monitor_enabled";
    private static final String STOP = "com.ltpo165.app.STOP_MONITOR";
    private static final String CHANNEL = "ltpo_monitor";
    private static final int ID = 166;
    private static volatile MonitorService live;
    private static final CopyOnWriteArraySet<Runnable> listeners = new CopyOnWriteArraySet<>();
    private static volatile Runnable legacyListener;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final MonitorStats stats = new MonitorStats();
    private final Runnable checkpoint = () -> sample(null);
    private final AtomicBoolean boundaryPending = new AtomicBoolean();
    private final Runnable boundarySample = () -> {
        boundaryPending.set(false);
        if (live == this) sample(null);
    };
    private volatile Reading last;
    private boolean registered;
    private PowerManager powerManager;
    private BatteryManager batteryManager;
    private BrightnessScale brightnessScale;
    private long appVersion;
    private int surface = EVERYDAY;

    /** Start a controlled surface interval only while recording a known, unplugged mode. */
    static Reading beginSurface(int kind) {
        MonitorService s = live;
        if (s == null) return null;
        if (kind != WARMUP && s.surface != WARMUP) return null;
        s.surface = kind;
        s.sample(null);
        Reading current = s.last;
        if (current == null || !current.unplugged || !current.interactive || current.charge <= 0
                || current.mode == UNKNOWN) {
            s.surface = EVERYDAY;
            s.last = null;
            s.sample(null);
            return null;
        }
        return current;
    }

    static void endSurface(Reading session, int renderHz, int modeHz, TrialSave trial) {
        MonitorService s = live;
        if (s == null || session == null || s.surface == EVERYDAY) {
            if (trial != null) trial.complete(false);
            return;
        }
        boolean ok = trial != null && s.last == session && session.surface > 0;
        if (ok) {
            session.renderHz = renderHz;
            session.modeHz = modeHz;
        }
        s.surface = EVERYDAY;
        s.sample(null, ok ? trial : null);
        if (!ok && trial != null) trial.complete(false);
    }

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (live == MonitorService.this) sample(intent.getAction());
        }
    };

    static boolean wanted(Context c) { return Prefs.sp(c).getBoolean(OPT_IN, false); }
    static boolean recording() { return live != null; }
    static boolean pluggedIn() {
        MonitorService s = live;
        Reading current = s == null ? null : s.last;
        return current != null && !current.unplugged;
    }

    static void addListener(Runnable ui) {
        if (ui != null) listeners.add(ui);
    }

    static void removeListener(Runnable ui) {
        if (ui != null) listeners.remove(ui);
    }

    static void listen(Runnable ui) {
        Runnable prev = legacyListener;
        if (prev != null) listeners.remove(prev);
        legacyListener = ui;
        if (ui != null) listeners.add(ui);
    }

    private static void notifyUi() {
        for (Runnable ui : listeners) ui.run();
    }

    static void enable(Context c) {
        Prefs.sp(c).edit().putBoolean(OPT_IN, true).apply();
        if (!restore(c)) {
            Prefs.sp(c).edit().putBoolean(OPT_IN, false).apply();
            Toast.makeText(c, "Android blocked monitoring. Try again with LTPO open.", Toast.LENGTH_LONG).show();
        }
    }

    static boolean restore(Context c) {
        if (!wanted(c) || recording()) return true;
        try {
            c.startForegroundService(new Intent(c, MonitorService.class));
            return true;
        } catch (RuntimeException e) {
            Log.w("LTPO165", "Monitor startup blocked", e);
            return false;
        }
    }

    static void disable(Context c) {
        Prefs.sp(c).edit().putBoolean(OPT_IN, false).apply();
        MonitorService s = live;
        if (s != null) s.finishRecording();
        else notifyUi();
        c.stopService(new Intent(c, MonitorService.class));
    }

    static void storageFailure() {
        MonitorService s = live;
        if (s == null) return;
        s.last = null;
        disable(s);
        Toast.makeText(s, "Recording stopped. Check available storage.", Toast.LENGTH_LONG).show();
    }

    // Called from the engine worker only on transitions. No IPC or disk I/O here.
    static void vote(boolean holding, boolean falseWake) {
        MonitorService s = live;
        if (s == null) return;
        if (holding) s.stats.hold(SystemClock.elapsedRealtime());
        else s.stats.release(SystemClock.elapsedRealtime(), falseWake);
    }

    static void voteError() {
        MonitorService s = live;
        if (s != null) s.stats.failure();
    }

    static void frame(long duration, long deadline, int dropped) {
        MonitorService s = live;
        if (s != null) s.stats.frame(duration, deadline, dropped);
    }

    static void boundary() {
        MonitorService s = live;
        if (s != null && s.boundaryPending.compareAndSet(false, true)) {
            s.main.post(s.boundarySample);
        }
    }

    static int mode(Context c) {
        LtpoEngineService engine = LtpoEngineService.getInstance();
        if (LtpoEngineService.isReleasePending()) return UNKNOWN;
        if (!Prefs.isEnabled(c)) return engine == null ? STOCK : UNKNOWN;
        return engine == null ? UNKNOWN : Prefs.rateIdToHz(Prefs.getPeakRateId(c));
    }

    static String status(Context c) {
        MonitorService s = live;
        if (s == null) return wanted(c) ? "Paused" : "Off";
        Reading current = s.last;
        if (current == null) return "Reading unavailable";
        if (current.mode == UNKNOWN) return "Waiting for controller";
        if (!current.unplugged) return "Plugged in";
        if (current.charge <= 0) return "Counter unavailable";
        return current.mode == STOCK ? "Stock" : current.mode + " Hz";
    }

    private PowerManager power() {
        if (powerManager == null) powerManager = getSystemService(PowerManager.class);
        return powerManager;
    }

    private BatteryManager battery() {
        if (batteryManager == null) batteryManager = getSystemService(BatteryManager.class);
        return batteryManager;
    }

    private static int nightMode(Configuration config) {
        int night = config.uiMode & Configuration.UI_MODE_NIGHT_MASK;
        if (night == Configuration.UI_MODE_NIGHT_YES) return 1;
        if (night == Configuration.UI_MODE_NIGHT_NO) return 0;
        return -1;
    }

    private Notification notification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Battery monitor",
                NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        nm.createNotificationChannel(channel);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open = PendingIntent.getActivity(this, ID,
                new Intent(this, MonitorActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP), flags);
        PendingIntent stop = PendingIntent.getService(this, ID,
                new Intent(this, MonitorService.class).setAction(STOP), flags);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_monitor).setContentTitle("LTPO battery monitor")
                .setContentText("Comparing stock and dynamic refresh while unplugged")
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, "Stop recording", stop).build())
                .build();
    }

    private void promoteForeground() {
        Notification n = notification();
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(ID, n);
    }

    private void satisfyForegroundContractBeforeStop() {
        if (live != this) {
            try {
                promoteForeground();
                stopForeground(STOP_FOREGROUND_REMOVE);
            } catch (RuntimeException e) {
                Log.w("LTPO165", "Monitor early stop foreground sync failed", e);
            }
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            satisfyForegroundContractBeforeStop();
            disable(this);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!wanted(this)) {
            satisfyForegroundContractBeforeStop();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (live == this) return START_STICKY;
        try {
            promoteForeground();
            power();
            battery();
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_POWER_CONNECTED);
            f.addAction(Intent.ACTION_POWER_DISCONNECTED);
            f.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, f, RECEIVER_NOT_EXPORTED);
            else registerReceiver(receiver, f);
            registered = true;
            brightnessScale = BrightnessScale.forDevice(getResources());
            try {
                appVersion = getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode();
            } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException ignored) {}
            LtpoEngineService engine = LtpoEngineService.getInstance();
            if (engine != null && engine.isHolding()) stats.hold(SystemClock.elapsedRealtime());
            live = this;
            engine = LtpoEngineService.getInstance();
            if (engine == null || !engine.isHolding()) stats.release(SystemClock.elapsedRealtime(), false);
            sample(null);
            return START_STICKY;
        } catch (RuntimeException e) {
            Log.w("LTPO165", "Monitor unavailable", e);
            cleanupWithoutOptOut();
            stopSelf();
            notifyUi();
            return START_NOT_STICKY;
        }
    }

    private Reading read(String action) {
        Reading r = new Reading();
        long epoch = LtpoEngineService.releaseEpoch();
        PowerManager power = power();
        BatteryManager battery = battery();
        if (power == null || battery == null) {
            throw new IllegalStateException("System services unavailable");
        }
        Intent info = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        r.charge = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
        r.unplugged = Intent.ACTION_POWER_DISCONNECTED.equals(action)
                || (info != null && info.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) == 0
                && info.getIntExtra(BatteryManager.EXTRA_STATUS, -1) != BatteryManager.BATTERY_STATUS_CHARGING
                && !Intent.ACTION_POWER_CONNECTED.equals(action));
        int level = -1;
        if (info != null) {
            int rawLevel = info.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = info.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            if (rawLevel >= 0 && scale > 0) level = Math.round(rawLevel * 100f / scale);
        }
        r.level = level >= 0 ? level : battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        r.temperature = info == null ? Integer.MIN_VALUE :
                info.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
        r.interactive = power.isInteractive();
        r.saver = power.isPowerSaveMode();
        try { r.thermal = power.getCurrentThermalStatus(); }
        catch (RuntimeException e) { r.thermal = -1; }
        try { r.brightness = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, -1); }
        catch (RuntimeException e) { r.brightness = -1; }
        r.brightnessMax = brightnessScale.observe(r.brightness);
        r.dim = BrightnessScale.dim(r.brightness, r.brightnessMax, Prefs.getLowBrightThreshold(this));
        try {
            r.autoBrightness = Settings.System.getInt(getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE, -1);
        } catch (RuntimeException ignored) {}
        r.night = nightMode(getResources().getConfiguration());
        r.appVersion = appVersion;
        r.allApps = Prefs.isAllApps(this);
        r.holdGames = Prefs.isNeverParkGames(this);
        r.skipCamera = Prefs.isSkipCamera(this);
        r.guard = Prefs.isLowBrightGuard(this);
        r.indicator = Prefs.isShowPill(this);
        r.surface = surface;
        r.mode = mode(this);
        // Master-off closes the preceding dynamic period before the worker releases the vote.
        // No stock period can start until shutdown is confirmed.
        r.stopping = !Prefs.isEnabled(this) && LtpoEngineService.getInstance() != null;
        r.idleMs = r.mode > 0 ? (int) Prefs.getIdleTimeoutMs(this) : 0;
        r.precision = r.mode > 0 && PowerActivityProbe.isWorking(this);
        r.dumps = PowerActivityProbe.getTotalDumpCalls();
        r.wall = System.currentTimeMillis();
        r.elapsed = SystemClock.elapsedRealtime();
        r.cpu = Process.getElapsedCpuTime();
        r.releaseEpoch = LtpoEngineService.releaseEpoch();
        if (r.releaseEpoch != epoch || (epoch & 1L) != 0) r.mode = UNKNOWN;
        return r;
    }

    // Closed intervals never span a process restart, pause, clear, or charging session.
    private void sample(String action) {
        sample(action, null);
    }

    private void sample(String action, TrialSave trial) {
        main.removeCallbacks(checkpoint);
        try {
            Reading next = read(action);
            Totals t = stats.close(next.elapsed);
            Reading prev = last;
            if (prev != null && !Intent.ACTION_POWER_DISCONNECTED.equals(action)) {
                // Only a deliberate endSurface can close a test. Any other boundary
                // invalidates the trial, even if it arrives close to the deadline.
                if (prev.surface == EVERYDAY || trial != null)
                    MonitorStore.get(this).write(prev, next, t, trial);
            }
            last = next;
            if (next.interactive && next.unplugged) main.postDelayed(checkpoint, CHECKPOINT);
        } catch (RuntimeException e) {
            last = null;
            surface = EVERYDAY;
            stats.close(SystemClock.elapsedRealtime());
            Log.w("LTPO165", "Missing battery boundary", e);
            if (trial != null) trial.complete(false);
            try {
                PowerManager power = power();
                if (power != null && power.isInteractive()) main.postDelayed(checkpoint, CHECKPOINT);
            } catch (RuntimeException ignored) {}
        }
        notifyUi();
    }

    private void unregisterReceiverSafely() {
        if (!registered) return;
        registered = false;
        try {
            unregisterReceiver(receiver);
        } catch (IllegalArgumentException ignored) {}
    }

    private void cleanupWithoutOptOut() {
        main.removeCallbacks(checkpoint);
        main.removeCallbacks(boundarySample);
        boundaryPending.set(false);
        if (live == this) live = null;
        last = null;
        surface = EVERYDAY;
        unregisterReceiverSafely();
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (RuntimeException ignored) {}
    }

    private void finishRecording() {
        if (live != this) return;
        main.removeCallbacks(boundarySample);
        boundaryPending.set(false);
        sample(null);
        main.removeCallbacks(checkpoint);
        live = null;
        last = null;
        surface = EVERYDAY;
        unregisterReceiverSafely();
        stopForeground(STOP_FOREGROUND_REMOVE);
        notifyUi();
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        Reading current = last;
        if (live == this && current != null && current.interactive) {
            if (nightMode(config) != current.night) sample(null);
        }
    }

    @Override public void onDestroy() {
        finishRecording();
        main.removeCallbacks(checkpoint);
        main.removeCallbacks(boundarySample);
        boundaryPending.set(false);
        unregisterReceiverSafely();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
