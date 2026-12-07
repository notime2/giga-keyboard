package com.dot.gigaime;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.inputmethodservice.InputMethodService;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.icu.text.BreakIterator;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.SurroundingText;
import android.widget.LinearLayout;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.PopupMenu;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;

public final class GigaKeyboard extends InputMethodService {
    private ThemePalette theme = ThemePalette.LIGHT_INDIGO;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> idleRelease;
    private LinearLayout root,candidateBar;
    private GradientDrawable stripBg;
    private static final int CHIP_HEIGHT=28;
    private final AtomicReferenceArray<Lexicon> builtIn=new AtomicReferenceArray<>(2);
    private final boolean[] reading=new boolean[2];
    private AddWord offer;
    private static final class Lexicon {
        final WordTable words;
        Lexicon(WordTable words) { this.words=words; }
    }
    private static final class AddWord {
        final InputConnection target;
        final EditorInfo editor;
        final String original, normalized;
        final boolean spaced,ru;
        AddWord(InputConnection target,EditorInfo editor,String original,String normalized,boolean spaced,boolean ru) {
            this.target=target; this.editor=editor; this.original=original; this.normalized=normalized; this.spaced=spaced; this.ru=ru;
        }
    }
    private SwipeChoices currentChoices;
    private DictationUndo undo;
    private enum Strip { EMPTY, PRIORITY, PENDING, FALLBACK }
    private Strip strip = Strip.EMPTY;
    private ClipboardOffer clipboard;
    private boolean inputViewActive, stripQueued, clipboardListening, pasteShown, nextWordsRequested;
    private Boolean clipboardPresent;
    private final Runnable stripRefresh = this::refreshStrip;
    private NextWordLexicon nextWords;
    private boolean nextWordsEnabled;
    private Prediction shownPrediction;
    private int shownCase;
    private static final class Prediction {
        final String[] words;
        final int position, following;
        Prediction(String[] words,int position,int following) {
            this.words=words; this.position=position; this.following=following;
        }
    }
    private static final class DictationUndo {
        final InputConnection connection;
        final EditorInfo editor;
        final String inserted;
        final int expectedEnd;
        DictationUndo(InputConnection connection,EditorInfo editor,String inserted,int expectedEnd) {
            this.connection=connection; this.editor=editor; this.inserted=inserted; this.expectedEnd=expectedEnd;
        }
    }
    private static final class SwipeChoices {
        final InputConnection connection;
        final EditorInfo editor;
        final String[] words;
        final int start,end;
        SwipeChoices(InputConnection connection,EditorInfo editor,String[] words,int start,int end) {
            this.connection=connection; this.editor=editor; this.words=words; this.start=start; this.end=end;
        }
    }
    private SwipeBoard letters;
    private MicKey mic;
    private VoiceIndicator indicator;
    private TextView abortDictation;
    private final MicGesture micGesture = new MicGesture();
    private final ExecutorService swipeWorker = Executors.newSingleThreadExecutor();
    private final AtomicReferenceArray<SwipeTemplate> swipeCache = new AtomicReferenceArray<>(2);
    private final String[] geometryRequested = new String[2]; // main thread
    private final ShiftLatch shiftLatch = new ShiftLatch();
    private long lastSwipeHint = -4000;
    private boolean swipeEnabled;
    private int symbolPage;
    private static final class SwipeTemplate {
        final String geometry;
        final SwipeDecoder decoder;
        SwipeTemplate(String geometry, SwipeDecoder decoder) { this.geometry=geometry; this.decoder=decoder; }
    }
    private long editGeneration, lastSpaceTime, pendingSwipe;
    private InputConnection lastSpaceTarget, autoSpaceTarget, heldConnection;
    private EditorInfo heldEditor;
    private boolean quickSymbols;
    private int cursor = -1, expectedSpaceCursor = -1, expectedAutoSpaceCursor = -1;
    private String message = "";
    private boolean russian = true, shift, symbols, decoding, destroyed;
    private boolean deleteWords, numberRow, letterSymbols, prominentLetterSymbols;
    private static final Typeface PROMINENT_HINT_TYPEFACE = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final int KEY_HEIGHT = SwipePrefs.NORMAL_KEY_HEIGHT_DP, DIGIT_HEIGHT = 40, KEY_MARGIN = 2;
    private float keyH, keyTextScale;
    private Session active;
    private String pendingDictation;
    private long pendingSince;
    private static final long PENDING_TTL = 120_000;
    private GigaEngine engine; // worker-thread only

    private final SharedPreferences.OnSharedPreferenceChangeListener swipePrefListener = (prefs, key) -> {
        if (destroyed) return;
        if (SwipePrefs.THEME_MODE.equals(key)) {
            applyTheme();
            return;
        }
        if (SwipePrefs.NEXT_WORD_SUGGESTIONS.equals(key)) {
            nextWordsEnabled=SwipePrefs.nextWordSuggestions(this);
            if(nextWordsEnabled && canOffer(getCurrentInputEditorInfo())) warmNextWords();
            requestStripRefresh();
            return;
        }
        swipeEnabled=SwipePrefs.enabled(this);
        deleteWords=SwipePrefs.deleteWords(this);
        numberRow=SwipePrefs.numberRow(this);
        letterSymbols=SwipePrefs.letterSymbols(this);
        prominentLetterSymbols=SwipePrefs.prominentLetterSymbols(this);
        if(!swipeEnabled && pendingSwipe!=0) { ++editGeneration; pendingSwipe=0; }
        renderStatus();
        if(letters!=null) drawKeys();
    };
    private final PersonalDictionary.Listener dictionaryListener = () -> {
        if (destroyed) return;
        if (pendingSwipe!=0) { ++editGeneration; pendingSwipe=0; requestStripRefresh(); }
        warmSwipePersonal();
        if (offer!=null) renderOffer();
        else if (currentChoices!=null) clearChoices();
    };

    @Override public void onCreate() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            setTheme(R.style.GigaImeTheme);
        }
        super.onCreate();
        theme = SwipePrefs.theme(this);
        configureNavigationBar();
        SwipeStatus.debug=(getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0;
        nextWordsEnabled=SwipePrefs.nextWordSuggestions(this);
        SwipePrefs.prefs(this).registerOnSharedPreferenceChangeListener(swipePrefListener);
        PersonalDictionary.warm(this);
        PersonalDictionary.addListener(dictionaryListener);
        clipboard = new ClipboardOffer(this, () -> {
            clipboardPresent = null;
            requestStripRefresh();
        });
    }

    @SuppressWarnings("deprecation") // Legacy bar colors and icon flags are needed on older Android.
    private void configureNavigationBar() {
        Window window = getWindow() == null ? null : getWindow().getWindow();
        if (window == null) return;
        int drawBars = WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS;
        window.setFlags(drawBars, drawBars | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);

        // Android 8 forces light navigation icons over the IME.
        boolean darkIcons = !theme.dark && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P;
        window.setNavigationBarColor(theme.dark ? theme.kbBg : (darkIcons ? theme.kbBg : theme.kbInk));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.setNavigationBarDividerColor(Color.TRANSPARENT);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.setNavigationBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            var controller = window.getInsetsController();
            if (controller != null) {
                int lightBar = android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(darkIcons ? lightBar : 0, lightBar);
            }
        } else {
            View decor = window.getDecorView();
            int flags = decor.getSystemUiVisibility();
            int lightBar = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            decor.setSystemUiVisibility(darkIcons ? flags | lightBar : flags & ~lightBar);
        }
    }

    private void styleAbortButton() {
        if (abortDictation == null) return;
        abortDictation.setTextColor(theme.kbInk);
        GradientDrawable abortBg = new GradientDrawable();
        abortBg.setColor(theme.kbAbortBg); abortBg.setCornerRadius(dp(8));
        abortDictation.setBackground(new RippleDrawable(ColorStateList.valueOf(theme.kbRipple), abortBg, null));
    }

    private void applyTheme() {
        ThemePalette next = SwipePrefs.theme(this);
        if (next == theme) return;
        theme = next;
        configureNavigationBar();
        if (root == null) return;
        root.setBackgroundColor(theme.kbBg);
        if (stripBg != null) stripBg.setColor(theme.kbStrip);
        styleAbortButton();
        if (indicator != null) indicator.setTheme(theme);
        if (letters != null) {
            letters.setTheme(theme);
            drawKeys();
        }
        if (currentChoices != null) showChoices(currentChoices);
        else if (offer != null) renderOffer();
        else if (undo != null) showUndo(undo.connection, undo.editor, undo.inserted, undo.expectedEnd);
        else {
            clearStrip();
            requestStripRefresh();
        }
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyTheme();
    }

    private static final class Session {
        final InputConnection target;
        final EditorInfo editor;
        volatile boolean stop, cancelled;
        Session(InputConnection target, EditorInfo editor) { this.target = target; this.editor = editor; }
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER);
        return l;
    }
    private TextView button(LinearLayout row, String title, String description, float weight,
                            float height, int background, int color, float sp, Runnable action) {
        return key(new TextView(this), row, title, description, weight, height, background, color, sp, action);
    }
    private <T extends View> T key(T b, LinearLayout row, String title, String description,
            float weight, float height, int background, int color, float sp, Runnable action) {
        if(b instanceof TextView) {
            TextView tv=(TextView)b;
            tv.setText(title); tv.setTextColor(color); tv.setTextSize(sp);
            tv.setGravity(Gravity.CENTER); tv.setSingleLine();
        }
        b.setClickable(true); b.setFocusable(true);
        if (description != null) b.setContentDescription(description);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(background); shape.setCornerRadius(dp(8));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(theme.kbRipple), shape, null));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(height), weight);
        int margin = dp(KEY_MARGIN);
        lp.setMargins(margin, margin, margin, margin);
        row.addView(b, lp); b.setOnClickListener(v -> action.run());
        return b;
    }

    @Override public View onCreateInputView() {
        theme = SwipePrefs.theme(this);
        configureNavigationBar();
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setClipChildren(false); root.setClipToPadding(false);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(theme.kbBg);
        FrameLayout strip=new FrameLayout(this);
        stripBg=new GradientDrawable();
        stripBg.setColor(theme.kbStrip); stripBg.setCornerRadius(dp(8)); strip.setBackground(stripBg);
        root.addView(strip,new LinearLayout.LayoutParams(-1,dp(CHIP_HEIGHT+4)));
        candidateBar=row();
        strip.addView(candidateBar,new FrameLayout.LayoutParams(-1,-1));
        indicator=new VoiceIndicator(this, theme);
        strip.addView(indicator,new FrameLayout.LayoutParams(-1,-1));
        abortDictation=new TextView(this);
        abortDictation.setText("✕"); abortDictation.setTextSize(15);
        abortDictation.setGravity(Gravity.CENTER);
        abortDictation.setContentDescription("Прервать диктовку");
        abortDictation.setClickable(true); abortDictation.setFocusable(true);
        styleAbortButton();
        FrameLayout.LayoutParams abortLp=new FrameLayout.LayoutParams(dp(CHIP_HEIGHT),dp(CHIP_HEIGHT),Gravity.RIGHT|Gravity.CENTER_VERTICAL);
        abortLp.rightMargin=dp(4);
        strip.addView(abortDictation,abortLp);
        abortDictation.setOnClickListener(v -> discard());
        abortDictation.setVisibility(View.GONE);
        swipeEnabled = SwipePrefs.enabled(this);
        deleteWords = SwipePrefs.deleteWords(this);
        numberRow = SwipePrefs.numberRow(this);
        letterSymbols = SwipePrefs.letterSymbols(this);
        prominentLetterSymbols = SwipePrefs.prominentLetterSymbols(this);
        letters = new SwipeBoard(this, theme, new SwipeBoard.Listener() {
            @Override public void onSwipe(List<SwipeDecoder.Point> trace, Map<Character,SwipeDecoder.Point> centers) {
                commitSwipe(trace, centers);
            }
            @Override public void onKeyboardLayout(Map<Character,SwipeDecoder.Point> centers) { warmSwipe(centers); }
            @Override public String[] holdOptions(char c) {
                if (symbols) return new String[0];
                String[] opts = LetterSymbols.options(c, russian, numberRow, letterSymbols);
                if (!shift || opts.length == 0) return opts;
                String[] shifted = opts.clone();
                for (int i = 0; i < shifted.length; i++)
                    if (shifted[i].length() == 1 && Character.isLetter(shifted[i].charAt(0)))
                        shifted[i] = shifted[i].toUpperCase(Locale.ROOT);
                return shifted;
            }
            @Override public void onHoldChoice(String text) { insert(text); }
            @Override public void onOpenSettings() { openSettings(); }
        }, new HeldKeys.Action() {
            @Override public boolean startHold() {
                heldConnection=getCurrentInputConnection(); heldEditor=getCurrentInputEditorInfo();
                return validHold();
            }
            @Override public boolean validHold() { return heldEditorStillActive(); }
            @Override public long repeatDelete(int index) { return repeatDeleteImpl(index); }
            @Override public void moveCursor(int dir) {
                edited();
                sendDownUpKeyEvents(dir<0 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT);
                if(root!=null) root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
            @Override public void showQuickSymbols() { openQuickSymbols(); }
            @Override public void hideQuickSymbols(String choice) { closeQuickSymbols(choice); }
            @Override public void endHold() { heldConnection=null; heldEditor=null; requestStripRefresh(); }
        });
        root.addView(letters);
        drawKeys(); renderStatus();
        return root;
    }

    private void drawKeys() {
        if (letters == null) return;
        letters.resetLetters(); letters.removeAllViews();
        float offset = SwipePrefs.keyboardHeightDp(this) - KEY_HEIGHT;
        if (offset > 0) {
            int available = getResources().getConfiguration().screenHeightDp;
            // For target API 35, screenHeightDp now includes window insets.
            if (Build.VERSION.SDK_INT >= 35) {
                var bars = getWindow().getWindow().getWindowManager().getMaximumWindowMetrics().getWindowInsets()
                    .getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                available -= (int) Math.ceil((bars.top + bars.bottom) / getResources().getDisplayMetrics().density);
            }
            int baseHeight = CHIP_HEIGHT + 4 + 4 * (KEY_HEIGHT + 2 * KEY_MARGIN)
                + (numberRow ? DIGIT_HEIGHT + 2 * KEY_MARGIN : 0);
            offset = Math.min(offset, Math.max(0, available - baseHeight - 4) / (numberRow ? 5f : 4f));
        }
        float digitHeight = DIGIT_HEIGHT + offset;
        keyH = KEY_HEIGHT + offset;
        keyTextScale = Math.max(1f, keyH / KEY_HEIGHT);
        // Spread the digit row (including its margins) over the four symbol rows.
        if (symbols && numberRow) keyH += (digitHeight + 2 * KEY_MARGIN) / 4;
        if (symbols) {
            String[] rows=SymbolPages.rows(symbolPage);
            charRow(rows[0]); charRow(rows[1]);
            LinearLayout r=row(); letters.addView(r);
            button(r, symbolPage==1 ? "=\\<" : "123", symbolPage==1 ? "Дополнительные символы" : "Назад к цифрам",
                1.45f,keyH,theme.kbKeySecondary,theme.kbInk,14 * keyTextScale,() -> { edited(); symbolPage=symbolPage==1 ? 2 : 1; drawKeys(); });
            addChars(r,rows[2],1);
            letters.holdDelete(button(r,"⌫","Удалить",1.4f,keyH,theme.kbKeySecondary,theme.kbInk,18,this::backspace));
        } else {
            if(numberRow) {
                LinearLayout nr=row(); letters.addView(nr);
                for(char d : "1234567890".toCharArray()) {
                    String digit = String.valueOf(d);
                    button(nr, digit, null, 1, digitHeight, theme.kbKeyPrimary, theme.kbInk, 20 * keyTextScale, () -> insert(digit));
                }
            }
            charRow(russian ? "йцукенгшщзхъ" : "qwertyuiop");
            charRow(russian ? "фывапролджэ" : "asdfghjkl");
            LinearLayout r = row(); letters.addView(r);
            int shiftState = shiftLatch.locked() ? KeyIcons.SHIFT_LOCKED : shift ? KeyIcons.SHIFT_ON : KeyIcons.SHIFT_OFF;
            key(KeyIcons.shiftKey(this, shiftState, shift ? theme.kbOnAccent : theme.kbInk), r, "",
                shiftLatch.locked() ? "Caps Lock включён. Дважды нажмите для выключения" : "Shift. Дважды нажмите для Caps Lock",
                1.3f, keyH, shift ? theme.kbAccent : theme.kbKeySecondary, shift ? theme.kbOnAccent : theme.kbInk, 18, this::tapShift);
            addChars(r, russian ? "ячсмитьбю" : "zxcvbnm", 1);
            letters.holdDelete(button(r, "⌫", "Удалить", 1.3f, keyH, theme.kbKeySecondary, theme.kbInk, 18, this::backspace));
        }
        LinearLayout bottom = row(); letters.addView(bottom);
        TextView switchPage=button(bottom, symbols ? "АБВ" : "123", "Буквы или цифры и символы", 1.2f, keyH, theme.kbKeySecondary, theme.kbInk, 15 * keyTextScale,
            () -> { edited(); symbols = !symbols; symbolPage = 1; drawKeys(); });
        if(!symbols) letters.holdSymbols(switchPage);
        TextView language = button(bottom, russian ? "RU" : "EN", "Переключить русский и английский", 1, keyH, theme.kbKeySecondary, theme.kbInk, 15 * keyTextScale,
            () -> { edited(); russian = !russian; symbols = false; symbolPage = 1;
                if(canOffer(getCurrentInputEditorInfo())) warmLexicon(russian);
                updateCaps(); drawKeys(); });
        language.setOnLongClickListener(v -> {
            getSystemService(InputMethodManager.class).showInputMethodPicker(); return true;
        });
        boolean prominentCommaHint = letterSymbols && prominentLetterSymbols;
        TextView comma = key(KeyIcons.commaKey(this,
                prominentCommaHint ? theme.kbHintProminent : theme.kbHint,
                (prominentCommaHint ? 14.5f : 13f) * keyTextScale,
                !quickSymbols, prominentCommaHint),
            bottom, ",", "Запятая, удерживать для настроек", .8f, keyH, theme.kbKeyPrimary, theme.kbInk, 19 * keyTextScale, () -> insert(","));
        if(quickSymbols) letters.quickSymbol(comma,",");
        else letters.holdSettings(comma);
        letters.holdSpace(button(bottom, "", "Пробел", 3.3f, keyH, theme.kbKeyPrimary, theme.kbInk, 14, this::space));
        mic = key(new MicKey(this, theme), bottom, "", "Начать диктовку", 1.08f, keyH, theme.kbKeyPrimary, theme.kbInk, 14, this::toggleMic);
        mic.setOnTouchListener((v, event) -> {
            int a = event.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                v.setPressed(true);
                MicGesture.State state = decoding ? MicGesture.State.DECODING :
                    active != null ? MicGesture.State.RECORDING : MicGesture.State.IDLE;
                micAct(micGesture.down(event.getEventTime(), state));
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                v.setPressed(false);
                micAct(micGesture.up(event.getEventTime()));
            }
            return true;
        });
        TextView period=button(bottom, ".", null, .8f, keyH, theme.kbKeyPrimary, theme.kbInk, 19 * keyTextScale, () -> insert("."));
        if(quickSymbols) letters.quickSymbol(period,".");
        key(KeyIcons.enterKey(this, theme.kbInk), bottom, "", "Ввод", 1.15f, keyH, theme.kbKeySecondary, theme.kbInk, 19, this::enter);
        renderStatus();
    }

    private void charRow(String chars) {
        LinearLayout r = row(); letters.addView(r); addChars(r, chars, 1);
    }

    private void addChars(LinearLayout r, String chars, float weight) {
        for (int i=0; i<chars.length(); i++) {
            String lower = String.valueOf(chars.charAt(i));
            String key = shift && !symbols ? lower.toUpperCase(Locale.ROOT) : lower;
            if (!symbols) {
                String[] opts = LetterSymbols.options(lower.charAt(0), russian, numberRow, letterSymbols);
                String desc = null;
                if (opts.length > 0) {
                    StringBuilder d = new StringBuilder(key).append(", удерживать для ");
                    for (int j = 0; j < opts.length; j++) {
                        if (j > 0) d.append(", ");
                        String o = opts[j];
                        d.append(o.length() == 1 && Character.isLetter(o.charAt(0)) && shift
                            ? o.toUpperCase(Locale.ROOT) : o);
                    }
                    desc = d.toString();
                }
                boolean prominentHints = letterSymbols && prominentLetterSymbols;
                FrameLayout wrap = new FrameLayout(this);
                TextView letter = new TextView(this);
                letter.setText(key); letter.setTextColor(theme.kbInk); letter.setTextSize(20 * keyTextScale);
                letter.setGravity(Gravity.CENTER); letter.setSingleLine();
                if (prominentHints) letter.setPadding(0, dp(4), 0, 0);
                letter.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                wrap.addView(letter, new FrameLayout.LayoutParams(-1, -1));
                String hint = LetterSymbols.hint(lower.charAt(0), russian, numberRow, letterSymbols);
                if (hint != null) {
                    TextView h = new TextView(this);
                    h.setText(hint);
                    h.setTextColor(prominentHints ? theme.kbHintProminent : theme.kbHint);
                    h.setTextSize((prominentHints ? 11f : 9f) * keyTextScale);
                    if (prominentHints) {
                        h.setTypeface(PROMINENT_HINT_TYPEFACE);
                        h.setIncludeFontPadding(false);
                    }
                    h.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT);
                    hp.topMargin = dp(2); hp.rightMargin = dp(3);
                    wrap.addView(h, hp);
                }
                FrameLayout v = key(wrap, r, key, desc, weight, keyH, theme.kbKeyPrimary, theme.kbInk, 20, () -> insert(key));
                letters.addLetter(lower.charAt(0), v);
            } else {
                TextView v = button(r, key, null, weight, keyH, theme.kbKeyPrimary, theme.kbInk, 20 * keyTextScale, () -> insert(key));
                if(quickSymbols) letters.quickSymbol(v,key);
                String alternatives = SymbolPages.alternatives(lower.charAt(0));
                if (!alternatives.isEmpty()) v.setOnLongClickListener(anchor -> {
                    Context menuContext = new ContextThemeWrapper(this,
                        theme.dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
                    PopupMenu menu = new PopupMenu(menuContext, anchor);
                    for(int j=0;j<alternatives.length();j++) menu.getMenu().add(alternatives.substring(j,j+1));
                    menu.setOnMenuItemClickListener(item -> { insert(item.getTitle().toString()); return true; });
                    menu.show(); return true;
                });
            }
        }
    }
    private void openSettings() {
        if (destroyed || !isInputViewShown()) return;
        edited();
        requestHideSelf(0);
        if (ownDemo(getCurrentInputEditorInfo())) return;
        startActivity(new Intent(this, SetupActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }
    private void tapShift() {
        invalidatePendingEdit();
        shiftLatch.tap(SystemClock.uptimeMillis(),shift);
        updateCaps(); drawKeys();
    }
    private void clearSpace() {
        lastSpaceTarget = null; expectedSpaceCursor = -1; lastSpaceTime = 0;
    }
    private void invalidatePendingEdit() {
        editGeneration++; pendingSwipe = 0; clearSpace(); clearAutoSpace(); clearChoices();
    }
    private void edited() { invalidatePendingEdit(); shiftLatch.typed(); }
    private void clearAutoSpace() { autoSpaceTarget = null; expectedAutoSpaceCursor = -1; }
    private void refreshCaps() {
        boolean hadShift = shift;
        updateCaps();
        if (shift != hadShift) drawKeys();
    }
    private static boolean unselected(InputConnection c) {
        CharSequence selection = c.getSelectedText(0);
        return selection == null || selection.length() == 0;
    }
    private void insert(String key) {
        InputConnection c = getCurrentInputConnection();
        boolean trim = c != null && autoSpaceTarget == c && key.length() == 1
            && ",.!?:;".contains(key) && unselected(c)
            && " ".contentEquals(nonNull(c.getTextBeforeCursor(1, 0)));
        edited();
        boolean committed=false;
        if(c!=null) {
            String text=key;
            if(",".equals(key)) {
                EditorInfo e=getCurrentInputEditorInfo();
                if(canTypeSmart(e) && !addressField(e)) {
                    CharSequence next=c.getTextAfterCursor(1,0);
                    if(next==null || next.length()==0 ||
                            (!Character.isWhitespace(next.charAt(0)) && !Character.isSpaceChar(next.charAt(0)))) text=", ";
                }
            }
            int before=cursor;
            c.beginBatchEdit();
            try {
                boolean trimmed=trim && c.deleteSurroundingText(1,0);
                committed=c.commitText(text,1);
                if(committed && ", ".equals(text)) {
                    autoSpaceTarget=c; expectedAutoSpaceCursor=before<0 ? -1 : before+2-(trimmed?1:0);
                }
            }
            finally { c.endBatchEdit(); }
        }
        refreshCaps();
        if(committed && key.length()==1 && Character.isLetter(key.charAt(0))) offerWord(false);
    }
    private static CharSequence nonNull(CharSequence c) { return c == null ? "" : c; }

    private void space() {
        InputConnection c = getCurrentInputConnection();
        EditorInfo e = getCurrentInputEditorInfo();
        if (c == null) return;
        boolean keep=offer!=null && offer.target==c && !offer.spaced;
        ++editGeneration; pendingSwipe = 0; shiftLatch.typed(); clearChoices();
        boolean alreadySpaced = autoSpaceTarget == c && unselected(c)
            && " ".contentEquals(nonNull(c.getTextBeforeCursor(1,0)));
        clearAutoSpace();
        long now = SystemClock.uptimeMillis();
        if (alreadySpaced) {
            lastSpaceTarget = c; lastSpaceTime = now; expectedSpaceCursor = cursor;
            return;
        }
        if (canTypeSmart(e) && c == lastSpaceTarget && now - lastSpaceTime <= 430 && unselected(c)
            && SpaceRule.canPunctuate(c.getTextBeforeCursor(2, 0))) {
            clearSpace();
            c.beginBatchEdit();
            try {
                if (c.deleteSurroundingText(1, 0)) c.commitText(". ", 1);
                else c.commitText(" ", 1);
            } finally { c.endBatchEdit(); }
        } else {
            int after = cursor < 0 ? -1 : cursor + 1;
            boolean allow = canTypeSmart(e) && unselected(c);
            if (c.commitText(" ", 1) && allow) {
                lastSpaceTarget = c; lastSpaceTime = now; expectedSpaceCursor = after;
            } else clearSpace();
        }
        refreshCaps();
        if(keep) offerWord(true);
    }
    private String layoutId(boolean ru, Map<Character,SwipeDecoder.Point> centers) {
        StringBuilder id=new StringBuilder();
        String keys=ru ? "йцукенгшщзхъфывапролджэячсмитьбю" : "qwertyuiopasdfghjklzxcvbnm";
        for(char ch:keys.toCharArray()) {
            SwipeDecoder.Point p=centers.get(ch);
            if(p!=null) id.append(ch).append(p.x).append(',').append(p.y).append(';');
        }
        return id.toString();
    }
    private Lexicon lexicon(boolean ru) throws java.io.IOException {
        int i=ru?0:1;
        Lexicon cached=builtIn.get(i);
        if(cached!=null) return cached;
        String base="dictionaries/"+PersonalDictionary.key(ru);
        try(var everyday=new InputStreamReader(getAssets().open(base+".txt"),StandardCharsets.UTF_8);
            var general=new InputStreamReader(getAssets().open(base+"-aosp.txt"),StandardCharsets.UTF_8)) {
            Lexicon words=new Lexicon(SwipeDecoder.mergedTable(everyday,general,ru));
            builtIn.set(i,words);
            return words;
        }
    }
    private void warmLexicon(boolean ru) {
        int i=ru?0:1;
        if(destroyed || reading[i] || builtIn.get(i)!=null) return;
        reading[i]=true;
        swipeWorker.execute(() -> {
            try { lexicon(ru); } catch(java.io.IOException ignored) {}
            ui.post(() -> {
                reading[i]=false;
                if(!destroyed && builtIn.get(i)!=null && offer!=null && offer.ru==ru) renderOffer();
            });
        });
    }
    private void warmNextWords() {
        if(!nextWordsEnabled || nextWordsRequested) return;
        nextWordsRequested=true;
        swipeWorker.execute(() -> {
            try(var source=getAssets().open("dictionaries/next-words.bin")) {
                NextWordLexicon loaded=NextWordLexicon.read(source);
                ui.post(() -> {
                    if(destroyed) return;
                    nextWords=loaded;
                    requestStripRefresh();
                });
            } catch(java.io.IOException ignored) {}
        });
    }
    private SwipeDecoder decoder(boolean ru,String layout,Map<Character,SwipeDecoder.Point> centers) throws java.io.IOException {
        int i=ru?0:1;
        SwipeTemplate current=swipeCache.get(i);
        if(current!=null && layout.equals(current.geometry)) return current.decoder;
        SwipeDecoder result=new SwipeDecoder(lexicon(ru).words,centers);
        swipeCache.set(i,new SwipeTemplate(layout,result));
        return result;
    }
    private void warmSwipePersonal() {
        if (destroyed || !swipeEnabled || symbols) return;
        final boolean ru = russian;
        final SwipeTemplate warm = swipeCache.get(ru ? 0 : 1);
        if (warm == null) return;
        swipeWorker.execute(() -> {
            PersonalDictionary.LangLexicon saved = PersonalDictionary.wordsBlocking(this, ru);
            warm.decoder.prepare(saved.base, saved.added);
        });
    }
    private void warmSwipe(Map<Character,SwipeDecoder.Point> centers) {
        if (destroyed || symbols || !swipeEnabled || centers.size()<(russian ? 32 : 26)) return;
        final boolean ru=russian;
        final int lang=ru ? 0 : 1;
        final String id=layoutId(ru,centers);
        if(id.equals(geometryRequested[lang])) return;
        geometryRequested[lang]=id;
        swipeWorker.execute(() -> {
            try {
                SwipeDecoder dec=decoder(ru,id,centers);
                PersonalDictionary.LangLexicon saved=PersonalDictionary.wordsBlocking(this,ru);
                dec.prepare(saved.base,saved.added);
            }
            catch(java.io.IOException ex) {
                ui.post(() -> { if(id.equals(geometryRequested[lang])) geometryRequested[lang]=null; });
            }
        });
    }
    private void swipeHint(int message) {
        long now=SystemClock.uptimeMillis();
        if(now-lastSwipeHint<2800) return;
        lastSwipeHint=now;
        Toast.makeText(this,message,Toast.LENGTH_SHORT).show();
    }
    private void commitSwipe(List<SwipeDecoder.Point> trace, Map<Character, SwipeDecoder.Point> centers) {
        final InputConnection target = getCurrentInputConnection();
        final EditorInfo editor = getCurrentInputEditorInfo();
        if (destroyed || symbols || !swipeEnabled) return;
        if (target == null || !canTypeSmart(editor)) {
            SwipeStatus.set(this,R.string.settings_swipe_unsupported);
            return;
        }
        clearSpace(); clearAutoSpace(); clearChoices(); shiftLatch.breakTapSequence();
        final long ticket=++editGeneration;
        pendingSwipe=ticket;
        final boolean ru=russian, capital=shift, allCaps=shiftLatch.locked();
        final String layout=layoutId(ru,centers);
        final String lang=ru ? "RU" : "EN";
        final int samples=trace.size();
        final boolean allowPersonal=canOffer(editor);
        final PersonalDictionary.LangLexicon loadedPersonal=allowPersonal
            ? PersonalDictionary.wordsIfLoaded(ru)
            : PersonalDictionary.LangLexicon.EMPTY;
        SwipeStatus.set(this,R.string.settings_swipe_searching,lang,samples);
        SwipeTemplate warm=swipeCache.get(ru ? 0 : 1);
        if(warm!=null && layout.equals(warm.geometry) && loadedPersonal!=null
                && warm.decoder.isPrepared(loadedPersonal.base,loadedPersonal.added)) {
            // A prepared dictionary is a bounded in-memory operation. Commit in this input turn
            // before Android can deliver a selection callback from another touch.
            finishSwipe(ticket,target,editor,lang,samples,
                warm.decoder.rank(trace,loadedPersonal.base,loadedPersonal.added),false,capital,allCaps);
            return;
        }
        swipeWorker.execute(() -> {
            String[] match=new String[0];
            boolean loadFailed=false;
            try {
                PersonalDictionary.LangLexicon saved=allowPersonal
                    ? PersonalDictionary.wordsBlocking(this,ru)
                    : PersonalDictionary.LangLexicon.EMPTY;
                SwipeDecoder dec=decoder(ru,layout,centers);
                dec.prepare(saved.base,saved.added);
                match=dec.rank(trace,saved.base,saved.added);
            }
            catch(java.io.IOException ex) { loadFailed=true; }
            final String[] candidate=match; final boolean error=loadFailed;
            ui.post(() -> finishSwipe(ticket,target,editor,lang,samples,candidate,error,capital,allCaps));
        });
    }
    private void finishSwipe(long ticket,InputConnection target,EditorInfo editor,String language,
                             int samples,String[] candidates,boolean error,boolean capital,boolean allCaps) {
        if(pendingSwipe==ticket) { pendingSwipe=0; requestStripRefresh(); }
        if(destroyed || ticket!=editGeneration || target!=getCurrentInputConnection()
            || editor!=getCurrentInputEditorInfo() || !isInputViewShown()) {
            SwipeStatus.trace("commit cancelled: destroyed="+destroyed+" generation="+(ticket==editGeneration)+
                " sameConnection="+(target==getCurrentInputConnection())+" sameEditor="+(editor==getCurrentInputEditorInfo())+
                " visible="+isInputViewShown());
            if(pendingSwipe==0) SwipeStatus.set(this,R.string.settings_swipe_cancelled);
            return;
        }
        if(candidates.length==0) {
            SwipeStatus.set(this,error ? R.string.settings_swipe_load_failed : R.string.settings_swipe_no_match,language,samples);
            swipeHint(error ? R.string.swipe_hint_load_failed : R.string.swipe_hint_no_match);
            return;
        }
        String[] words=candidates.clone();
        for(int i=0;i<words.length;i++) words[i]=caseWord(words[i],capital,allCaps);
        String word=words[0];
        CharSequence before=cursor<0 ? "" : nonNull(target.getTextBeforeCursor(1,0));
        String prefix=before.length()!=0 && Character.isLetterOrDigit(before.charAt(0)) ? " " : "";
        int pos=cursor<0 ? -1 : cursor+prefix.length()+word.length()+1;
        if(target.commitText(prefix+word+" ",1)) {
            autoSpaceTarget=target; expectedAutoSpaceCursor=pos; shiftLatch.typed();
            SwipeStatus.set(this,R.string.settings_swipe_inserted,language,samples);
            refreshCaps();
            showChoices(new SwipeChoices(target,editor,words,pos<0 ? -1 : pos-word.length()-1,pos));
        } else {
            SwipeStatus.set(this,R.string.settings_swipe_rejected,language,samples);
            swipeHint(R.string.swipe_hint_rejected);
        }
    }
    private static String caseWord(String word,boolean capital,boolean allCaps) {
        return allCaps ? word.toUpperCase(Locale.ROOT) :
            capital ? word.substring(0,1).toUpperCase(Locale.ROOT)+word.substring(1) : word;
    }
    private void clearChoices() {
        currentChoices=null; offer=null; undo=null;
        if(strip!=Strip.FALLBACK) clearStrip();
        requestStripRefresh();
    }
    private void clearStrip() {
        strip=Strip.EMPTY;
        shownPrediction=null;
        pasteShown=false;
        if(candidateBar!=null && candidateBar.getChildCount()!=0) candidateBar.removeAllViews();
    }
    private void requestStripRefresh() {
        if(!inputViewActive || destroyed || stripQueued || candidateBar==null) return;
        stripQueued=true;
        candidateBar.post(stripRefresh);
    }
    private void listenClipboard(boolean listen) {
        if(clipboardListening==listen) return;
        clipboardListening=listen;
        clipboardPresent=null;
        clipboard.setListening(listen);
    }
    private void stopStrip() {
        inputViewActive=false;
        if(stripQueued) candidateBar.removeCallbacks(stripRefresh);
        stripQueued=false;
        listenClipboard(false);
        clearStrip();
    }
    private boolean stripVisible() {
        return inputViewActive && !destroyed && candidateBar!=null && isInputViewShown()
            && root.isShown() && root.getWindowVisibility()==View.VISIBLE;
    }
    private void refreshStrip() {
        stripQueued=false;
        if(stripVisible() && active==null && !decoding && heldConnection==null) {
            EditorInfo editor=getCurrentInputEditorInfo();
            maybeShowPending(editor);
            if(strip!=Strip.PRIORITY && strip!=Strip.PENDING && pendingSwipe==0 && canOffer(editor)) {
                InputConnection target=getCurrentInputConnection();
                if(target!=null) {
                    renderFallbacks(target,editor);
                    return;
                }
            }
        }
        listenClipboard(false);
        if(strip==Strip.FALLBACK) clearStrip();
    }
    private void renderFallbacks(InputConnection target,EditorInfo editor) {
        listenClipboard(true);
        if(clipboardPresent==null) clipboardPresent=clipboard.hasText();
        boolean paste=clipboardPresent;
        Prediction prediction=predictionAt(target);
        String[] words=prediction==null ? null : prediction.words;
        String[] previous=shownPrediction==null ? null : shownPrediction.words;
        int casing=shiftLatch.locked() ? 2 : shift ? 1 : 0;
        if(strip==Strip.FALLBACK && paste==pasteShown && words==previous && (words==null || casing==shownCase)) {
            shownPrediction=prediction;
            return;
        }
        if(strip==Strip.FALLBACK) clearStrip();
        if(words==null && !paste) return;
        strip=Strip.FALLBACK;
        shownPrediction=prediction;
        shownCase=casing;
        pasteShown=paste;
        int count=words==null ? 0 : Math.min(words.length,paste ? 2 : 3);
        boolean single=count+(paste ? 1 : 0)==1;
        if(single) placeholder();
        for(int i=0;i<count;i++) {
            String word=caseWord(words[i],shift,shiftLatch.locked());
            chip(word,"Следующее слово: "+word,false,() -> chooseNextWord(target,editor,words,word,casing));
        }
        if(paste) chip("Вставить","Вставить из буфера",false,() -> pasteClipboard(target,editor));
        if(single) placeholder();
    }
    private Prediction predictionAt(InputConnection target) {
        if(!nextWordsEnabled || symbols || nextWords==null) return null;
        if(Build.VERSION.SDK_INT>=31) {
            SurroundingText surrounding=target.getSurroundingText(NextWordLexicon.CONTEXT,1,0);
            if(surrounding==null || surrounding.getSelectionStart()!=surrounding.getSelectionEnd()) return null;
            int end=surrounding.getSelectionEnd();
            CharSequence text=surrounding.getText();
            int position=surrounding.getOffset()<0 ? cursor : surrounding.getOffset()+end;
            return prediction(nextWords.following(text,end,surrounding.getOffset()==0,russian),position,
                end==text.length() ? -1 : text.charAt(end));
        }
        if(cursor<0) return null;
        CharSequence before=target.getTextBeforeCursor(NextWordLexicon.CONTEXT,0);
        if(before==null) return null;
        String[] words=nextWords.following(before,before.length(),before.length()<NextWordLexicon.CONTEXT,russian);
        if(words==null || !unselected(target)) return null;
        CharSequence after=target.getTextAfterCursor(1,0);
        return after==null ? null : prediction(words,cursor,after.length()==0 ? -1 : after.charAt(0));
    }
    private static Prediction prediction(String[] words,int position,int following) {
        if(words==null || position<0 || (following>=0 && !NextWordLexicon.whitespace((char)following)
            && ",.!?:;…)]}»”".indexOf(following)<0)) return null;
        return new Prediction(words,position,following);
    }
    private boolean fallbackStillCurrent(InputConnection target,EditorInfo editor) {
        return strip==Strip.FALLBACK && stripVisible() && active==null && !decoding && pendingSwipe==0
            && heldConnection==null && target==getCurrentInputConnection() && editor==getCurrentInputEditorInfo()
            && canOffer(editor);
    }
    private void chooseNextWord(InputConnection target,EditorInfo editor,String[] words,String word,int casing) {
        Prediction shown=shownPrediction;
        if(shown==null || shown.words!=words || shownCase!=casing || !fallbackStillCurrent(target,editor)) return;
        Prediction live=predictionAt(target);
        if(live==null || live.words!=words || live.position!=shown.position || live.following!=shown.following) {
            requestStripRefresh();
            return;
        }
        edited();
        boolean append=live.following<0;
        String text=append ? word+" " : word;
        int advance=!append && NextWordLexicon.whitespace((char)live.following) ? 2 : 1;
        if(target.commitText(text,advance) && append) {
            autoSpaceTarget=target;
            expectedAutoSpaceCursor=live.position+text.length();
        }
        refreshCaps();
    }
    private void pasteClipboard(InputConnection target,EditorInfo editor) {
        if(!pasteShown || !fallbackStillCurrent(target,editor)) return;
        if(clipboard.paste(text -> {
            edited();
            return target.commitText(text,1);
        })) {
            clipboardPresent=false;
            refreshCaps();
        } else {
            clipboardPresent=null;
            requestStripRefresh();
        }
    }
    private boolean ownDemo(EditorInfo e) {
        return e!=null && getPackageName().equals(e.packageName) && e.fieldId==R.id.voice_demo
            && SetupActivity.PRIVATE_VOICE_DEMO.equals(e.privateImeOptions);
    }
    private boolean canOffer(EditorInfo e) {
        if(!canTypeSmart(e)) return false;
        if(ownDemo(e)) return true;
        if((e.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)!=0 ||
                (e.inputType & InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)!=0) return false;
        return !addressField(e);
    }
    private static boolean addressField(EditorInfo e) {
        int variation=e.inputType & InputType.TYPE_MASK_VARIATION;
        return variation==InputType.TYPE_TEXT_VARIATION_URI || variation==InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            || variation==InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS;
    }
    private String candidateAt(InputConnection c,boolean spaced,boolean ru) {
        if(!unselected(c)) return null;
        String before=nonNull(c.getTextBeforeCursor(WordLexicon.MAX+(spaced?2:1),0)).toString();
        if(spaced) {
            if(!before.endsWith(" ")) return null;
            before=before.substring(0,before.length()-1);
        } else {
            CharSequence after=c.getTextAfterCursor(1,0);
            if(after!=null && after.length()>0 && Character.isLetterOrDigit(after.charAt(0))) return null;
        }
        return WordLexicon.typedWord(before,ru);
    }
    private boolean stillCurrent(AddWord x) {
        return x.target==getCurrentInputConnection() && x.editor==getCurrentInputEditorInfo()
            && x.ru==russian && canOffer(x.editor) && x.original.equals(candidateAt(x.target,x.spaced,x.ru));
    }
    private void offerWord(boolean spaced) {
        EditorInfo e=getCurrentInputEditorInfo();
        InputConnection c=getCurrentInputConnection();
        if(symbols || candidateBar==null || c==null || !canOffer(e)) return;
        String word=candidateAt(c,spaced,russian);
        if(word==null) return;
        offer=new AddWord(c,e,word,WordLexicon.normalize(word,russian),spaced,russian);
        renderOffer();
    }
    private void renderOffer() {
        AddWord x=offer;
        if(x==null) return;
        int index=x.ru?0:1;
        Lexicon base=builtIn.get(index);
        if(base==null) { warmLexicon(x.ru); return; }
        PersonalDictionary.LangLexicon saved=PersonalDictionary.wordsIfLoaded(x.ru);
        if(saved==null) { PersonalDictionary.warm(this); return; }
        if(symbols || base.words.contains(x.normalized) || saved.contains(x.normalized) ||
                saved.size()>=WordLexicon.CAP || !stillCurrent(x)) { clearChoices(); return; }
        clearStrip();
        strip=Strip.PRIORITY;
        placeholder();
        chip("+ "+x.original,"Добавить в словарь: "+x.original,true,()->saveWord(x));
        placeholder();
    }
    private void saveWord(AddWord x) {
        if(x!=offer || !isInputViewShown() || !stillCurrent(x)) { clearChoices(); return; }
        if(PersonalDictionary.addWord(this,x.ru,x.normalized)) {
            Toast.makeText(this,"Слово добавлено в словарь",Toast.LENGTH_SHORT).show();
        }
        clearChoices();
    }
    private void placeholder() {
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(CHIP_HEIGHT),1);
        lp.setMargins(dp(2),dp(2),dp(2),dp(2));
        candidateBar.addView(new View(this),lp);
    }
    private void fitChip(TextView chip) {
        LinearLayout.LayoutParams lp=(LinearLayout.LayoutParams)chip.getLayoutParams();
        lp.width=LinearLayout.LayoutParams.WRAP_CONTENT; lp.weight=0;
        chip.setEllipsize(null);
    }
    private TextView chip(String title,String desc,boolean main,Runnable action) {
        TextView option=button(candidateBar,title,desc,1,CHIP_HEIGHT, main?theme.kbChipMain:theme.kbChipRegular,theme.kbInk,14,action);
        option.setEllipsize(TextUtils.TruncateAt.END);
        option.setPadding(dp(5),0,dp(5),0);
        if(main) option.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        return option;
    }
    private void showChoices(SwipeChoices choices) {
        clearChoices();
        if(candidateBar==null || symbols) return;
        clearStrip();
        strip=Strip.PRIORITY;
        currentChoices=choices;
        for(int i:new int[]{1,0,2}) {
            if(i>=choices.words.length) { placeholder(); continue; }
            String word=choices.words[i];
            chip(word,(i==0?"Основной вариант: ":i==1?"Второй вариант: ":"Третий вариант: ")+word,
                i==0,()->chooseSwipeWord(choices,i));
        }
    }
    private void chooseSwipeWord(SwipeChoices choices,int index) {
        if(choices!=currentChoices) return;
        clearChoices();
        if(index==0 || index>=choices.words.length || choices.connection!=getCurrentInputConnection()
            || choices.editor!=getCurrentInputEditorInfo() || !isInputViewShown()) return;
        InputConnection c=choices.connection;
        String suffix=choices.words[0]+" ";
        CharSequence before=c.getTextBeforeCursor(suffix.length(),0);
        if(!suffix.contentEquals(nonNull(before)) || !unselected(c)) return;
        // Replace only if Android can confirm the insertion's original cursor.
        int end=choices.end;
        if(end<0 || (cursor!=end && cursor!=choices.start)) return;
        int start=end-suffix.length();
        if(start<0) return;
        final String replacement=choices.words[index]+" ";
        edited();
        c.beginBatchEdit();
        try {
            if(c.setSelection(start,end)) {
                if(c.commitText(replacement,1)) {
                    autoSpaceTarget=c; expectedAutoSpaceCursor=start+replacement.length();
                } else c.setSelection(end,end);
            }
        } finally { c.endBatchEdit(); }
        refreshCaps();
    }
    private boolean heldEditorStillActive() {
        return !destroyed && isInputViewShown() && heldConnection!=null && heldEditor!=null
            && heldConnection==getCurrentInputConnection() && heldEditor==getCurrentInputEditorInfo();
    }
    private void openQuickSymbols() {
        ++editGeneration; pendingSwipe=0; clearSpace(); clearChoices(); shiftLatch.breakTapSequence();
        quickSymbols=true;
        symbols=true; symbolPage=1;
        drawKeys();
    }
    private void closeQuickSymbols(String choice) {
        quickSymbols=false; symbols=false; symbolPage=1;
        if(choice!=null && heldEditorStillActive()) insert(choice);
        else updateCaps();
        if(!destroyed) drawKeys();
    }
    private void cancelHeldKeys() { if(letters!=null) letters.cancelHeld(); }

    private void backspace() { deleteOne(); }
    private boolean deleteOne() {
        edited();
        InputConnection c = getCurrentInputConnection();
        if (c == null) return false;
        boolean deleted;
        CharSequence selected = c.getSelectedText(0);
        if (selected != null && selected.length() > 0) deleted=c.commitText("",1);
        else {
            // Use a grapheme boundary for ordinary editors, so emoji / combining marks are not torn apart.
            // Do not request surrounding content from a password or incognito text field.
            EditorInfo e=getCurrentInputEditorInfo();
            CharSequence before=canDictate(e) ? c.getTextBeforeCursor(96,0) : null;
            if(before!=null && before.length()==0) { refreshCaps(); return false; }
            int units=0;
            if(before!=null && before.length()>0) {
                BreakIterator boundaries=BreakIterator.getCharacterInstance(Locale.ROOT);
                boundaries.setText(before.toString());
                boundaries.last();
                int boundary=boundaries.previous();
                if(boundary!=BreakIterator.DONE) units=before.length()-boundary;
            }
            deleted=units>0 && c.deleteSurroundingText(units,0);
            if(!deleted) deleted=c.deleteSurroundingTextInCodePoints(1,0);
            if(!deleted) { sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL); deleted=true; }
        }
        refreshCaps();
        if(deleted) offerWord(false);
        return deleted;
    }
    private long repeatDeleteImpl(int index) {
        InputConnection c = getCurrentInputConnection();
        EditorInfo e = getCurrentInputEditorInfo();
        if (!deleteWords || index < 10 || c == null || !canDictate(e) || !unselected(c)) {
            return deleteOne() ? HeldKeys.DELETE_INTERVAL : 0;
        }
        CharSequence before = c.getTextBeforeCursor(256, 0);
        int units = before == null ? 0 : DeleteRule.wordUnits(before);
        boolean deleted = false;
        if (units > 0) {
            edited();
            c.beginBatchEdit();
            try { deleted = c.deleteSurroundingText(units, 0); } finally { c.endBatchEdit(); }
        }
        if (!deleted) return deleteOne() ? HeldKeys.DELETE_INTERVAL : 0;
        refreshCaps();
        offerWord(false);
        return Math.max(120, Math.round(300 * Math.pow(0.85, index - 10)));
    }
    private void enter() {
        edited();
        if (!sendDefaultEditorAction(true)) sendKeyChar('\n');
        updateCaps(); drawKeys();
    }
    private void updateCaps() {
        InputConnection c = getCurrentInputConnection();
        EditorInfo e = getCurrentInputEditorInfo();
        boolean auto = c != null && e != null && (e.inputType & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT
            && c.getCursorCapsMode(e.inputType) != 0;
        shift = shiftLatch.upper(auto);
    }
    static boolean allowsVoice(int type) {
        int cls = type & InputType.TYPE_MASK_CLASS, v = type & InputType.TYPE_MASK_VARIATION;
        if (cls != InputType.TYPE_CLASS_TEXT) return false;
        return v != InputType.TYPE_TEXT_VARIATION_PASSWORD && v != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            && v != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
    }
    private static boolean canTypeSmart(EditorInfo e) {
        // No learning or saved history: incognito/no-personalized-learning is safe for local swipe.
        return e != null && allowsVoice(e.inputType);
    }
    private boolean canDictate(EditorInfo e) {
        return canTypeSmart(e)
            && (ownDemo(e) || (e.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) == 0);
    }
    private void renderStatus() {
        if (mic == null || indicator == null) return;
        boolean allowed = canDictate(getCurrentInputEditorInfo());
        int state = decoding ? VoiceIndicator.DECODING : active != null ? VoiceIndicator.RECORDING : 0;
        mic.setEnabled(allowed);
        mic.setAlpha(1f);
        mic.setState(state);
        mic.setContentDescription(!allowed ? "Диктовка недоступна в этом поле" :
            decoding ? "Распознавание…" :
            active != null ? "Закончить и вставить" : "Начать диктовку. Удерживайте, чтобы говорить, пока держите");
        indicator.show(state);
        candidateBar.setVisibility(state==0?View.VISIBLE:View.INVISIBLE);
        if (abortDictation != null) abortDictation.setVisibility(state==0?View.GONE:View.VISIBLE);
        Window window = getWindow() == null ? null : getWindow().getWindow();
        if (window != null) {
            if (state != 0) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        requestStripRefresh();
        if (letters != null) letters.setSwipeEnabled(swipeEnabled && canTypeSmart(getCurrentInputEditorInfo()) && !symbols);
    }

    private void schedulePendingExpiry(String snapshot) {
        ui.postDelayed(() -> {
            if (pendingDictation == snapshot) hidePending();
        }, PENDING_TTL);
    }
    private void hidePending() {
        pendingDictation=null;
        if(strip==Strip.PENDING) clearStrip();
        requestStripRefresh();
    }
    private void maybeShowPending(EditorInfo editor) {
        if(pendingDictation==null) return;
        if(SystemClock.uptimeMillis()-pendingSince>PENDING_TTL) { hidePending(); return; }
        if(strip==Strip.PRIORITY || strip==Strip.PENDING || !canDictate(editor)) return;
        clearStrip();
        strip=Strip.PENDING;
        placeholder();
        fitChip(chip("Вставить диктовку", "Вставить распознанный текст", true, this::insertPending));
        TextView dismiss=chip("✕", "Скрыть диктовку", false, this::hidePending);
        LinearLayout.LayoutParams dismissLp=(LinearLayout.LayoutParams)dismiss.getLayoutParams();
        dismissLp.width=dp(CHIP_HEIGHT); dismissLp.weight=0;
        dismiss.setPadding(0,0,0,0);
        placeholder();
    }
    private void insertPending() {
        String text = pendingDictation;
        if (text == null) return;
        InputConnection c = getCurrentInputConnection();
        EditorInfo e = getCurrentInputEditorInfo();
        if (SystemClock.uptimeMillis() - pendingSince > PENDING_TTL) { pendingDictation = null; clearChoices(); return; }
        if (c == null || !canDictate(e)) { clearChoices(); return; }
        pendingDictation = null;
        if (!commitDictation(c, text)) {
            Toast.makeText(this, "Приложение не приняло текст.", Toast.LENGTH_SHORT).show();
            clearChoices();
        }
    }
    private boolean commitDictation(InputConnection c, String transcript) {
        CharSequence selected = c.getSelectedText(0);
        CharSequence before = c.getTextBeforeCursor(1, 0);
        String prefix = (selected == null || selected.length() == 0) && before != null && before.length() > 0
            && Character.isLetterOrDigit(before.charAt(before.length()-1))
            && Character.isLetterOrDigit(transcript.charAt(0)) ? " " : "";
        String inserted = prefix + transcript;
        int end = cursor < 0 ? -1 : cursor + inserted.length();
        if (!c.commitText(inserted, 1)) return false;
        showUndo(c, getCurrentInputEditorInfo(), inserted, end);
        return true;
    }
    private void showUndo(InputConnection c, EditorInfo e, String inserted, int end) {
        clearChoices();
        undo = new DictationUndo(c, e, inserted, end);
        if (candidateBar == null) return;
        clearStrip();
        strip=Strip.PRIORITY;
        placeholder();
        fitChip(chip("Удалить вставленный текст", "Удалить вставленный текст диктовки", true, this::undoDictation));
        placeholder();
    }
    private void undoDictation() {
        DictationUndo u = undo;
        if (u == null) return;
        InputConnection c = getCurrentInputConnection();
        if (c != u.connection || getCurrentInputEditorInfo() != u.editor || !unselected(c)) return;
        if (u.expectedEnd >= 0 && cursor != u.expectedEnd) return;
        if (!u.inserted.contentEquals(nonNull(c.getTextBeforeCursor(u.inserted.length(), 0)))) return;
        c.beginBatchEdit();
        try { c.deleteSurroundingText(u.inserted.length(), 0); } finally { c.endBatchEdit(); }
        clearChoices();
    }

    @Override public void onStartInput(EditorInfo info, boolean restarting) {
        stopStrip();
        cancelHeldKeys();
        super.onStartInput(info, restarting);
        cursor = info.initialSelStart == info.initialSelEnd ? info.initialSelStart : -1;
        edited(); detach();
    }
    @Override public void onStartInputView(EditorInfo info, boolean restarting) {
        cancelHeldKeys();
        super.onStartInputView(info, restarting);
        inputViewActive=true;
        swipeEnabled=SwipePrefs.enabled(this);
        symbolPage=1;
        int type = info.inputType & InputType.TYPE_MASK_CLASS;
        symbols = type == InputType.TYPE_CLASS_NUMBER || type == InputType.TYPE_CLASS_PHONE || type == InputType.TYPE_CLASS_DATETIME;
        if(canOffer(info)) { warmNextWords(); warmLexicon(russian); }
        applyTheme();
        updateCaps(); drawKeys(); renderStatus();
    }
    @Override public void onUpdateSelection(int oldStart, int oldEnd, int newStart, int newEnd,
                                            int candidatesStart, int candidatesEnd) {
        super.onUpdateSelection(oldStart, oldEnd, newStart, newEnd, candidatesStart, candidatesEnd);
        cursor = newStart == newEnd ? newStart : -1;
        if(offer!=null && (cursor<0 || !stillCurrent(offer))) clearChoices();
        SwipeChoices candidates=currentChoices;
        if(candidates!=null && candidates.end>=0 && cursor!=candidates.end && cursor!=candidates.start)
            clearChoices();
        if(undo!=null && undo.expectedEnd>=0 && cursor!=undo.expectedEnd) clearChoices();
        if (lastSpaceTarget != null && expectedSpaceCursor >= 0 && cursor != expectedSpaceCursor) clearSpace();
        if (autoSpaceTarget != null && expectedAutoSpaceCursor >= 0 && cursor != expectedAutoSpaceCursor) clearAutoSpace();
        if (oldStart >= 0 && oldEnd >= 0 && (oldStart != newStart || oldEnd != newEnd)) {
            if (pendingSwipe != 0) { ++editGeneration; pendingSwipe = 0; }
        }
        requestStripRefresh();
    }
    @Override public void onFinishInputView(boolean finishingInput) { stopStrip(); cancelHeldKeys(); edited(); detach(); super.onFinishInputView(finishingInput); }
    @Override public void onFinishInput() { stopStrip(); cancelHeldKeys(); edited(); detach(); super.onFinishInput(); }
    @Override public void onWindowHidden() { stopStrip(); cancelHeldKeys(); edited(); detach(); super.onWindowHidden(); }
    @Override public void onDestroy() {
        destroyed = true;
        stopStrip();
        cancelHeldKeys();
        SwipePrefs.prefs(this).unregisterOnSharedPreferenceChangeListener(swipePrefListener);
        PersonalDictionary.removeListener(dictionaryListener);
        edited(); discard(); pendingDictation = null; swipeWorker.shutdownNow();
        if (idleRelease != null) idleRelease.cancel(false);
        worker.execute(this::releaseEngine);
        worker.shutdown(); super.onDestroy();
    }

    private void toggleMic() { if (active != null) stopDictation(); else startDictation(); }
    private void micAct(MicGesture.Act act) {
        if (act == MicGesture.Act.START) startDictation();
        else if (act == MicGesture.Act.STOP) stopDictation();
    }
    private void startDictation() {
        edited();
        if (active != null) return;
        EditorInfo e = getCurrentInputEditorInfo();
        InputConnection c = getCurrentInputConnection();
        if(c==null || !canDictate(e)) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
            || !ModelStore.ready(this)) {
            startActivity(new Intent(this, SetupActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        pendingDictation = null;
        Session session = new Session(c,e);
        active = session; message = "Слушаю… до " + ModelSpec.MAX_SECONDS + " секунд"; renderStatus();
        if (idleRelease != null) idleRelease.cancel(false);
        worker.execute(() -> capture(session));
    }
    private void stopDictation() {
        edited();
        if (active != null && !decoding) {
            active.stop = true; decoding = true; message = "Распознавание на устройстве…"; renderStatus();
        }
    }
    private void detach() {
        if (active != null && !decoding) {
            active.stop = true; decoding = true; message = "Распознавание на устройстве…"; renderStatus();
        }
    }

    private void discard() {
        if (active != null) { active.cancelled = true; active.stop = true; active = null; }
        decoding = false; message = ""; renderStatus();
    }

    private void releaseEngine() { if (engine != null) { engine.close(); engine = null; } }

    private void capture(Session s) {
        if (s.cancelled) return;
        float[] pcm = new float[ModelSpec.RATE * ModelSpec.MAX_SECONDS];
        short[] chunk = new short[480];
        int n = 0, peak = 0;
        boolean muted = getSystemService(AudioManager.class).isMicrophoneMute(), silenced = false, checkedSilence = false;
        AudioRecord recorder = null;
        try {
            int min = AudioRecord.getMinBufferSize(ModelSpec.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) throw new IllegalStateException("Формат записи недоступен.");
            recorder = new AudioRecord(MediaRecorder.AudioSource.MIC, ModelSpec.RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 3840) * 2);
            if (recorder.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("Микрофон недоступен.");
            if (s.stop) { finish(s, null, "Запись слишком короткая."); return; }
            recorder.startRecording();
            if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING)
                throw new IllegalStateException("Не удалось начать запись с микрофона.");
            long nextLevel = 0, silenceCheck = SystemClock.uptimeMillis() + 300;
            while (!s.stop && n < pcm.length) {
                int got = recorder.read(chunk, 0, Math.min(chunk.length, pcm.length - n));
                if (got < 0) throw new IllegalStateException("Ошибка записи с микрофона.");
                double square = 0;
                for (int i = 0; i < got; i++) {
                    peak = Math.max(peak, Math.abs((int)chunk[i]));
                    float v = chunk[i] / 32768f;
                    pcm[n++] = v; square += v*v;
                }
                long now = SystemClock.uptimeMillis();
                if (!checkedSilence && now >= silenceCheck) {
                    checkedSilence = true;
                    if (Build.VERSION.SDK_INT >= 29) {
                        AudioRecordingConfiguration config = recorder.getActiveRecordingConfiguration();
                        silenced = config != null && config.isClientSilenced();
                    }
                }
                if (got > 0 && now >= nextLevel) {
                    nextLevel = now + 55;
                    float volume = Math.min(1, (float)Math.sqrt(square/got)*11);
                    ui.post(() -> { if (active == s && indicator != null) indicator.setLevel(volume); });
                }
            }
        } catch (RuntimeException e) {
            Arrays.fill(pcm, 0);
            finish(s, null, "Не удалось записать звук. Проверьте доступ к микрофону."); return;
        } finally {
            if (recorder != null) {
                try { recorder.stop(); } catch (RuntimeException ignored) {}
                recorder.release();
            }
            Arrays.fill(chunk, (short)0);
        }
        if (s.cancelled) { Arrays.fill(pcm, 0); return; }
        if (n < ModelSpec.RATE / 5) { Arrays.fill(pcm, 0); finish(s, null, "Запись слишком короткая."); return; }
        if (muted) { Arrays.fill(pcm, 0); finish(s, null, "Микрофон выключен в системе. Включите его и повторите."); return; }
        if (silenced) { Arrays.fill(pcm, 0); finish(s, null, "Микрофон занят другим приложением."); return; }
        if (peak == 0) { Arrays.fill(pcm, 0); finish(s, null, "Микрофон не передаёт звук. Проверьте доступ к микрофону в быстрых настройках Android."); return; }
        if (peak < 160) { Arrays.fill(pcm, 0); finish(s, null, "Не слышно речи. Говорите ближе к микрофону."); return; }
        ui.post(() -> {
            if (active == s) { decoding = true; message = "Распознавание на устройстве…"; renderStatus(); }
        });
        float[] samples = Arrays.copyOf(pcm, n);
        Arrays.fill(pcm, 0);
        try {
            if (engine == null) engine = new GigaEngine(ModelStore.dir(this));
            if (s.cancelled) { finish(s, null, ""); return; }
            String result = engine.decode(samples);
            finish(s, result, result.isEmpty() ? "Речь не распознана. Попробуйте ещё раз." : "");
        } catch (RuntimeException | LinkageError e) {
            releaseEngine();
            finish(s, null, "Не удалось запустить GigaAM v4 на этом устройстве.");
        } finally { Arrays.fill(samples, 0); }
    }

    private void finish(Session session, String transcript, String note) {
        ui.post(() -> {
            if (destroyed) return;
            if (active != session && active != null) return;
            if (idleRelease != null) idleRelease.cancel(false);
            idleRelease = worker.schedule(this::releaseEngine, 60, TimeUnit.SECONDS);
            if (active != session || session.cancelled) return;
            active = null; decoding = false; message = note;
            InputConnection current = getCurrentInputConnection();
            EditorInfo currentInfo = getCurrentInputEditorInfo();
            boolean spoken = transcript != null && !transcript.isEmpty();
            if (spoken && current != null && current == session.target
                && currentInfo == session.editor && canDictate(currentInfo)) {
                if (!commitDictation(current, transcript)) message = "Приложение не приняло текст.";
            } else if (spoken) {
                pendingDictation = transcript;
                pendingSince = SystemClock.uptimeMillis();
                schedulePendingExpiry(transcript);
                clearChoices();
            }
            if (!message.isEmpty()) Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
            updateCaps(); drawKeys(); renderStatus();
        });
    }
}
