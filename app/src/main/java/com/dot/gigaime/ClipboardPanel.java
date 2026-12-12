package com.dot.gigaime;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** A keyboard-sized view. No dialog or editor takes input focus away from the destination. */
final class ClipboardPanel extends LinearLayout {
    interface Actions {
        void close();
        void paste(List<String> clips, String separator);
    }

    private static final String[] SEPARATORS = {"\n", " ", ", ", ""};
    private final ThemePalette theme;
    private final ClipboardStore store;
    private final Actions actions;
    private final ArrayList<String> selected = new ArrayList<>();
    private boolean pinned, choosing, separators, confirming;
    private int separator;
    private String detail;
    private ListView list;
    private int first, offset;

    ClipboardPanel(Context context, ThemePalette theme, ClipboardStore store, Actions actions) {
        super(context);
        this.theme = theme;
        this.store = store;
        this.actions = actions;
        setOrientation(VERTICAL);
        setBackgroundColor(theme.kbBg);
        setSaveEnabled(false);
        render();
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private String label(int id) { return getResources().getString(id); }
    private GradientDrawable rounded(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(10));
        return shape;
    }

    private TextView text(String title, int size, int color) {
        TextView view = new TextView(getContext());
        view.setText(title);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER);
        view.setIncludeFontPadding(false);
        return view;
    }

    private TextView button(LinearLayout row, String title, float weight, int fill, int ink, Runnable click) {
        TextView b = text(title, 14, ink);
        b.setSingleLine();
        b.setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, TypedValue.COMPLEX_UNIT_SP);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(theme.kbRipple), rounded(fill), null));
        b.setPadding(dp(4), 0, dp(4), 0);
        b.setOnClickListener(v -> { if (v.isAttachedToWindow()) click.run(); });
        b.setFocusable(true);
        LayoutParams lp = new LayoutParams(weight == 0 ? dp(42) : 0, -1, weight);
        if (fill != Color.TRANSPARENT && row.getChildCount() > 0) lp.setMarginStart(dp(5));
        row.addView(b, lp);
        return b;
    }

    private LinearLayout bar() {
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(theme.kbStrip);
        row.setPadding(dp(3), dp(3), dp(3), dp(3));
        addView(row, new LayoutParams(-1, dp(44)));
        return row;
    }

    private void backButton(LinearLayout row, int description, Runnable click) {
        TextView back = button(row, "←", 0, Color.TRANSPARENT, theme.kbInk, click);
        back.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE);
        back.setTextSize(23);
        back.setContentDescription(label(description));
    }

    void back() {
        if (confirming) confirming = false;
        else if (detail != null) detail = null;
        else if (separators) separators = false;
        else if (choosing) { choosing = false; selected.clear(); }
        else { actions.close(); return; }
        render();
    }

    void refresh() {
        ClipboardHistory h = store.history();
        selected.removeIf(item -> !h.contains(item));
        if (detail != null && !h.contains(detail)) {
            detail = null;
            confirming = false;
        }
        render();
    }

    private void render() {
        if (list != null && list.getChildCount() != 0) {
            first = list.getFirstVisiblePosition();
            offset = list.getChildAt(0).getTop() - list.getPaddingTop();
        }
        list = null;
        removeAllViews();
        if (detail != null) showDetail();
        else if (separators) showSeparators();
        else showList();
    }

    private void tab(LinearLayout head, boolean pins, int title, float weight) {
        boolean active = pinned == pins;
        TextView t = button(head, label(title), weight, Color.TRANSPARENT,
            active ? theme.tonalFg : theme.muted, () -> {
                pinned = pins;
                list = null;
                first = offset = 0;
                render();
            });
        t.setSelected(active);
        if (active) {
            GradientDrawable line = new GradientDrawable();
            line.setColor(theme.tonalFg);
            line.setCornerRadius(dp(2));
            line.setBounds(0, 0, dp(58), dp(3));
            t.setCompoundDrawables(null, null, null, line);
            t.setPadding(0, dp(3), 0, 0);
        }
    }

    private void showList() {
        LinearLayout head = bar();
        backButton(head, R.string.clip_back, actions::close);
        tab(head, false, R.string.clip_recent, 1);
        tab(head, true, R.string.clip_pinned, 1.4f);
        TextView select = button(head, label(choosing ? R.string.settings_cancel : R.string.clip_select),
            .89f, Color.TRANSPARENT, theme.tonalFg, () -> {
                choosing = !choosing;
                selected.clear();
                render();
            });
        ClipboardHistory history = store.history();
        if (history.pinned.isEmpty() && history.copies.isEmpty() && !choosing) {
            select.setEnabled(false);
            select.setAlpha(.45f);
        }
        List<String> entries = pinned ? new ArrayList<>(history.pinned) : history.recent();
        if (entries.isEmpty()) {
            LinearLayout empty = new LinearLayout(getContext());
            empty.setOrientation(VERTICAL);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(12), 0, dp(12), 0);
            empty.addView(text(label(pinned ? R.string.clip_no_pins : R.string.clip_empty), 16, theme.kbInk));
            TextView hint = text(label(pinned ? R.string.clip_pin_hint : R.string.clip_empty_hint), 14, theme.muted);
            hint.setPadding(0, dp(5), 0, 0);
            empty.addView(hint);
            addView(empty, new LayoutParams(-1, 0, 1));
        } else {
            list = new ListView(getContext());
            list.setDivider(null);
            list.setDividerHeight(dp(4));
            list.setPadding(dp(6), dp(4), dp(6), dp(4));
            list.setItemsCanFocus(true);
            list.setAdapter(new BaseAdapter() {
                @Override public int getCount() { return entries.size(); }
                @Override public String getItem(int position) { return entries.get(position); }
                @Override public long getItemId(int position) { return position; }
                @Override public View getView(int position, View recycled, ViewGroup parent) {
                    return clipRow(getItem(position), position);
                }
            });
            addView(list, new LayoutParams(-1, 0, 1));
            list.setSelectionFromTop(Math.min(first, entries.size()-1), offset);
        }
        if (choosing) {
            LinearLayout bar = bar();
            button(bar, getResources().getStringArray(R.array.clip_separators)[separator], 1.2f,
                theme.kbKeyPrimary, theme.kbInk, () -> { separators = true; render(); });
            TextView apply = button(bar, getResources().getString(R.string.clip_paste_count, selected.size()),
                1, theme.kbAccent, theme.kbOnAccent, () -> actions.paste(new ArrayList<>(selected), SEPARATORS[separator]));
            apply.setEnabled(!selected.isEmpty());
            apply.setAlpha(selected.isEmpty() ? .45f : 1f);
        }
    }

    private LinearLayout clipRow(String value, int position) {
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setLayoutParams(new ListView.LayoutParams(-1, dp(53)));
        GradientDrawable bg = rounded(theme.kbKeyPrimary);
        row.setBackground(bg);
        int index = selected.indexOf(value);
        TextView item = text(value, 15, theme.kbInk);
        item.setMaxLines(2);
        item.setEllipsize(TextUtils.TruncateAt.END);
        item.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        item.setPadding(dp(12), 0, dp(6), 0);
        item.setBackground(new RippleDrawable(ColorStateList.valueOf(theme.kbRipple), null, rounded(Color.WHITE)));
        item.setOnClickListener(v -> {
            if (!v.isAttachedToWindow()) return;
            if (!choosing) { actions.paste(java.util.Collections.singletonList(value), ""); return; }
            if (!selected.remove(value)) selected.add(value);
            render();
        });
        item.setFocusable(true);
        if (choosing) {
            boolean checked = index >= 0;
            if (checked) bg.setStroke(dp(2), theme.kbAccent);
            TextView mark = text(checked ? String.valueOf(index+1) : "", 13, theme.kbOnAccent);
            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            if (checked) circle.setColor(theme.kbAccent);
            else circle.setStroke(dp(1), theme.muted);
            mark.setBackground(circle);
            LayoutParams lp = new LayoutParams(dp(23), dp(23));
            lp.setMarginStart(dp(11));
            row.addView(mark, lp);
            mark.setOnClickListener(v -> item.performClick());
            mark.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            item.setSelected(checked);
        }
        row.addView(item, new LayoutParams(0, -1, 1));
        if (!choosing) {
            Runnable open = () -> { detail = value; render(); };
            item.setOnLongClickListener(v -> { open.run(); return true; });
            TextView more = button(row, "⋯", 0, Color.TRANSPARENT, theme.muted, open);
            more.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE);
            more.setTextSize(21);
            more.setContentDescription(getResources().getString(R.string.clip_more, position + 1));
        }
        return row;
    }

    private void showDetail() {
        String value = detail;
        LinearLayout head = bar();
        backButton(head, R.string.clip_back_list, this::back);
        TextView title = text(label(confirming ? R.string.clip_delete_title : R.string.clip_detail), 15, theme.kbInk);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title);
        ScrollView scroll = new ScrollView(getContext());
        TextView body = text(confirming ? label(R.string.clip_delete_hint) : value, 15, theme.kbInk);
        body.setGravity(Gravity.START);
        body.setPadding(dp(12), dp(9), dp(12), dp(9));
        scroll.setBackground(rounded(theme.kbKeyPrimary));
        scroll.addView(body);
        LayoutParams lp = new LayoutParams(-1, 0, 1);
        lp.setMargins(dp(6), dp(4), dp(6), dp(4));
        addView(scroll, lp);
        LinearLayout bar = bar();
        if (confirming) {
            button(bar, label(R.string.settings_cancel), 1, Color.TRANSPARENT, theme.tonalFg, this::back);
            button(bar, label(R.string.clip_delete), 1, Color.TRANSPARENT, theme.danger, () -> store.remove(value));
        } else {
            int pin = store.history().pinned.contains(value) ? R.string.clip_unpin : R.string.clip_pin;
            button(bar, label(pin), 1.15f, Color.TRANSPARENT, theme.tonalFg, () -> {
                detail = null;
                store.refresh();
                store.togglePin(value);
            });
            button(bar, label(R.string.clip_delete), 1, Color.TRANSPARENT, theme.danger, () -> { confirming = true; render(); });
            button(bar, label(R.string.clip_paste), 1, theme.kbAccent, theme.kbOnAccent,
                () -> actions.paste(java.util.Collections.singletonList(value), ""));
        }
    }

    private void showSeparators() {
        LinearLayout head = bar();
        backButton(head, R.string.clip_back_list, this::back);
        head.addView(text(label(R.string.clip_separator), 15, theme.kbInk));
        String[] names = getResources().getStringArray(R.array.clip_separators);
        for (int i = 0; i < names.length; i += 2) {
            LinearLayout row = new LinearLayout(getContext());
            row.setPadding(dp(4), dp(3), dp(4), dp(3));
            addView(row, new LayoutParams(-1, 0, 1));
            for (int j = i; j < i + 2; j++) {
                int index = j;
                button(row, names[j], 1, j == separator ? theme.kbAccent : theme.kbKeyPrimary,
                    j == separator ? theme.kbOnAccent : theme.kbInk, () -> {
                        separator = index;
                        separators = false;
                        render();
                    }).setSelected(j == separator);
            }
        }
    }
}
