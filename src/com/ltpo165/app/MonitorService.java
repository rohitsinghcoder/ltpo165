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

import static com.ltpo165.app.MonitorStats.*;

/** Independent of the display engine so the same observer runs during stock periods. */
public final class MonitorService extends Service {
    private static final String OPT_IN = "monitor_enabled";
    private static final String STOP = "com.ltpo165.app.STOP_MONITOR";
    private static final String CHANNEL = "ltpo_monitor";
    private static final int ID = 166;
    private static volatile MonitorService live;
    private static Runnable listener;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final MonitorStats stats = new MonitorStats();
    private final Runnable checkpoint = () -> sample(null);
    private Reading last;
    private boolean registered;
    private int brightnessMax = 4095;
    private long appVersion;
    private int surface = EVERYDAY;

    /** Start a controlled surface interval only while recording a known, unplugged mode. */
    static Reading beginSurface(int kind) {
        MonitorService s = live;
        if (s == null) return null;
        if (kind != WARMUP && s.surface != WARMUP) return null;
        s.surface = kind;
        s.sample(null);
        if (s.last == null || !s.last.unplugged || !s.last.interactive || s.last.charge <= 0
                || s.last.mode == UNKNOWN) {
            s.surface = EVERYDAY;
            s.last = null;
            s.sample(null);
            return null;
        }
        return s.last;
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
    static boolean pluggedIn() { return live != null && live.last != null && !live.last.unplugged; }
    static void listen(Runnable ui) { listener = ui; }
    private static void notifyUi() { if (listener != null) listener.run(); }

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
        if (live != null) live.finishRecording();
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
        if (live != null) live.sample(null);
    }

    static int mode(Context c) {
        LtpoEngineService engine = LtpoEngineService.getInstance();
        if (LtpoEngineService.isReleasePending()) return UNKNOWN;
        if (!Prefs.isEnabled(c)) return engine == null ? STOCK : UNKNOWN;
        return engine == null ? UNKNOWN : Prefs.rateIdToHz(Prefs.getPeakRateId(c));
    }

    static String status(Context c) {
        if (!recording()) return wanted(c) ? "Paused" : "Off";
        if (live.last == null) return "Reading unavailable";
        if (live.last.mode == UNKNOWN) return "Waiting for controller";
        if (!live.last.unplugged) return "Plugged in";
        if (live.last.charge <= 0) return "Counter unavailable";
        return live.last.mode == STOCK ? "Stock" : live.last.mode + " Hz";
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

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            disable(this);
            return START_NOT_STICKY;
        }
        if (!wanted(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (live == this) return START_STICKY;
        try {
            Notification n = notification();
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(ID, n);
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_POWER_CONNECTED);
            f.addAction(Intent.ACTION_POWER_DISCONNECTED);
            f.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, f, RECEIVER_NOT_EXPORTED);
            else registerReceiver(receiver, f);
            registered = true;
            try {
                appVersion = getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode();
                int id = getResources().getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android");
                if (id != 0 && getResources().getInteger(id) > 0) brightnessMax = getResources().getInteger(id);
            } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException ignored) {}
            live = this;
            LtpoEngineService engine = LtpoEngineService.getInstance();
            if (engine != null && engine.isHolding()) stats.hold(SystemClock.elapsedRealtime());
            sample(null);
            return START_STICKY;
        } catch (RuntimeException e) {
            Log.w("LTPO165", "Monitor unavailable", e);
            disable(this);
            notifyUi();
            return START_NOT_STICKY;
        }
    }

    private Reading read(String action) {
        Reading r = new Reading();
        long epoch = LtpoEngineService.releaseEpoch();
        PowerManager power = getSystemService(PowerManager.class);
        BatteryManager battery = getSystemService(BatteryManager.class);
        Intent info = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        r.charge = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
        r.unplugged = Intent.ACTION_POWER_DISCONNECTED.equals(action)
                || (info != null && info.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) == 0
                && !Intent.ACTION_POWER_CONNECTED.equals(action));
        r.level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        r.temperature = info == null ? Integer.MIN_VALUE :
                info.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
        r.interactive = power.isInteractive();
        r.saver = power.isPowerSaveMode();
        try { r.thermal = power.getCurrentThermalStatus(); }
        catch (RuntimeException e) { r.thermal = -1; }
        try { r.brightness = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, -1); }
        catch (RuntimeException e) { r.brightness = -1; }
        if (r.brightness > brightnessMax) brightnessMax = r.brightness <= 4095 ? 4095 :
                r.brightness <= 8191 ? 8191 : r.brightness;
        r.brightnessMax = brightnessMax;
        if (r.brightness >= 0) r.dim = r.brightness < Math.round(brightnessMax *
                (Prefs.getLowBrightThreshold(this) / 255f)) ? 1 : 0;
        try {
            r.autoBrightness = Settings.System.getInt(getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE, -1);
        } catch (RuntimeException ignored) {}
        int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        if (night == Configuration.UI_MODE_NIGHT_YES) r.night = 1;
        if (night == Configuration.UI_MODE_NIGHT_NO) r.night = 0;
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
            if (last != null && !Intent.ACTION_POWER_DISCONNECTED.equals(action)) {
                // Only a deliberate endSurface can close a test. Any other boundary
                // invalidates the trial, even if it arrives close to the deadline.
                if (last.surface == EVERYDAY || trial != null)
                    MonitorStore.get(this).write(last, next, t, trial);
            }
            last = next;
            if (next.interactive && next.unplugged) main.postDelayed(checkpoint, CHECKPOINT);
        } catch (RuntimeException e) {
            last = null;
            Log.w("LTPO165", "Missing battery boundary", e);
            if (trial != null) trial.complete(false);
            if (getSystemService(PowerManager.class).isInteractive()) main.postDelayed(checkpoint, CHECKPOINT);
        }
        notifyUi();
    }

    private void finishRecording() {
        if (live != this) return;
        sample(null);
        main.removeCallbacks(checkpoint);
        live = null;
        last = null;
        if (registered) {
            unregisterReceiver(receiver);
            registered = false;
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        notifyUi();
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        if (live == this && last != null && last.interactive) {
            int night = config.uiMode & Configuration.UI_MODE_NIGHT_MASK;
            if ((night == Configuration.UI_MODE_NIGHT_YES ? 1 : 0) != last.night) sample(null);
        }
    }

    @Override public void onDestroy() {
        finishRecording();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
