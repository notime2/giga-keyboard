package com.dot.gigaime;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.IOException;

public final class SetupActivity extends Activity {
    static final String PRIVATE_VOICE_DEMO = "com.dot.gigaime.voice_demo";
    private static final String STATE_SCROLL_Y = "scroll_y";
    private static final int IMPORT_DICTIONARY = 8, EXPORT_DICTIONARY = 9;

    private static boolean dictionaryBusy;
    private static SettingsText dictionaryMessage;
    private ThemePalette theme = ThemePalette.LIGHT_INDIGO;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private ScrollView scroll;
    private HeightSeekBar heightSlider;
    private TextView modelPill, modelSub, micPill, micSub, imePill, imeSub;
    private TextView swipeStatus, symbolHoldHint, dictBadge, dictCounts, dictionaryStatus;
    private Switch autoYoSwitch, retroSwitch, adaptiveSwitch, adaptiveSwipeSwitch;
    private ClipboardStore clipboardStore;
    private final Runnable clipboardListener = this::updateClipboardViews;
    private Button retentionButton, clearRecent, clearPinned;
    private TextView autoYoSub, retroSub, adaptiveSub, adaptiveResetStatus;
    private LinearLayout adaptiveStatusBox;
    private TextView adaptiveTapsPill, adaptiveTapsDetail, adaptiveSwipePill, adaptiveSwipeDetail, wordProgress;
    private Button modelButton, microphoneButton, imeSettingsButton, imePickButton;
    private Button importButton, exportButton, clearButton, resetAdaptiveButton;
    private Button[] themeButtons;
    private final PersonalDictionary.Listener dictionaryListener = this::updateDictionaryViews;
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            refreshStatus();
            ui.postDelayed(this, 400);
        }
    };

    private int dp(float x) { return Math.round(x * getResources().getDisplayMetrics().density); }

    private static void set(TextView v, CharSequence s) {
        if (!v.getText().toString().contentEquals(s)) v.setText(s);
    }

    private GradientDrawable rounded(int fill, int stroke, float strokeDp, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) g.setStroke(Math.max(1, dp(strokeDp)), stroke);
        return g;
    }

    private LinearLayout.LayoutParams lp(int w, int h, int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.topMargin = dp(topDp);
        return p;
    }

    private TextView text(LinearLayout parent, String value, int sp, boolean bold, int color, int topDp) {
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(sp);
        v.setTextColor(color);
        v.setLineSpacing(0, 1.18f);
        if (bold) v.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        parent.addView(v, lp(-1, -2, topDp));
        return v;
    }

    private TextView heading(LinearLayout parent, String value, int topDp) {
        TextView v = text(parent, value, 18, true, theme.ink, topDp);
        if (Build.VERSION.SDK_INT >= 28) v.setAccessibilityHeading(true);
        return v;
    }

    private TextView pill() {
        TextView v = new TextView(this);
        v.setTextSize(12);
        v.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        v.setSingleLine();
        v.setGravity(Gravity.CENTER);
        v.setPadding(dp(10), dp(4), dp(10), dp(4));
        return v;
    }

    private void stylePill(TextView v, String label, int bg, int fg) {
        if (label.contentEquals(v.getText()) && v.getTag() != null && (Integer) v.getTag() == bg) return;
        v.setText(label);
        v.setTextColor(fg);
        v.setBackground(rounded(bg, 0, 0, 100));
        v.setTag(bg);
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(rounded(theme.card, theme.line, 1, 20));
        c.setPadding(dp(18), dp(18), dp(18), dp(18));
        parent.addView(c, lp(-1, -2, 14));
        return c;
    }

    private LinearLayout inset(LinearLayout parent, int topDp) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(rounded(theme.inset, theme.insetLine, 1, 12));
        c.setPadding(dp(14), dp(12), dp(14), dp(14));
        parent.addView(c, lp(-1, -2, topDp));
        return c;
    }

    private LinearLayout row(LinearLayout parent, int topDp) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        parent.addView(r, lp(-1, -2, topDp));
        return r;
    }

    private void divider(LinearLayout parent, int topDp) {
        View v = new View(this);
        v.setBackgroundColor(theme.divider);
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        parent.addView(v, lp(-1, Math.max(1, dp(1)), topDp));
    }

    private TextView[] statusRow(LinearLayout parent, String title, int topDp) {
        LinearLayout r = row(parent, topDp);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(16);
        t.setTextColor(theme.ink);
        t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        TextView p = pill();
        r.addView(p, new LinearLayout.LayoutParams(-2, -2));
        TextView sub = text(parent, "", 14, false, theme.muted, 4);
        return new TextView[]{p, sub};
    }

    private void styleButton(Button b, int fill, int stroke, int textColor) {
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(theme.buttonRipple), rounded(fill, stroke, 1, 12), null));
        b.setTextColor(textColor);
    }

    private Button button(LinearLayout parent, String title, int fill, int stroke, int textColor, View.OnClickListener click) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(title);
        b.setTextSize(14);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setStateListAnimator(null);
        b.setMinHeight(dp(46));
        b.setMinimumHeight(dp(46));
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        b.setOnClickListener(click);
        styleButton(b, fill, stroke, textColor);
        LinearLayout.LayoutParams p;
        if (parent.getOrientation() == LinearLayout.HORIZONTAL) {
            p = new LinearLayout.LayoutParams(0, -2, 1);
            if (parent.getChildCount() > 0) p.setMarginStart(dp(10));
        } else {
            p = lp(-1, -2, 10);
        }
        parent.addView(b, p);
        return b;
    }

    private Button primary(LinearLayout parent, String title, View.OnClickListener click) {
        return button(parent, title, theme.accent, theme.accent, Color.WHITE, click);
    }

    private Button tonal(LinearLayout parent, String title, View.OnClickListener click) {
        return button(parent, title, theme.tonalBg, theme.tonalBg, theme.tonalFg, click);
    }

    private Switch toggle(LinearLayout parent, String label, boolean checked, CompoundButton.OnCheckedChangeListener listener) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextSize(16);
        sw.setTextColor(theme.ink);
        sw.setMinHeight(dp(48));
        int[][] states = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(states, new int[]{theme.switchOnThumb, theme.switchOffThumb}));
        sw.setTrackTintList(new ColorStateList(states, new int[]{theme.switchOnTrack, theme.switchOffTrack}));
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener(listener);
        parent.addView(sw, lp(-1, -2, 6));
        return sw;
    }

    @SuppressWarnings("deprecation") // Legacy bar colors and icon flags are needed on older Android.
    private void configureSystemBars() {
        Window window = getWindow();
        if (window == null) return;
        int drawBars = WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS;
        window.setFlags(drawBars, drawBars
            | WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
            | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        boolean darkNavIcons = !theme.dark && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1;
        window.setBackgroundDrawable(new ColorDrawable(theme.page));
        window.setStatusBarColor(theme.page);
        window.setNavigationBarColor(theme.dark ? theme.page : (darkNavIcons ? theme.page : theme.ink));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.setNavigationBarDividerColor(Color.TRANSPARENT);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.setNavigationBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            var controller = window.getInsetsController();
            if (controller != null) {
                int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(theme.dark ? 0 : mask, mask);
            }
        } else {
            View decor = window.getDecorView();
            int flags = decor.getSystemUiVisibility();
            int statusFlag = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            int navFlag = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            flags = theme.dark ? (flags & ~statusFlag) : (flags | statusFlag);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                flags = darkNavIcons ? (flags | navFlag) : (flags & ~navFlag);
            }
            decor.setSystemUiVisibility(flags);
        }
    }

    private void styleChoice(Button button, boolean selected) {
        int fill = selected ? theme.accent : theme.tonalBg;
        styleButton(button, fill, fill, selected ? Color.WHITE : theme.tonalFg);
        button.setSelected(selected);
    }

    private void styleThemeButtons() {
        if (themeButtons == null) return;
        int mode = SwipePrefs.themeMode(this);
        for (int i = 0; i < themeButtons.length; i++) styleChoice(themeButtons[i], i == mode);
    }

    private void selectTheme(int mode) {
        if (mode == SwipePrefs.themeMode(this)) return;
        SwipePrefs.themeMode(this, mode);
        if (SwipePrefs.theme(this) != theme) {
            recreate();
        } else {
            styleThemeButtons();
        }
    }

    private static void enabledLook(View v, boolean on) {
        v.setEnabled(on);
        v.setAlpha(on ? 1f : 0.48f);
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    /** 0: not enabled in Android, 1: enabled but another keyboard is active, 2: active. */
    private int keyboardState() {
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        String own = getPackageName();
        boolean enabled = false;
        for (InputMethodInfo info : imm.getEnabledInputMethodList()) {
            if (own.equals(info.getPackageName())) { enabled = true; break; }
        }
        if (!enabled) return 0;
        String current = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        return current != null && current.startsWith(own + "/") ? 2 : 1;
    }

    @Override protected void onCreate(Bundle state) {
        theme = SwipePrefs.theme(this);
        setTheme(theme.dark ? android.R.style.Theme_Material_NoActionBar
            : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(state);
        SwipePrefs.initKeyVibration(this);
        PersonalDictionary.warm(this);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setBackgroundColor(theme.page);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                var bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return WindowInsets.CONSUMED;
        });
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(20), dp(16), dp(28));
        scroll.addView(content);

        buildHero(content);
        buildSetupCard(content);
        buildMicCard(content);
        buildSwipeCard(content);
        buildClipboardCard(content);
        buildDictionaryCard(content);
        buildGuideCard(content);

        content.setFocusableInTouchMode(true);
        content.requestFocus();
        setContentView(scroll);
        configureSystemBars();
        scroll.requestApplyInsets();
        if (state != null && state.containsKey(STATE_SCROLL_Y)) {
            int savedY = state.getInt(STATE_SCROLL_Y);
            scroll.post(() -> scroll.scrollTo(0, savedY));
        }
        PersonalDictionary.addListener(dictionaryListener);
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (scroll != null) outState.putInt(STATE_SCROLL_Y, scroll.getScrollY());
    }

    private void buildHero(LinearLayout content) {
        LinearLayout hero = row(content, 4);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.keyboard_icon);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        hero.addView(icon, new LinearLayout.LayoutParams(dp(56), dp(56)));
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(14), 0, 0, 0);
        LinearLayout titleRow = row(column, 0);
        TextView title = new TextView(this);
        title.setText(getString(R.string.app_name));
        title.setTextSize(24);
        title.setTextColor(theme.ink);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        titleRow.addView(title, new LinearLayout.LayoutParams(-2, -2));
        String version = versionName();
        if (!version.isEmpty()) {
            TextView badge = pill();
            stylePill(badge, "v" + version, theme.grayBg, theme.grayFg);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, -2);
            bp.setMarginStart(dp(8));
            titleRow.addView(badge, bp);
        }
        text(column, getString(R.string.settings_intro), 14, false, theme.muted, 4);
        hero.addView(column, new LinearLayout.LayoutParams(0, -2, 1));
    }

    private void buildSetupCard(LinearLayout content) {
        LinearLayout card = card(content);
        heading(card, getString(R.string.settings_setup), 0);
        text(card, getString(R.string.settings_setup_intro), 14, false, theme.muted, 4);

        TextView[] model = statusRow(card, getString(R.string.settings_model_step), 16);
        modelPill = model[0];
        modelSub = model[1];
        modelButton = primary(card, getString(R.string.settings_model_download), v -> {
            ModelStore.download(this);
            ui.removeCallbacks(refresh);
            refresh.run();
        });
        divider(card, 16);

        TextView[] mic = statusRow(card, getString(R.string.settings_mic_step), 16);
        micPill = mic[0];
        micSub = mic[1];
        microphoneButton = primary(card, getString(R.string.settings_mic_allow), v ->
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 7));
        divider(card, 16);

        TextView[] ime = statusRow(card, getString(R.string.settings_ime_step), 16);
        imePill = ime[0];
        imeSub = ime[1];
        imeSettingsButton = tonal(card, getString(R.string.settings_ime_open), v ->
            startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)));
        imePickButton = tonal(card, getString(R.string.settings_ime_pick), v ->
            getSystemService(InputMethodManager.class).showInputMethodPicker());
    }

    private void buildMicCard(LinearLayout content) {
        LinearLayout card = card(content);
        heading(card, getString(R.string.settings_mic_key), 0);
        toggle(card, getString(R.string.settings_mic_left), SwipePrefs.micLeft(this),
            (v, checked) -> SwipePrefs.micLeft(this, checked));
        Switch highlight = toggle(card, getString(R.string.settings_mic_highlight), SwipePrefs.micHighlight(this), null);
        Switch soft = toggle(card, getString(R.string.settings_mic_soft), SwipePrefs.micSoft(this),
            (v, checked) -> SwipePrefs.micSoft(this, checked));
        soft.setPaddingRelative(dp(16), 0, 0, 0);
        enabledLook(soft, highlight.isChecked());
        highlight.setOnCheckedChangeListener((v, checked) -> {
            SwipePrefs.micHighlight(this, checked);
            enabledLook(soft, checked);
        });
    }

    private TextView[] compactStatusRow(LinearLayout parent, String title, int topDp) {
        LinearLayout r = row(parent, topDp);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(14);
        t.setTextColor(theme.ink);
        t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        TextView p = pill();
        r.addView(p, new LinearLayout.LayoutParams(-2, -2));
        TextView sub = text(parent, "", 13, false, theme.muted, 4);
        return new TextView[]{p, sub};
    }

    private void warmAdaptiveSummaries() {
        if (SwipePrefs.wordPersonalization(this)) WordProfileStore.get(this).warm();
        if (AdaptiveTouchStore.cachedSummary() == null) {
            AdaptiveTouchStore.loadAsync(this, loaded -> ui.post(this::updateAdaptiveStatusViews));
        }
        if (AdaptiveSwipeStore.cachedSummary() == null) {
            AdaptiveSwipeStore.loadAsync(this, loaded -> ui.post(this::updateAdaptiveStatusViews));
        }
    }

    private void updateAdaptiveStatusViews() {
        if (adaptiveTapsPill == null || adaptiveSwipePill == null) return;
        boolean wordsOn = SwipePrefs.wordPersonalization(this);
        WordProfile ru = wordsOn ? WordProfileStore.get(this).profile(true) : null;
        if (ru != null) {
            int n = ru.styleCount();
            set(wordProgress, n < RussianStyleModel.MIN_WORDS
                ? getString(R.string.settings_word_learning, n, RussianStyleModel.MIN_WORDS)
                : getResources().getQuantityString(R.plurals.settings_word_progress, n, n));
        }
        wordProgress.setVisibility(ru == null ? View.GONE : View.VISIBLE);
        boolean ac = SwipePrefs.autocorrect(this);
        boolean on = ac && SwipePrefs.adaptiveTouch(this);
        boolean swipeOn = SwipePrefs.adaptiveSwipe(this);
        if (adaptiveStatusBox != null) adaptiveStatusBox.setAlpha(ac || swipeOn ? 1f : 0.62f);

        AdaptiveTouchModel.Summary tap = AdaptiveTouchStore.cachedSummary();
        if (tap == null) tap = AdaptiveTouchModel.Summary.EMPTY;
        AdaptiveSwipeModel.Summary swipe = AdaptiveSwipeStore.cachedSummary();
        if (swipe == null) swipe = AdaptiveSwipeModel.Summary.EMPTY;

        if (!on) {
            stylePill(adaptiveTapsPill, getString(R.string.settings_adaptive_state_off), theme.grayBg, theme.grayFg);
            set(adaptiveTapsDetail, tap.hasData()
                ? getString(R.string.settings_adaptive_taps_off_saved, tap.taps)
                : getString(R.string.settings_adaptive_taps_off_empty));
        } else {
            switch (tap.state) {
                case AdaptiveTouchModel.Summary.STATE_ACTIVE:
                    stylePill(adaptiveTapsPill, getString(R.string.settings_adaptive_state_active), theme.greenBg, theme.greenFg);
                    set(adaptiveTapsDetail, tap.regime == 1
                        ? getString(R.string.settings_adaptive_taps_active_r2, tap.taps, tap.rmsPercent)
                        : getString(R.string.settings_adaptive_taps_active, tap.taps, tap.rmsPercent));
                    break;
                case AdaptiveTouchModel.Summary.STATE_COLLECTING:
                    stylePill(adaptiveTapsPill, getString(R.string.settings_adaptive_state_learning), theme.amberBg, theme.amberFg);
                    set(adaptiveTapsDetail, getString(R.string.settings_adaptive_taps_learning,
                        Math.min(tap.taps, AdaptiveTouchModel.MIN_ACTIVE_TAPS), AdaptiveTouchModel.MIN_ACTIVE_TAPS,
                        Math.min(tap.sessions, AdaptiveTouchModel.MIN_ACTIVE_SESSIONS), AdaptiveTouchModel.MIN_ACTIVE_SESSIONS));
                    break;
                case AdaptiveTouchModel.Summary.STATE_STOCK_CLEAN:
                    stylePill(adaptiveTapsPill, getString(R.string.settings_adaptive_state_stock), theme.grayBg, theme.grayFg);
                    set(adaptiveTapsDetail, getString(R.string.settings_adaptive_taps_clean, tap.taps));
                    break;
                case AdaptiveTouchModel.Summary.STATE_PAUSED:
                    stylePill(adaptiveTapsPill, getString(R.string.settings_adaptive_state_stock), theme.amberBg, theme.amberFg);
                    set(adaptiveTapsDetail, getString(R.string.settings_adaptive_taps_paused, tap.taps));
                    break;
                default:
                    stylePill(adaptiveTapsPill, getString(R.string.settings_adaptive_state_empty), theme.grayBg, theme.grayFg);
                    set(adaptiveTapsDetail, getString(R.string.settings_adaptive_taps_empty,
                        AdaptiveTouchModel.MIN_ACTIVE_TAPS, AdaptiveTouchModel.MIN_ACTIVE_SESSIONS));
                    break;
            }
        }
        if (!swipeOn) {
            stylePill(adaptiveSwipePill, getString(R.string.settings_adaptive_state_off), theme.grayBg, theme.grayFg);
            set(adaptiveSwipeDetail, swipe.hasData()
                ? getString(R.string.settings_adaptive_swipe_off_saved, swipe.swipes)
                : getString(R.string.settings_adaptive_swipe_off_empty));
        } else if (swipe.russianPath) {
            if (swipe.state == AdaptiveSwipeModel.Summary.STATE_ACTIVE) {
                stylePill(adaptiveSwipePill, getString(R.string.settings_adaptive_state_active), theme.greenBg, theme.greenFg);
                set(adaptiveSwipeDetail, getResources().getQuantityString(R.plurals.settings_path_count, swipe.swipes, swipe.swipes));
            } else if (swipe.state == AdaptiveSwipeModel.Summary.STATE_COLLECTING) {
                stylePill(adaptiveSwipePill, getString(R.string.settings_adaptive_state_learning), theme.amberBg, theme.amberFg);
                set(adaptiveSwipeDetail, getString(R.string.settings_path_learning, swipe.swipes, RussianSwipeAdapter.MIN_PATHS));
            } else {
                stylePill(adaptiveSwipePill, getString(R.string.settings_path_standard), theme.grayBg, theme.grayFg);
                set(adaptiveSwipeDetail, getResources().getQuantityString(R.plurals.settings_path_count, swipe.swipes, swipe.swipes));
            }
        } else {
            int minSwipes = AdaptiveSwipeModel.MIN_ACTIVE_ANCHORS / 2;
            int minSingleSwipes = AdaptiveSwipeModel.MIN_SINGLE_SESSION_ANCHORS / 2;
            switch (swipe.state) {
                case AdaptiveSwipeModel.Summary.STATE_ACTIVE:
                    stylePill(adaptiveSwipePill, getString(R.string.settings_adaptive_state_active), theme.greenBg, theme.greenFg);
                    set(adaptiveSwipeDetail, swipe.regime == 1
                        ? getString(R.string.settings_adaptive_swipe_active_r2, swipe.swipes, swipe.rmsPercent)
                        : getString(R.string.settings_adaptive_swipe_active, swipe.swipes, swipe.rmsPercent));
                    break;
                case AdaptiveSwipeModel.Summary.STATE_COLLECTING:
                    stylePill(adaptiveSwipePill, getString(R.string.settings_adaptive_state_learning), theme.amberBg, theme.amberFg);
                    if (swipe.swipes >= minSwipes && swipe.sessions < AdaptiveSwipeModel.MIN_ACTIVE_SESSIONS) {
                        set(adaptiveSwipeDetail, getString(R.string.settings_adaptive_swipe_learning_session,
                            Math.min(swipe.swipes, minSingleSwipes), minSingleSwipes));
                    } else {
                        set(adaptiveSwipeDetail, getString(R.string.settings_adaptive_swipe_learning,
                            Math.min(swipe.swipes, minSwipes), minSwipes,
                            Math.min(swipe.sessions, AdaptiveSwipeModel.MIN_ACTIVE_SESSIONS), AdaptiveSwipeModel.MIN_ACTIVE_SESSIONS));
                    }
                    break;
                case AdaptiveSwipeModel.Summary.STATE_STOCK_CLEAN:
                    stylePill(adaptiveSwipePill, getString(R.string.settings_adaptive_state_stock), theme.grayBg, theme.grayFg);
                    set(adaptiveSwipeDetail, getString(R.string.settings_adaptive_swipe_clean, swipe.swipes));
                    break;
                case AdaptiveSwipeModel.Summary.STATE_PAUSED:
                    stylePill(adaptiveSwipePill, getString(R.string.settings_adaptive_state_stock), theme.amberBg, theme.amberFg);
                    set(adaptiveSwipeDetail, getString(R.string.settings_adaptive_swipe_paused, swipe.swipes));
                    break;
                default:
                    stylePill(adaptiveSwipePill, getString(R.string.settings_adaptive_state_empty), theme.grayBg, theme.grayFg);
                    set(adaptiveSwipeDetail, getString(R.string.settings_path_learning, 0, RussianSwipeAdapter.MIN_PATHS));
                    break;
            }
        }
        enabledLook(resetAdaptiveButton, on || swipeOn || tap.hasData() || swipe.hasData());
    }

    private void updateAutocorrectViews() {
        if (autoYoSwitch == null) return;
        boolean ac = SwipePrefs.autocorrect(this);
        enabledLook(autoYoSwitch, ac);
        autoYoSub.setAlpha(ac ? 1f : 0.48f);
        enabledLook(retroSwitch, ac);
        retroSub.setAlpha(ac ? 1f : 0.48f);
        enabledLook(adaptiveSwitch, ac);
        adaptiveSub.setAlpha(ac ? 1f : 0.48f);
        adaptiveSwipeSwitch.setChecked(SwipePrefs.adaptiveSwipe(this));
        updateAdaptiveStatusViews();
    }

    private void buildSwipeCard(LinearLayout content) {
        LinearLayout card = card(content);
        heading(card, getString(R.string.settings_swipe), 0);
        toggle(card, getString(R.string.settings_swipe_enable), SwipePrefs.enabled(this),
            (v, checked) -> SwipePrefs.enabled(this, checked));
        toggle(card, getString(R.string.settings_space_swipe_language), SwipePrefs.spaceSwipeLanguage(this),
            (v, checked) -> SwipePrefs.spaceSwipeLanguage(this, checked));
        text(card, getString(R.string.settings_space_swipe_language_hint), 14, false, theme.muted, 4);
        toggle(card, getString(R.string.settings_next_word), SwipePrefs.nextWordSuggestions(this),
            (v, checked) -> SwipePrefs.nextWordSuggestions(this, checked));
        text(card, getString(R.string.settings_next_word_hint), 14, false, theme.muted, 4);
        toggle(card, getString(R.string.settings_profanity_filter), SwipePrefs.profanityFilter(this),
            (v, checked) -> SwipePrefs.profanityFilter(this, checked));
        text(card, getString(R.string.settings_profanity_filter_hint), 14, false, theme.muted, 4);
        toggle(card, getString(R.string.settings_word_personalization), SwipePrefs.wordPersonalization(this),
            (v, checked) -> {
                SwipePrefs.wordPersonalization(this, checked);
                if (checked) WordProfileStore.get(this).warm();
                updateAdaptiveStatusViews();
            });
        text(card, getString(R.string.settings_word_personalization_hint), 14, false, theme.muted, 4);
        wordProgress = text(card, "", 13, true, theme.tonalFg, 8);
        wordProgress.setVisibility(View.GONE);
        tonal(card, getString(R.string.settings_word_reset), v -> new AlertDialog.Builder(this)
            .setTitle(R.string.settings_word_reset_title)
            .setMessage(R.string.settings_word_reset_body)
            .setNegativeButton(R.string.settings_cancel, null)
            .setPositiveButton(R.string.settings_word_reset_action, (dialog, which) -> {
                WordProfileStore.reset(this, done -> Toast.makeText(this,
                    done ? R.string.settings_word_reset_done : R.string.settings_word_reset_failed,
                    Toast.LENGTH_SHORT).show());
            }).show());
        toggle(card, getString(R.string.settings_autocorrect), SwipePrefs.autocorrect(this), (v, checked) -> {
            SwipePrefs.autocorrect(this, checked);
            updateAutocorrectViews();
        });
        text(card, getString(R.string.settings_autocorrect_hint), 14, false, theme.muted, 4);
        LinearLayout autocorrectSub = new LinearLayout(this);
        autocorrectSub.setOrientation(LinearLayout.VERTICAL);
        autocorrectSub.setPaddingRelative(dp(16), 0, 0, 0);
        card.addView(autocorrectSub, lp(-1, -2, 2));
        autoYoSwitch = toggle(autocorrectSub, getString(R.string.settings_auto_yo), SwipePrefs.autoYo(this),
            (v, checked) -> SwipePrefs.autoYo(this, checked));
        autoYoSub = text(autocorrectSub, getString(R.string.settings_auto_yo_hint), 14, false, theme.muted, 4);
        retroSwitch = toggle(autocorrectSub, getString(R.string.settings_retroactive_repair), SwipePrefs.retroactiveRepair(this),
            (v, checked) -> SwipePrefs.retroactiveRepair(this, checked));
        retroSub = text(autocorrectSub, getString(R.string.settings_retroactive_repair_hint), 14, false, theme.muted, 4);
        adaptiveSwitch = toggle(autocorrectSub, getString(R.string.settings_adaptive_touch), SwipePrefs.adaptiveTouch(this),
            (v, checked) -> {
                SwipePrefs.adaptiveTouch(this, checked);
                updateAutocorrectViews();
            });
        adaptiveSub = text(autocorrectSub, getString(R.string.settings_adaptive_touch_hint), 14, false, theme.muted, 4);
        adaptiveSwipeSwitch = toggle(card, getString(R.string.settings_adaptive_swipe),
            SwipePrefs.adaptiveSwipe(this), (v, checked) -> {
                // A refresh of an inherited value is not a new opt-in.
                if (checked == SwipePrefs.adaptiveSwipe(this)) return;
                SwipePrefs.adaptiveSwipe(this, checked);
                updateAdaptiveStatusViews();
            });
        text(card, getString(R.string.settings_adaptive_swipe_hint), 14, false, theme.muted, 4);
        adaptiveStatusBox = inset(card, 8);
        TextView[] tapRow = compactStatusRow(adaptiveStatusBox, getString(R.string.settings_adaptive_taps_label), 0);
        adaptiveTapsPill = tapRow[0];
        adaptiveTapsDetail = tapRow[1];
        divider(adaptiveStatusBox, 10);
        TextView[] swipeRow = compactStatusRow(adaptiveStatusBox, getString(R.string.settings_adaptive_swipe_label), 10);
        adaptiveSwipePill = swipeRow[0];
        adaptiveSwipeDetail = swipeRow[1];
        resetAdaptiveButton = tonal(card, getString(R.string.settings_adaptive_touch_reset), v -> {
            SwipePrefs.bumpAdaptiveTouchReset(this);
            int gen = SwipePrefs.adaptiveTouchResetGen(this);
            AdaptiveTouchStore.clear(this, gen);
            AdaptiveSwipeStore.clear(this, gen);
            set(adaptiveResetStatus, getString(R.string.settings_adaptive_touch_reset_done));
            adaptiveResetStatus.setVisibility(View.VISIBLE);
            Toast.makeText(this, R.string.settings_adaptive_touch_reset_done, Toast.LENGTH_SHORT).show();
            updateAutocorrectViews();
        });
        adaptiveResetStatus = text(card, "", 14, false, theme.ink, 8);
        adaptiveResetStatus.setBackground(rounded(theme.tonalBg, theme.tonalBg, 0, 12));
        adaptiveResetStatus.setPadding(dp(14), dp(10), dp(14), dp(10));
        adaptiveResetStatus.setVisibility(View.GONE);
        adaptiveResetStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        updateAutocorrectViews();
        toggle(card, getString(R.string.settings_delete_words), SwipePrefs.deleteWords(this),
            (v, checked) -> SwipePrefs.deleteWords(this, checked));
        text(card, getString(R.string.settings_delete_words_hint), 14, false, theme.muted, 4);
        toggle(card, getString(R.string.settings_swipe_delete_word), SwipePrefs.swipeDeleteWord(this),
            (v, checked) -> SwipePrefs.swipeDeleteWord(this, checked));
        text(card, getString(R.string.settings_swipe_delete_word_hint), 14, false, theme.muted, 4);
        toggle(card, getString(R.string.settings_number_row), SwipePrefs.numberRow(this),
            (v, checked) -> SwipePrefs.numberRow(this, checked));
        boolean symbolsOn = SwipePrefs.letterSymbols(this);
        final Switch[] prominentSymbols = new Switch[1];
        final TextView[] prominentSub = new TextView[1];
        toggle(card, getString(R.string.settings_letter_symbols), symbolsOn, (v, checked) -> {
            SwipePrefs.letterSymbols(this, checked);
            enabledLook(prominentSymbols[0], checked);
            prominentSub[0].setAlpha(checked ? 1f : 0.48f);
        });
        text(card, getString(R.string.settings_letter_symbols_hint), 14, false, theme.muted, 4);
        prominentSymbols[0] = toggle(card, getString(R.string.settings_prominent_symbols), SwipePrefs.prominentLetterSymbols(this),
            (v, checked) -> SwipePrefs.prominentLetterSymbols(this, checked));
        prominentSub[0] = text(card, getString(R.string.settings_prominent_symbols_hint), 14, false, theme.muted, 4);
        enabledLook(prominentSymbols[0], symbolsOn);
        prominentSub[0].setAlpha(symbolsOn ? 1f : 0.48f);
        toggle(card, getString(R.string.settings_key_preview), SwipePrefs.keyPreview(this),
            (v, checked) -> SwipePrefs.keyPreview(this, checked));
        text(card, getString(R.string.settings_key_preview_hint), 14, false, theme.muted, 4);
        buildKeyVibration(card);
        buildSymbolHold(card);
        text(card, getString(R.string.settings_theme), 16, true, theme.ink, 12);
        LinearLayout themeRowTop = row(card, 8);
        LinearLayout themeRowBottom = row(card, 8);
        themeButtons = new Button[]{
            tonal(themeRowTop, getString(R.string.settings_theme_system), v -> selectTheme(ThemePalette.SYSTEM)),
            tonal(themeRowTop, getString(R.string.settings_theme_light), v -> selectTheme(ThemePalette.LIGHT)),
            tonal(themeRowBottom, getString(R.string.settings_theme_dark), v -> selectTheme(ThemePalette.DARK)),
            tonal(themeRowBottom, "AMOLED", v -> selectTheme(ThemePalette.AMOLED))
        };
        for (Button b : themeButtons) b.setSingleLine(true);
        styleThemeButtons();
        HeightSeekBar height = new HeightSeekBar();
        heightSlider = height;
        height.setId(View.generateViewId());
        height.setMin(SwipePrefs.MIN_KEY_HEIGHT_DP);
        height.setMax(SwipePrefs.MAX_KEY_HEIGHT_DP);
        height.setProgress(SwipePrefs.keyboardHeightDp(this));
        styleSlider(height);
        text(card, getString(R.string.settings_height), 16, true, theme.ink, 12).setLabelFor(height.getId());
        card.addView(height, lp(-1, -2, 0));
        text(card, getString(R.string.settings_height_hint), 14, false, theme.muted, 0);
        text(card, getString(R.string.settings_demo_intro), 14, false, theme.muted, 8);

        EditText scratch = new EditText(this);
        scratch.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        scratch.setId(R.id.voice_demo);
        scratch.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        scratch.setPrivateImeOptions(PRIVATE_VOICE_DEMO);
        // Demo text is discarded when Activity is destroyed, not saved in a Bundle.
        scratch.setSaveEnabled(false);
        scratch.setHint(R.string.settings_demo_hint);
        scratch.setHintTextColor(theme.inputHint);
        scratch.setTextColor(theme.ink);
        scratch.setTextSize(16);
        scratch.setMinHeight(dp(52));
        scratch.setPadding(dp(14), dp(12), dp(14), dp(12));
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_focused}, rounded(theme.inputBg, theme.accent, 2, 12));
        background.addState(new int[]{}, rounded(theme.inputBg, theme.inputStroke, 1, 12));
        scratch.setBackground(background);
        card.addView(scratch, lp(-1, -2, 12));

        swipeStatus = text(card, "", 14, false, theme.muted, 10);
        swipeStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    }

    private void styleSlider(SeekBar slider) {
        slider.setMinimumHeight(dp(48));
        slider.setThumbTintList(ColorStateList.valueOf(theme.switchOnThumb));
        slider.setProgressTintList(ColorStateList.valueOf(theme.accent));
        slider.setProgressBackgroundTintList(ColorStateList.valueOf(theme.switchOffTrack));
    }

    private void buildKeyVibration(LinearLayout card) {
        SwipePrefs.PressDuration option = SwipePrefs.KEY_VIBRATION;
        Switch enabled = toggle(card, getString(R.string.settings_key_vibration), option.enabled(this), null);
        TextView hint = text(card, "", 14, false, theme.muted, 4);
        LinearLayout modes = row(card, 8);
        Button system = tonal(modes, getString(R.string.settings_vibration_system), null);
        Button manual = tonal(modes, getString(R.string.settings_vibration_manual), null);
        LinearLayout duration = durationControls(card, option, R.string.settings_vibration_duration);
        Button mechanical = tonal(card, getString(R.string.settings_vibration_mechanical), null);
        TextView mechanicalHint = text(card, getString(R.string.settings_vibration_mechanical_note), 14, false, theme.muted, 4);
        Runnable refreshMode = () -> {
            boolean on = enabled.isChecked();
            KeyVibration.Mode mode = SwipePrefs.vibrationMode(this);
            modes.setVisibility(on ? View.VISIBLE : View.GONE);
            int mechanicalVisibility = on && KeyVibration.supportsMechanicalMode() ? View.VISIBLE : View.GONE;
            mechanical.setVisibility(mechanicalVisibility);
            mechanicalHint.setVisibility(mechanicalVisibility);
            duration.setVisibility(on && mode == KeyVibration.Mode.MANUAL ? View.VISIBLE : View.GONE);
            styleChoice(system, mode == KeyVibration.Mode.SYSTEM);
            styleChoice(manual, mode == KeyVibration.Mode.MANUAL);
            styleChoice(mechanical, mode == KeyVibration.Mode.MECHANICAL);
            if (!on) hint.setText(R.string.settings_key_vibration_hint);
            else if (mode == KeyVibration.Mode.SYSTEM) hint.setText(R.string.settings_vibration_system_hint);
            else if (mode == KeyVibration.Mode.MANUAL) hint.setText(R.string.settings_vibration_manual_hint);
            else hint.setText(R.string.settings_vibration_mechanical_hint);
        };
        enabled.setOnCheckedChangeListener((v, checked) -> {
            option.enabled(this, checked);
            refreshMode.run();
        });
        View.OnClickListener select = v -> {
            KeyVibration.Mode mode = v == mechanical ? KeyVibration.Mode.MECHANICAL
                : v == system ? KeyVibration.Mode.SYSTEM : KeyVibration.Mode.MANUAL;
            SwipePrefs.vibrationMode(this, mode);
            refreshMode.run();
            KeyVibration.pulse(v, option.millis(this)).run();
        };
        system.setOnClickListener(select);
        manual.setOnClickListener(select);
        mechanical.setOnClickListener(select);
        refreshMode.run();
    }

    private void buildSymbolHold(LinearLayout card) {
        SwipePrefs.PressDuration option = SwipePrefs.SYMBOL_HOLD;
        Switch enabled = toggle(card, getString(R.string.settings_symbol_hold), option.enabled(this), null);
        symbolHoldHint = text(card, "", 14, false, theme.muted, 4);
        LinearLayout duration = durationControls(card, option, R.string.settings_symbol_delay);
        duration.setVisibility(enabled.isChecked() ? View.VISIBLE : View.GONE);
        enabled.setOnCheckedChangeListener((v, checked) -> {
            option.enabled(this, checked);
            duration.setVisibility(checked ? View.VISIBLE : View.GONE);
        });
    }

    private LinearLayout durationControls(LinearLayout card, SwipePrefs.PressDuration option, int sliderLabel) {
        LinearLayout controls = row(card, 4);
        SeekBar slider = new SeekBar(this);
        styleSlider(slider);
        slider.setContentDescription(getString(sliderLabel));
        slider.setMin(option.minMs / option.stepMs);
        slider.setMax(option.maxMs / option.stepMs);
        slider.setKeyProgressIncrement(1);
        slider.setProgress(option.millis(this) / option.stepMs);
        controls.addView(slider, new LinearLayout.LayoutParams(0, -2, 1));
        TextView value = pill();
        value.setMinWidth(dp(76));
        if (Build.VERSION.SDK_INT >= 30) value.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        controls.addView(value);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean dragging;
            private void save() {
                int ms = slider.getProgress() * option.stepMs;
                option.millis(SetupActivity.this, ms);
                if (option == SwipePrefs.KEY_VIBRATION) KeyVibration.pulse(slider, ms).run();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                save();
            }
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                showDuration(bar, value, progress * option.stepMs);
                if (fromUser && !dragging) save();
            }
        });
        showDuration(slider, value, slider.getProgress() * option.stepMs);
        return controls;
    }

    private void showDuration(SeekBar slider, TextView value, int millis) {
        String label = getString(R.string.settings_milliseconds, millis);
        stylePill(value, label, theme.tonalBg, theme.tonalFg);
        if (Build.VERSION.SDK_INT >= 30) slider.setStateDescription(label);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        boolean handled = super.dispatchTouchEvent(event);
        // Another view can receive an intervening tap or a split-off pointer.
        if (heightSlider != null && (event.getPointerCount() > 1
                || (event.getActionMasked() == MotionEvent.ACTION_DOWN && !heightSlider.tapping))) {
            heightSlider.cancelTap();
        }
        return handled;
    }

    private final class HeightSeekBar extends SeekBar implements SeekBar.OnSeekBarChangeListener {
        private final int touchSlop, doubleTapSlop;
        private boolean tapping, dragging, resetting;
        private float downX, downY, firstTapX, firstTapY;
        private long firstTapUpAt = -1;

        HeightSeekBar() {
            super(SetupActivity.this);
            ViewConfiguration config = ViewConfiguration.get(getContext());
            touchSlop = config.getScaledTouchSlop();
            doubleTapSlop = config.getScaledDoubleTapSlop();
            setOnSeekBarChangeListener(this);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            boolean reset = completesDoubleTap(event);
            resetting = reset;
            boolean handled = super.onTouchEvent(event);
            resetting = false;
            if (!handled) {
                cancelTap();
            } else if (reset) {
                setProgress(SwipePrefs.NORMAL_KEY_HEIGHT_DP);
                saveHeight();
            }
            return handled;
        }

        private boolean completesDoubleTap(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getX();
                    downY = event.getY();
                    tapping = true;
                    if (firstTapUpAt >= 0
                            && (event.getEventTime() - firstTapUpAt > ViewConfiguration.getDoubleTapTimeout()
                            || outsideSlop(downX - firstTapX, downY - firstTapY, doubleTapSlop))) {
                        firstTapUpAt = -1;
                    }
                    return false;
                case MotionEvent.ACTION_MOVE:
                    if (tapping && movedPastSlop(event)) cancelTap();
                    return false;
                case MotionEvent.ACTION_UP:
                    if (!tapping || (event.getFlags() & MotionEvent.FLAG_CANCELED) != 0
                            || event.getEventTime() - event.getDownTime() >= ViewConfiguration.getLongPressTimeout()
                            || movedPastSlop(event)) {
                        cancelTap();
                        return false;
                    }
                    tapping = false;
                    if (firstTapUpAt >= 0) {
                        firstTapUpAt = -1;
                        return true;
                    }
                    firstTapUpAt = event.getEventTime();
                    firstTapX = downX;
                    firstTapY = downY;
                    return false;
                default: // Additional pointers or cancellation.
                    cancelTap();
                    return false;
            }
        }

        private void cancelTap() {
            tapping = false;
            firstTapUpAt = -1;
        }

        private boolean movedPastSlop(MotionEvent event) {
            if (outsideSlop(event.getX() - downX, event.getY() - downY, touchSlop)) return true;
            for (int i = 0; i < event.getHistorySize(); i++) {
                if (outsideSlop(event.getHistoricalX(i) - downX, event.getHistoricalY(i) - downY, touchSlop)) {
                    return true;
                }
            }
            return false;
        }

        private boolean outsideSlop(float dx, float dy, int slop) {
            return dx * dx + dy * dy > slop * slop;
        }

        private void saveHeight() {
            SwipePrefs.keyboardHeightDp(SetupActivity.this, getProgress());
        }

        @Override public void onStartTrackingTouch(SeekBar bar) { dragging = true; }
        @Override public void onStopTrackingTouch(SeekBar bar) {
            dragging = false;
            // The native second release seeks before the thumb is reset.
            if (!resetting) saveHeight();
        }
        @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
            // Rebuild the keyboard once per drag; keyboard and accessibility steps apply right away.
            if (fromUser && !dragging && !resetting) saveHeight();
        }
    }

    private void buildClipboardCard(LinearLayout content) {
        clipboardStore = ClipboardStore.get(this);
        LinearLayout card = card(content);
        heading(card, getString(R.string.clip_title), 0);
        toggle(card, getString(R.string.clip_enable), SwipePrefs.clipboardSince(this) > 0, (v, checked) -> {
            if (!checked && !clipboardStore.history().copies.isEmpty()) {
                v.setChecked(true);
                new AlertDialog.Builder(this)
                    .setTitle(R.string.clip_disable_title)
                    .setMessage(R.string.clip_disable_message)
                    .setNegativeButton(R.string.settings_cancel, null)
                    .setPositiveButton(R.string.clip_disable, (dialog, which) -> {
                        SwipePrefs.clipboardEnabled(this, false);
                        v.setChecked(false);
                        updateClipboardViews();
                    }).show();
                return;
            }
            if (checked != (SwipePrefs.clipboardSince(this) > 0)) SwipePrefs.clipboardEnabled(this, checked);
            updateClipboardViews();
        });
        text(card, getString(R.string.clip_hint), 14, false, theme.muted, 4);
        retentionButton = tonal(card, "", v -> {
            new AlertDialog.Builder(this)
                .setTitle(R.string.clip_retention)
                .setSingleChoiceItems(R.array.clip_hours, retentionIndex(), (dialog, which) -> {
                    SwipePrefs.clipboardHours(this, ClipboardHistory.PERIODS[which]);
                    updateClipboardViews();
                    dialog.dismiss();
                }).show();
        });
        clearRecent = tonal(card, getString(R.string.clip_clear_recent), v -> new AlertDialog.Builder(this)
            .setTitle(R.string.clip_clear_title).setMessage(R.string.clip_clear_message)
            .setNegativeButton(R.string.settings_cancel, null)
            .setPositiveButton(R.string.clip_clear_recent, (dialog, which) -> clipboardStore.clearRecent()).show());
        clearPinned = tonal(card, getString(R.string.clip_clear_pinned), v -> new AlertDialog.Builder(this)
            .setTitle(R.string.clip_pins_title).setMessage(R.string.clip_pins_message)
            .setNegativeButton(R.string.settings_cancel, null)
            .setPositiveButton(R.string.clip_delete, (dialog, which) -> clipboardStore.clearPinned()).show());
        clipboardStore.addListener(clipboardListener);
        updateClipboardViews();
    }

    private int retentionIndex() {
        int hours = SwipePrefs.clipboardHours(this);
        for (int i = 0; i < ClipboardHistory.PERIODS.length; i++) {
            if (ClipboardHistory.PERIODS[i] == hours) return i;
        }
        return 1;
    }

    private void updateClipboardViews() {
        boolean enabled = SwipePrefs.clipboardSince(this) > 0;
        retentionButton.setText(getString(R.string.clip_retention) + " · "
            + getResources().getStringArray(R.array.clip_hours)[retentionIndex()]);
        retentionButton.setVisibility(enabled ? View.VISIBLE : View.GONE);
        clearRecent.setVisibility(enabled && !clipboardStore.history().copies.isEmpty() ? View.VISIBLE : View.GONE);
        clearPinned.setVisibility(clipboardStore.history().pinned.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void buildDictionaryCard(LinearLayout content) {
        LinearLayout card = card(content);
        LinearLayout head = row(card, 0);
        TextView title = new TextView(this);
        title.setText(R.string.settings_dictionaries);
        title.setTextSize(18);
        title.setTextColor(theme.ink);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        dictBadge = pill();
        head.addView(dictBadge, new LinearLayout.LayoutParams(-2, -2));
        text(card, getString(R.string.settings_dictionaries_intro), 14, false, theme.muted, 6);

        LinearLayout builtIn = inset(card, 14);
        text(builtIn, getString(R.string.settings_builtin_title), 15, true, theme.ink, 0);
        text(builtIn, getString(R.string.settings_builtin_intro), 14, false, theme.muted, 6);

        LinearLayout personal = inset(card, 12);
        text(personal, getString(R.string.settings_personal_title, WordLexicon.CAP), 15, true, theme.ink, 0);
        text(personal, getString(R.string.settings_personal_intro), 14, false, theme.muted, 6);
        dictCounts = text(personal, "", 14, true, theme.tonalFg, 8);

        divider(card, 18);
        text(card, getString(R.string.settings_backup), 16, true, theme.ink, 14);
        text(card, getString(R.string.settings_backup_intro, WordLexicon.MAX_WEIGHT, WordLexicon.MANUAL_WEIGHT),
            14, false, theme.muted, 4);
        TextView example = text(card, DictionaryBackup.HEADER + "\nru\tёлочка\nru\tнейросеть\t25000\nen\tkeyboard\n" + DictionaryBackup.END,
            13, false, theme.ink, 10);
        example.setTypeface(Typeface.MONOSPACE);
        example.setBackground(rounded(theme.inset, theme.insetLine, 1, 12));
        example.setPadding(dp(14), dp(12), dp(14), dp(12));
        example.setTextIsSelectable(true);

        LinearLayout actions = row(card, 4);
        importButton = tonal(actions, getString(R.string.settings_import), v -> pickDictionaryFile(IMPORT_DICTIONARY));
        exportButton = tonal(actions, getString(R.string.settings_export), v -> pickDictionaryFile(EXPORT_DICTIONARY));
        clearButton = button(card, getString(R.string.settings_clear), theme.card, theme.danger, theme.danger, v -> confirmDictionaryClear());

        dictionaryStatus = text(card, "", 14, false, theme.ink, 12);
        dictionaryStatus.setBackground(rounded(theme.tonalBg, theme.tonalBg, 0, 12));
        dictionaryStatus.setPadding(dp(14), dp(10), dp(14), dp(10));
        dictionaryStatus.setVisibility(View.GONE);
        dictionaryStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    }

    private void buildGuideCard(LinearLayout content) {
        LinearLayout card = card(content);
        heading(card, getString(R.string.settings_guide), 0);
        guideRow(card, R.string.settings_guide_voice, getString(R.string.settings_guide_voice_body, ModelSpec.MAX_SECONDS), 12);
        divider(card, 12);
        guideRow(card, R.string.settings_guide_letters, getString(R.string.settings_guide_letters_body), 12);
        divider(card, 12);
        guideRow(card, R.string.settings_guide_symbols, getString(R.string.settings_guide_symbols_body), 12);
        divider(card, 12);
        guideRow(card, R.string.settings_guide_privacy, getString(R.string.settings_guide_privacy_body), 12);
    }

    private void guideRow(LinearLayout card, int title, String body, int topDp) {
        text(card, getString(title), 15, true, theme.ink, topDp);
        text(card, body, 14, false, theme.muted, 4);
    }

    private void refreshStatus() {
        boolean modelReady = ModelStore.ready(this);
        boolean permission = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;

        if (modelReady) {
            stylePill(modelPill, getString(R.string.settings_model_ready), theme.greenBg, theme.greenFg);
            set(modelSub, getString(R.string.settings_model_ready_hint));
        } else {
            stylePill(modelPill, getString(ModelStore.busy ? R.string.settings_downloading : R.string.settings_model_missing),
                theme.amberBg, theme.amberFg);
            SettingsText status = ModelStore.status;
            set(modelSub, status == null ? getString(R.string.settings_model_missing_hint) : status.resolve(this));
        }
        modelButton.setVisibility(modelReady ? View.GONE : View.VISIBLE);
        enabledLook(modelButton, !ModelStore.busy && !modelReady);

        if (permission) {
            stylePill(micPill, getString(R.string.settings_mic_allowed), theme.greenBg, theme.greenFg);
            set(micSub, getString(R.string.settings_mic_allowed_hint));
        } else {
            stylePill(micPill, getString(R.string.settings_mic_missing), theme.amberBg, theme.amberFg);
            set(micSub, getString(R.string.settings_mic_missing_hint));
        }
        microphoneButton.setVisibility(permission ? View.GONE : View.VISIBLE);

        int keyboard = keyboardState();
        if (keyboard == 2) {
            stylePill(imePill, getString(R.string.settings_ime_active), theme.greenBg, theme.greenFg);
            set(imeSub, getString(R.string.settings_ime_active_hint));
            styleButton(imeSettingsButton, theme.tonalBg, theme.tonalBg, theme.tonalFg);
            styleButton(imePickButton, theme.tonalBg, theme.tonalBg, theme.tonalFg);
            imeSettingsButton.setVisibility(View.GONE);
        } else if (keyboard == 1) {
            stylePill(imePill, getString(R.string.settings_ime_inactive), theme.amberBg, theme.amberFg);
            set(imeSub, getString(R.string.settings_ime_inactive_hint));
            styleButton(imePickButton, theme.accent, theme.accent, Color.WHITE);
            styleButton(imeSettingsButton, theme.tonalBg, theme.tonalBg, theme.tonalFg);
            imeSettingsButton.setVisibility(View.VISIBLE);
        } else {
            stylePill(imePill, getString(R.string.settings_ime_disabled), theme.amberBg, theme.amberFg);
            set(imeSub, getString(R.string.settings_ime_disabled_hint));
            styleButton(imeSettingsButton, theme.accent, theme.accent, Color.WHITE);
            styleButton(imePickButton, theme.tonalBg, theme.tonalBg, theme.tonalFg);
            imeSettingsButton.setVisibility(View.VISIBLE);
        }

        set(swipeStatus, SwipePrefs.enabled(this) ? SwipeStatus.get(this) : getString(R.string.settings_swipe_disabled));
        set(symbolHoldHint, getString(R.string.settings_symbol_hold_hint, ViewConfiguration.getLongPressTimeout()));
        updateAdaptiveStatusViews();
        updateDictionaryViews();
    }

    private void updateDictionaryViews() {
        if (dictBadge == null) return;
        PersonalDictionary.LangLexicon ru = PersonalDictionary.wordsIfLoaded(true);
        PersonalDictionary.LangLexicon en = PersonalDictionary.wordsIfLoaded(false);
        boolean loaded = ru != null && en != null;
        int r = loaded ? ru.size() : 0, e = loaded ? en.size() : 0;
        if (!loaded) {
            stylePill(dictBadge, getString(R.string.settings_loading), theme.grayBg, theme.grayFg);
            set(dictCounts, getString(R.string.settings_personal_loading));
        } else if (r + e == 0) {
            stylePill(dictBadge, getString(R.string.settings_personal_empty), theme.grayBg, theme.grayFg);
            set(dictCounts, getString(R.string.settings_personal_empty_hint));
        } else {
            stylePill(dictBadge, getString(R.string.settings_personal_total, r + e), theme.greenBg, theme.greenFg);
            set(dictCounts, getString(R.string.settings_personal_counts, r, e));
        }
        enabledLook(importButton, !dictionaryBusy);
        enabledLook(exportButton, !dictionaryBusy && loaded);
        enabledLook(clearButton, !dictionaryBusy && loaded && r + e > 0);
        if (dictionaryStatus != null) {
            set(dictionaryStatus, dictionaryMessage == null ? "" : dictionaryMessage.resolve(this));
            dictionaryStatus.setVisibility(dictionaryMessage == null ? View.GONE : View.VISIBLE);
        }
    }

    private void dictionaryStatus(int resource, Object... args) {
        dictionaryMessage = new SettingsText(resource, args);
        updateDictionaryViews();
    }

    private void pickDictionaryFile(int request) {
        if (dictionaryBusy) return;
        boolean export = request == EXPORT_DICTIONARY;
        Intent picker = new Intent(export ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(export ? "text/plain" : "*/*");
        if (export) picker.putExtra(Intent.EXTRA_TITLE, "giga-personal-dictionary.txt");
        try {
            startActivityForResult(picker, request);
        } catch (ActivityNotFoundException e) {
            dictionaryStatus(R.string.settings_picker_missing);
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if ((request != IMPORT_DICTIONARY && request != EXPORT_DICTIONARY) || result != RESULT_OK || dictionaryBusy) return;
        Uri file = data == null ? null : data.getData();
        if (file == null || !ContentResolver.SCHEME_CONTENT.equals(file.getScheme())) {
            dictionaryStatus(R.string.settings_file_invalid);
            return;
        }
        boolean export = request == EXPORT_DICTIONARY;
        dictionaryBusy = true;
        dictionaryStatus(export ? R.string.settings_exporting : R.string.settings_importing);
        new Thread(() -> {
            try {
                if (export) {
                    DictionaryBackup snapshot = PersonalDictionary.snapshotBlocking(SetupActivity.this);
                    try (var output = getContentResolver().openOutputStream(file, "wt")) {
                        if (output == null) throw new IOException();
                        snapshot.write(output);
                    }
                    ui.post(() -> finishDictionaryOperation(R.string.settings_export_done));
                } else {
                    DictionaryBackup incoming;
                    try (var input = getContentResolver().openInputStream(file)) {
                        if (input == null) throw new IOException();
                        incoming = DictionaryBackup.read(input);
                    }
                    int added = PersonalDictionary.mergeBlocking(SetupActivity.this, incoming);
                    ui.post(() -> {
                        if (added < 0) finishDictionaryOperation(R.string.settings_import_limit, WordLexicon.CAP);
                        else if (added == 0) finishDictionaryOperation(R.string.settings_import_empty);
                        else finishDictionaryOperation(R.string.settings_import_done, added);
                    });
                }
            } catch (IOException | SecurityException e) {
                ui.post(() -> finishDictionaryOperation(export
                    ? R.string.settings_export_failed : R.string.settings_import_failed));
            }
        }, "dictionary-file").start();
    }

    private void finishDictionaryOperation(int resource, Object... args) {
        dictionaryBusy = false;
        dictionaryStatus(resource, args);
    }

    private void confirmDictionaryClear() {
        if (dictionaryBusy) return;
        PersonalDictionary.LangLexicon ru = PersonalDictionary.wordsIfLoaded(true);
        PersonalDictionary.LangLexicon en = PersonalDictionary.wordsIfLoaded(false);
        if (ru == null || en == null) {
            dictionaryStatus(R.string.settings_clear_loading);
            return;
        }
        if (ru.isEmpty() && en.isEmpty()) {
            dictionaryStatus(R.string.settings_clear_empty);
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle(R.string.settings_clear_title)
            .setMessage(getString(R.string.settings_clear_body, ru.size(), en.size()))
            .setNegativeButton(R.string.settings_cancel, null)
            .setPositiveButton(R.string.settings_clear_action, (dialog, which) -> {
                if (dictionaryBusy) return;
                PersonalDictionary.clear(this);
                dictionaryStatus(R.string.settings_clear_done);
            })
            .show();
    }

    @Override protected void onResume() {
        super.onResume();
        if (SwipePrefs.theme(this) != theme) {
            recreate();
            return;
        }
        styleThemeButtons();
        clipboardStore.refresh();
        warmAdaptiveSummaries();
        updateAutocorrectViews();
        ui.removeCallbacks(refresh);
        refresh.run();
    }
    @Override protected void onPause() { ui.removeCallbacks(refresh); super.onPause(); }
    @Override protected void onDestroy() {
        clipboardStore.removeListener(clipboardListener);
        PersonalDictionary.removeListener(dictionaryListener);
        super.onDestroy();
    }
}
