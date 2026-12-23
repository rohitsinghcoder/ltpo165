package com.ltpo165.app;

import android.app.AppOpsManager;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStats;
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
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.TextView;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Zero-Accessibility, Zero-Overlay, Banking-Safe Dynamic LTPO Engine for OnePlus 15 (ColorOS 17).
 *
 * Designed for 8-10 hour daily battery life:
 * - Zero AccessibilityService (never triggers Google Pay / UPI reboot latch).
 * - Zero Overlay required (floating pill is opt-in & OFF by default, auto-hidden on payment/bank apps).
 * - Zero Choreographer loop (avoids ~500k synthetic VSync wakeups/hr on ColorOS 17).
 * - Zero wakeups while screen is OFF, while Master Switch is OFF (stops self cleanly), or in DIM_GUARD.
 * - Deadline-driven Precision Mode (with one-time DUMP) + zero-ADB ColorOS VRR Mode (`oplus_vrr_service` tx 69).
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
    private static final float GPU_EXTEND_THRESHOLD = 0.12f;
    private static final float GPU_WAKE_LOW_THRESHOLD = 0.06f;
    private static final float GPU_WAKE_HIGH_THRESHOLD = 0.18f;
    private static final float GPU_60HZ_APP_THRESHOLD = 0.10f;
    private static final long MAX_GPU_EXTEND_MS = 8_000L;
    private static final long POST_RELEASE_GPU_GRACE_MS = 300L;

    // Adaptive polling intervals tuned for 8-10 hr daily usage
    private static final long POLL_VRR_BURST_MS = 120L;    // 0..3s static
    private static final long POLL_VRR_MED_MS = 250L;      // 3..20s static
    private static final long POLL_VRR_SLOW_MS = 450L;     // 20..60s static
    private static final long POLL_VRR_DEEP_MS = 600L;     // >60s static
    private static final long POLL_DUMP_DIM_0_MS = 200L;   // 0..4s dim 120Hz parked
    private static final long POLL_DUMP_DIM_1_MS = 400L;   // 4..20s
    private static final long POLL_DUMP_DIM_2_MS = 750L;   // 20..60s
    private static final long POLL_DUMP_DIM_3_MS = 1000L;  // >60s
    private static final long POLL_GAME_MS = 1500L;
    private static final long POLL_PILL_WATCH_MS = 350L;
    private static final long USAGE_TTL_ACTIVE_MS = 800L;
    private static final long USAGE_TTL_STATIC_MS = 4500L;
    private static final long APP_OPS_CACHE_TTL_MS = 60_000L;
    private static final int MAX_RELEASE_RETRIES = 5;

    public enum State {
        OFF,
        BOOSTED,
        PARKED_LTPO,
        GAME_HOLD,
        SKIPPED_APP,
        DIM_GUARD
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

    /** Kept for compatibility with single-listener callers; prefers add/removeStateListener. */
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

    private final IBinder displayToken = new Binder();
    private final Object rateLock = new Object();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private HandlerThread engineThread;
    private Handler engineHandler;

    private WindowManager wm;
    private UsageStatsManager usageStats;
    private AppOpsManager appOpsManager;
    private KeyguardManager keyguardManager;
    private volatile TextView statusPillView;
    private final Map<String, Boolean> gameCache = new HashMap<>();
    private final UsageEvents.Event reuseEvent = new UsageEvents.Event();

    private volatile boolean destroyed = false;
    private volatile Config cfg;
    private volatile int maxBrightness = 4095;
    private volatile int currentBrightness = 2048;
    private volatile int lowBrightCutoff = 560;
    private boolean brightnessObserverRegistered = false;

    // Engine state (mutated on engineThread; volatile for UI reads)
    private volatile boolean isHolding = false;
    private volatile int heldRateId = 0;
    private volatile State currentState = State.OFF;
    private volatile String currentPkg = "";
    private volatile String lastTrigger = "init";
    private volatile long switchCount = 0;
    private volatile long interactionCount = 0;
    private volatile boolean screenOn = true;
    private volatile boolean pendingRelease = false;
    private int releaseRetryCount = 0;

    // Cached per-package classification (recomputed only when currentPkg or cfg changes)
    private boolean pkgIsPayment = false;
    private boolean pkgIsEligible = true;
    private boolean pkgIsGame = false;
    private boolean pillHiddenForPayment = false;

    // Dedup notification/tile IPCs
    private boolean notifStateInitialized = false;
    private boolean lastNotifEnabled = false;
    private int lastNotifPeakRateId = -1;

    // Polling & timing state (engineThread only)
    private boolean sawTouchIdle = false;
    private long idleSinceMs = 0L;
    private long lastReleaseMs = 0L;
    private boolean sawLowGpuWhileParked = false;
    private long last60HzDumpMs = 0L;
    private long lastSeenUserActivityMs = 0L;
    private long boostStartMs = 0L;
    private long boostDeadlineMs = 0L;
    private long lastUsagePollMs = 0L;
    private long lastUsageQueryEndWallMs = 0L;
    private boolean lastUsageAllowed = false;
    private long lastUsageCheckMs = -APP_OPS_CACHE_TTL_MS;

    // Pre-allocated runnables (zero lambda allocations on hot path)
    private final Runnable updatePillRunnable = this::updatePillUi;
    private final Runnable detachPillRunnable = this::detachPillOverlay;
    private final Runnable syncPillRunnable = this::syncPillOverlay;
    private final Runnable notifyListenersRunnable = () -> {
        if (destroyed) return;
        for (StateListener l : sListeners) {
            try { l.onStateChanged(); } catch (Throwable ignored) {}
        }
    };

    private final Runnable loopRunnable = new Runnable() {
        @Override
        public void run() {
            long nextDelay = engineTick();
            if (nextDelay > 0 && !destroyed && screenOn && cfg.enabled && engineHandler != null) {
                engineHandler.postDelayed(this, nextDelay);
            }
        }
    };

    private final Runnable retryReleaseRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed || !pendingRelease) return;
            attemptReleaseToken();
            if (pendingRelease && releaseRetryCount < MAX_RELEASE_RETRIES && engineHandler != null) {
                releaseRetryCount++;
                engineHandler.postDelayed(this, 500L * releaseRetryCount);
            } else {
                pendingRelease = false;
                releaseRetryCount = 0;
                if (!cfg.enabled) {
                    mainHandler.post(LtpoEngineService.this::stopSelf);
                }
            }
        }
    };

    private ContentObserver brightnessObserver;

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (destroyed || intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                screenOn = false;
                if (engineHandler != null) {
                    engineHandler.removeCallbacks(loopRunnable);
                    engineHandler.post(() -> {
                        sawTouchIdle = false;
                        idleSinceMs = 0L;
                        sawLowGpuWhileParked = false;
                        releaseHold(cfg.enabled ? State.PARKED_LTPO : State.OFF, "screen-off");
                    });
                }
            } else if (Intent.ACTION_SCREEN_ON.equals(action) || Intent.ACTION_USER_PRESENT.equals(action)) {
                screenOn = true;
                final boolean isUnlock = Intent.ACTION_USER_PRESENT.equals(action);
                if (engineHandler != null && cfg.enabled) {
                    engineHandler.removeCallbacks(loopRunnable);
                    engineHandler.post(() -> {
                        if (destroyed || !screenOn || !cfg.enabled) return;
                        refreshBrightnessCache();
                        lastUsageCheckMs = -APP_OPS_CACHE_TTL_MS; // re-check AppOps on wake
                        boolean locked = !isUnlock && keyguardManager != null && keyguardManager.isKeyguardLocked();
                        evaluateForegroundAndMaybeBoost(isUnlock ? "unlock" : "screen-wake", !locked);
                    });
                }
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        usageStats = (UsageStatsManager) getSystemService(USAGE_STATS_SERVICE);
        appOpsManager = (AppOpsManager) getSystemService(APP_OPS_SERVICE);
        keyguardManager = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        screenOn = (pm == null) || pm.isInteractive();

        engineThread = new HandlerThread("ltpo165-engine", Process.THREAD_PRIORITY_BACKGROUND);
        engineThread.start();
        engineHandler = new Handler(engineThread.getLooper());

        brightnessObserver = new ContentObserver(engineHandler) {
            @Override
            public void onChange(boolean selfChange) {
                if (destroyed || !screenOn || !cfg.lowBrightGuard) return;
                boolean wasBlocked = isBlockedByLowBrightness();
                refreshBrightnessCache();
                boolean nowBlocked = isBlockedByLowBrightness();
                if (wasBlocked != nowBlocked && cfg.enabled) {
                    engineHandler.removeCallbacks(loopRunnable);
                    engineHandler.post(loopRunnable);
                }
            }
        };

        initMaxBrightness();
        cfg = new Config(this);
        recomputeCutoff();
        refreshBrightnessCache();
        syncBrightnessObserver();

        if (!startAsForeground()) {
            stopSelf();
            return;
        }

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(screenReceiver, filter);
        }

        if (DEBUG_LOG) {
            Log.i(TAG, "LtpoEngineService v2 created; interactive=" + screenOn
                    + " vrr=" + OplusVrrBridge.isAvailable()
                    + " dump=" + PowerActivityProbe.hasDumpPermission(this)
                    + " screenmode=" + OplusRateBridge.isServiceReachable());
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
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
        sInstance = null;
        unregisterBrightnessObserver();
        try { unregisterReceiver(screenReceiver); } catch (Throwable ignored) {}
        mainHandler.removeCallbacksAndMessages(null);
        if (engineHandler != null) {
            engineHandler.removeCallbacksAndMessages(null);
        }
        if (engineThread != null) {
            engineThread.quitSafely();
            try { engineThread.join(400); } catch (InterruptedException ignored) {}
        }
        detachPillOverlay();
        synchronized (rateLock) {
            OplusRateBridge.releaseDisplayRateStatus(displayToken);
            isHolding = false;
            heldRateId = 0;
            pendingRelease = false;
            currentState = State.OFF;
        }
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID);
        } catch (Throwable ignored) {}
        requestTileSync();
        notifyListenersNowOnMain();
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        if (statusPillView != null) mainHandler.post(updatePillRunnable);
    }

    /** Lightweight foreground refresh (e.g. after returning from Usage Access Settings) without forcing a boost. */
    public void refreshPermissionsNow() {
        PowerActivityProbe.invalidatePermissionCache();
        if (engineHandler == null || destroyed) return;
        engineHandler.post(() -> {
            if (destroyed) return;
            lastUsageCheckMs = -APP_OPS_CACHE_TTL_MS;
            refreshForegroundAppIfPermitted(true);
            notifyListeners();
        });
    }

    public void onConfigChanged() {
        if (destroyed) return;
        PowerActivityProbe.invalidatePermissionCache();
        final Config next = new Config(this);
        cfg = next;
        recomputeCutoff();

        if (next.lowBrightGuard) refreshBrightnessCache();
        syncBrightnessObserver();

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
            if (!next.enabled) {
                sawTouchIdle = false;
                idleSinceMs = 0L;
                sawLowGpuWhileParked = false;
                releaseHold(State.OFF, "master-off");
                if (!pendingRelease) {
                    mainHandler.post(this::stopSelf);
                }
                return;
            }
            if (!screenOn) {
                releaseHold(State.PARKED_LTPO, "screen-off");
                return;
            }
            lastUsageCheckMs = -APP_OPS_CACHE_TTL_MS;
            evaluateForegroundAndMaybeBoost("config-on", true);
        });
    }

    private void evaluateForegroundAndMaybeBoost(String reason, boolean allowBoost) {
        if (destroyed || !screenOn || !cfg.enabled) return;
        refreshForegroundAppIfPermitted(true);
        recomputePkgFlags();

        // Sync optional pill ONLY after currentPkg is known, never over payment/bank apps.
        if (cfg.showPill && !pkgIsPayment && lastUsageAllowed && !currentPkg.isEmpty()) {
            pillHiddenForPayment = false;
            mainHandler.post(syncPillRunnable);
        } else if (statusPillView != null) {
            pillHiddenForPayment = pkgIsPayment;
            mainHandler.post(detachPillRunnable);
        }

        if (pkgIsPayment) {
            releaseHold(State.SKIPPED_APP, "payment-safe");
            scheduleLoop(cfg.showPill ? POLL_PILL_WATCH_MS : 800L);
            return;
        }
        if (!pkgIsEligible) {
            releaseHold(State.SKIPPED_APP, "skip");
            scheduleLoop(500L);
            return;
        }
        if (isBlockedByLowBrightness()) {
            releaseHold(State.DIM_GUARD, "dim-guard");
            scheduleLoop(cfg.showPill ? 2000L : 0L);
            return;
        }
        if (cfg.neverParkGames && pkgIsGame) {
            acquireHold(cfg.peakRateId, State.GAME_HOLD, "game");
            scheduleLoop(cfg.showPill ? POLL_PILL_WATCH_MS : POLL_GAME_MS);
            return;
        }
        if (PowerActivityProbe.isWorking(this)) {
            long act = PowerActivityProbe.readLastUserActivityUptimeMs(this);
            if (act > 0) lastSeenUserActivityMs = act;
        }
        if (allowBoost) {
            boostNow(reason);
            scheduleLoop(computeBoostSleepMs(SystemClock.uptimeMillis(), PowerActivityProbe.isWorking(this)));
        } else {
            sawTouchIdle = false;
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

    private void initMaxBrightness() {
        int max = 4095;
        try {
            int resId = getResources().getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android");
            if (resId != 0) {
                int v = getResources().getInteger(resId);
                if (v > 0) max = v;
            }
        } catch (Throwable ignored) {}
        maxBrightness = max;
    }

    private void recomputeCutoff() {
        Config c = cfg;
        int thresh = (c != null) ? c.lowBrightThreshold : 35;
        lowBrightCutoff = Math.round(maxBrightness * (thresh / 255f));
    }

    private void refreshBrightnessCache() {
        try {
            int b = Settings.System.getInt(
                    getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, maxBrightness / 2);
            currentBrightness = b;
            if (b > maxBrightness) {
                maxBrightness = (b <= 4095) ? 4095 : (b <= 8191 ? 8191 : b);
                recomputeCutoff();
            }
        } catch (Throwable ignored) {}
    }

    private void syncBrightnessObserver() {
        boolean want = cfg.enabled && cfg.lowBrightGuard;
        if (want && !brightnessObserverRegistered) {
            try {
                getContentResolver().registerContentObserver(
                        Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS),
                        false, brightnessObserver);
                brightnessObserverRegistered = true;
            } catch (Throwable ignored) {}
        } else if (!want && brightnessObserverRegistered) {
            unregisterBrightnessObserver();
        }
    }

    private void unregisterBrightnessObserver() {
        if (!brightnessObserverRegistered) return;
        brightnessObserverRegistered = false;
        try { getContentResolver().unregisterContentObserver(brightnessObserver); } catch (Throwable ignored) {}
    }

    private void scheduleLoop(long delayMs) {
        if (engineHandler == null || destroyed || !screenOn || !cfg.enabled) return;
        engineHandler.removeCallbacks(loopRunnable);
        if (delayMs > 0) {
            engineHandler.postDelayed(loopRunnable, delayMs);
        }
    }

    /**
     * Core single-threaded state machine tick (runs on background engineThread).
     * Returns next poll delay in ms (or 0 to sleep completely until an event fires).
     */
    private long engineTick() {
        final Config c = cfg;
        if (destroyed || !screenOn || !c.enabled) return 0L;

        // State-aware UsageStats polling interval (avoids 6,000+ unnecessary IPCs/hr while static)
        long usageTtl = (statusPillView != null) ? POLL_PILL_WATCH_MS
                : (isHolding || currentState == State.SKIPPED_APP || currentState == State.GAME_HOLD)
                ? USAGE_TTL_ACTIVE_MS
                : USAGE_TTL_STATIC_MS;
        boolean appChanged = refreshForegroundAppIfPermitted(false, usageTtl);
        if (appChanged) recomputePkgFlags();

        // Payment / Banking safety: always detach optional pill and yield immediately.
        if (pkgIsPayment) {
            if (statusPillView != null) {
                pillHiddenForPayment = true;
                mainHandler.post(detachPillRunnable);
            }
            if (isHolding || currentState != State.SKIPPED_APP) {
                releaseHold(State.SKIPPED_APP, "payment-safe");
            }
            return c.showPill ? POLL_PILL_WATCH_MS : 800L;
        } else if (pillHiddenForPayment && c.showPill && lastUsageAllowed && !currentPkg.isEmpty()) {
            pillHiddenForPayment = false;
            mainHandler.post(syncPillRunnable);
        }

        if (!pkgIsEligible) {
            if (isHolding || currentState != State.SKIPPED_APP) {
                releaseHold(State.SKIPPED_APP, "skip");
            }
            return c.showPill ? POLL_PILL_WATCH_MS : 500L;
        } else if (currentState == State.SKIPPED_APP) {
            currentState = State.PARKED_LTPO;
            sawTouchIdle = false;
            idleSinceMs = SystemClock.uptimeMillis();
            postUpdatePillIfVisible();
            notifyListeners();
        }

        if (isBlockedByLowBrightness()) {
            if (isHolding || currentState != State.DIM_GUARD) {
                releaseHold(State.DIM_GUARD, "dim-guard");
            }
            // Event-driven via brightnessObserver: 0 wakeups unless floating pill needs banking watch!
            return c.showPill ? 2000L : 0L;
        } else if (currentState == State.DIM_GUARD) {
            currentState = State.PARKED_LTPO;
            sawTouchIdle = false;
            idleSinceMs = SystemClock.uptimeMillis();
            postUpdatePillIfVisible();
            notifyListeners();
        }

        if (c.neverParkGames && pkgIsGame) {
            if (!isHolding || currentState != State.GAME_HOLD || heldRateId != c.peakRateId) {
                acquireHold(c.peakRateId, State.GAME_HOLD, "game");
            }
            return c.showPill ? POLL_PILL_WATCH_MS : POLL_GAME_MS;
        } else if (currentState == State.GAME_HOLD) {
            boostNow("exit-game");
            return computeBoostSleepMs(SystemClock.uptimeMillis(), PowerActivityProbe.isWorking(this));
        }

        if (appChanged) {
            interactionCount++;
            boostNow("app-switch");
            return computeBoostSleepMs(SystemClock.uptimeMillis(), PowerActivityProbe.isWorking(this));
        }

        long nowMs = SystemClock.uptimeMillis();
        boolean precision = PowerActivityProbe.isWorking(this);

        if (isHolding) {
            if (heldRateId != c.peakRateId) {
                acquireHold(c.peakRateId, State.BOOSTED, "rate-change");
            }
            if (precision) {
                // Deadline-driven: only query power.dump() once the current deadline is reached!
                if (nowMs >= boostDeadlineMs) {
                    long actTs = PowerActivityProbe.readLastUserActivityUptimeMs(this);
                    if (actTs > 0) {
                        if (actTs > lastSeenUserActivityMs) {
                            lastSeenUserActivityMs = actTs;
                            interactionCount++;
                        }
                        long nextDeadline = actTs + c.idleMs;
                        if (nextDeadline > boostDeadlineMs) boostDeadlineMs = nextDeadline;
                        if ((nowMs - actTs) >= c.idleMs) {
                            releaseHold(State.PARKED_LTPO, "idle-input");
                            return POLL_VRR_BURST_MS;
                        }
                    } else {
                        // Safe fallback if dump transiently returns -1: never lock at 165 Hz!
                        releaseHold(State.PARKED_LTPO, "idle-fallback");
                        return POLL_VRR_BURST_MS;
                    }
                }
                return computeBoostSleepMs(nowMs, true);
            } else {
                // Zero-ADB VRR mode: skip mathematical no-op GPU checks until near deadline,
                // and cap GPU-only extension so video/Maps always return to LTPO.
                long extendWindow = Math.min(c.idleMs, 1000L);
                if (nowMs >= (boostDeadlineMs - extendWindow)
                        && (nowMs - boostStartMs) < MAX_GPU_EXTEND_MS) {
                    float gpu = OplusOifaceBridge.readGpuLoad();
                    if (gpu >= GPU_EXTEND_THRESHOLD) {
                        long ext = nowMs + extendWindow;
                        if (ext > boostDeadlineMs) boostDeadlineMs = ext;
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
        float renderHz = OplusVrrBridge.readRenderHz();

        if (renderHz > 0f && renderHz <= TOUCH_IDLE_MAX_HZ) {
            sawTouchIdle = true;
            // In Precision Mode, recover 60 Hz-capped apps if GPU is actively rendering motion.
            if (precision && renderHz >= 58f && (nowMs - last60HzDumpMs) >= 400L) {
                float gpu = OplusOifaceBridge.readGpuLoad();
                if (gpu >= GPU_60HZ_APP_THRESHOLD) {
                    last60HzDumpMs = nowMs;
                    long actTs = PowerActivityProbe.readLastUserActivityUptimeMs(this);
                    if (actTs > lastSeenUserActivityMs) {
                        lastSeenUserActivityMs = actTs;
                        if (checkAppEligibleBeforeWake()) {
                            interactionCount++;
                            boostNow("input-60");
                            return computeBoostSleepMs(nowMs, true);
                        }
                        return 500L;
                    }
                }
            }
            return parkedVrrDelay(staticDurationMs);
        }

        if (sawTouchIdle && renderHz >= TOUCH_WAKE_MIN_HZ) {
            sawTouchIdle = false;
            if (precision) {
                // Verify real user input so clock ticks / notification banners never cause false 165 Hz flashes!
                long actTs = PowerActivityProbe.readLastUserActivityUptimeMs(this);
                if (actTs > lastSeenUserActivityMs) {
                    lastSeenUserActivityMs = actTs;
                    if (!checkAppEligibleBeforeWake()) return 500L;
                    interactionCount++;
                    boostNow("vrr-touch");
                    return computeBoostSleepMs(nowMs, true);
                }
                idleSinceMs = nowMs;
                return POLL_DUMP_DIM_0_MS;
            } else {
                if (!checkAppEligibleBeforeWake()) return 500L;
                interactionCount++;
                boostNow("vrr-touch");
                return computeBoostSleepMs(nowMs, false);
            }
        }

        // renderHz > 65 (either 0.8-2.5s before TouchIdle drops to 60 Hz, or dim screen <30 nits)
        if (precision) {
            long actTs = PowerActivityProbe.readLastUserActivityUptimeMs(this);
            if (actTs > lastSeenUserActivityMs) {
                lastSeenUserActivityMs = actTs;
                if (!checkAppEligibleBeforeWake()) return 500L;
                interactionCount++;
                boostNow("input");
                return computeBoostSleepMs(nowMs, true);
            }
            if (staticDurationMs < 4_000L) return POLL_DUMP_DIM_0_MS;
            if (staticDurationMs < 20_000L) return POLL_DUMP_DIM_1_MS;
            if (staticDurationMs < 60_000L) return POLL_DUMP_DIM_2_MS;
            return POLL_DUMP_DIM_3_MS;
        }

        // Zero-ADB VRR mode while parked at 120 Hz: recover rapid re-scrolls cleanly via GPU edge,
        // without false-looping on static dim 120 Hz screens.
        if (renderHz >= TOUCH_WAKE_MIN_HZ && (nowMs - lastReleaseMs) >= POST_RELEASE_GPU_GRACE_MS) {
            float gpu = OplusOifaceBridge.readGpuLoad();
            if (gpu >= 0f && gpu < GPU_WAKE_LOW_THRESHOLD) {
                sawLowGpuWhileParked = true;
            } else if (sawLowGpuWhileParked && gpu >= GPU_WAKE_HIGH_THRESHOLD) {
                sawLowGpuWhileParked = false;
                if (!checkAppEligibleBeforeWake()) return 500L;
                interactionCount++;
                boostNow("gpu-motion");
                return computeBoostSleepMs(nowMs, false);
            }
        }
        return parkedVrrDelay(staticDurationMs);
    }

    /** Re-checks foreground app immediately before waking from static idle so Camera/Bank/Excluded apps never flash 165 Hz. */
    private boolean checkAppEligibleBeforeWake() {
        if (refreshForegroundAppIfPermitted(true, 0L)) {
            recomputePkgFlags();
        }
        if (pkgIsPayment) {
            if (statusPillView != null) {
                pillHiddenForPayment = true;
                mainHandler.post(detachPillRunnable);
            }
            releaseHold(State.SKIPPED_APP, "payment-safe");
            return false;
        }
        if (!pkgIsEligible) {
            releaseHold(State.SKIPPED_APP, "skip");
            return false;
        }
        if (isBlockedByLowBrightness()) {
            releaseHold(State.DIM_GUARD, "dim-guard");
            return false;
        }
        return true;
    }

    private long computeBoostSleepMs(long nowMs, boolean precision) {
        long rem = boostDeadlineMs - nowMs;
        if (rem <= 0L) return 80L;
        long cap = (statusPillView != null) ? POLL_PILL_WATCH_MS
                : (lastUsageAllowed ? USAGE_TTL_ACTIVE_MS : (precision ? rem : Math.min(rem, 400L)));
        if (!precision) {
            long extendWindow = Math.min(cfg.idleMs, 1000L);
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
        if (staticDurationMs < 3_000L) return POLL_VRR_BURST_MS;
        if (staticDurationMs < 20_000L) return POLL_VRR_MED_MS;
        if (staticDurationMs < 60_000L) return POLL_VRR_SLOW_MS;
        return POLL_VRR_DEEP_MS;
    }

    private void boostNow(String reason) {
        if (destroyed || !screenOn || !cfg.enabled) return;
        long nowMs = SystemClock.uptimeMillis();
        sawTouchIdle = false;
        idleSinceMs = 0L;
        sawLowGpuWhileParked = false;
        boostStartMs = nowMs;
        boostDeadlineMs = nowMs + cfg.idleMs;
        acquireHold(cfg.peakRateId, State.BOOSTED, reason);
    }

    private void acquireHold(int rateId, State nextState, String reason) {
        boolean changed;
        synchronized (rateLock) {
            if (destroyed) return;
            boolean rateChanged = !isHolding || heldRateId != rateId;
            if (rateChanged) {
                boolean ok = OplusRateBridge.holdDisplayRate(rateId, displayToken);
                if (ok) {
                    isHolding = true;
                    heldRateId = rateId;
                    pendingRelease = false;
                    releaseRetryCount = 0;
                    currentState = nextState;
                    lastTrigger = reason;
                    switchCount++;
                    changed = true;
                    if (DEBUG_LOG) Log.d(TAG, "HOLD rateId=" + rateId + " reason=" + reason);
                } else {
                    if (!isHolding) currentState = State.PARKED_LTPO;
                    lastTrigger = "hold-failed";
                    changed = true;
                    Log.w(TAG, "HOLD failed rateId=" + rateId + " reason=" + reason);
                }
            } else {
                changed = (currentState != nextState);
                currentState = nextState;
                lastTrigger = reason;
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
            boolean wasHolding = isHolding;
            needNotify = wasHolding || currentState != nextState;
            isHolding = false;
            heldRateId = 0;
            lastTrigger = reason;
            currentState = nextState;
            sawTouchIdle = false;
            sawLowGpuWhileParked = false;
            long now = SystemClock.uptimeMillis();
            idleSinceMs = now;
            lastReleaseMs = now;
            if (wasHolding || pendingRelease) {
                attemptReleaseTokenLocked();
                switchCount++;
            }
        }
        if (pendingRelease && engineHandler != null && !destroyed) {
            releaseRetryCount = 1;
            engineHandler.removeCallbacks(retryReleaseRunnable);
            engineHandler.postDelayed(retryReleaseRunnable, 500L);
        }
        if (needNotify) {
            postUpdatePillIfVisible();
            notifyListeners();
        }
    }

    private void attemptReleaseToken() {
        synchronized (rateLock) {
            if (destroyed) return;
            attemptReleaseTokenLocked();
        }
    }

    private void attemptReleaseTokenLocked() {
        int res = OplusRateBridge.releaseDisplayRateStatus(displayToken);
        if (res >= OplusRateBridge.RESULT_REFUSED) {
            pendingRelease = false;
            releaseRetryCount = 0;
            if (DEBUG_LOG) Log.d(TAG, "RELEASE -> stock LTPO res=" + res);
        } else {
            pendingRelease = true;
            Log.w(TAG, "RELEASE IPC error; scheduling retry");
        }
    }

    private boolean refreshForegroundAppIfPermitted(boolean force) {
        return refreshForegroundAppIfPermitted(force, USAGE_TTL_ACTIVE_MS);
    }

    private boolean refreshForegroundAppIfPermitted(boolean force, long minIntervalMs) {
        if (usageStats == null) return false;
        long now = SystemClock.uptimeMillis();
        if (force || (now - lastUsageCheckMs) >= APP_OPS_CACHE_TTL_MS) {
            lastUsageAllowed = checkUsageAccess(appOpsManager, getPackageName());
            lastUsageCheckMs = now;
        }
        if (!lastUsageAllowed) {
            if (!currentPkg.isEmpty()) {
                currentPkg = "";
                recomputePkgFlags();
                return true;
            }
            return false;
        }
        if (!force && (now - lastUsagePollMs) < minIntervalMs) return false;
        lastUsagePollMs = now;
        try {
            long end = System.currentTimeMillis();
            long start;
            if (force || currentPkg.isEmpty() || lastUsageQueryEndWallMs <= 0L) {
                start = end - 30_000L;
            } else {
                start = Math.max(end - 12_000L, lastUsageQueryEndWallMs - 1_000L);
            }
            lastUsageQueryEndWallMs = end;

            UsageEvents events = usageStats.queryEvents(start, end);
            String latest = null;
            while (events != null && events.hasNextEvent()) {
                events.getNextEvent(reuseEvent);
                int t = reuseEvent.getEventType();
                if (t == UsageEvents.Event.ACTIVITY_RESUMED || t == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    String p = reuseEvent.getPackageName();
                    if (p != null && !p.isEmpty()) latest = p;
                }
            }
            // Wider fallback on startup/unlock when user stayed in one app > 30 s
            if (latest == null && currentPkg.isEmpty()) {
                List<UsageStats> stats = usageStats.queryUsageStats(
                        UsageStatsManager.INTERVAL_DAILY, end - 3_600_000L, end);
                if (stats != null) {
                    long bestTime = 0L;
                    for (UsageStats s : stats) {
                        if (s != null && s.getLastTimeUsed() > bestTime && s.getPackageName() != null) {
                            bestTime = s.getLastTimeUsed();
                            latest = s.getPackageName();
                        }
                    }
                }
            }
            if (latest != null && !latest.equals(currentPkg)) {
                currentPkg = latest;
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private void recomputePkgFlags() {
        Config c = cfg;
        String pkg = currentPkg;
        pkgIsPayment = Prefs.isPaymentPackage(pkg);
        if (pkg == null || pkg.isEmpty()) {
            pkgIsEligible = c.allApps;
            pkgIsGame = false;
            return;
        }
        if (pkgIsPayment || (c.skipCamera && Prefs.isCameraPackage(pkg))) {
            pkgIsEligible = false;
        } else if (c.allApps) {
            pkgIsEligible = !c.excludedApps.contains(pkg);
        } else {
            pkgIsEligible = pkg.equals(getPackageName()) || c.armedApps.contains(pkg);
        }
        pkgIsGame = c.neverParkGames && isGamePackage(pkg);
    }

    private boolean isBlockedByLowBrightness() {
        return cfg.lowBrightGuard && currentBrightness < lowBrightCutoff;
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

    private boolean startAsForeground() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "LTPO 165 Engine", NotificationManager.IMPORTANCE_MIN);
                ch.setDescription("Zero-Accessibility, zero-overlay dynamic 165 Hz to 1 Hz LTPO controller.");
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
                .setContentTitle(c.enabled ? ("LTPO " + hz + " active") : "LTPO 165 paused")
                .setContentText(c.enabled ? (hz + " Hz active \u00B7 1 Hz LTPO idle") : "Tap to resume")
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
        if (c.showPill && c.enabled
                && Settings.canDrawOverlays(this)
                && hasUsageAccess(this)
                && !Prefs.isPaymentPackage(currentPkg)) {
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
        int hz = Prefs.rateIdToHz(cfg.peakRateId);
        boolean light = Appearance.light(this);
        String text;
        switch (currentState) {
            case BOOSTED: text = hz + " Hz"; break;
            case GAME_HOLD: text = hz + " GAME"; break;
            case PARKED_LTPO: text = "LTPO"; break;
            case SKIPPED_APP: text = "STOCK"; break;
            case DIM_GUARD: text = "DIM"; break;
            default: text = "OFF";
        }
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
    public boolean isHolding() { return isHolding; }
    public String getCurrentPkg() { return currentPkg; }
    public String getLastTrigger() { return lastTrigger; }
    public long getSwitchCount() { return switchCount; }
    public long getInteractionCount() { return interactionCount; }
    public boolean isPrecisionMode() { return PowerActivityProbe.isWorking(this); }
}
