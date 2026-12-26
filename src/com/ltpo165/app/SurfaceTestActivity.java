package com.ltpo165.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Toast;

import static com.ltpo165.app.MonitorStats.*;

/** A known solid background in this window only. Never captures another app's pixels. */
public final class SurfaceTestActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final TrialSave save = new TrialSave(this::finishTrial);
    private int kind, renderHz, modeHz;
    private Reading session;
    private boolean started, ended;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        kind = getIntent().getIntExtra("surface", GRAY);
        if (state != null || (kind != GRAY && kind != LIGHT) || isInMultiWindowMode()) {
            Toast.makeText(this, "Start a new test in full screen.", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        View field = new View(this);
        field.setBackgroundColor(kind == GRAY ? 0xff242424 : 0xffededed);
        field.setContentDescription("Stop display test");
        field.setOnClickListener(v -> end(false));
        setContentView(field);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 30 && getWindow().getInsetsController() != null) {
            getWindow().getInsetsController().hide(WindowInsets.Type.systemBars());
        } else {
            field.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (isFinishing()) return;
        if (!focus && started) {
            end(false);
        } else if (focus && !started) {
            started = true;
            session = MonitorService.beginSurface(WARMUP);
            if (session == null) { end(false); return; }
            main.postDelayed(this::measure, 10_000L);
        }
    }

    private void measure() {
        session = MonitorService.beginSurface(kind);
        if (session == null) { end(false); return; }
        // One read near the end of the still interval. Keep vendor IPC off the UI thread.
        main.postDelayed(() -> new Thread(() -> {
            OplusVrrBridge.Snapshot snapshot = new OplusVrrBridge.Snapshot();
            if (OplusVrrBridge.readSnapshot(snapshot)) {
                main.post(() -> {
                    if (ended) return;
                    renderHz = Math.round(snapshot.renderHz);
                    modeHz = Math.round(snapshot.modeHz);
                });
            }
        }, "ltpo-test-read").start(), TRIAL_MS - 5_000L);
        main.postDelayed(() -> end(true), TRIAL_MS);
    }

    private void end(boolean complete) {
        if (ended) {
            // The measurement has closed. Leaving while SQLite is busy only dismisses the result.
            if (!complete) {
                save.detach();
                if (!isFinishing()) finish();
            }
            return;
        }
        ended = true;
        main.removeCallbacksAndMessages(null);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        MonitorService.endSurface(session, renderHz, modeHz, complete ? save : null);
        if (!complete) save.complete(false);
    }

    private void finishTrial(boolean saved) {
        if (isFinishing() || isDestroyed()) return;
        if (saved) {
            setResult(RESULT_OK, new Intent().putExtra("surface", kind)
                    .putExtra("render", renderHz).putExtra("mode", modeHz)
                    .putExtra("brightness", session.brightness).putExtra("peak", session.mode));
        } else {
            Toast.makeText(this, "Test stopped. No complete reading was saved.", Toast.LENGTH_SHORT).show();
        }
        finish();
    }

    @Override protected void onPause() {
        if (started) end(false);
        super.onPause();
    }

    @Override protected void onDestroy() {
        save.detach();
        if (started && !ended) end(false);
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
