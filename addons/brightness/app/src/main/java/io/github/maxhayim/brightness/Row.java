package io.github.maxhayim.brightness;

import android.content.Context;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * One settings row: a name with a line saying what it does on the left, its value on the right. OK runs onClick;
 * Left and Right run onStep with -1 or +1, held keys repeat. A row with a bar draws its value as a slider.
 */
final class Row extends LinearLayout {
    interface Step {
        void step(int direction);
    }

    private final TextView label;
    private final TextView value;
    private final TextView desc;
    private final View fill;
    private final View rest;
    private final String labelText;
    private float rangeMin = 0f;
    private float rangeMax = 100f;
    private float rangeCurrent = 0f;

    Row(Context context, String name, String description, boolean bar, Runnable onClick, Step onStep) {
        super(context);
        this.labelText = name;
        float dp = context.getResources().getDisplayMetrics().density;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        int ph = Math.round(16 * dp), pv = Math.round(10 * dp);
        setPadding(ph, pv, ph, pv);
        setBackgroundResource(R.drawable.row_background);
        boolean active = onClick != null || onStep != null;
        setFocusable(active);
        setClickable(onClick != null);
        if (onClick != null) setOnClickListener(v -> onClick.run());
        if (onStep != null) {
            setOnKeyListener((v, code, e) -> {
                if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                if (e.getAction() == KeyEvent.ACTION_DOWN) {
                    onStep.step(code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                    announceValue();
                }
                return true;
            });
        }

        LinearLayout text = new LinearLayout(context);
        text.setOrientation(VERTICAL);
        label = new TextView(context);
        label.setText(name);
        label.setTextSize(17);
        label.setTextColor(0xFFFFFFFF);
        text.addView(label);
        desc = new TextView(context);
        desc.setTextSize(12);
        desc.setTextColor(0xFFB1BAC4);
        desc.setPadding(0, Math.round(2 * dp), Math.round(16 * dp), 0);
        text.addView(desc);
        setDetail(description);
        addView(text, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        if (bar) {
            LinearLayout track = new LinearLayout(context);
            track.setOrientation(HORIZONTAL);
            track.setBackgroundColor(0x33FFFFFF);
            fill = new View(context);
            fill.setBackgroundColor(0xFFF5A524);
            rest = new View(context);
            track.addView(fill, new LayoutParams(0, LayoutParams.MATCH_PARENT, 0f));
            track.addView(rest, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
            FrameLayout holder = new FrameLayout(context);
            holder.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            holder.addView(track, new FrameLayout.LayoutParams(Math.round(200 * dp), Math.round(6 * dp), Gravity.CENTER_VERTICAL));
            LayoutParams hp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            hp.rightMargin = Math.round(16 * dp);
            addView(holder, hp);
        } else {
            fill = rest = null;
        }

        value = new TextView(context);
        value.setTextSize(17);
        value.setTextColor(0xFFC9D1D9);
        value.setGravity(Gravity.END);
        value.setMinWidth(Math.round(90 * dp));
        addView(value, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        if (bar && onStep != null) {
            setAccessibilityDelegate(new AccessibilityDelegate() {
                @Override
                public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName(SeekBar.class.getName());
                    info.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
                            AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, rangeMin, rangeMax, rangeCurrent));
                    info.setScrollable(true);
                    if (rangeCurrent < rangeMax) {
                        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
                    }
                    if (rangeCurrent > rangeMin) {
                        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
                    }
                }

                @Override
                public boolean performAccessibilityAction(View host, int action, Bundle args) {
                    if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
                        onStep.step(1);
                        announceValue();
                        return true;
                    }
                    if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
                        onStep.step(-1);
                        announceValue();
                        return true;
                    }
                    return super.performAccessibilityAction(host, action, args);
                }
            });
        }
    }

    void setDetail(String d) {
        desc.setText(d == null ? "" : d);
        desc.setVisibility(d == null || d.isEmpty() ? GONE : VISIBLE);
    }

    void setValue(String v) {
        value.setText(v);
    }

    /** Visibly differentiates inactive scheduled/TV rows without lowering opacity below WCAG contrast limits. */
    void setMuted(boolean muted) {
        label.setTextColor(muted ? 0xFFB1BAC4 : 0xFFFFFFFF);
        value.setTextColor(muted ? 0xFFB1BAC4 : 0xFFC9D1D9);
    }

    void setRange(int min, int max, int current) {
        this.rangeMin = min;
        this.rangeMax = max;
        this.rangeCurrent = current;
    }

    /** The slider's position, 0 to 1. */
    void setBar(float fraction) {
        if (fill == null) return;
        float f = Math.max(0f, Math.min(1f, fraction));
        rangeCurrent = Math.round(f * 100f);
        ((LayoutParams) fill.getLayoutParams()).weight = f;
        ((LayoutParams) rest.getLayoutParams()).weight = 1f - f;
        fill.requestLayout();
    }

    private void announceValue() {
        CharSequence current = value.getText();
        if (current == null || current.length() == 0) return;
        sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED);
        announceForAccessibility(labelText + ", " + current);
    }
}
