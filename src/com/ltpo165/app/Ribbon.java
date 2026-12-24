package com.ltpo165.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.View;

/** Folded dial. All geometry and lighting are static between size changes. */
final class Ribbon extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path[] folds = new Path[46];
    private final Shader[] shades = new Shader[folds.length];
    private final boolean light;
    private float angle, size = 1;

    void turn(float position, float lift) {
        angle = (position - 1) * 12 + lift * 2;
        size = .94f + position * .06f + .045f * lift;
        invalidate();
    }

    Ribbon(Context context, boolean light) {
        super(context);
        this.light = light;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        if (w <= 0 || h <= 0) return;
        float radius = Math.min(w * .49f, h * .84f);
        float cx = w * .97f, cy = h + .12f * radius;
        int[] colors = light
                ? new int[]{0xffffdcc0, 0xffff9559, 0xffed5320, 0xff9f3317}
                : new int[]{0xffffd8aa, 0xffff8550, 0xffe64c18, 0xff71230f};
        for (int i = 0; i < folds.length; i++) {
            float t = i / (folds.length - 1f);
            double a = Math.PI * (1.01 + .63 * t);
            float x = (float) Math.cos(a), y = (float) Math.sin(a);
            float r = radius * (.76f + .24f * (float) Math.sin(t * 3.9));
            float endX = cx + x * r, endY = cy + y * r;
            float breadth = r * .086f;
            Path p = folds[i] = new Path();
            float inside = .24f + .16f * t;
            p.moveTo(cx + x * r * inside, cy + y * r * inside);
            p.lineTo(endX, endY);
            p.lineTo(endX - (x * .55f + y) * breadth, endY + (x - y * .55f) * breadth);
            p.lineTo(cx + (x * r - y * breadth) * inside, cy + (y * r + x * breadth) * inside);
            p.close();
            shades[i] = new LinearGradient(endX, endY,
                    endX - y * breadth - x * breadth * .042f,
                    endY + x * breadth - y * breadth * .042f,
                    colors, new float[]{0, .19f, .43f, .82f}, Shader.TileMode.CLAMP);
        }
    }

    @Override protected void onDraw(Canvas c) {
        if (folds[0] == null) return;
        c.save();
        float x = getWidth() * .97f;
        float y = getHeight() + Math.min(getWidth() * .49f, getHeight() * .84f) * .12f;
        c.rotate(angle, x, y);
        c.scale(size, size, x, y);
        for (int i = 0; i < folds.length; i++) {
            paint.setShader(shades[i]);
            c.drawPath(folds[i], paint);
        }
        c.restore();
    }
}
