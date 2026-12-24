package com.ltpo165.app;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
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
            if (!isLaidOut()) {
                fraction = target;
                return;
            }
            slide = ValueAnimator.ofFloat(fraction, target);
            slide.setDuration(150);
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
            }
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas c) {
            float y = getHeight() / 2f;
            paint.setColor((int) colors.evaluate(fraction, palette.switchOff, palette.switchOn));
            c.drawRoundRect(0, y - dp(13.5f), getWidth(), y + dp(13.5f), dp(14), dp(14), paint);
            paint.setColor(android.graphics.Color.WHITE);
            c.drawCircle(dp(13.5f) + fraction * (getWidth() - dp(27)), y, dp(10.5f), paint);
        }
    }

    Toggle attachToggle(LinearLayout r, String title, boolean value, Consumer<Boolean> accept) {
        Toggle button = new Toggle(title, value);
        button.setOnClickListener(v -> accept.accept(button.isChecked()));
        r.addView(button);
        action(r, 0, 0, v -> button.performClick());
        return button;
    }

    Toggle toggle(LinearLayout parent, int icon, String title, String subtitle,
                  boolean value, Consumer<Boolean> accept) {
        return attachToggle(item(parent, icon, title, subtitle), title, value, accept);
    }

    class Choices extends LinearLayout {
        Choices(String[] labels, int selected, IntConsumer listener) {
            super(Ui.this);
            setBackground(fill(palette.well, 14));
            setPadding(dp(3), dp(3), dp(3), dp(3));
            for (int i = 0; i < labels.length; i++) {
                int index = i;
                TextView option = label(labels[i], 14, palette.ink, true);
                option.setGravity(Gravity.CENTER);
                option.setMinimumHeight(dp(48));
                option.setPadding(dp(1), dp(5), dp(1), dp(5));
                option.setOnClickListener(v -> {
                    if (!option.isSelected()) {
                        select(index);
                        listener.accept(index);
                    }
                });
                option.setFocusable(true);
                LinearLayout.LayoutParams params = weight();
                params.height = MATCH_PARENT;
                addView(option, params);
            }
            select(selected);
        }

        void select(int index) {
            for (int i = 0; i < getChildCount(); i++) {
                TextView item = (TextView) getChildAt(i);
                item.setSelected(i == index);
                item.setTextColor(i == index ? palette.ink : palette.secondary);
                item.setBackground(i == index ? surface(palette.selection, 11) : null);
            }
        }
    }
}
