package com.ltpo165.app;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.FrameMetrics;
import android.view.View;
import android.view.Window;
import android.widget.HorizontalScrollView;
import android.widget.TextView;

public class MotionActivity extends Ui {
    private TextView state;
    private final MotionFrameWindow frameWindow = new MotionFrameWindow();
    private volatile boolean measuring;
    private HandlerThread metricsThread;
    private final Window.OnFrameMetricsAvailableListener metrics = (window, frame, dropped) -> {
        if (Build.VERSION.SDK_INT < 31 || !measuring) return;
        long vsync = frame.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP);
        boolean inWindow;
        synchronized (frameWindow) {
            inWindow = frameWindow.contains(vsync);
        }
        if (!inWindow || frame.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1) return;
        MonitorService.frame(frame.getMetric(FrameMetrics.TOTAL_DURATION),
                frame.getMetric(FrameMetrics.DEADLINE), dropped);
    };
    private LtpoEngineService.StateListener stateListener;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        page("Motion test");
        scroll();
        state = label("", 26, palette.ink, true);
        state.setPadding(dp(8), dp(24), dp(8), 0);
        body.addView(state);
        note(body, "Swipe across the scale, then leave the screen still. Watch the controller return to LTPO after your idle delay.");
        gap(body, 16);
        HorizontalScrollView track = new HorizontalScrollView(this);
        track.setBackground(surface(palette.panel, 19));
        track.setClipToOutline(true);
        track.setHorizontalScrollBarEnabled(false);
        track.addView(new Scale(), android.view.ViewGroup.LayoutParams.WRAP_CONTENT, dp(220));
        track.post(() -> {
            // Ignore only the initial positioning. A user can swipe away from x = 0.
            track.scrollTo(dp(2400), 0);
            track.setOnScrollChangeListener((v, x, y, oldX, oldY) -> {
                if (measuring && x != oldX) {
                    long nowNs = System.nanoTime();
                    synchronized (frameWindow) {
                        frameWindow.scroll(nowNs);
                    }
                }
            });
        });
        body.addView(track, full());
        gap(body, 12);
        note(body, "This shows what the controller requests. ColorOS chooses the actual idle rate, which can stay above 1 Hz at low brightness.");
    }

    private class Scale extends View {
        private static final int TICKS = 280;
        private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Rect clip = new android.graphics.Rect();
        private final String[] majorLabels = new String[TICKS];
        private final float[] halfs = new float[TICKS];
        private float stepPx, padPx, midY, labelY, majorStroke, minorStroke;

        Scale() {
            super(MotionActivity.this);
            // HorizontalScrollView measures its child with UNSPECIFIED width.
            setMinimumWidth(dp(5660));
            pen.setTextSize(dp(13));
            pen.setStrokeCap(Paint.Cap.ROUND);
            pen.setTextAlign(Paint.Align.CENTER);
            pen.setTypeface(android.graphics.Typeface.MONOSPACE);
            for (int i = 0; i < TICKS; i += 5) majorLabels[i] = String.valueOf(i);
            precomputeMetrics();
        }

        private void precomputeMetrics() {
            float density = getResources().getDisplayMetrics().density;
            stepPx = 20f * density;
            padPx = Math.round(40f * density);
            midY = Math.round(96f * density);
            labelY = Math.round(198f * density);
            majorStroke = Math.round(3f * density);
            minorStroke = Math.round(1.5f * density);
            float majorBase = Math.round(58f * density);
            float minorBase = Math.round(32f * density);
            float waveAmp = Math.round(16f * density);
            for (int i = 0; i < TICKS; i++) {
                halfs[i] = ((i % 5 == 0) ? majorBase : minorBase)
                        + waveAmp * (float) Math.sin(i * .36);
            }
        }

        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            super.onSizeChanged(w, h, oldW, oldH);
            precomputeMetrics();
        }

        @Override protected void onDraw(Canvas c) {
            int first = 0, last = TICKS - 1;
            if (c.getClipBounds(clip)) {
                first = Math.max(0, (int) ((clip.left - padPx) / stepPx) - 2);
                last = Math.min(TICKS - 1, (int) ((clip.right - padPx) / stepPx) + 2);
            }
            for (int i = first; i <= last; i++) {
                boolean major = (i % 5 == 0);
                float x = padPx + i * stepPx;
                pen.setColor(major ? palette.accent : palette.secondary);
                pen.setStrokeWidth(major ? majorStroke : minorStroke);
                float half = halfs[i];
                c.drawLine(x, midY - half, x, midY + half, pen);
                if (major) c.drawText(majorLabels[i], x, labelY, pen);
            }
        }
    }

    private void stopMetricsThread() {
        HandlerThread thread = metricsThread;
        metricsThread = null;
        if (thread != null) thread.quitSafely();
    }

    @Override protected void onResume() {
        super.onResume();
        synchronized (frameWindow) {
            frameWindow.clear();
        }
        if (Build.VERSION.SDK_INT >= 31 && MonitorService.recording()) {
            try {
                stopMetricsThread();
                HandlerThread thread = new HandlerThread("ltpo-frame-metrics");
                thread.start();
                metricsThread = thread;
                getWindow().addOnFrameMetricsAvailableListener(metrics, new Handler(thread.getLooper()));
                measuring = true;
            } catch (RuntimeException e) {
                stopMetricsThread();
                Log.w("LTPO165", "Window frame timing unavailable", e);
            }
        }
        stateListener = Controller.addListener(this::update);
        update();
    }

    @Override protected void onPause() {
        if (measuring) {
            measuring = false;
            synchronized (frameWindow) {
                frameWindow.clear();
            }
            try {
                getWindow().removeOnFrameMetricsAvailableListener(metrics);
            } catch (IllegalArgumentException | IllegalStateException ignored) {}
            MonitorService.boundary();
        }
        stopMetricsThread();
        Controller.removeListener(stateListener);
        stateListener = null;
        super.onPause();
    }

    @Override protected void onDestroy() {
        stopMetricsThread();
        super.onDestroy();
    }

    private void update() {
        if (isDestroyed() || isFinishing()) return;
        String text = Controller.state(this);
        if (!text.contentEquals(state.getText())) state.setText(text);
    }
}
