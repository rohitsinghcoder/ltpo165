package com.ltpo165.app;

import android.app.AppOpsManager;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.service.quicksettings.TileService;
import android.util.Log;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.TextView;

import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * ColorOS dynamic refresh controller. A single handler serializes display requests,
 * input estimates and foreground checks. Vendor votes do not measure panel refresh.
 * App-specific rules are best effort and require Usage Access.
 */
public class LtpoEngineService extends Service {
    private static final String TAG = "LTPO165";
    private static final boolean DEBUG_LOG = false;
    private static final String CHANNEL_ID = "ltpo165_engine";
    private static final int NOTIF_ID = 165;
    public static final String ACTION_REFRESH = "com.ltpo165.app.ACTION_REFRESH";
    public static final String ACTION_TOGGLE = "com.ltpo165.app.ACTION_TOGGLE";

    private static final float TOUCH_IDLE_MAX_HZ = 65f;
    private static final float TOUCH_WAKE_MIN_HZ = 85f;
    private static final float GPU_FLING_COAST_THRESHOLD = 0.08f;
    private static final float GPU_EXTEND_THRESHOLD = 0.08f;
    private static final float GPU_WAKE_LOW_THRESHOLD = 0.03f;
    private static final float GPU_PARKED_TRIGGER_THRESHOLD = 0.03f;
    private static final long INPUT_THROTTLE_SLACK_MS = 150L;
    private static final long MAX_FLING_COAST_MS = 2_000L;
    private static final long FLING_COAST_STEP_MS = 350L;
    private static final long APP_SWITCH_CAP_MS = 1_200L;
    private static final long MAX_GPU_EXTEND_MS = 12_000L;
    private static final long SPECULATIVE_VERIFY_DELAY_MS = 65L;
    private static final long FALSE_WAKE_COOLDOWN_MS = 1_200L;
    private static final long BRIGHTNESS_DEBOUNCE_MS = 200L;
    private static final long HOLD_FAIL_COOLDOWN_MS = 1_500L;

    // Ultra-responsive polling fallback (primary wake is push-driven via DisplayManager EVENT_TYPE_DISPLAY_REFRESH_RATE)
    private static final long POLL_VRR_BURST_MS = 40L;     // 0..5s static (~20 ms avg fallback)
    private static final long POLL_VRR_MED_MS = 70L;       // 5..30s static (~35 ms avg)
    private static final long POLL_VRR_SLOW_MS = 110L;     // 30..120s static (~55 ms avg)
    private static final long POLL_VRR_DEEP_MS = 160L;     // >120s static (~80 ms avg)
    private static final long POLL_PARKED120_0_MS = 40L;   // 0..3.5s post-release 120 Hz (instant re-touch!)
    private static final long POLL_PARKED120_1_MS = 90L;   // 3.5..20s
    private static final long POLL_PARKED120_2_MS = 160L;  // 20..60s
    private static final long POLL_PARKED120_3_MS = 260L;  // >60s
    private static final long POLL_GAME_MS = 2_500L;
    private static final long POLL_VIDEO_MS = 2_000L;
    private static final long POLL_PILL_WATCH_MS = 250L;

    // UsageStats polling TTLs
    private static final long USAGE_TTL_LAUNCH_MS = 150L;  // Fast banking/app-launch catch
    private static final long USAGE_TTL_ACTIVE_MS = 500L;
    private static final long USAGE_TTL_STATIC_MS = 8_000L;
    private static final long APP_OPS_CACHE_TTL_MS = 60_000L;
    private static final int MAX_RELEASE_RETRIES = 5;
    private static final int RING_SIZE = 16;

    public enum State {
        OFF,
        BOOSTED,
        PARKED_LTPO,
        GAME_HOLD,
        SKIPPED_APP,
        DIM_GUARD,
        THERMAL_GUARD
    }

    public interface StateListener {
        void onStateChanged();
    }

    /** Immutable configuration snapshot swapped atomically on onConfigChanged(). */
    private static final class Config {
        final boolean enabled;
        final boolean allApps;
        final int peakRateId;
        final long idleMs;
        final boolean showPill;
        final boolean neverParkGames;
        final boolean skipCamera;
        final boolean lowBrightGuard;
        final int lowBrightThreshold;
        final Set<String> armedApps;
        final Set<String> excludedApps;

        Config(Context ctx) {
            enabled = Prefs.isEnabled(ctx);
            allApps = Prefs.isAllApps(ctx);
            peakRateId = Prefs.getPeakRateId(ctx);
            idleMs = Prefs.getIdleTimeoutMs(ctx);
            showPill = Prefs.isShowPill(ctx);
            neverParkGames = Prefs.isNeverParkGames(ctx);
            skipCamera = Prefs.isSkipCamera(ctx);
            lowBrightGuard = Prefs.isLowBrightGuard(ctx);
            lowBrightThreshold = Prefs.getLowBrightThreshold(ctx);
            armedApps = Collections.unmodifiableSet(Prefs.getArmedApps(ctx));
            excludedApps = Collections.unmodifiableSet(Prefs.getExcludedApps(ctx));
        }
    }

    private static volatile LtpoEngineService sInstance;
    private static final CopyOnWriteArraySet<StateListener> sListeners = new CopyOnWriteArraySet<>();

    public static LtpoEngineService getInstance() { return sInstance; }

    public static void addStateListener(StateListener l) {
        if (l != null) sListeners.add(l);
    }

    public static void removeStateListener(StateListener l) {
        if (l != null) sListeners.remove(l);
    }

    public static void setStateListener(StateListener l) {
        sListeners.clear();
        if (l != null) sListeners.add(l);
    }

    public static boolean start(Context ctx) {
        Intent i = new Intent(ctx.getApplicationContext(), LtpoEngineService.class);
        i.setAction(ACTION_REFRESH);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.getApplicationContext().startForegroundService(i);
            } else {
                ctx.getApplicationContext().startService(i);
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "startForegroundService failed: " + t.getMessage());
            return false;
        }
    }

    public static void stop(Context ctx) {
        try {
            ctx.getApplicationContext().stopService(new Intent(ctx.getApplicationContext(), LtpoEngineService.class));
        } catch (Throwable ignored) {}
    }

    public static boolean hasUsageAccess(Context ctx) {
        try {
            AppOpsManager appOps = (AppOpsManager) ctx.getSystemService(Context.APP_OPS_SERVICE);
            return checkUsageAccess(appOps, ctx.getPackageName());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean checkUsageAccess(AppOpsManager appOps, String pkgName) {
        if (appOps == null) return false;
        try {
            int mode = Build.VERSION.SDK_INT >= 29
                    ? appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), pkgName)
                    : appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), pkgName);
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static final DisplayOwner display = new DisplayOwner(OplusRateBridge.forToken(new Binder()));
    private static final Object rateLock = display.rateLock;
    private final Object session = new Object();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private HandlerThread engineThread;
    private Handler engineHandler;

    private WindowManager wm;
    private UsageStatsManager usageStats;
    private AppOpsManager appOpsManager;
    private KeyguardManager keyguardManager;
    private PowerManager powerManager;
    private AudioManager audioManager;
    private DisplayManager displayManager;
    private volatile TextView statusPillView;
    private boolean displayListenerRegistered = false;
    private volatile long displayRefreshEvents = 0L;

    private final Map<String, Boolean> gameCache = new HashMap<>();
    private final Set<String> seenHighHzPkgs = new HashSet<>();
    private final ForegroundTracker foreground = new ForegroundTracker();
    private final UsageEvents.Event reuseEvent = new UsageEvents.Event();
    private final OplusVrrBridge.Snapshot vrrSnap = new OplusVrrBridge.Snapshot();

    // 16-entry transition ring buffer for zero-cost `dumpsys activity service` diagnostics
    private final String[] eventRing = new String[RING_SIZE];
    private int eventRingPos = 0;

    private volatile boolean destroyed = false;
    private boolean fgStarted = false;
    private volatile Config cfg;
    private BrightnessScale brightnessScale;
    private volatile int currentBrightness = -1;
    private volatile boolean isLandscape = false;
    private volatile boolean brightnessObserverRegistered = false;

    // Engine state (mutated on engineThread; volatile for UI reads)
    private volatile boolean isHolding = false;
    private volatile int heldRateId = 0;
    private volatile State currentState = State.OFF;
    private volatile String currentPkg = "";
    private volatile String lastTrigger = "init";
    private volatile long switchCount = 0;
    private volatile long interactionCount = 0;
    private volatile boolean screenOn = true;
    private volatile boolean powerSaveMode = false;
    private int releaseRetryCount = 0;

    // Cached per-package classification (mutated on engineThread; volatile for main/dump reads)
    private volatile boolean pkgIsPayment = false;
    private volatile boolean pkgIsEligible = true;
    private volatile boolean pkgIsGame = false;

    // Dedup notification/tile IPCs (mainThread only)
    private boolean notifStateInitialized = false;
    private boolean lastNotifEnabled = false;
    private int lastNotifPeakRateId = -1;

    // Polling & timing state (engineThread only)
    private boolean sawTouchIdle = false;
    private boolean pendingSpeculativeVerify = false;
    private long speculativeVerifyAtMs = 0L;
    private long falseWakeCooldownUntilMs = 0L;
    private long idleSinceMs = 0L;
    private long lastReleaseMs = 0L;
    private boolean sawLowGpuWhileParked = false;
    private final ParkedGpu standardGpu = new ParkedGpu();
    private long last60HzGpuMs = 0L;
    private long last60HzDumpMs = 0L;
    private long dump60HzBackoffMs = 300L;
    private long lastParked120DumpMs = 0L;
    private long parked120GpuDumpBackoffMs = 200L;
    private long lastSeenUserActivityMs = 0L;
    private long boostStartMs = 0L;
    private long boostDeadlineMs = 0L;
    private boolean launchBurstActive = false;
    private int dumpMissStreak = 0;
    private long holdFailCooldownUntilMs = 0L;
    private long skippedSinceMs = 0L;
    private long lastUsagePollMs = 0L;
    private boolean lastUsageAllowed = false;
    private long lastUsageCheckMs = -APP_OPS_CACHE_TTL_MS;
    private volatile ThermalGuard thermal;
    private PowerManager.OnThermalStatusChangedListener thermalListener;

    // Pre-allocated runnables (zero lambda allocations on hot path)
    private final Runnable updatePillRunnable = this::updatePillUi;
    private final Runnable detachPillRunnable = this::detachPillOverlay;
    private final Runnable syncPillRunnable = this::syncPillOverlay;
    private final Runnable stopIfDisabledRunnable = () -> {
        if (!destroyed && !cfg.enabled) stopSelf();
    };
    private final Runnable notifyListenersRunnable = () -> {
        if (destroyed) return;
        for (StateListener l : sListeners) {
            try { l.onStateChanged(); } catch (Throwable ignored) {}
        }
    };
    private final Runnable loopRunnable = new Runnable() {
        @Override
        public void run() {
            // A broadcast can queue a tick while the preceding one is in an IPC.
            // Coalesce duplicate callbacks before scheduling the next deadline.
            engineHandler.removeCallbacks(this);
            long nextDelay = limitPolling(engineTick());
            long scheduledDelay = GuardSchedule.nextDelay(
                    nextDelay, destroyed, screenOn, powerSaveMode, cfg.enabled);
            if (scheduledDelay > 0 && engineHandler != null) {
                engineHandler.postDelayed(this, scheduledDelay);
            }
        }
    };

    private final Runnable brightnessChangedRunnable = () -> {
        if (destroyed || !screenOn || !cfg.lowBrightGuard || !cfg.enabled) return;
        boolean wasBlocked = isBlockedByLowBrightness();
        int before = currentBrightness;
        refreshBrightnessCache();
        if (currentBrightness != before) notifyListeners();
        boolean nowBlocked = isBlockedByLowBrightness();
        if (wasBlocked != nowBlocked
                || (!nowBlocked && currentState == State.DIM_GUARD)
                || (nowBlocked && isHolding)) {
            scheduleLoop(0L);
            if (engineHandler != null) engineHandler.post(loopRunnable);
        }
    };

    private final Runnable retryReleaseRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed || !display.pending()) return;
            attemptReleaseToken();
            if (destroyed) return;
            if (display.pending() && releaseRetryCount < MAX_RELEASE_RETRIES && screenOn) {
                releaseRetryCount++;
                engineHandler.postDelayed(this, 500L * releaseRetryCount);
            } else {
                if (display.pending()) Log.w(TAG, "Display release still unconfirmed after retries");
                postUpdatePillIfVisible();
                notifyListeners();
                if (!cfg.enabled) {
                    mainHandler.post(stopIfDisabledRunnable);
                } else if (!display.pending() && screenOn && !powerSaveMode) {
                    // The retry is the wake source while the original vote is unresolved.
                    engineHandler.removeCallbacks(loopRunnable);
                    engineHandler.post(loopRunnable);
                }
            }
        }
    };

    private ContentObserver brightnessObserver;
    private final AppOpsManager.OnOpChangedListener usageListener = (op, pkg) -> {
        if (!destroyed && getPackageName().equals(pkg)) {
            refreshPermissionsNow();
        }
    };

    private final DisplayManager.DisplayListener displayRefreshListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int displayId) {}
        @Override public void onDisplayRemoved(int displayId) {}
        @Override public void onDisplayChanged(int displayId) {
            if (displayId != Display.DEFAULT_DISPLAY
                    || destroyed || !screenOn || powerSaveMode || !cfg.enabled) {
                return;
            }
            if (display.pending() || isHolding || currentState == State.SKIPPED_APP || currentState == State.DIM_GUARD
                    || currentState == State.THERMAL_GUARD) {
                return;
            }
            if (isKeyguardLocked()) return;
            long now = SystemClock.uptimeMillis();
            if ((now - lastReleaseMs) < 120L) return; // ignore our own 165->120 release echo
            displayRefreshEvents++;
            if (engineHandler != null) {
                engineHandler.removeCallbacks(loopRunnable);
                engineHandler.post(loopRunnable);
            }
        }
    };

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (destroyed || intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                screenOn = false;
                syncBrightnessObserver();
                syncThermalObserver();
                mainHandler.post(detachPillRunnable);
                if (engineHandler != null) {
                    engineHandler.removeCallbacks(loopRunnable);
                    engineHandler.removeCallbacks(brightnessChangedRunnable);
                    engineHandler.post(() -> {
                        resetIdleTracking();
                        resetForeground();
                        engineHandler.removeCallbacks(retryReleaseRunnable);
                        releaseRetryCount = 0;
                        releaseHold(cfg.enabled ? State.PARKED_LTPO : State.OFF, "screen-off");
                        if (!cfg.enabled) mainHandler.post(stopIfDisabledRunnable);
                    });
                }
            } else if (Intent.ACTION_SCREEN_ON.equals(action) || Intent.ACTION_USER_PRESENT.equals(action)) {
                screenOn = true;
                syncBrightnessObserver();
                syncThermalObserver();
                final boolean isUnlock = Intent.ACTION_USER_PRESENT.equals(action);
                if (engineHandler != null && cfg.enabled) {
                    engineHandler.removeCallbacks(loopRunnable);
                    engineHandler.post(() -> {
                        if (destroyed || !screenOn || !cfg.enabled) return;
                        recoverDisplay();
                        powerSaveMode = isDevicePowerSaveMode();
                        if (powerSaveMode) {
                            releaseHold(State.PARKED_LTPO, "battery-saver");
                            return;
                        }
                        if (!isUnlock && isKeyguardLocked()) {
                            // Zero wakeups on lockscreen; wait for ACTION_USER_PRESENT (protects FOD/AOD too).
                            resetForeground();
                            mainHandler.post(detachPillRunnable);
                            releaseHold(State.PARKED_LTPO, "keyguard");
                            return;
                        }
                        if (cfg.lowBrightGuard) refreshBrightnessCache();
                        lastUsageCheckMs = -APP_OPS_CACHE_TTL_MS;
                        evaluateForegroundAndMaybeBoost(isUnlock ? "unlock" : "screen-wake", true);
                    });
                }
            } else if (PowerManager.ACTION_POWER_SAVE_MODE_CHANGED.equals(action)) {
                boolean ps = isDevicePowerSaveMode();
                powerSaveMode = ps;
                if (ps) detachPillOverlay();
                if (engineHandler != null && cfg.enabled) {
                    engineHandler.removeCallbacks(loopRunnable);
                    engineHandler.post(() -> {
                        if (destroyed || !cfg.enabled) return;
                        if (ps) {
                            releaseHold(State.PARKED_LTPO, "battery-saver");
                        } else if (screenOn && !isKeyguardLocked()) {
                            // The screen may have woken in Battery Saver without a brightness event.
                            if (cfg.lowBrightGuard) refreshBrightnessCache();
                            evaluateForegroundAndMaybeBoost("power-save-off", false);
                        }
                    });
                }
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        display.attach(session);
        sInstance = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        usageStats = (UsageStatsManager) getSystemService(USAGE_STATS_SERVICE);
        appOpsManager = (AppOpsManager) getSystemService(APP_OPS_SERVICE);
        keyguardManager = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        powerManager = (PowerManager) getSystemService(POWER_SERVICE);
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        displayManager = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        screenOn = (powerManager == null) || powerManager.isInteractive();
        powerSaveMode = isDevicePowerSaveMode();
        isLandscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;

        // Default thread priority avoids 50-150 ms background-cgroup scheduling lag on cold touch
        engineThread = new HandlerThread("ltpo165-engine", Process.THREAD_PRIORITY_DEFAULT);
        engineThread.start();
        engineHandler = new Handler(engineThread.getLooper());

        brightnessObserver = new ContentObserver(engineHandler) {
            @Override
            public void onChange(boolean selfChange) {
                if (destroyed || !screenOn || !cfg.lowBrightGuard || engineHandler == null) return;
                engineHandler.removeCallbacks(brightnessChangedRunnable);
                engineHandler.postDelayed(brightnessChangedRunnable, BRIGHTNESS_DEBOUNCE_MS);
            }
        };

        brightnessScale = BrightnessScale.forDevice(getResources());
        cfg = new Config(this);
        syncBrightnessObserver();
        if (cfg.lowBrightGuard) refreshBrightnessCache();

        fgStarted = startAsForeground();
        if (!fgStarted) {
            Prefs.setEnabled(this, false);
            stopSelf();
            return;
        }

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        filter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(screenReceiver, filter);
        }
        registerDisplayRefreshListener();
        try {
            appOpsManager.startWatchingMode(AppOpsManager.OPSTR_GET_USAGE_STATS, getPackageName(), usageListener);
        } catch (RuntimeException ignored) { /* periodic permission check remains active */ }

        if (DEBUG_LOG) {
            Log.i(TAG, "LtpoEngineService created; interactive=" + screenOn
                    + " vrr=" + OplusVrrBridge.isAvailable()
                    + " dump=" + PowerActivityProbe.hasDumpPermission(this)
                    + " screenmode=" + OplusRateBridge.isServiceReachable());
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!fgStarted) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_TOGGLE.equals(intent.getAction())) {
            Prefs.setEnabled(this, !Prefs.isEnabled(this));
        }
        if (!Prefs.isEnabled(this)) {
            onConfigChanged();
            return START_NOT_STICKY;
        }
        onConfigChanged();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        display.detach(session);
        sInstance = null;
        syncThermalObserver();
        unregisterDisplayRefreshListener();
        try { appOpsManager.stopWatchingMode(usageListener); } catch (RuntimeException ignored) {}
        unregisterBrightnessObserver();
        if (fgStarted) {
            try { unregisterReceiver(screenReceiver); } catch (Throwable ignored) {}
        }
        mainHandler.removeCallbacksAndMessages(null);
        if (engineHandler != null) {
            engineHandler.removeCallbacksAndMessages(null);
            if (display.pending()) engineHandler.post(this::finishRelease);
        }
        if (engineThread != null) {
            engineThread.quitSafely();
            // Never wait for a slow vendor transaction on the UI thread.
            try { engineThread.join(1); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        detachPillOverlay();
        MonitorService.vote(false, false);
        MonitorService.boundary();
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID);
        } catch (Throwable ignored) {}
        requestTileSync();
        notifyListenersNowOnMain();
        super.onDestroy();
    }

    private void finishRelease() {
        if (display.release(session)) mainHandler.post(this::releaseStatusChanged);
    }

    private void releaseStatusChanged() {
        MonitorService.boundary();
        requestTileSync();
        notifyListenersNowOnMain();
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        boolean nextLandscape = (config.orientation == Configuration.ORIENTATION_LANDSCAPE);
        boolean orientChanged = (nextLandscape != isLandscape);
        isLandscape = nextLandscape;
        if (statusPillView != null) mainHandler.post(updatePillRunnable);
        if (orientChanged && engineHandler != null && !destroyed && screenOn && cfg.enabled) {
            engineHandler.removeCallbacks(loopRunnable);
            engineHandler.post(loopRunnable);
        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW && engineHandler != null && !destroyed) {
            engineHandler.post(() -> {
                gameCache.clear();
                seenHighHzPkgs.clear();
            });
        }
    }

    @Override
    protected void dump(FileDescriptor fd, PrintWriter pw, String[] args) {
        Config c = cfg;
        ThermalGuard guard = thermal;
        pw.println("LTPO 165 Engine v2.5.2");
        pw.println("  state=" + currentState + " holding=" + isHolding + " pendingRelease=" + display.pending()
                + " heldRateId=" + heldRateId + " voteMode=" + display.describe()
                + " displayListener=" + displayListenerRegistered + " pushEvents=" + displayRefreshEvents);
        pw.println("  enabled=" + (c != null && c.enabled) + " peakHz=" + (c != null ? Prefs.rateIdToHz(c.peakRateId) : 0)
                + " idleMs=" + (c != null ? c.idleMs : 0) + " allApps=" + (c != null && c.allApps)
                + " showPill=" + (c != null && c.showPill));
        pw.println("  screenOn=" + screenOn + " locked=" + isKeyguardLocked()
                + " powerSave=" + powerSaveMode + " landscape=" + isLandscape
                + " thermal=" + (guard == null ? "inactive" : guard.status()));
        pw.println("  pkg=" + currentPkg + " eligible=" + pkgIsEligible
                + " game=" + pkgIsGame + " payment=" + pkgIsPayment
                + " activePayComps=" + foreground.payments.activeCount());
        pw.println("  brightness=" + currentBrightness + "/" + brightnessScale.maximum()
                + " cutoff=" + BrightnessScale.cutoff(brightnessScale.maximum(), c.lowBrightThreshold)
                + " lowBrightGuard=" + c.lowBrightGuard + " observing=" + brightnessObserverRegistered);
        pw.println("  switches=" + switchCount + " interactions=" + interactionCount
                + " lastTrigger=" + lastTrigger);
        pw.println("  bridges: power=" + PowerActivityProbe.getHealthSummary(this)
                + " vrr=" + OplusVrrBridge.getHealthSummary()
                + " oiface=" + OplusOifaceBridge.getHealthSummary()
                + " usageAllowed=" + lastUsageAllowed);
        pw.println("  recentTransitions:");
        synchronized (eventRing) {
            for (int i = 0; i < RING_SIZE; i++) {
                String entry = eventRing[(eventRingPos + i) % RING_SIZE];
                if (entry != null) pw.println("    " + entry);
            }
        }
    }

    /** Lightweight foreground & permission refresh without forcing a boost. */
    public void refreshPermissionsNow() {
        PowerActivityProbe.invalidatePermissionCache();
        if (engineHandler == null || destroyed) return;
        engineHandler.post(() -> {
            if (destroyed || !cfg.enabled) return;
            lastUsageCheckMs = -APP_OPS_CACHE_TTL_MS;
            if (!screenOn || isKeyguardLocked()) {
                resetForeground();
                mainHandler.post(detachPillRunnable);
                return;
            }
            refreshForegroundAppIfPermitted(true, true, 0L);
            recomputePkgFlags();
            syncDesiredPill(cfg);
            if (screenOn && cfg.enabled && !powerSaveMode && (pkgIsPayment || !pkgIsEligible)) {
                releaseHold(State.SKIPPED_APP, "usage-refresh");
                if (!isKeyguardLocked()) scheduleLoop(cfg.showPill ? POLL_PILL_WATCH_MS : 1_000L);
            }
            notifyListeners();
        });
    }

    public void onConfigChanged() {
        if (destroyed) return;
        PowerActivityProbe.invalidatePermissionCache();
        final Config next = new Config(this);
        cfg = next;
        MonitorService.boundary();
        syncBrightnessObserver();
        syncThermalObserver();

        if (next.enabled) {
            mainHandler.removeCallbacks(stopIfDisabledRunnable);
        }
        mainHandler.post(() -> {
            if (destroyed) return;
            syncNotificationAndTileIfChanged(next);
            if (!next.enabled || !next.showPill) {
                detachPillOverlay();
            }
        });

        if (engineHandler == null) return;
        engineHandler.removeCallbacks(loopRunnable);
        engineHandler.post(() -> {
            if (destroyed) return;
            if (screenOn) recoverDisplay();
            if (!next.enabled) {
                resetIdleTracking();
                releaseHold(State.OFF, "master-off");
                if (!display.pending() || !screenOn) {
                    mainHandler.post(stopIfDisabledRunnable);
                }
                return;
            }
            if (next.lowBrightGuard) refreshBrightnessCache();
            powerSaveMode = isDevicePowerSaveMode();
            if (!screenOn) {
                releaseHold(State.PARKED_LTPO, "screen-off");
                return;
            }
            if (powerSaveMode) {
                mainHandler.post(detachPillRunnable);
                releaseHold(State.PARKED_LTPO, "battery-saver");
                return;
            }
            if (isKeyguardLocked()) {
                resetForeground();
                mainHandler.post(detachPillRunnable);
                releaseHold(State.PARKED_LTPO, "keyguard");
                return;
            }
            lastUsageCheckMs = -APP_OPS_CACHE_TTL_MS;
            evaluateForegroundAndMaybeBoost("config-on", true);
        });
    }

    private void evaluateForegroundAndMaybeBoost(String reason, boolean allowBoost) {
        Config c = cfg;
        if (destroyed || !screenOn || powerSaveMode || !c.enabled) return;
        if (isKeyguardLocked()) {
            resetForeground();
            mainHandler.post(detachPillRunnable);
            releaseHold(State.PARKED_LTPO, "keyguard");
            return;
        }
        refreshForegroundAppIfPermitted(true, true, 0L);
        recomputePkgFlags();
        syncDesiredPill(c);

        if (display.pending()) {
            scheduleLoop(GuardSchedule.watchDelay(c.showPill, POLL_PILL_WATCH_MS));
            return;
        }
        if (pkgIsPayment) {
            skippedSinceMs = SystemClock.uptimeMillis();
            releaseHold(State.SKIPPED_APP, "payment-safe");
            scheduleLoop(c.showPill ? POLL_PILL_WATCH_MS : 1_000L);
            return;
        }
        if (!pkgIsEligible) {
            skippedSinceMs = SystemClock.uptimeMillis();
            releaseHold(State.SKIPPED_APP, "skip");
            scheduleLoop(c.showPill ? POLL_PILL_WATCH_MS : 1_000L);
            return;
        }
        if (isBlockedByLowBrightness()) {
            releaseHold(State.DIM_GUARD, "dim-guard");
            scheduleLoop(GuardSchedule.watchDelay(c.showPill, POLL_PILL_WATCH_MS));
            return;
        }
        ThermalGuard guard = thermal;
        if (guard != null && guard.check(SystemClock.uptimeMillis())) {
            releaseHold(State.THERMAL_GUARD, "thermal-guard");
            scheduleLoop(guard.delayWhileBlocked(c.showPill, POLL_PILL_WATCH_MS));
            return;
        }
        if (c.neverParkGames && pkgIsGame) {
            acquireHold(c.peakRateId, State.GAME_HOLD, "game");
            scheduleLoop(c.showPill ? POLL_PILL_WATCH_MS : POLL_GAME_MS);
            return;
        }
        if (isFullscreenVideoPlaying()) {
            releaseHold(State.PARKED_LTPO, "video-hold");
            scheduleLoop(c.showPill ? POLL_PILL_WATCH_MS : POLL_VIDEO_MS);
            return;
        }
        long probeStart = SystemClock.uptimeMillis();
        if (PowerActivityProbe.isWorking(this)) {
            long actTs = PowerActivityProbe.readLastUserActivityUptimeMs(this);
            if (actTs > 0) lastSeenUserActivityMs = actTs;
        }
        if (allowBoost) {
            if (!recheckAfterProbe(c, probeStart, false)) {
                scheduleLoop(afterRejectedWake(c));
                return;
            }
            boostNow(reason, 0L, c.idleMs);
            scheduleLoop(computeBoostSleepMs(SystemClock.uptimeMillis(), PowerActivityProbe.isWorking(this)));
        } else {
            resetIdleTracking();
            idleSinceMs = SystemClock.uptimeMillis();
            if (isHolding) releaseHold(State.PARKED_LTPO, reason);
            else {
                currentState = State.PARKED_LTPO;
                postUpdatePillIfVisible();
                notifyListeners();
            }
            scheduleLoop(POLL_VRR_BURST_MS);
        }
    }

    private void refreshBrightnessCache() {
        int value;
        try {
            value = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, -1);
        } catch (RuntimeException ignored) { value = -1; }
        brightnessScale.observe(value);
        currentBrightness = value;
    }

    // Main thread, called on UI resume. A failed observer must not introduce a polling timer.
    void retryBrightnessObserver() {
        if (destroyed || !screenOn || !cfg.enabled || !cfg.lowBrightGuard) return;
        if (brightnessObserverRegistered && currentBrightness >= 0) return;
        syncBrightnessObserver();
        engineHandler.removeCallbacks(brightnessChangedRunnable);
        engineHandler.post(brightnessChangedRunnable);
    }

    String brightnessSummary() {
        if (!cfg.lowBrightGuard) return "Low light guard  ·  Off";
        int max = brightnessScale.maximum();
        String value = currentBrightness < 0 ? "Unavailable" : currentBrightness + "/" + max;
        return "Brightness  ·  " + value + "  ·  Cutoff " + BrightnessScale.cutoff(max, cfg.lowBrightThreshold)
                + (brightnessObserverRegistered ? "" : "\nBrightness updates unavailable. Unlock to retry.");
    }

    private void syncBrightnessObserver() {
        boolean want = screenOn && cfg.enabled && cfg.lowBrightGuard;
        if (want && !brightnessObserverRegistered) {
            try {
                getContentResolver().registerContentObserver(
                        Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS),
                        false, brightnessObserver);
                brightnessObserverRegistered = true;
            } catch (RuntimeException e) {
                Log.w(TAG, "Brightness updates unavailable. Will retry on resume or unlock.", e);
            }
        } else if (!want && brightnessObserverRegistered) {
            unregisterBrightnessObserver();
        }
    }

    private void unregisterBrightnessObserver() {
        if (!brightnessObserverRegistered) return;
        brightnessObserverRegistered = false;
        try { getContentResolver().unregisterContentObserver(brightnessObserver); } catch (Throwable ignored) {}
    }

    private void registerDisplayRefreshListener() {
        if (displayListenerRegistered || displayManager == null || engineHandler == null) return;
        if (Build.VERSION.SDK_INT >= 36) {
            try {
                displayManager.registerDisplayListener(
                        engineHandler::post,
                        DisplayManager.EVENT_TYPE_DISPLAY_REFRESH_RATE,
                        displayRefreshListener);
                displayListenerRegistered = true;
            } catch (Throwable t) {
                Log.w(TAG, "registerDisplayListener(REFRESH_RATE) failed: " + t.getMessage());
            }
        }
    }

    private void unregisterDisplayRefreshListener() {
        if (!displayListenerRegistered || displayManager == null) return;
        displayListenerRegistered = false;
        try { displayManager.unregisterDisplayListener(displayRefreshListener); } catch (Throwable ignored) {}
    }

    private final GuardSchedule.Queue loopQueue = new GuardSchedule.Queue() {
        public void cancel() { engineHandler.removeCallbacks(loopRunnable); }
        public void post(long delayMs) { engineHandler.postDelayed(loopRunnable, delayMs); }
    };

    private long limitPolling(long requestedMs) {
        // A failed release or a dim skipped app can otherwise keep a normal timer alive.
        boolean blocked = display.pending() || (!isHolding && isBlockedByLowBrightness());
        return GuardSchedule.limit(requestedMs, blocked, cfg.showPill, POLL_PILL_WATCH_MS);
    }

    private void scheduleLoop(long delayMs) {
        if (engineHandler == null) return;
        GuardSchedule.replace(loopQueue, limitPolling(delayMs), destroyed, screenOn, powerSaveMode, cfg.enabled);
    }

    /**
     * Core single-threaded state machine tick (runs on engineThread).
     * Returns next poll delay in ms (or 0 to sleep completely until a broadcast/observer fires).
     */
    private long engineTick() {
        final Config c = cfg;
        if (destroyed || !screenOn || powerSaveMode || !c.enabled) return 0L;

        // Lockscreen / Keyguard guard: zero wakeups + protects FOD (130) & AOD (121)
        if (isKeyguardLocked()) {
            resetForeground();
            if (statusPillView != null) mainHandler.post(detachPillRunnable);
            if (isHolding) releaseHold(State.PARKED_LTPO, "keyguard");
            return 0L;
        }

        long nowMs = SystemClock.uptimeMillis();

        // State-aware UsageStats polling interval
        long usageTtl = computeUsageTtlMs(c, nowMs);
        boolean appChanged = refreshForegroundAppIfPermitted(false, false, usageTtl);
        if (appChanged) {
            standardGpu.reset(false);
            recomputePkgFlags();
            dump60HzBackoffMs = 350L;
            parked120GpuDumpBackoffMs = 200L;
            skippedSinceMs = 0L;
        }
        syncDesiredPill(c);

        if (display.pending()) return GuardSchedule.watchDelay(c.showPill, POLL_PILL_WATCH_MS);

        // Payment / Banking safety: detach pill and yield immediately.
        if (pkgIsPayment) {
            if (skippedSinceMs == 0L) skippedSinceMs = nowMs;
            if (isHolding || currentState != State.SKIPPED_APP) {
                releaseHold(State.SKIPPED_APP, "payment-safe");
            }
            return c.showPill ? POLL_PILL_WATCH_MS : skippedBackoffMs(nowMs - skippedSinceMs);
        }

        if (!pkgIsEligible) {
            if (skippedSinceMs == 0L) skippedSinceMs = nowMs;
            if (isHolding || currentState != State.SKIPPED_APP) {
                releaseHold(State.SKIPPED_APP, "skip");
            }
            return c.showPill ? POLL_PILL_WATCH_MS : skippedBackoffMs(nowMs - skippedSinceMs);
        } else if (currentState == State.SKIPPED_APP) {
            skippedSinceMs = 0L;
            currentState = State.PARKED_LTPO;
            resetIdleTracking();
            idleSinceMs = nowMs;
            postUpdatePillIfVisible();
            notifyListeners();
        }

        if (isBlockedByLowBrightness()) {
            if (isHolding || currentState != State.DIM_GUARD) {
                releaseHold(State.DIM_GUARD, "dim-guard");
            }
            // Zero wakeups when pill is OFF; fast banking watch when pill is ON.
            return GuardSchedule.watchDelay(c.showPill, POLL_PILL_WATCH_MS);
        } else if (currentState == State.DIM_GUARD) {
            currentState = State.PARKED_LTPO;
            resetIdleTracking();
            idleSinceMs = nowMs;
            postUpdatePillIfVisible();
            notifyListeners();
        }

        ThermalGuard guard = thermal;
        if (guard != null && guard.check(nowMs)) {
            if (isHolding || currentState != State.THERMAL_GUARD)
                releaseHold(State.THERMAL_GUARD, "thermal-guard");
            return guard.delayWhileBlocked(c.showPill, POLL_PILL_WATCH_MS);
        } else if (currentState == State.THERMAL_GUARD) {
            currentState = State.PARKED_LTPO;
            resetIdleTracking();
            postUpdatePillIfVisible();
            notifyListeners();
        }

        if (c.neverParkGames && pkgIsGame) {
            if (!isHolding || currentState != State.GAME_HOLD || heldRateId != c.peakRateId) {
                if (nowMs >= holdFailCooldownUntilMs) {
                    acquireHold(c.peakRateId, State.GAME_HOLD, "game");
                }
            }
            return c.showPill ? POLL_PILL_WATCH_MS : POLL_GAME_MS;
        } else if (currentState == State.GAME_HOLD) {
            boostNow("exit-game", 0L, Math.min(c.idleMs, APP_SWITCH_CAP_MS));
            return computeBoostSleepMs(nowMs, PowerActivityProbe.isWorking(this));
        }

        if (isFullscreenVideoPlaying()) {
            if (isHolding) releaseHold(State.PARKED_LTPO, "video-hold");
            return c.showPill ? POLL_PILL_WATCH_MS : POLL_VIDEO_MS;
        }

        if (appChanged) {
            interactionCount++;
            boostNow("app-switch", 0L, Math.min(c.idleMs, APP_SWITCH_CAP_MS));
            return computeBoostSleepMs(nowMs, PowerActivityProbe.isWorking(this));
        }

        boolean precision = PowerActivityProbe.isWorking(this);

        // --- ACTIVE BOOST (165 / 144 Hz) ---
        if (isHolding) {
            if (heldRateId != c.peakRateId && nowMs >= holdFailCooldownUntilMs) {
                acquireHold(c.peakRateId, State.BOOSTED, "rate-change");
            }

            // Deferred verification of zero-wait speculative boost (~65 ms after instant 165 Hz ramp):
            // Confirms real touch & foreground safety without adding ANY latency to frame 1.
            boolean verificationMiss = false;
            if (pendingSpeculativeVerify && nowMs >= speculativeVerifyAtMs) {
                pendingSpeculativeVerify = false;
                if (!checkAppEligibleBeforeWake()) {
                    return afterRejectedWake(c);
                }
                if (precision) {
                    long actTs = PowerActivityProbe.readLastUserActivityUptimeMs(this);
                    if (!recheckAfterProbe(c, nowMs, false)) return afterRejectedWake(c);
                    nowMs = SystemClock.uptimeMillis();
                    verificationMiss = actTs <= 0;
                    lastParked120DumpMs = nowMs;
                    if (freshInput(c, actTs)) {
                        lastSeenUserActivityMs = actTs;
                        dumpMissStreak = 0;
                        interactionCount++;
                        long effectiveIdleMs = c.idleMs + INPUT_THROTTLE_SLACK_MS;
                        boostDeadlineMs = Math.max(nowMs + 400L, actTs + effectiveIdleMs);
                    } else if (actTs > 0) {
                        // Confirmed non-touch blip (clock tick / notification / static animation):
                        // drop immediately and cool down so animations never flash 165 Hz.
                        falseWakeCooldownUntilMs = nowMs + FALSE_WAKE_COOLDOWN_MS;
                        parked120GpuDumpBackoffMs = Math.min(4_000L, parked120GpuDumpBackoffMs * 2L);
                        releaseHold(State.PARKED_LTPO, "false-wake");
                        return POLL_VRR_BURST_MS;
                    }
                } else {
                    interactionCount++;
                }
            }

            if (precision) {
                if (nowMs >= boostDeadlineMs) {
                    // A timed-out verification may itself have crossed this deadline.
                    long actTs = -1L;
                    if (!verificationMiss) {
                        actTs = PowerActivityProbe.readLastUserActivityUptimeMs(this);
                        if (!recheckAfterProbe(c, nowMs, false)) return afterRejectedWake(c);
                        nowMs = SystemClock.uptimeMillis();
                    }
                    if (actTs > 0) {
                        dumpMissStreak = 0;
                        if (actTs > lastSeenUserActivityMs) {
                            lastSeenUserActivityMs = actTs;
                            interactionCount++;
                        }
                        long effectiveIdleMs = c.idleMs + INPUT_THROTTLE_SLACK_MS;
                        long nextDeadline = actTs + effectiveIdleMs;
                        if (nextDeadline > nowMs) {
                            if (nextDeadline > boostDeadlineMs) boostDeadlineMs = nextDeadline;
                        } else {
                            // Finger lifted >= effectiveIdleMs ago: allow bounded GPU fling-coasting
                            // so long inertial scrolls never drop 165->120 mid-motion!
                            long sinceAct = nowMs - actTs;
                            if (sinceAct < (effectiveIdleMs + MAX_FLING_COAST_MS)) {
                                boolean vrrOk = OplusVrrBridge.readSnapshot(vrrSnap);
                                float gpu = OplusOifaceBridge.readGpuLoad();
                                if (gpu >= GPU_FLING_COAST_THRESHOLD
                                        && (!vrrOk || vrrSnap.renderHz > TOUCH_IDLE_MAX_HZ)) {
                                    boostDeadlineMs = Math.min(
                                            nowMs + FLING_COAST_STEP_MS,
                                            actTs + effectiveIdleMs + MAX_FLING_COAST_MS);
                                    return computeBoostSleepMs(nowMs, true);
                                }
                            }
                            releaseHold(State.PARKED_LTPO, "idle-input");
                            return POLL_VRR_BURST_MS;
                        }
                    } else if (++dumpMissStreak == 1) {
                        // Single transient timeout/busy grace: retry once in 150 ms before dropping
                        boostDeadlineMs = nowMs + 150L;
                        return 150L;
                    } else {
                        dumpMissStreak = 0;
                        releaseHold(State.PARKED_LTPO, "idle-fallback");
                        return POLL_VRR_BURST_MS;
                    }
                }
                return computeBoostSleepMs(nowMs, true);
            } else {
                // Zero-ADB VRR mode: extend smoothly during continuous scrolls while protecting 60 Hz video
                long extendWindow = Math.min(c.idleMs, 1_000L);
                if (nowMs >= (boostDeadlineMs - extendWindow)
                        && (nowMs - boostStartMs) < MAX_GPU_EXTEND_MS) {
                    boolean vrrOk = OplusVrrBridge.readSnapshot(vrrSnap);
                    if (!vrrOk || vrrSnap.renderHz > TOUCH_IDLE_MAX_HZ) {
                        float gpu = OplusOifaceBridge.readGpuLoad();
                        if (gpu >= GPU_EXTEND_THRESHOLD) {
                            long ext = nowMs + extendWindow;
                            if (ext > boostDeadlineMs) boostDeadlineMs = ext;
                        }
                    }
                }
                if (nowMs >= boostDeadlineMs) {
                    releaseHold(State.PARKED_LTPO, "idle-timeout");
                    return POLL_VRR_BURST_MS;
                }
                return computeBoostSleepMs(nowMs, false);
            }
        }

        // --- PARKED (Stock 1-120 Hz LTPO) ---
        if (idleSinceMs == 0L) idleSinceMs = nowMs;
        long staticDurationMs = nowMs - idleSinceMs;

        boolean vrrOk = OplusVrrBridge.readSnapshot(vrrSnap);
        float renderHz = vrrOk ? vrrSnap.renderHz : -1f;
        // A service outage can span a full cooldown. Recovery is not a touch edge.
        if (!vrrOk) sawTouchIdle = false;
        if (renderHz < TOUCH_WAKE_MIN_HZ || precision) standardGpu.reset(false);
        if (!precision || renderHz < TOUCH_WAKE_MIN_HZ || appChanged) sawLowGpuWhileParked = false;

        if (renderHz >= TOUCH_WAKE_MIN_HZ && !currentPkg.isEmpty()) {
            if (seenHighHzPkgs.size() >= 64) seenHighHzPkgs.clear();
            seenHighHzPkgs.add(currentPkg);
        }

        // Case 1: low render rate is a hint about idleness, not panel telemetry.
        if (renderHz > 0f && renderHz <= TOUCH_IDLE_MAX_HZ) {
            sawTouchIdle = true;
            parked120GpuDumpBackoffMs = 200L;
            // Prefer the VRR edge for apps previously seen at a high render rate.
            boolean is60HzCappedApp = !currentPkg.isEmpty() && !seenHighHzPkgs.contains(currentPkg);
            if (precision && is60HzCappedApp && renderHz >= 58f && (nowMs - last60HzGpuMs) >= 70L) {
                last60HzGpuMs = nowMs;
                float gpu = OplusOifaceBridge.readGpuLoad();
                if (gpu >= GPU_PARKED_TRIGGER_THRESHOLD && (nowMs - last60HzDumpMs) >= dump60HzBackoffMs) {
                    last60HzDumpMs = nowMs;
                    long actTs = PowerActivityProbe.readLastUserActivityUptimeMs(this);
                    if (freshInput(c, actTs)) {
                        lastSeenUserActivityMs = actTs;
                        dump60HzBackoffMs = 300L;
                        if (recheckAfterProbe(c, nowMs, true)) {
                            interactionCount++;
                            boostNow("input-60", actTs, c.idleMs);
                            return computeBoostSleepMs(SystemClock.uptimeMillis(), true);
                        }
                        return afterRejectedWake(c);
                    }
                    // Non-touch 60fps animation/video: back off dump probes exponentially
                    dump60HzBackoffMs = Math.min(4_500L, dump60HzBackoffMs * 2L);
                } else if (gpu >= 0f && gpu < GPU_PARKED_TRIGGER_THRESHOLD) {
                    dump60HzBackoffMs = 300L;
                }
            }
            return parkedVrrDelay(staticDurationMs);
        }

        // Case 2: Kernel Touch-Wake Edge (60 Hz TouchIdle -> 120 Hz active!)
        if (sawTouchIdle && renderHz >= TOUCH_WAKE_MIN_HZ) {
            sawTouchIdle = false;
            if (nowMs >= falseWakeCooldownUntilMs) {
                // Refresh app eligibility before the vote. Input verification can follow later.
                if (lastUsageAllowed && !checkAppEligibleBeforeWake()) {
                    return afterRejectedWake(c);
                }
                boostNowSpeculative("vrr-touch", nowMs, c.idleMs);
                return SPECULATIVE_VERIFY_DELAY_MS;
            }
            // Within false-wake cooldown: confirm real input first before boosting
            if (precision) {
                long actTs = PowerActivityProbe.readLastUserActivityUptimeMs(this);
                lastParked120DumpMs = nowMs;
                if (freshInput(c, actTs)) {
                    lastSeenUserActivityMs = actTs;
                    if (!recheckAfterProbe(c, nowMs, true)) return afterRejectedWake(c);
                    interactionCount++;
                    boostNow("vrr-touch", actTs, c.idleMs);
                    return computeBoostSleepMs(SystemClock.uptimeMillis(), true);
                }
            }
            return parked120Delay(staticDurationMs);
        }

        // Case 3: Parked while renderHz > 65 Hz (0-3.5 s post-release before TouchIdle, or dim screen)
        if (precision) {
            float gpu = OplusOifaceBridge.readGpuLoad();
            if (!(gpu >= 0f && gpu <= 1f) || renderHz < TOUCH_WAKE_MIN_HZ) {
                sawLowGpuWhileParked = false;
            } else if (gpu < GPU_WAKE_LOW_THRESHOLD) {
                sawLowGpuWhileParked = true;
                parked120GpuDumpBackoffMs = 200L;
            } else if (sawLowGpuWhileParked
                    && gpu >= GPU_PARKED_TRIGGER_THRESHOLD
                    && (nowMs - lastReleaseMs) >= ParkedGpu.GRACE_MS
                    && nowMs >= falseWakeCooldownUntilMs) {
                // Instant re-touch during the 0-3.5s post-release window: GPU rose from idle ->
                // boost speculatively immediately (0 ms power.dump wait!), verified 65 ms later!
                sawLowGpuWhileParked = false;
                if (lastUsageAllowed && !checkAppEligibleBeforeWake()) {
                    return afterRejectedWake(c);
                }
                boostNowSpeculative("gpu-touch", nowMs, c.idleMs);
                return SPECULATIVE_VERIFY_DELAY_MS;
            }

            long sinceDump = nowMs - lastParked120DumpMs;
            boolean gpuTriggered = (gpu >= GPU_PARKED_TRIGGER_THRESHOLD && sinceDump >= parked120GpuDumpBackoffMs);
            boolean heartbeatDue = (sinceDump >= parked120HeartbeatMs(staticDurationMs));
            if (gpuTriggered || heartbeatDue || (gpu < 0f && sinceDump >= 350L)) {
                lastParked120DumpMs = nowMs;
                long actTs = PowerActivityProbe.readLastUserActivityUptimeMs(this);
                if (freshInput(c, actTs)) {
                    lastSeenUserActivityMs = actTs;
                    parked120GpuDumpBackoffMs = 200L;
                    if (!recheckAfterProbe(c, nowMs, true)) return afterRejectedWake(c);
                    interactionCount++;
                    boostNow("input", actTs, c.idleMs);
                    return computeBoostSleepMs(SystemClock.uptimeMillis(), true);
                }
                if (gpuTriggered) {
                    parked120GpuDumpBackoffMs = Math.min(4_000L, parked120GpuDumpBackoffMs * 2L);
                }
            }
            return parked120Delay(staticDurationMs);
        }

        // Zero-ADB VRR fallback while parked at 120 Hz: instant re-scroll via GPU rising edge
        long sinceRelease = nowMs - lastReleaseMs;
        if (renderHz >= TOUCH_WAKE_MIN_HZ && standardGpu.shouldRead(sinceRelease)
                && standardGpu.risingEdge(sinceRelease, OplusOifaceBridge.readGpuLoad())) {
            if (!checkAppEligibleBeforeWake()) return afterRejectedWake(c);
            interactionCount++;
            boostNow("gpu-motion", 0L, c.idleMs);
            return computeBoostSleepMs(nowMs, false);
        }
        return parked120Delay(staticDurationMs);
    }

    // A missed baseline can make a previous session's input look new on recovery.
    // Never apply the minimum boost duration to a touch whose idle deadline passed.
    private boolean freshInput(Config c, long timestampMs) {
        return timestampMs > lastSeenUserActivityMs
                && SystemClock.uptimeMillis() - timestampMs < c.idleMs + INPUT_THROTTLE_SLACK_MS;
    }

    // A slow power read can outlive the last foreground and brightness observations.
    private boolean recheckAfterProbe(Config c, long startedMs, boolean waking) {
        if (destroyed || cfg != c || !screenOn || powerSaveMode || !c.enabled) return false;
        boolean slow = SystemClock.uptimeMillis() - startedMs >= USAGE_TTL_LAUNCH_MS;
        if (slow && c.lowBrightGuard) refreshBrightnessCache();
        if ((slow || waking) && !checkAppEligibleBeforeWake()) return false;
        ThermalGuard guard = thermal;
        if (guard != null && guard.blocked()) {
            releaseHold(State.THERMAL_GUARD, "thermal-guard");
            return false;
        }
        return true;
    }

    private long afterRejectedWake(Config c) {
        if (destroyed || cfg != c || !screenOn || powerSaveMode || !c.enabled) return 0L;
        if (isKeyguardLocked()) return 0L;
        ThermalGuard guard = thermal;
        if (guard != null && guard.blocked()) return guard.delayWhileBlocked(c.showPill, POLL_PILL_WATCH_MS);
        if (c.showPill) return POLL_PILL_WATCH_MS;
        return currentState == State.DIM_GUARD ? 0L : 1_000L;
    }

    /** Refresh foreground eligibility immediately before requesting a display vote. */
    private boolean checkAppEligibleBeforeWake() {
        if (isKeyguardLocked()) {
            resetForeground();
            mainHandler.post(detachPillRunnable);
            releaseHold(State.PARKED_LTPO, "keyguard");
            return false;
        }
        if (refreshForegroundAppIfPermitted(true, false, 0L)) {
            recomputePkgFlags();
        }
        syncDesiredPill(cfg);
        if (pkgIsPayment) {
            skippedSinceMs = SystemClock.uptimeMillis();
            releaseHold(State.SKIPPED_APP, "payment-safe");
            return false;
        }
        if (!pkgIsEligible) {
            skippedSinceMs = SystemClock.uptimeMillis();
            releaseHold(State.SKIPPED_APP, "skip");
            return false;
        }
        if (isBlockedByLowBrightness()) {
            releaseHold(State.DIM_GUARD, "dim-guard");
            return false;
        }
        if (isFullscreenVideoPlaying()) {
            releaseHold(State.PARKED_LTPO, "video-hold");
            return false;
        }
        if (cfg.neverParkGames && pkgIsGame) {
            acquireHold(cfg.peakRateId, State.GAME_HOLD, "game");
            return false;
        }
        return true;
    }

    private long computeUsageTtlMs(Config c, long nowMs) {
        if (statusPillView != null) return POLL_PILL_WATCH_MS;
        if (isHolding) {
            if (isLauncherOrSearch(currentPkg) || (launchBurstActive && (nowMs - boostStartMs) < 1_500L)) {
                return USAGE_TTL_LAUNCH_MS;
            }
            return USAGE_TTL_ACTIVE_MS;
        }
        if (currentState == State.SKIPPED_APP) {
            return skippedBackoffMs(skippedSinceMs > 0L ? (nowMs - skippedSinceMs) : 0L);
        }
        if (currentState == State.GAME_HOLD) return POLL_GAME_MS;
        return USAGE_TTL_STATIC_MS;
    }

    private long computeBoostSleepMs(long nowMs, boolean precision) {
        if (pendingSpeculativeVerify) {
            long untilVerify = speculativeVerifyAtMs - nowMs;
            if (untilVerify > 0L) return Math.max(25L, untilVerify);
            return 25L;
        }
        long rem = boostDeadlineMs - nowMs;
        if (rem <= 0L) return 80L;
        long cap;
        if (statusPillView != null) {
            cap = POLL_PILL_WATCH_MS;
        } else if (lastUsageAllowed) {
            long ttl = computeUsageTtlMs(cfg, nowMs);
            long sincePoll = nowMs - lastUsagePollMs;
            cap = Math.max(80L, ttl - sincePoll);
        } else {
            cap = precision ? rem : Math.min(rem, 400L);
        }
        if (!precision) {
            long extendWindow = Math.min(cfg.idleMs, 1_000L);
            long untilExtend = (boostDeadlineMs - extendWindow) - nowMs;
            if (untilExtend > 80L) {
                cap = Math.min(cap, untilExtend);
            } else {
                cap = Math.min(cap, 300L);
            }
        }
        return Math.max(80L, Math.min(rem, cap));
    }

    private static long parkedVrrDelay(long staticDurationMs) {
        if (staticDurationMs < 5_000L) return POLL_VRR_BURST_MS;
        if (staticDurationMs < 30_000L) return POLL_VRR_MED_MS;
        if (staticDurationMs < 120_000L) return POLL_VRR_SLOW_MS;
        return POLL_VRR_DEEP_MS;
    }

    private static long parked120Delay(long staticDurationMs) {
        if (staticDurationMs < 3_500L) return POLL_PARKED120_0_MS;
        if (staticDurationMs < 20_000L) return POLL_PARKED120_1_MS;
        if (staticDurationMs < 60_000L) return POLL_PARKED120_2_MS;
        return POLL_PARKED120_3_MS;
    }

    private static long parked120HeartbeatMs(long staticDurationMs) {
        if (staticDurationMs < 3_500L) return 1_200L;
        if (staticDurationMs < 20_000L) return 2_000L;
        return 3_500L;
    }

    private static long skippedBackoffMs(long durMs) {
        if (durMs < 5_000L) return 1_000L;
        if (durMs < 20_000L) return 1_500L;
        return 2_500L;
    }

    private static boolean isLauncherOrSearch(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        return pkg.equals("com.android.launcher")
                || pkg.equals("com.oppo.quicksearchbox")
                || pkg.equals("com.android.systemui")
                || pkg.equals("com.google.android.googlequicksearchbox");
    }

    private void resetIdleTracking() {
        standardGpu.reset(false);
        sawTouchIdle = false;
        pendingSpeculativeVerify = false;
        speculativeVerifyAtMs = 0L;
        idleSinceMs = 0L;
        sawLowGpuWhileParked = false;
        dump60HzBackoffMs = 300L;
        parked120GpuDumpBackoffMs = 200L;
        dumpMissStreak = 0;
    }

    private void boostNowSpeculative(String reason, long nowMs, long durationMs) {
        if (destroyed || !screenOn || powerSaveMode || !cfg.enabled) return;
        standardGpu.reset(false);
        sawTouchIdle = false;
        idleSinceMs = 0L;
        sawLowGpuWhileParked = false;
        dumpMissStreak = 0;
        boostStartMs = nowMs;
        launchBurstActive = isLauncherOrSearch(currentPkg);
        pendingSpeculativeVerify = true;
        speculativeVerifyAtMs = nowMs + SPECULATIVE_VERIFY_DELAY_MS;
        boostDeadlineMs = nowMs + durationMs + INPUT_THROTTLE_SLACK_MS;
        acquireHold(cfg.peakRateId, State.BOOSTED, reason);
    }

    private void boostNow(String reason, long actTs, long durationMs) {
        if (destroyed || !screenOn || powerSaveMode || !cfg.enabled) return;
        standardGpu.reset(false);
        long nowMs = SystemClock.uptimeMillis();
        sawTouchIdle = false;
        pendingSpeculativeVerify = false;
        speculativeVerifyAtMs = 0L;
        idleSinceMs = 0L;
        sawLowGpuWhileParked = false;
        dumpMissStreak = 0;
        boostStartMs = nowMs;
        launchBurstActive = isLauncherOrSearch(currentPkg);
        long effectiveMs = durationMs + INPUT_THROTTLE_SLACK_MS;
        if (actTs > 0L) {
            // Align deadline to real kernel touch timestamp (eliminates wake-delay overshoot)
            boostDeadlineMs = Math.max(nowMs + 400L, actTs + effectiveMs);
        } else {
            boostDeadlineMs = nowMs + durationMs;
        }
        acquireHold(cfg.peakRateId, State.BOOSTED, reason);
    }

    private void acquireHold(int rateId, State nextState, String reason) {
        boolean changed;
        synchronized (rateLock) {
            if (destroyed || !cfg.enabled || !screenOn || powerSaveMode || isKeyguardLocked()) return;
            // A thermal callback may have arrived during a slow input probe.
            ThermalGuard guard = thermal;
            if (guard != null && guard.blocked()) return;
            if (SystemClock.uptimeMillis() < holdFailCooldownUntilMs) return;
            if (display.pending()) return;
            boolean rateChanged = !isHolding || heldRateId != rateId;
            if (rateChanged) {
                boolean ok = display.hold(session, rateId);
                if (destroyed) return;
                if (ok) {
                    isHolding = true;
                    MonitorService.vote(true, false);
                    heldRateId = rateId;
                    releaseRetryCount = 0;
                    holdFailCooldownUntilMs = 0L;
                    currentState = nextState;
                    lastTrigger = reason;
                    switchCount++;
                    changed = true;
                    recordTransition(nextState, reason);
                    if (DEBUG_LOG) Log.d(TAG, "HOLD rateId=" + rateId + " reason=" + reason);
                } else {
                    MonitorService.voteError();
                    holdFailCooldownUntilMs = SystemClock.uptimeMillis() + HOLD_FAIL_COOLDOWN_MS;
                    if (isHolding) MonitorService.vote(false, false);
                    isHolding = false;
                    heldRateId = 0;
                    currentState = State.PARKED_LTPO;
                    // A failed change can leave the previous rate or the requested one active.
                    attemptReleaseTokenLocked();
                    scheduleReleaseRetry();
                    lastTrigger = "hold-failed";
                    changed = true;
                    recordTransition(currentState, "hold-failed");
                    Log.w(TAG, "HOLD failed rateId=" + rateId + " reason=" + reason);
                }
            } else {
                changed = (currentState != nextState);
                currentState = nextState;
                lastTrigger = reason;
                if (changed) recordTransition(nextState, reason);
            }
        }
        if (changed) {
            postUpdatePillIfVisible();
            notifyListeners();
        }
    }

    private void releaseHold(State nextState, String reason) {
        boolean needNotify;
        synchronized (rateLock) {
            if (destroyed) return;
            boolean wasHolding = isHolding;
            if (wasHolding) MonitorService.vote(false, "false-wake".equals(reason));
            needNotify = wasHolding || display.pending() || currentState != nextState;
            isHolding = false;
            heldRateId = 0;
            lastTrigger = reason;
            currentState = nextState;
            sawTouchIdle = false;
            pendingSpeculativeVerify = false;
            speculativeVerifyAtMs = 0L;
            sawLowGpuWhileParked = false;
            dumpMissStreak = 0;
            long now = SystemClock.uptimeMillis();
            idleSinceMs = now;
            lastReleaseMs = now;
            standardGpu.reset(wasHolding && "idle-timeout".equals(reason));
            if (wasHolding || (display.pending() && releaseRetryCount == 0)) {
                attemptReleaseTokenLocked();
                switchCount++;
            }
            if (needNotify) recordTransition(nextState, reason);
        }
        scheduleReleaseRetry();
        if (needNotify) {
            postUpdatePillIfVisible();
            notifyListeners();
        }
    }

    private void scheduleReleaseRetry() {
        if (display.pending() && releaseRetryCount == 0 && screenOn && !destroyed) {
            releaseRetryCount = 1;
            engineHandler.removeCallbacks(retryReleaseRunnable);
            engineHandler.postDelayed(retryReleaseRunnable, 500L);
        }
    }

    // Only a new configuration, explicit recovery or wake starts another retry window.
    private void recoverDisplay() {
        if (!display.pending()) return;
        engineHandler.removeCallbacks(retryReleaseRunnable);
        releaseRetryCount = 0;
        attemptReleaseToken();
        scheduleReleaseRetry();
    }

    private void recordTransition(State state, String reason) {
        String entry = SystemClock.uptimeMillis() + "ms " + state + " (" + reason + ") pkg=" + currentPkg;
        synchronized (eventRing) {
            eventRing[eventRingPos] = entry;
            eventRingPos = (eventRingPos + 1) % RING_SIZE;
        }
    }

    private void attemptReleaseToken() {
        synchronized (rateLock) {
            if (destroyed) return;
            attemptReleaseTokenLocked();
        }
    }

    private void attemptReleaseTokenLocked() {
        boolean wasPending = display.pending();
        if (display.release(session)) {
            releaseRetryCount = 0;
            if (DEBUG_LOG) Log.d(TAG, "RELEASE -> stock LTPO");
        } else {
            MonitorService.voteError();
            Log.w(TAG, "Display release unconfirmed");
        }
        if (wasPending != display.pending() || (display.pending() && releaseRetryCount == 0))
            mainHandler.post(this::releaseStatusChanged);
    }

    private boolean refreshForegroundAppIfPermitted(boolean bypassThrottle, boolean checkPermission, long minIntervalMs) {
        long now = SystemClock.uptimeMillis();
        if (checkPermission || (now - lastUsageCheckMs) >= APP_OPS_CACHE_TTL_MS) {
            boolean wasAllowed = lastUsageAllowed;
            lastUsageAllowed = usageStats != null && checkUsageAccess(appOpsManager, getPackageName());
            lastUsageCheckMs = now;
            if (wasAllowed && !lastUsageAllowed) {
                boolean changed = !currentPkg.isEmpty() || pkgIsPayment;
                resetForeground();
                return changed;
            }
        }
        if (!lastUsageAllowed || (!bypassThrottle && now - lastUsagePollMs < minIntervalMs)) return false;
        lastUsagePollMs = now;
        long end = System.currentTimeMillis();
        long start = foreground.beginQuery(end, SystemClock.elapsedRealtime());
        try {
            if (start < end) {
                UsageEvents events = usageStats.queryEvents(start, end);
                if (events == null) {
                    foreground.invalidate(end);
                } else {
                    while (events.getNextEvent(reuseEvent)) {
                        foreground.onEvent(reuseEvent.getEventType(), reuseEvent.getPackageName(),
                                reuseEvent.getClassName(), reuseEvent.getTimeStamp());
                    }
                }
            }
        } catch (RuntimeException ignored) {
            foreground.invalidate(end);
        }
        String latest = foreground.currentPackage();
        boolean changed = !latest.equals(currentPkg) || pkgIsPayment != foreground.payments.hasActivePaymentActivity();
        currentPkg = latest;
        return changed;
    }

    private void resetForeground() {
        foreground.reset(System.currentTimeMillis(), SystemClock.elapsedRealtime());
        currentPkg = "";
        recomputePkgFlags();
    }

    private void recomputePkgFlags() {
        Config c = cfg;
        String pkg = currentPkg;
        pkgIsPayment = Prefs.isPaymentPackage(pkg) || foreground.payments.hasActivePaymentActivity();
        pkgIsEligible = Prefs.eligible(pkg, getPackageName(), pkgIsPayment, c.skipCamera,
                c.allApps, c.excludedApps, c.armedApps);
        pkgIsGame = c.neverParkGames && isGamePackage(pkg);
    }

    private boolean isKeyguardLocked() {
        try {
            return keyguardManager != null && keyguardManager.isKeyguardLocked();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isDevicePowerSaveMode() {
        try {
            return powerManager != null && powerManager.isPowerSaveMode();
        } catch (Throwable ignored) {
            return false;
        }
    }

    // Main thread. A callback queued before screen-off must not change a new session.
    private void syncThermalObserver() {
        if (powerManager == null) return;
        if (destroyed || !screenOn || !cfg.enabled) {
            thermal = null;
            if (thermalListener != null) {
                try { powerManager.removeThermalStatusListener(thermalListener); }
                catch (RuntimeException ignored) {}
                thermalListener = null;
            }
            return;
        }
        if (thermal != null) return;
        ThermalGuard guard = new ThermalGuard(powerManager::getCurrentThermalStatus);
        thermal = guard;
        thermalListener = value -> {
            if (thermal != guard || !guard.report(value) || powerSaveMode || currentState == State.DIM_GUARD) return;
            // A running tick can reschedule loopRunnable. Keep this reevaluation separate.
            engineHandler.postAtFrontOfQueue(() -> {
                if (thermal == guard && !destroyed && screenOn && cfg.enabled && !powerSaveMode)
                    loopRunnable.run();
            });
        };
        try { powerManager.addThermalStatusListener(getMainExecutor(), thermalListener); }
        catch (RuntimeException e) {
            thermalListener = null;
            Log.w(TAG, "Thermal notifications unavailable. Using cached checks.", e);
        }
    }

    private boolean isFullscreenVideoPlaying() {
        if (!isLandscape || pkgIsGame || audioManager == null) return false;
        try {
            return audioManager.isMusicActive();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isBlockedByLowBrightness() {
        Config c = cfg;
        return c.lowBrightGuard && BrightnessScale.dim(currentBrightness,
                brightnessScale.maximum(), c.lowBrightThreshold) != 0;
    }

    private boolean isGamePackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        Boolean cached = gameCache.get(pkg);
        if (cached != null) return cached;
        boolean game = false;
        try {
            ApplicationInfo ai = getPackageManager().getApplicationInfo(pkg, 0);
            if (Build.VERSION.SDK_INT >= 26 && ai.category == ApplicationInfo.CATEGORY_GAME) {
                game = true;
            } else if ((ai.flags & ApplicationInfo.FLAG_IS_GAME) != 0) {
                game = true;
            }
        } catch (PackageManager.NameNotFoundException ignored) {}
        if (gameCache.size() > 256) gameCache.clear();
        gameCache.put(pkg, game);
        return game;
    }

    private void syncDesiredPill(Config c) {
        boolean wantPill = c.showPill && c.enabled && screenOn && !powerSaveMode
                && lastUsageAllowed && !pkgIsPayment
                && !currentPkg.isEmpty() && !isKeyguardLocked();
        if (wantPill && statusPillView == null) {
            mainHandler.post(syncPillRunnable);
        } else if (!wantPill && statusPillView != null) {
            mainHandler.post(detachPillRunnable);
        }
    }

    private boolean startAsForeground() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "LTPO 165 Engine", NotificationManager.IMPORTANCE_MIN);
                ch.setDescription("Dynamic refresh controller for ColorOS.");
                ch.setShowBadge(false);
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) nm.createNotificationChannel(ch);
            }
            Notification n = buildNotification(cfg);
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_ID, n);
            }
            notifStateInitialized = true;
            lastNotifEnabled = cfg.enabled;
            lastNotifPeakRateId = cfg.peakRateId;
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "startForeground failed (likely background FGS restriction): " + t.getMessage());
            return false;
        }
    }

    private Notification buildNotification(Config c) {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        int hz = Prefs.rateIdToHz(c.peakRateId);
        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return b.setSmallIcon(R.drawable.ic_tile)
                .setContentTitle(c.enabled ? "Dynamic refresh on" : "LTPO 165 paused")
                .setContentText(c.enabled ? (hz + " Hz peak · System refresh when idle") : "Tap to resume")
                .setOngoing(true)
                .setContentIntent(pi)
                .build();
    }

    private void syncNotificationAndTileIfChanged(Config c) {
        if (destroyed) return;
        if (notifStateInitialized && lastNotifEnabled == c.enabled && lastNotifPeakRateId == c.peakRateId) {
            return;
        }
        notifStateInitialized = true;
        lastNotifEnabled = c.enabled;
        lastNotifPeakRateId = c.peakRateId;
        requestTileSync();
        if (c.enabled) {
            try {
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) nm.notify(NOTIF_ID, buildNotification(c));
            } catch (Throwable ignored) {}
        }
    }

    // Optional visible HUD pill (OFF by default; requires Usage Access so it auto-hides over banking/UPI apps)
    private void syncPillOverlay() {
        if (destroyed) return;
        Config c = cfg;
        if (c.showPill && c.enabled && screenOn && !powerSaveMode
                && !isKeyguardLocked()
                && Settings.canDrawOverlays(this)
                && hasUsageAccess(this)
                && !currentPkg.isEmpty()
                && !Prefs.isPaymentPackage(currentPkg)
                && !pkgIsPayment) {
            attachPillOverlay();
            updatePillUi();
        } else {
            detachPillOverlay();
        }
    }

    private void attachPillOverlay() {
        if (destroyed || wm == null || statusPillView != null || !Settings.canDrawOverlays(this)) return;
        try {
            TextView tv = new TextView(this);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            tv.setPadding(dp(8), dp(3), dp(8), dp(3));

            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(12));
            tv.setBackground(bg);

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
            );
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.x = 0;
            lp.y = dp(40);
            wm.addView(tv, lp);
            statusPillView = tv;
        } catch (Throwable t) {
            Log.w(TAG, "Failed to attach optional pill", t);
        }
    }

    private void detachPillOverlay() {
        TextView tv = statusPillView;
        if (wm != null && tv != null) {
            statusPillView = null;
            try { wm.removeView(tv); } catch (Throwable ignored) {}
        }
    }

    private void postUpdatePillIfVisible() {
        if (statusPillView != null && !destroyed) {
            mainHandler.post(updatePillRunnable);
        }
    }

    void updatePillUi() {
        if (destroyed) return;
        TextView tv = statusPillView;
        if (tv == null) return;
        int hz = Prefs.rateIdToHz(heldRateId != 0 ? heldRateId : cfg.peakRateId);
        boolean light = Appearance.light(this);
        String text;
        switch (currentState) {
            case BOOSTED: text = hz + " Hz"; break;
            case GAME_HOLD: text = hz + " GAME"; break;
            case PARKED_LTPO: text = "LTPO"; break;
            case SKIPPED_APP: text = "STOCK"; break;
            case DIM_GUARD: text = "DIM"; break;
            case THERMAL_GUARD: text = "HEAT"; break;
            default: text = "OFF";
        }
        if (display.pending()) text = "RETRY";
        // State-only redraw: never wake SurfaceFlinger while idle.
        if (text.contentEquals(tv.getText()) && Boolean.valueOf(light).equals(tv.getTag())) return;
        Appearance colors = new Appearance(light);
        int ink;
        switch (currentState) {
            case BOOSTED:
            case GAME_HOLD: ink = colors.accent; break;
            case PARKED_LTPO: ink = colors.idle; break;
            case DIM_GUARD: ink = colors.dim; break;
            default: ink = colors.secondary;
        }
        tv.setTag(light);
        tv.setText(text);
        tv.setTextColor(ink);
        GradientDrawable bg = (GradientDrawable) tv.getBackground();
        bg.setColor(colors.pillBackground);
        bg.setStroke(dp(1), colors.pillBorder);
    }

    private void requestTileSync() {
        try {
            TileService.requestListeningState(this, new ComponentName(this, LtpoTileService.class));
        } catch (Throwable ignored) {}
    }

    private void notifyListeners() {
        if (!destroyed && !sListeners.isEmpty()) {
            mainHandler.post(notifyListenersRunnable);
        }
    }

    private void notifyListenersNowOnMain() {
        for (StateListener l : sListeners) {
            try { l.onStateChanged(); } catch (Throwable ignored) {}
        }
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    public State getCurrentState() { return currentState; }
    static boolean isReleasePending() { return display.pending(); }
    static long releaseEpoch() { return display.epoch(); }
    public boolean isHolding() { return isHolding; }
    public String getCurrentPkg() { return currentPkg; }
    public String getLastTrigger() { return lastTrigger; }
    public long getSwitchCount() { return switchCount; }
    public long getInteractionCount() { return interactionCount; }
    public boolean isPrecisionMode() { return PowerActivityProbe.isWorking(this); }
}
