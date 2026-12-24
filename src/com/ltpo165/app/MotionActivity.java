package com.ltpo165.app;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.TextView;

public class MotionActivity extends Ui {
    private TextView state;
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
        track.setBackground(fill(palette.panel, 24));
        track.setClipToOutline(true);
        track.setHorizontalScrollBarEnabled(false);
        track.addView(new Scale(), dp(5600), dp(260));
        track.post(() -> { if (saved == null) track.scrollTo(dp(2400), 0); });
        panel().addView(track);
        gap(body, 12);
        note(body, "This shows what the controller requests. ColorOS chooses the actual idle rate, which can stay above 1 Hz at low brightness.");
    }

    private class Scale extends View {
        private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Rect clip = new android.graphics.Rect();
        private final String[] majorLabels = new String[280];
        Scale() {
            super(MotionActivity.this);
            pen.setTextSize(dp(15));
            pen.setTextAlign(Paint.Align.CENTER);
            pen.setTypeface(android.graphics.Typeface.MONOSPACE);
            for (int i = 0; i < 280; i += 5) majorLabels[i] = String.valueOf(i);
        }
        @Override protected void onDraw(Canvas c) {
            int first = 0, last = 279;
            if (c.getClipBounds(clip)) {
                int step = Math.max(1, dp(20));
                int pad = dp(40);
                first = Math.max(0, (clip.left - pad) / step - 2);
                last = Math.min(279, (clip.right - pad) / step + 2);
            }
            float midY = dp(117);
            float labelY = dp(235);
            for (int i = first; i <= last; i++) {
                boolean major = (i % 5 == 0);
                float x = dp(i * 20 + 40);
                pen.setColor(major ? palette.accent : 0xff6d6e78);
                pen.setStrokeWidth(dp(major ? 4 : 2));
                float half = dp(major ? 74 : 34) + dp(16) * (float) Math.sin(i * .36);
                c.drawLine(x, midY - half, x, midY + half, pen);
                if (major) c.drawText(majorLabels[i], x, labelY, pen);
            }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        stateListener = Controller.addListener(this::update);
        update();
    }

    @Override protected void onPause() {
        Controller.removeListener(stateListener);
        stateListener = null;
        super.onPause();
    }

    private void update() {
        if (isDestroyed() || isFinishing()) return;
        state.setText(Controller.state(this));
    }
}
