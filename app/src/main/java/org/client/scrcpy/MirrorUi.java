package org.client.scrcpy;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

final class MirrorUi {
    static final int BACKGROUND = 0xff10151c;
    static final int PANEL = 0xff19222c;
    static final int BORDER = 0xff344350;
    static final int TEXT = 0xfff1f6f8;
    static final int SECONDARY = 0xffb1c0cd;
    static final int ACCENT = 0xffa6efdc;
    static final int ACCENT_INK = 0xff102a25;
    static final int ERROR = 0xffffc0b9;

    private final Context context;

    MirrorUi(Context context) {
        this.context = context;
    }

    int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    LinearLayout column() {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    LinearLayout row() {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.HORIZONTAL);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    TextView text(CharSequence title, int size, int color) {
        TextView view = new TextView(context);
        view.setText(title);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    TextView heading(CharSequence title, int size) {
        TextView view = text(title, size, TEXT);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        if (Build.VERSION.SDK_INT >= 28) {
            view.setAccessibilityHeading(true);
        }
        return view;
    }

    Button button(CharSequence label, boolean primary, View.OnClickListener action) {
        Button view = new Button(context);
        view.setText(label);
        view.setAllCaps(false);
        view.setTextSize(14);
        view.setTextColor(primary ? ACCENT_INK : TEXT);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setMinWidth(0);
        view.setMinimumWidth(0);
        view.setMinHeight(dp(48));
        view.setMinimumHeight(dp(48));
        view.setPadding(dp(14), dp(7), dp(14), dp(7));
        view.setStateListAnimator(null);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x34488e86),
                shape(primary ? ACCENT : PANEL, primary ? ACCENT : BORDER, 12), null));
        view.setOnClickListener(action);
        return view;
    }

    LinearLayout card() {
        LinearLayout view = column();
        view.setBackground(shape(PANEL, BORDER, 16));
        view.setPadding(dp(16), dp(14), dp(16), dp(14));
        return view;
    }

    GradientDrawable shape(int fill, int border, int corner) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(corner));
        drawable.setStroke(dp(1), border);
        return drawable;
    }

    EditText input(CharSequence hint, CharSequence value, int inputType) {
        EditText input = new EditText(context);
        input.setSingleLine();
        input.setInputType(inputType);
        input.setText(value);
        input.setHint(hint);
        input.setTextColor(TEXT);
        input.setHintTextColor(SECONDARY);
        input.setTextSize(16);
        input.setMinHeight(dp(52));
        input.setPadding(dp(14), dp(10), dp(14), dp(10));
        input.setBackground(shape(BACKGROUND, BORDER, 12));
        return input;
    }

    void add(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(top);
        parent.addView(child, params);
    }

    void addWeighted(LinearLayout parent, View child, int start) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        params.setMarginStart(dp(start));
        parent.addView(child, params);
    }

    View scrollable(LinearLayout content) {
        return scrollable(content, Gravity.TOP);
    }

    View scrollable(LinearLayout content, int verticalGravity) {
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        FrameLayout wrapper = new FrameLayout(context);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                verticalGravity | Gravity.CENTER_HORIZONTAL);
        wrapper.addView(content, params);
        scroll.addView(wrapper);
        centerContent(wrapper, content, 20, 24);
        return scroll;
    }

    void centerContent(View container, View content, int topPadding, int bottomPadding) {
        content.setPadding(dp(20), dp(topPadding), dp(20), dp(bottomPadding));
        container.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int side = Math.max(dp(20), (right - left - dp(560)) / 2);
            if (content.getPaddingLeft() != side) {
                content.setPadding(side, dp(topPadding), side, dp(bottomPadding));
            }
        });
    }

    void applyWindowInsets(View root) {
        root.setBackgroundColor(BACKGROUND);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        root.requestApplyInsets();
    }
}
