package com.ltpo165.app;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.function.Consumer;
import java.util.function.IntConsumer;

import static android.view.ViewGroup.LayoutParams.*;

abstract class Ui extends Activity {
    Appearance palette;
    LinearLayout root, header, body;

    @Override protected void onCreate(Bundle saved) {
        palette = new Appearance(Appearance.light(this));
        setTheme(palette.light ? R.style.LightTheme : R.style.AppTheme);
        super.onCreate(saved);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        root = column();
        root.setBackgroundColor(palette.page);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = Build.VERSION.SDK_INT >= 30
                    ? insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                            | WindowInsets.Type.ime())
                    : insets.getSystemWindowInsets();
            int gutter = Math.max(dp(16), (view.getWidth() - bars.left - bars.right - dp(540)) / 2);
            view.setPadding(bars.left + gutter, bars.top, bars.right + gutter, bars.bottom);
            return insets;
        });
        header = row();
        header.setMinimumHeight(dp(68));
        root.addView(header, full());
        setContentView(root);
    }

    @Override protected void onStart() {
        super.onStart();
        // Settings may have changed the theme while this activity was in the back stack.
        if (palette.light != Appearance.light(this)) recreate();
    }

    void page(String title) {
        header.addView(iconButton(R.drawable.ic_back, "Back", v -> finish()));
        header.addView(label(title, 22, palette.ink, true), weight());
    }

    void scroll() {
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        body = column();
        body.setPadding(0, dp(4), 0, dp(24));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
    }

    int dp(float x) { return Math.round(x * getResources().getDisplayMetrics().density); }
    LinearLayout.LayoutParams full() { return new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT); }
    LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1); }

    GradientDrawable fill(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    GradientDrawable surface(int color, int radius) {
        GradientDrawable d = fill(color, radius);
        d.setStroke(Math.max(1, dp(.65f)), palette.divider);
        return d;
    }

    void section(String text) {
        TextView heading = label(text.toUpperCase(java.util.Locale.ROOT), 11, palette.secondary, true);
        heading.setLetterSpacing(.12f);
        heading.setPadding(dp(5), dp(20), 0, dp(9));
        heading.setAccessibilityHeading(true);
        body.addView(heading, full());
    }

    void action(View view, int bg, int radius, View.OnClickListener click) {
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(palette.ripple),
                fill(bg, radius), fill(palette.ink, radius)));
        view.setOnClickListener(click);
        view.setFocusable(true);
    }

    LinearLayout row() {
        LinearLayout box = new LinearLayout(this);
        box.setGravity(Gravity.CENTER_VERTICAL);
        return box;
    }

    LinearLayout column() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        return box;
    }

    LinearLayout panel() {
        LinearLayout box = column();
        box.setBackground(surface(palette.panel, 19));
        box.setClipToOutline(true);
        body.addView(box, full());
        return box;
    }

    TextView label(String text, float sp, int color, boolean medium) {
        TextView t = new TextView(this);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(Typeface.create(medium ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        t.setIncludeFontPadding(false);
        t.setLetterSpacing(medium ? -.012f : 0);
        t.setText(text);
        return t;
    }

    void note(LinearLayout parent, String text) {
        TextView t = label(text, 14, palette.secondary, false);
        t.setPadding(dp(8), dp(10), dp(8), dp(12));
        t.setLineSpacing(dp(2), 1);
        parent.addView(t, full());
    }

    void gap(LinearLayout parent, int height) {
        parent.addView(new View(this), MATCH_PARENT, dp(height));
    }

    void divider(LinearLayout parent, int inset) {
        View line = new View(this);
        line.setBackgroundColor(palette.divider);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH_PARENT, dp(.6f));
        lp.setMargins(dp(inset), 0, dp(20), 0);
        parent.addView(line, lp);
    }

    ImageView icon(int id, int color) {
        ImageView image = new ImageView(this);
        image.setImageResource(id);
        image.setColorFilter(color);
        return image;
    }

    ImageView iconButton(int id, String description, View.OnClickListener listener) {
        ImageView button = icon(id, palette.ink);
        button.setContentDescription(description);
        button.setPadding(dp(13), dp(13), dp(13), dp(13));
        button.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        action(button, 0, 24, listener);
        return button;
    }

    LinearLayout item(LinearLayout parent, int icon, String title, String subtitle) {
        LinearLayout r = row();
        r.setMinimumHeight(dp(62));
        r.setPadding(dp(18), dp(9), dp(16), dp(9));
        r.addView(icon(icon, palette.icon), dp(21), dp(21));
        LinearLayout titles = column();
        titles.setPadding(dp(13), 0, dp(8), 0);
        titles.addView(label(title, 16, palette.ink, true));
        if (subtitle != null) {
            gap(titles, 3);
            titles.addView(label(subtitle, 13, palette.secondary, false));
        }
        r.addView(titles, weight());
        parent.addView(r, full());
        return r;
    }

    TextView link(LinearLayout parent, int icon, String title, String sub, View.OnClickListener click) {
        LinearLayout r = item(parent, icon, title, sub);
        TextView detail = label("", 14, palette.secondary, false);
        detail.setMaxWidth(dp(112));
        detail.setPadding(0, 0, dp(6), 0);
        r.addView(detail);
        r.addView(icon(R.drawable.ic_chevron, palette.secondary), dp(18), dp(18));
        action(r, 0, 0, click);
        return detail;
    }

    private static void tick(View v) {
        v.performHapticFeedback(Build.VERSION.SDK_INT >= 34
                ? HapticFeedbackConstants.SEGMENT_TICK : HapticFeedbackConstants.CLOCK_TICK);
    }

    // Keep native checked state, keyboard input and accessibility with a consistent track on OEM skins.
    class Toggle extends CompoundButton {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float fraction;
        private ValueAnimator slide;
        private final android.animation.ArgbEvaluator colors = new android.animation.ArgbEvaluator();

        Toggle(String title, boolean checked) {
            super(Ui.this);
            setContentDescription(title);
            setButtonDrawable(null);
            setBackground(null);
            setPadding(0, 0, 0, 0);
            setChecked(checked);
            setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        }

        @Override public CharSequence getAccessibilityClassName() { return "android.widget.Switch"; }

        @Override public void setChecked(boolean checked) {
            if (isChecked() == checked) return;
            super.setChecked(checked);
            if (slide != null) slide.cancel();
            float target = checked ? 1 : 0;
            if (!isLaidOut() || !ValueAnimator.areAnimatorsEnabled()) {
                fraction = target;
                return;
            }
            slide = ValueAnimator.ofFloat(fraction, target);
            slide.setDuration(215);
            slide.setInterpolator(new android.view.animation.PathInterpolator(.25f, .85f, .3f, 1f));
            slide.addUpdateListener(frame -> {
                fraction = (float) frame.getAnimatedValue();
                invalidate();
            });
            slide.start();
        }

        @Override protected void onDetachedFromWindow() {
            if (slide != null) {
                slide.cancel();
                slide = null;
                fraction = isChecked() ? 1 : 0;
            }
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas c) {
            float y = getHeight() / 2f;
            paint.setColor((int) colors.evaluate(fraction, palette.switchOff, palette.switchOn));
            c.drawRoundRect(0, y - dp(13.5f), getWidth(), y + dp(13.5f), dp(14), dp(14), paint);
            paint.setColor(android.graphics.Color.WHITE);
            float x = dp(13.5f) + fraction * (getWidth() - dp(27));
            float bulge = 4 * fraction * (1 - fraction);
            float ry = dp(10.5f), rx = ry + dp(2) * bulge;
            c.drawRoundRect(x - rx, y - ry, x + rx, y + ry, ry, ry, paint);
        }
    }

    Toggle attachToggle(LinearLayout r, String title, boolean value, Consumer<Boolean> accept) {
        Toggle button = new Toggle(title, value);
        button.setOnClickListener(v -> { tick(v); accept.accept(button.isChecked()); });
        r.addView(button);
        action(r, 0, 0, v -> button.performClick());
        return button;
    }

    Toggle toggle(LinearLayout parent, int icon, String title, String subtitle,
                  boolean value, Consumer<Boolean> accept) {
        return attachToggle(item(parent, icon, title, subtitle), title, value, accept);
    }

    interface TravelListener { void move(float position, float lift); }

    class Choices extends LinearLayout {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final SelectionMotion motion = new SelectionMotion();
        private final ValueAnimator flight = ValueAnimator.ofFloat(0, 1);
        private final int slop = ViewConfiguration.get(Ui.this).getScaledTouchSlop();
        private final int[] colors = new int[33];
        private Shader finish;
        private int selected = -1;
        private float downX, downY;
        private boolean dragging;
        private TravelListener companion;

        Choices(String[] labels, int initial, IntConsumer listener) {
            super(Ui.this);
            setBackground(fill(palette.well, 18));
            setPadding(dp(4), dp(3), dp(4), dp(3));
            setClipToPadding(false);
            setBaselineAligned(false);
            setWillNotDraw(false);
            android.animation.ArgbEvaluator blend = new android.animation.ArgbEvaluator();
            for (int i = 0; i < colors.length; i++) {
                colors[i] = (int) blend.evaluate(i / 32f, palette.secondary, palette.accent);
            }
            flight.setInterpolator(null);
            flight.addUpdateListener(a -> {
                motion.at(a.getAnimatedFraction());
                renderPose();
            });
            for (int i = 0; i < labels.length; i++) {
                int index = i;
                TextView option = label(labels[i], 14, palette.secondary, true);
                option.setGravity(Gravity.CENTER);
                option.setMinimumHeight(dp(48));
                option.setPadding(dp(1), dp(5), dp(1), dp(5));
                option.setOnClickListener(v -> {
                    if (index == selected) return;
                    select(index);
                    tick(v);
                    listener.accept(index);
                });
                option.setFocusable(true);
                LinearLayout.LayoutParams params = weight();
                params.height = MATCH_PARENT;
                addView(option, params);
            }
            select(initial);
        }

        void follow(TravelListener listener) {
            companion = listener;
            renderPose();
        }

        void select(int index) {
            selected = index;
            for (int i = 0; i < getChildCount(); i++) getChildAt(i).setSelected(i == index);
            flight.cancel();
            if (!isLaidOut() || !ValueAnimator.areAnimatorsEnabled()) {
                motion.snap(index);
                renderPose();
                return;
            }
            flight.setDuration(motion.aim(index));
            flight.start();
        }

        private void renderPose() {
            for (int i = 0; i < getChildCount(); i++) {
                TextView item = (TextView) getChildAt(i);
                float focus = Math.max(0, 1 - Math.abs(i - motion.position) * 1.35f);
                int color = colors[Math.round(32 * focus)];
                if (item.getCurrentTextColor() != color) item.setTextColor(color);
                item.setTranslationY(-focus * (dp(1) + dp(4) * motion.lift));
                float scale = 1 + focus * (.035f + .045f * motion.lift);
                item.setScaleX(scale);
                item.setScaleY(scale);
            }
            if (companion != null) companion.move(motion.position, motion.lift);
            invalidate();
        }

        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            super.onSizeChanged(w, h, oldW, oldH);
            finish = new LinearGradient(0, 0, 0, Math.max(h, 1),
                    palette.light ? 0xffffffff : 0xff463c33,
                    palette.light ? 0xfffff3e9 : 0xff332d28, Shader.TileMode.CLAMP);
        }

        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            if (getChildCount() < 2) return;
            float pos = Math.min(getChildCount() - 1, Math.max(0, motion.position));
            int i = Math.min(getChildCount() - 2, (int) pos);
            View a = getChildAt(i), b = getChildAt(i + 1);
            float center = (a.getLeft() + a.getRight()) * .5f
                    + (pos - i) * ((b.getLeft() + b.getRight()) - (a.getLeft() + a.getRight())) * .5f;
            float half = .5f * (a.getWidth() + (pos - i) * (b.getWidth() - a.getWidth()));
            float left = center - half - dp(6) * motion.stretch;
            float right = center + half + dp(6) * motion.stretch;
            float lift = motion.lift * dp(5);
            float top = dp(5) - lift, bottom = getHeight() - dp(5) - lift;
            float r = dp(14) + dp(3) * motion.lift;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(palette.light ? 0x12000000 : 0x45000000);
            float shadow = dp(1.5f) + lift;
            c.drawRoundRect(left, top + shadow, right, bottom + shadow, r, r, paint);
            paint.setColor(0xffffffff);
            paint.setShader(finish);
            c.drawRoundRect(left, top, right, bottom, r, r, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1, dp(.7f)));
            paint.setColor(palette.light ? 0x35b14f1d : 0x50ffb886);
            c.drawRoundRect(left, top, right, bottom, r, r, paint);
            if (getHeight() <= dp(58) && getResources().getConfiguration().fontScale <= 1.25f) {
                paint.setColor(palette.switchOn);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeWidth(dp(2));
                float span = dp(6) + dp(6) * motion.stretch;
                c.drawLine(center - span, bottom - dp(6), center + span, bottom - dp(6), paint);
            }
        }

        // Horizontal drags preview a choice. The service sees only the final committed value.
        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getX();
                    downY = e.getY();
                    dragging = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    float dx = Math.abs(e.getX() - downX);
                    if (dx > slop && dx > Math.abs(e.getY() - downY) * 1.4f) {
                        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                        dragging = true;
                        flight.cancel();
                        preview(e.getX());
                        return true;
                    }
                    break;
            }
            return false;
        }

        private void preview(float x) {
            View a = getChildAt(0), b = getChildAt(getChildCount() - 1);
            float start = (a.getLeft() + a.getRight()) * .5f;
            float width = (b.getLeft() + b.getRight()) * .5f - start;
            if (width == 0) return;
            float value = Math.min(1, Math.max(0, (x - start) / width)) * (getChildCount() - 1);
            motion.snap(value);
            if (ValueAnimator.areAnimatorsEnabled()) motion.lift = .8f;
            renderPose();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!dragging) return super.onTouchEvent(event);
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_MOVE) preview(event.getX());
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                dragging = false;
                if (action == MotionEvent.ACTION_UP) preview(event.getX());
                int index = Math.round(motion.position);
                if (action == MotionEvent.ACTION_UP && index != selected) getChildAt(index).performClick();
                else select(selected);
            }
            return true;
        }

        @Override protected void onDetachedFromWindow() {
            flight.cancel();
            dragging = false;
            motion.snap(selected);
            renderPose();
            super.onDetachedFromWindow();
        }
    }
}
