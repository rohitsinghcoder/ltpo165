package com.ltpo165.app;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.TextView;

public class MotionActivity extends Ui {
    private TextView state;
    private long lastScroll;
    private boolean measuring;
    private final android.view.Window.OnFrameMetricsAvailableListener metrics = (window, frame, dropped) -> {
        if (android.os.Build.VERSION.SDK_INT < 31 || !measuring || lastScroll == 0
                || android.os.SystemClock.uptimeMillis() - lastScroll > 125
                || frame.getMetric(android.view.FrameMetrics.FIRST_DRAW_FRAME) == 1) return;
        MonitorService.frame(frame.getMetric(android.view.FrameMetrics.TOTAL_DURATION),
                frame.getMetric(android.view.FrameMetrics.DEADLINE), dropped);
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
        track.setOnScrollChangeListener((v, x, y, oldX, oldY) -> {
            if (measuring && x != oldX && oldX != 0) lastScroll = android.os.SystemClock.uptimeMillis();
        });
        track.addView(new Scale(), android.view.ViewGroup.LayoutParams.WRAP_CONTENT, dp(220));
        track.post(() -> track.scrollTo(dp(2400), 0));
        body.addView(track, full());
        gap(body, 12);
        note(body, "This shows what the controller requests. ColorOS chooses the actual idle rate, which can stay above 1 Hz at low brightness.");
    }

    private class Scale extends View {
        private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Rect clip = new android.graphics.Rect();
        private final String[] majorLabels = new String[280];
        Scale() {
            super(MotionActivity.this);
            // HorizontalScrollView measures its child with UNSPECIFIED width.
            setMinimumWidth(dp(5660));
            pen.setTextSize(dp(13));
            pen.setStrokeCap(Paint.Cap.ROUND);
            pen.setTextAlign(Paint.Align.CENTER);
            pen.setTypeface(android.graphics.Typeface.MONOSPACE);
            for (int i = 0; i < 280; i += 5) majorLabels[i] = String.valueOf(i);
        }
        @Override protected void onDraw(Canvas c) {
            int first = 0, last = 279;
            if (c.getClipBounds(clip)) {
                float step = 20f * getResources().getDisplayMetrics().density;
                int pad = dp(40);
                first = Math.max(0, (int) ((clip.left - pad) / step) - 2);
                last = Math.min(279, (int) ((clip.right - pad) / step) + 2);
            }
            float midY = dp(96);
            float labelY = dp(198);
            for (int i = first; i <= last; i++) {
                boolean major = (i % 5 == 0);
                float x = dp(i * 20 + 40);
                pen.setColor(major ? palette.accent : palette.secondary);
                pen.setStrokeWidth(dp(major ? 3 : 1.5f));
                float half = dp(major ? 58 : 32) + dp(16) * (float) Math.sin(i * .36);
                c.drawLine(x, midY - half, x, midY + half, pen);
                if (major) c.drawText(majorLabels[i], x, labelY, pen);
            }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (android.os.Build.VERSION.SDK_INT >= 31 && MonitorService.recording()) {
            try {
                getWindow().addOnFrameMetricsAvailableListener(metrics, new android.os.Handler(getMainLooper()));
                measuring = true;
            } catch (IllegalStateException e) {
                android.util.Log.w("LTPO165", "Window frame timing unavailable", e);
            }
        }
        stateListener = Controller.addListener(this::update);
        update();
    }

    @Override protected void onPause() {
        if (measuring) {
            measuring = false;
            lastScroll = 0;
            getWindow().removeOnFrameMetricsAvailableListener(metrics);
            MonitorService.boundary();
        }
        Controller.removeListener(stateListener);
        stateListener = null;
        super.onPause();
    }

    private void update() {
        if (isDestroyed() || isFinishing()) return;
        state.setText(Controller.state(this));
    }
}
