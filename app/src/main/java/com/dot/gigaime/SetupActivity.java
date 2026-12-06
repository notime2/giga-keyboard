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
import java.io.IOException;

public final class SetupActivity extends Activity {
    static final String PRIVATE_VOICE_DEMO = "com.dot.gigaime.voice_demo";
    private static final String STATE_SCROLL_Y = "scroll_y";
    private static final int IMPORT_DICTIONARY = 8, EXPORT_DICTIONARY = 9;

    private static boolean dictionaryBusy;
    private static String dictionaryMessage = "";
    private ThemePalette theme = ThemePalette.LIGHT_INDIGO;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private ScrollView scroll;
    private HeightSeekBar heightSlider;
    private TextView modelPill, modelSub, micPill, micSub, imePill, imeSub;
    private TextView swipeStatus, dictBadge, dictCounts, dictionaryStatus;
    private Button modelButton, microphoneButton, imeSettingsButton, imePickButton;
    private Button importButton, exportButton, clearButton;
    private Button[] themeButtons;
    private final PersonalDictionary.Listener dictionaryListener = this::updateDictionaryViews;
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            refreshStatus();
            ui.postDelayed(this, 400);
        }
    };

    private int dp(float x) { return Math.round(x * getResources().getDisplayMetrics().density); }

    private static String count(int n) {
        String s = Integer.toString(n);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (i > 0 && (s.length() - i) % 3 == 0) b.append('\u00A0');
            b.append(s.charAt(i));
        }
        return b.toString();
    }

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

    private void styleThemeButtons() {
        if (themeButtons == null) return;
        int mode = SwipePrefs.themeMode(this);
        for (int i = 0; i < themeButtons.length; i++) {
            boolean active = i == mode;
            styleButton(themeButtons[i],
                active ? theme.accent : theme.tonalBg,
                active ? theme.accent : theme.tonalBg,
                active ? Color.WHITE : theme.tonalFg);
            themeButtons[i].setSelected(active);
        }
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
        buildSwipeCard(content);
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
        text(column, "Свайп и офлайн-диктовка на русском и английском", 14, false, theme.muted, 4);
        hero.addView(column, new LinearLayout.LayoutParams(0, -2, 1));
    }

    private void buildSetupCard(LinearLayout content) {
        LinearLayout card = card(content);
        heading(card, "Настройка", 0);
        text(card, "Три шага, чтобы диктовка и свайп заработали.", 14, false, theme.muted, 4);

        TextView[] model = statusRow(card, "1. Модель диктовки", 16);
        modelPill = model[0];
        modelSub = model[1];
        modelButton = primary(card, "Скачать модель · около 242 МБ", v -> {
            ModelStore.download(this);
            ui.removeCallbacks(refresh);
            refresh.run();
        });
        divider(card, 16);

        TextView[] mic = statusRow(card, "2. Микрофон", 16);
        micPill = mic[0];
        micSub = mic[1];
        microphoneButton = primary(card, "Разрешить микрофон", v ->
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 7));
        divider(card, 16);

        TextView[] ime = statusRow(card, "3. Клавиатура в Android", 16);
        imePill = ime[0];
        imeSub = ime[1];
        imeSettingsButton = tonal(card, "Открыть настройки клавиатур", v ->
            startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)));
        imePickButton = tonal(card, "Выбрать клавиатуру", v ->
            getSystemService(InputMethodManager.class).showInputMethodPicker());
    }

    private void buildSwipeCard(LinearLayout content) {
        LinearLayout card = card(content);
        heading(card, "Свайп и проверка", 0);
        toggle(card, "Набор свайпом", SwipePrefs.enabled(this),
            (v, checked) -> SwipePrefs.enabled(this, checked));
        toggle(card, "Подсказки следующего слова", SwipePrefs.nextWordSuggestions(this),
            (v, checked) -> SwipePrefs.nextWordSuggestions(this, checked));
        toggle(card, "Удерживать ⌫: сначала символы, потом слова", SwipePrefs.deleteWords(this),
            (v, checked) -> SwipePrefs.deleteWords(this, checked));
        text(card, "Выключено: по одному символу до отпускания.", 14, false, theme.muted, 4);
        toggle(card, "Ряд цифр над буквами", SwipePrefs.numberRow(this),
            (v, checked) -> SwipePrefs.numberRow(this, checked));
        boolean symbolsOn = SwipePrefs.letterSymbols(this);
        final Switch[] prominentSymbols = new Switch[1];
        final TextView[] prominentSub = new TextView[1];
        toggle(card, "Символы на буквах (удержание)", symbolsOn, (v, checked) -> {
            SwipePrefs.letterSymbols(this, checked);
            enabledLook(prominentSymbols[0], checked);
            prominentSub[0].setAlpha(checked ? 1f : 0.48f);
        });
        text(card, "Подсказка в углу клавиши. Удержите букву и отпустите или проведите к нужному знаку.", 14, false, theme.muted, 4);
        prominentSymbols[0] = toggle(card, "Сделать доп. символы заметней", SwipePrefs.prominentLetterSymbols(this),
            (v, checked) -> SwipePrefs.prominentLetterSymbols(this, checked));
        prominentSub[0] = text(card, "Чуть крупнее и ближе по контрасту к основным буквам.", 14, false, theme.muted, 4);
        enabledLook(prominentSymbols[0], symbolsOn);
        prominentSub[0].setAlpha(symbolsOn ? 1f : 0.48f);
        text(card, "Тема оформления", 16, true, theme.ink, 12);
        LinearLayout themeRowTop = row(card, 8);
        LinearLayout themeRowBottom = row(card, 8);
        themeButtons = new Button[]{
            tonal(themeRowTop, "Системная", v -> selectTheme(ThemePalette.SYSTEM)),
            tonal(themeRowTop, "Светлая", v -> selectTheme(ThemePalette.LIGHT)),
            tonal(themeRowBottom, "Тёмная", v -> selectTheme(ThemePalette.DARK)),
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
        height.setMinimumHeight(dp(48));
        height.setThumbTintList(ColorStateList.valueOf(theme.switchOnThumb));
        height.setProgressTintList(ColorStateList.valueOf(theme.accent));
        height.setProgressBackgroundTintList(ColorStateList.valueOf(theme.switchOffTrack));
        text(card, "Высота клавиатуры", 16, true, theme.ink, 12).setLabelFor(height.getId());
        card.addView(height, lp(-1, -2, 0));
        text(card, "Двойное касание вернёт стандартную высоту.", 14, false, theme.muted, 0);
        text(card, "Выберите ГигаКлавиатуру, коснитесь поля ниже и проведите по буквам «п-р-и-в-е-т» одним движением. Когда отпустите палец, появится слово.", 14, false, theme.muted, 8);

        EditText scratch = new EditText(this);
        scratch.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        scratch.setId(R.id.voice_demo);
        scratch.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        scratch.setPrivateImeOptions(PRIVATE_VOICE_DEMO);
        // Demo text is discarded when Activity is destroyed, not saved in a Bundle.
        scratch.setSaveEnabled(false);
        scratch.setHint("Проверка свайпа и диктовки");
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

    private void buildDictionaryCard(LinearLayout content) {
        LinearLayout card = card(content);
        LinearLayout head = row(card, 0);
        TextView title = new TextView(this);
        title.setText("Словари");
        title.setTextSize(18);
        title.setTextColor(theme.ink);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        dictBadge = pill();
        head.addView(dictBadge, new LinearLayout.LayoutParams(-2, -2));
        text(card, "Свайп ищет слова в двух словарях: встроенном и личном. Оба работают без интернета, ничего не отправляют и не меняют раскладку.", 14, false, theme.muted, 6);

        LinearLayout builtIn = inset(card, 14);
        text(builtIn, "Встроенный · около 434\u00A0000 слов", 15, true, theme.ink, 0);
        text(builtIn, "Около 299\u00A0000 русских и 134\u00A0000 английских словоформ входят в приложение вместе с частотой. Частые слова выигрывают, когда жест подходит к нескольким. Редкие формы почти не мешают: они срабатывают только при точном жесте.", 14, false, theme.muted, 6);

        LinearLayout personal = inset(card, 12);
        text(personal, "Личный · до " + count(WordLexicon.CAP) + " слов на язык", 15, true, theme.ink, 0);
        text(personal, "Сюда попадают слова, которые вы сохранили кнопкой «+ слово» или импортировали из файла. У них повышенный приоритет в свайпе. Русские и английские слова хранятся на телефоне отдельно и остаются после обновления приложения. В полях паролей и в приватных полях других приложений слова не предлагаются.", 14, false, theme.muted, 6);
        dictCounts = text(personal, "", 14, true, theme.tonalFg, 8);

        divider(card, 18);
        text(card, "Резервная копия и импорт", 16, true, theme.ink, 14);
        text(card, "Нужен файл .txt в UTF-8 с первой и последней строкой как в примере. В каждой строке: ru или en, Tab (табуляция), слово. По желанию добавьте ещё Tab и вес слова, число от 1 до " + count(WordLexicon.MAX_WEIGHT) + ". Без веса слову дают " + count(WordLexicon.MANUAL_WEIGHT) + ". Импорт добавляет слова и не удаляет сохранённые. Если слово уже есть, остаётся больший вес.", 14, false, theme.muted, 4);
        TextView example = text(card, DictionaryBackup.HEADER + "\nru\tёлочка\nru\tнейросеть\t25000\nen\tkeyboard\n" + DictionaryBackup.END,
            13, false, theme.ink, 10);
        example.setTypeface(Typeface.MONOSPACE);
        example.setBackground(rounded(theme.inset, theme.insetLine, 1, 12));
        example.setPadding(dp(14), dp(12), dp(14), dp(12));
        example.setTextIsSelectable(true);

        LinearLayout actions = row(card, 4);
        importButton = tonal(actions, "Импортировать", v -> pickDictionaryFile(IMPORT_DICTIONARY));
        exportButton = tonal(actions, "Экспортировать", v -> pickDictionaryFile(EXPORT_DICTIONARY));
        clearButton = button(card, "Очистить личный словарь", theme.card, theme.danger, theme.danger, v -> confirmDictionaryClear());

        dictionaryStatus = text(card, dictionaryMessage, 14, false, theme.ink, 12);
        dictionaryStatus.setBackground(rounded(theme.tonalBg, theme.tonalBg, 0, 12));
        dictionaryStatus.setPadding(dp(14), dp(10), dp(14), dp(10));
        dictionaryStatus.setVisibility(dictionaryMessage.isEmpty() ? View.GONE : View.VISIBLE);
        dictionaryStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    }

    private void buildGuideCard(LinearLayout content) {
        LinearLayout card = card(content);
        heading(card, "Жесты и приватность", 0);
        guideRow(card, "Диктовка", "Нажмите микрофон справа от пробела, говорите и нажмите его снова — или держите микрофон, пока говорите. За раз до "
            + ModelSpec.MAX_SECONDS + " секунд. Кнопка «✕» в панели прерывает диктовку. Текст не отправляется сам.", 12);
        divider(card, 12);
        guideRow(card, "Буквы и регистр", "RU/EN меняет раскладку. Удержание «е» вводит «ё». Двойной пробел ставит точку. Двойной Shift включает и выключает Caps Lock. Удержание ⌫ удаляет символы или слова по настройке. Скольжение по пробелу двигает курсор.", 12);
        divider(card, 12);
        guideRow(card, "Символы", "Удержите «123», проведите к знаку и отпустите. Кнопка «=\\<» в разделе «123» открывает вторую страницу символов.", 12);
        divider(card, 12);
        guideRow(card, "Приватность", "Интернет нужен только для загрузки модели. Запись и текст не отправляются. В полях пароля микрофон выключен.", 12);
    }

    private void guideRow(LinearLayout card, String title, String body, int topDp) {
        text(card, title, 15, true, theme.ink, topDp);
        text(card, body, 14, false, theme.muted, 4);
    }

    private void refreshStatus() {
        boolean modelReady = ModelStore.ready(this);
        boolean permission = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;

        if (modelReady) {
            stylePill(modelPill, "Готова", theme.greenBg, theme.greenFg);
            set(modelSub, "GigaAM v4 загружена. Диктовка работает без интернета.");
        } else if (ModelStore.busy) {
            stylePill(modelPill, "Загрузка", theme.amberBg, theme.amberFg);
            set(modelSub, ModelStore.status);
        } else {
            stylePill(modelPill, "Не скачана", theme.amberBg, theme.amberFg);
            set(modelSub, ModelStore.status.isEmpty()
                ? "Нужна один раз, около 242 МБ. Дальше диктовка работает офлайн."
                : ModelStore.status);
        }
        modelButton.setVisibility(modelReady ? View.GONE : View.VISIBLE);
        enabledLook(modelButton, !ModelStore.busy && !modelReady);

        if (permission) {
            stylePill(micPill, "Разрешён", theme.greenBg, theme.greenFg);
            set(micSub, "Микрофон включается только по нажатию на клавишу.");
        } else {
            stylePill(micPill, "Нужен доступ", theme.amberBg, theme.amberFg);
            set(micSub, "Запись начинается только после нажатия на микрофон на клавиатуре.");
        }
        microphoneButton.setVisibility(permission ? View.GONE : View.VISIBLE);

        int keyboard = keyboardState();
        if (keyboard == 2) {
            stylePill(imePill, "Активна", theme.greenBg, theme.greenFg);
            set(imeSub, "ГигаКлавиатура сейчас основная.");
            styleButton(imeSettingsButton, theme.tonalBg, theme.tonalBg, theme.tonalFg);
            styleButton(imePickButton, theme.tonalBg, theme.tonalBg, theme.tonalFg);
            imeSettingsButton.setVisibility(View.GONE);
        } else if (keyboard == 1) {
            stylePill(imePill, "Не выбрана", theme.amberBg, theme.amberFg);
            set(imeSub, "Клавиатура включена, но сейчас используется другая.");
            styleButton(imePickButton, theme.accent, theme.accent, Color.WHITE);
            styleButton(imeSettingsButton, theme.tonalBg, theme.tonalBg, theme.tonalFg);
            imeSettingsButton.setVisibility(View.VISIBLE);
        } else {
            stylePill(imePill, "Выключена", theme.amberBg, theme.amberFg);
            set(imeSub, "Включите ГигаКлавиатуру в настройках Android, затем выберите её.");
            styleButton(imeSettingsButton, theme.accent, theme.accent, Color.WHITE);
            styleButton(imePickButton, theme.tonalBg, theme.tonalBg, theme.tonalFg);
            imeSettingsButton.setVisibility(View.VISIBLE);
        }

        if (swipeStatus != null) {
            String status;
            if (!SwipePrefs.enabled(this)) status = "Свайп выключен. Включите переключатель выше.";
            else {
                status = SwipeStatus.get();
                if (status == null || status.isEmpty()) status = "Проведите по буквам в поле выше.";
            }
            set(swipeStatus, status);
        }
        updateDictionaryViews();
    }

    private void updateDictionaryViews() {
        if (dictBadge == null) return;
        PersonalDictionary.LangLexicon ru = PersonalDictionary.wordsIfLoaded(true);
        PersonalDictionary.LangLexicon en = PersonalDictionary.wordsIfLoaded(false);
        boolean loaded = ru != null && en != null;
        int r = loaded ? ru.size() : 0, e = loaded ? en.size() : 0;
        if (!loaded) {
            stylePill(dictBadge, "Загрузка", theme.grayBg, theme.grayFg);
            set(dictCounts, "Загружаю личный словарь…");
        } else if (r + e == 0) {
            stylePill(dictBadge, "Личных нет", theme.grayBg, theme.grayFg);
            set(dictCounts, "Пока пусто. Нажмите «+ слово» над клавишами или импортируйте файл.");
        } else {
            stylePill(dictBadge, "Личных: " + count(r + e), theme.greenBg, theme.greenFg);
            set(dictCounts, "Сейчас: русских " + count(r) + ", английских " + count(e) + ".");
        }
        enabledLook(importButton, !dictionaryBusy);
        enabledLook(exportButton, !dictionaryBusy && loaded);
        enabledLook(clearButton, !dictionaryBusy && loaded && r + e > 0);
        if (dictionaryStatus != null) {
            set(dictionaryStatus, dictionaryMessage);
            dictionaryStatus.setVisibility(dictionaryMessage.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    private void dictionaryStatus(String message) {
        dictionaryMessage = message;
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
            dictionaryStatus("Не удалось открыть выбор файлов. Проверьте, что приложение «Файлы» доступно.");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if ((request != IMPORT_DICTIONARY && request != EXPORT_DICTIONARY) || result != RESULT_OK || dictionaryBusy) return;
        Uri file = data == null ? null : data.getData();
        if (file == null || !ContentResolver.SCHEME_CONTENT.equals(file.getScheme())) {
            dictionaryStatus("Не удалось открыть файл. Выберите файл ещё раз.");
            return;
        }
        boolean export = request == EXPORT_DICTIONARY;
        dictionaryBusy = true;
        dictionaryStatus(export ? "Экспорт словаря…" : "Импорт словаря…");
        new Thread(() -> {
            try {
                if (export) {
                    DictionaryBackup snapshot = PersonalDictionary.snapshotBlocking(SetupActivity.this);
                    try (var output = getContentResolver().openOutputStream(file, "wt")) {
                        if (output == null) throw new IOException();
                        snapshot.write(output);
                    }
                    ui.post(() -> finishDictionaryOperation("Словарь сохранён в файл."));
                } else {
                    DictionaryBackup incoming;
                    try (var input = getContentResolver().openInputStream(file)) {
                        if (input == null) throw new IOException();
                        incoming = DictionaryBackup.read(input);
                    }
                    int added = PersonalDictionary.mergeBlocking(SetupActivity.this, incoming);
                    ui.post(() -> finishDictionaryOperation(added < 0
                        ? "Словарь не изменён: максимум " + count(WordLexicon.CAP) + " слов на язык."
                        : added == 0 ? "Новых слов в файле нет." : "Добавлено слов: " + count(added)));
                }
            } catch (IOException | SecurityException e) {
                ui.post(() -> finishDictionaryOperation(export
                    ? "Не удалось сохранить словарь. Выберите другое место для файла."
                    : "Не удалось импортировать словарь. Выберите .txt из экспорта или проверьте формат по примеру выше."));
            }
        }, "dictionary-file").start();
    }

    private void finishDictionaryOperation(String message) {
        dictionaryBusy = false;
        dictionaryStatus(message);
    }

    private void confirmDictionaryClear() {
        if (dictionaryBusy) return;
        PersonalDictionary.LangLexicon ru = PersonalDictionary.wordsIfLoaded(true);
        PersonalDictionary.LangLexicon en = PersonalDictionary.wordsIfLoaded(false);
        if (ru == null || en == null) {
            dictionaryStatus("Личный словарь ещё загружается. Повторите через секунду.");
            return;
        }
        if (ru.isEmpty() && en.isEmpty()) {
            dictionaryStatus("Личный словарь уже пуст.");
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle("Очистить личный словарь?")
            .setMessage("Удалятся сохранённые и импортированные слова: русских " + count(ru.size())
                + ", английских " + count(en.size()) + ". Встроенный словарь не изменится. "
                + "Вернуть личные слова можно только из файла экспорта.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Очистить словарь", (dialog, which) -> {
                if (dictionaryBusy) return;
                PersonalDictionary.clear(this);
                dictionaryStatus("Личный словарь очищен.");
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
        ui.removeCallbacks(refresh);
        refresh.run();
    }
    @Override protected void onPause() { ui.removeCallbacks(refresh); super.onPause(); }
    @Override protected void onDestroy() {
        PersonalDictionary.removeListener(dictionaryListener);
        super.onDestroy();
    }
}
