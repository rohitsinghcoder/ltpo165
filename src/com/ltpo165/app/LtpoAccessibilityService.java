package com.ltpo165.app;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.service.quicksettings.TileService;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.TextView;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Core dynamic LTPO engine:
 * - Detects finger touches instantaneously via a 1x1 FLAG_WATCH_OUTSIDE_TOUCH accessibility overlay
 *   plus scroll/click/window AccessibilityEvents.
 * - Boosts display to 165 Hz (or 144 Hz) via oplusscreenmode requestRefreshRateWithToken (tx 13).
 * - Releases the token cleanly after the idle delay so ColorOS 17 ADFR drops to true 1 Hz in ~15 ms.
 */
public class LtpoAccessibilityService extends AccessibilityService {
    private static final String TAG = "LTPO165";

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

    private static volatile LtpoAccessibilityService sInstance;
    private static volatile StateListener sListener;

    public static LtpoAccessibilityService getInstance() {
        return sInstance;
    }

    public static void setStateListener(StateListener l) {
        sListener = l;
    }

    private final IBinder displayToken = new Binder();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ipcExecutor = Executors.newSingleThreadExecutor();
    private final Map<String, Boolean> gameCache = new HashMap<>();

    private WindowManager wm;
    private View touchSensorView;
    private TextView statusPillView;

    private volatile boolean isHolding = false;
    private volatile int heldRateId = 0;
    private volatile State currentState = State.OFF;
    private volatile String currentPkg = "";
    private volatile String lastTrigger = "init";
    private volatile long switchCount = 0;
    private volatile long touchEventCount = 0;
    private volatile boolean screenOn = true;
    private long lastBoostRequestMs = 0L;

    private final Runnable idleReleaseRunnable = () -> {
        if (!screenOn || !Prefs.isEnabled(this)) {
            releaseHold(State.OFF, "disabled/screen-off");
            return;
        }
        if (Prefs.isNeverParkGames(this) && isGamePackage(currentPkg)) {
            return;
        }
        releaseHold(State.PARKED_LTPO, "idle-timeout");
    };

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                screenOn = false;
                mainHandler.removeCallbacks(idleReleaseRunnable);
                releaseHold(Prefs.isEnabled(LtpoAccessibilityService.this) ? State.PARKED_LTPO : State.OFF, "screen-off");
            } else if (Intent.ACTION_SCREEN_ON.equals(action) || Intent.ACTION_USER_PRESENT.equals(action)) {
                screenOn = true;
                if (Prefs.isEnabled(LtpoAccessibilityService.this)) {
                    onUserActivity("screen-wake");
                }
            }
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInstance = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(screenReceiver, filter);
        }

        attachTouchSensor();
        syncPillOverlay();
        onConfigChanged();
        requestTileSync();
        Log.i(TAG, "LtpoAccessibilityService connected; oplusscreenmode reachable=" + OplusRateBridge.isServiceReachable());
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || !screenOn) return;
        int type = event.getEventType();

        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            CharSequence pkgCs = event.getPackageName();
            if (pkgCs != null && pkgCs.length() > 0) {
                String pkg = pkgCs.toString();
                // Ignore transient IME / tiny system overlays only when needed,
                // but allow SystemUI & Launcher so shade/home run at 165 Hz too.
                if (!pkg.equals("android")) {
                    boolean changed = !pkg.equals(currentPkg);
                    currentPkg = pkg;
                    if (changed) {
                        handleForegroundChange(pkg);
                        return;
                    }
                }
            }
            if (Prefs.isEnabled(this)) {
                onUserActivity("window");
            }
            return;
        }

        if (!Prefs.isEnabled(this)) return;

        if (type == AccessibilityEvent.TYPE_VIEW_SCROLLED
                || type == AccessibilityEvent.TYPE_VIEW_CLICKED
                || type == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED
                || type == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START
                || type == AccessibilityEvent.TYPE_GESTURE_DETECTION_START) {
            onUserActivity(type == AccessibilityEvent.TYPE_VIEW_SCROLLED ? "scroll" : "a11y-tap");
        }
    }

    @Override
    public void onInterrupt() {
        // Nothing to interrupt.
    }

    @Override
    public void onDestroy() {
        sInstance = null;
        mainHandler.removeCallbacks(idleReleaseRunnable);
        try {
            unregisterReceiver(screenReceiver);
        } catch (Throwable ignored) {}
        detachTouchSensor();
        detachPillOverlay();
        // Synchronously drop token so display immediately returns to stock 1-120 Hz LTPO.
        OplusRateBridge.releaseDisplayRate(displayToken);
        isHolding = false;
        heldRateId = 0;
        currentState = State.OFF;
        ipcExecutor.shutdownNow();
        requestTileSync();
        notifyListener();
        super.onDestroy();
    }

    public void onConfigChanged() {
        mainHandler.post(() -> {
            syncPillOverlay();
            requestTileSync();
            if (!Prefs.isEnabled(this)) {
                mainHandler.removeCallbacks(idleReleaseRunnable);
                releaseHold(State.OFF, "master-off");
                return;
            }
            if (!isPackageEligible(currentPkg)) {
                mainHandler.removeCallbacks(idleReleaseRunnable);
                releaseHold(State.SKIPPED_APP, "ineligible");
                return;
            }
            if (Prefs.isNeverParkGames(this) && isGamePackage(currentPkg)) {
                mainHandler.removeCallbacks(idleReleaseRunnable);
                acquireHold(Prefs.getPeakRateId(this), State.GAME_HOLD, "game-config");
                return;
            }
            // Start cleanly boosted briefly, then park to 1 Hz LTPO.
            onUserActivity("config-on");
        });
    }

    private void handleForegroundChange(String pkg) {
        if (!Prefs.isEnabled(this)) {
            releaseHold(State.OFF, "disabled");
            return;
        }
        if (!isPackageEligible(pkg)) {
            mainHandler.removeCallbacks(idleReleaseRunnable);
            releaseHold(State.SKIPPED_APP, "skip:" + shortPkg(pkg));
            return;
        }
        if (Prefs.isNeverParkGames(this) && isGamePackage(pkg)) {
            mainHandler.removeCallbacks(idleReleaseRunnable);
            acquireHold(Prefs.getPeakRateId(this), State.GAME_HOLD, "game:" + shortPkg(pkg));
            return;
        }
        onUserActivity("app:" + shortPkg(pkg));
    }

    public void onUserActivity(String reason) {
        if (!screenOn || !Prefs.isEnabled(this)) return;
        if (!isPackageEligible(currentPkg)) {
            if (isHolding) {
                mainHandler.removeCallbacks(idleReleaseRunnable);
                releaseHold(State.SKIPPED_APP, "skip");
            }
            return;
        }
        if (isBlockedByLowBrightness()) {
            if (isHolding || currentState != State.DIM_GUARD) {
                mainHandler.removeCallbacks(idleReleaseRunnable);
                releaseHold(State.DIM_GUARD, "dim-guard");
            }
            return;
        }
        if (Prefs.isNeverParkGames(this) && isGamePackage(currentPkg)) {
            mainHandler.removeCallbacks(idleReleaseRunnable);
            acquireHold(Prefs.getPeakRateId(this), State.GAME_HOLD, "game");
            return;
        }

        int targetRate = Prefs.getPeakRateId(this);
        long now = SystemClock.uptimeMillis();

        // Reschedule idle drop-to-1Hz timer on every touch/scroll.
        mainHandler.removeCallbacks(idleReleaseRunnable);
        mainHandler.postDelayed(idleReleaseRunnable, Prefs.getIdleTimeoutMs(this));

        // Debounce redundant binder calls while already holding targetRate.
        if (isHolding && heldRateId == targetRate && (now - lastBoostRequestMs) < 1200L) {
            return;
        }
        lastBoostRequestMs = now;
        acquireHold(targetRate, State.BOOSTED, reason);
    }

    private void acquireHold(int rateId, State nextState, String reason) {
        boolean rateChanged = !isHolding || heldRateId != rateId;
        lastTrigger = reason;
        currentState = nextState;
        if (rateChanged) {
            isHolding = true;
            heldRateId = rateId;
            switchCount++;
            ipcExecutor.execute(() -> {
                boolean ok = OplusRateBridge.holdDisplayRate(rateId, displayToken);
                Log.d(TAG, "HOLD rateId=" + rateId + " (" + Prefs.rateIdToHz(rateId) + "Hz) reason=" + reason + " ok=" + ok);
            });
        }
        updatePillUi();
        notifyListener();
    }

    private void releaseHold(State nextState, String reason) {
        boolean wasHolding = isHolding;
        isHolding = false;
        heldRateId = 0;
        lastTrigger = reason;
        currentState = nextState;
        if (wasHolding) {
            switchCount++;
            ipcExecutor.execute(() -> {
                boolean ok = OplusRateBridge.releaseDisplayRate(displayToken);
                Log.d(TAG, "RELEASE -> 1Hz LTPO reason=" + reason + " ok=" + ok);
            });
        }
        updatePillUi();
        notifyListener();
    }

    private boolean isPackageEligible(String pkg) {
        if (pkg == null || pkg.isEmpty()) return Prefs.isAllApps(this);
        if (Prefs.isSkipCamera(this) && Prefs.isCameraPackage(pkg)) return false;
        if (Prefs.isAllApps(this)) {
            return !Prefs.getExcludedApps(this).contains(pkg);
        }
        // In Selected Apps mode, allow our own app so the user can test immediately, plus armed apps.
        if (pkg.equals(getPackageName())) return true;
        Set<String> armed = Prefs.getArmedApps(this);
        return armed.contains(pkg);
    }

    private volatile int cachedMaxBrightness = -1;

    private int getMaxBrightness() {
        if (cachedMaxBrightness > 0) return cachedMaxBrightness;
        int max = 4095;
        try {
            int resId = getResources().getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android");
            if (resId != 0) {
                int v = getResources().getInteger(resId);
                if (v > 0) max = v;
            }
        } catch (Throwable ignored) {}
        cachedMaxBrightness = max;
        return max;
    }

    private boolean isBlockedByLowBrightness() {
        if (!Prefs.isLowBrightGuard(this)) return false;
        try {
            int max = getMaxBrightness();
            int b = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, max / 2);
            // Threshold is ~12% of the panel's true brightness scale (~500/4095 ≈ ~12 nits on OP15).
            int cutoff = Math.round(max * (Prefs.getLowBrightThreshold(this) / 255f));
            return b < cutoff;
        } catch (Throwable ignored) {
            return false;
        }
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
        gameCache.put(pkg, game);
        return game;
    }

    private void attachTouchSensor() {
        if (wm == null || touchSensorView != null) return;
        try {
            View v = new View(this);
            v.setOnTouchListener((view, event) -> {
                if (event != null && event.getAction() == MotionEvent.ACTION_OUTSIDE) {
                    touchEventCount++;
                    onUserActivity("touch");
                }
                return false;
            });
            // 1x1 pixel at (0,0) sits outside the 176px physical rounded corner,
            // so it never intercepts touches while remaining touchable enough for
            // InputDispatcher to deliver ACTION_OUTSIDE on every touch anywhere on screen.
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    1,
                    1,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
            );
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = 0;
            lp.y = 0;
            wm.addView(v, lp);
            touchSensorView = v;
            Log.i(TAG, "Touch sensor overlay attached");
        } catch (Throwable t) {
            Log.w(TAG, "Failed to attach touch sensor overlay", t);
        }
    }

    private void detachTouchSensor() {
        if (wm != null && touchSensorView != null) {
            try { wm.removeView(touchSensorView); } catch (Throwable ignored) {}
            touchSensorView = null;
        }
    }

    private void syncPillOverlay() {
        if (Prefs.isShowPill(this) && Prefs.isEnabled(this)) {
            attachPillOverlay();
            updatePillUi();
        } else {
            detachPillOverlay();
        }
    }

    private void attachPillOverlay() {
        if (wm == null || statusPillView != null) return;
        try {
            TextView tv = new TextView(this);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            int padH = dp(8);
            int padV = dp(3);
            tv.setPadding(padH, padV, padH, padV);

            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(12));
            bg.setColor(0xB311151C);
            bg.setStroke(dp(1), 0x44FFFFFF);
            tv.setBackground(bg);

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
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
            Log.w(TAG, "Failed to attach status pill", t);
        }
    }

    private void detachPillOverlay() {
        if (wm != null && statusPillView != null) {
            try { wm.removeView(statusPillView); } catch (Throwable ignored) {}
            statusPillView = null;
        }
    }

    private void updatePillUi() {
        TextView tv = statusPillView;
        if (tv == null) return;
        int hz = Prefs.rateIdToHz(Prefs.getPeakRateId(this));
        final String text;
        final int textColor;
        final int strokeColor;
        switch (currentState) {
            case BOOSTED:
                text = hz + " Hz";
                textColor = 0xFFFF4D6A;
                strokeColor = 0x88E5002B;
                break;
            case GAME_HOLD:
                text = hz + " GAME";
                textColor = 0xFFF59E0B;
                strokeColor = 0x88F59E0B;
                break;
            case PARKED_LTPO:
                text = "LTPO";
                textColor = 0xFF4ADE80;
                strokeColor = 0x6622C55E;
                break;
            case SKIPPED_APP:
                text = "STOCK";
                textColor = 0xFF94A3B8;
                strokeColor = 0x4494A3B8;
                break;
            case DIM_GUARD:
                text = "DIM 120";
                textColor = 0xFF60A5FA;
                strokeColor = 0x5560A5FA;
                break;
            default:
                text = "OFF";
                textColor = 0xFF64748B;
                strokeColor = 0x3364748B;
                break;
        }
        // Only touch view if text actually changed — zero redundant redraws while idle!
        if (!text.equals(tv.getText().toString())) {
            tv.setText(text);
            tv.setTextColor(textColor);
            if (tv.getBackground() instanceof GradientDrawable) {
                ((GradientDrawable) tv.getBackground()).setStroke(dp(1), strokeColor);
            }
        }
    }

    private void requestTileSync() {
        try {
            TileService.requestListeningState(this, new ComponentName(this, LtpoTileService.class));
        } catch (Throwable ignored) {}
    }

    private void notifyListener() {
        StateListener l = sListener;
        if (l != null) {
            mainHandler.post(l::onStateChanged);
        }
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private static String shortPkg(String pkg) {
        if (pkg == null) return "";
        int dot = pkg.lastIndexOf('.');
        return (dot >= 0 && dot + 1 < pkg.length()) ? pkg.substring(dot + 1) : pkg;
    }

    // Live telemetry getters for MainActivity
    public State getCurrentState() { return currentState; }
    public boolean isHolding() { return isHolding; }
    public String getCurrentPkg() { return currentPkg; }
    public String getLastTrigger() { return lastTrigger; }
    public long getSwitchCount() { return switchCount; }
    public long getTouchEventCount() { return touchEventCount; }
}
