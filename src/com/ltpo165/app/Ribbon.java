package com.ltpo165.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

/** A fixed fan of curves. Rebuild only on resize, never on a timer. */
final class Ribbon extends View {
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path[] lines = new Path[48];
    private Shader glow, strands;

    private final boolean light;

    Ribbon(Context context, boolean light) {
        super(context);
        this.light = light;
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        if (w <= 0 || h <= 0) {
            glow = null;
            strands = null;
            return;
        }
        glow = new RadialGradient(w * .92f, h * .84f, w * .62f,
                light ? new int[]{0x76ff9260, 0x39ff9c70, 0x00fffaf6}
                        : new int[]{0x72ed3300, 0x30a52309, 0x00202225}, null, Shader.TileMode.CLAMP);
        strands = new LinearGradient(.25f*w, h, w, .6f*h,
                light ? new int[]{0x00ff4526, 0xbbee5422, 0xffef3914, 0xffff8738, 0xffed3d14}
                        : new int[]{0x00ff4526, 0xaaff3821, 0xffff391e, 0xffffb172, 0xffff4d16},
                new float[]{0,.32f,.63f,.86f,1}, Shader.TileMode.CLAMP);
        for (int i=0; i<lines.length; i++) {
            float t = i / (lines.length - 1f);
            Path p = lines[i] = new Path();
            p.moveTo(0, h * (.87f + t*.35f));
            p.cubicTo(w*.38f, h*(1.10f+t*.13f), w*(.50f+t*.14f), h*(1.13f-t*.48f),
                    w*(.69f+t*.09f), h*(.61f+t*.29f));
            p.cubicTo(w*(.81f+t*.08f), h*(.26f+t*.86f), w*.97f, h*(.32f+t*.08f), w*1.12f, h*(.42f-t*.02f));
        }
    }

    @Override protected void onDraw(Canvas c) {
        if (glow == null || strands == null) return;
        ink.setStyle(Paint.Style.FILL);
        ink.setShader(glow);
        c.drawPaint(ink);
        ink.setStyle(Paint.Style.STROKE);
        ink.setShader(strands);
        ink.setStrokeWidth(getResources().getDisplayMetrics().density * .85f);
        for (Path p : lines) c.drawPath(p, ink);
    }
}
