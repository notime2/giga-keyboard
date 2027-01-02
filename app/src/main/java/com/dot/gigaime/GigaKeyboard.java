package com.dot.gigaime;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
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
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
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
    private ClipboardStore clipboardStore;
    private ClipboardPanel clipboardPanel;
    private FrameLayout stripFrame;
    private ImageView clipboardButton;
    private boolean inputViewActive, stripQueued, pasteShown, nextWordsRequested;
    private Boolean clipboardPresent;
    private final Runnable historyListener = () -> {
        if (clipboardPanel != null) clipboardPanel.refresh();
    };
    private final Runnable stripRefresh = this::refreshStrip;
    private NextWordLexicon nextWords;
    private volatile ContextModel russianFeatures;
    private boolean featuresRequested;
    private final ExecutorService nextWorker = Executors.newSingleThreadExecutor();
    private boolean russianNextRequested;
    private RussianContinuationModel russianNext;
    private RussianContinuationModel.Session nextSession;
    private volatile NextRequest nextRequest;
    private static final class NextRequest {
        final int[] tokens;
        // Only the UI thread reads or publishes these fields.
        RussianContinuationModel.Scores scores;
        boolean finished, timedOut;

        NextRequest(int[] tokens) { this.tokens = tokens; }
    }
    private GestureModel gestureModel; // loaded and published with the decoder on swipeWorker only
    private boolean russianGestureAttempted;
    private boolean nextWordsEnabled;
    private boolean personalize;
    private WordProfileStore wordStore;
    private WordLearning learning;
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
        final EditorEdit.Insertion insertion;
        DictationUndo(InputConnection connection, EditorInfo editor, EditorEdit.Insertion insertion) {
            this.connection=connection; this.editor=editor; this.insertion=insertion;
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
    private ColorStateList previewKeyColors;
    // Only enabled keys receive touch callbacks. SwipeBoard handles space, delete, 123 and overlapping taps.
    private final View.OnTouchListener keyFeedback = (v, event) -> {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) letters.vibrateOnPress();
        if (previewKeyColors != null) letters.previewTouch(v, event);
        return false;
    };
    private MicKey mic;
    private VoiceIndicator indicator;
    private TextView abortDictation;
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
        final Map<Character, SwipeDecoder.Point> centers;
        SwipeTemplate(String geometry, Map<Character, SwipeDecoder.Point> centers, SwipeDecoder decoder) {
            this.geometry = geometry;
            this.centers = centers;
            this.decoder = decoder;
        }
    }
    private volatile long editGeneration;
    private long lastSpaceTime, pendingSwipe;
    private InputConnection lastSpaceTarget, autoSpaceTarget, heldConnection;
    private EditorInfo heldEditor;
    private DeleteSwipe deletion;
    private boolean quickSymbols;
    private int cursor = -1, expectedSpaceCursor = -1, expectedAutoSpaceCursor = -1;
    private String message = "";
    private boolean russian = true, shift, symbols, decoding, destroyed;
    private boolean deleteWords, numberRow, letterSymbols, prominentLetterSymbols;
    private boolean autocorrectEnabled, autoYoEnabled, retroactiveEnabled, adaptiveTouchEnabled;
    private int adaptiveResetGen;
    private final AutocorrectEngine autocorrect = new AutocorrectEngine();
    private final boolean[] typingModelRequested = new boolean[2];
    private AdaptiveTouchModel adaptiveModel = new AdaptiveTouchModel();
    private AdaptiveTouchLabels adaptiveLabels = new AdaptiveTouchLabels(adaptiveModel);
    private boolean adaptiveLoaded;
    private AdaptiveSwipeModel adaptiveSwipeModel = new AdaptiveSwipeModel();
    private AdaptiveSwipeLabels adaptiveSwipeLabels = new AdaptiveSwipeLabels(adaptiveSwipeModel);
    private boolean adaptiveSwipeEnabled, adaptiveSwipeLoaded, adaptiveSwipeReady;
    private EditorEdit.Insertion pendingMotion;
    private final Runnable expireMotion = this::discardMotion;
    // Some editors delay or coalesce cursor acknowledgements. Bound pending edits for silent editors.
    private static final int MAX_ADAPTIVE_CURSOR_ECHOES = 64;
    private final ArrayList<Integer> adaptiveCursorEchoes = new ArrayList<>();
    private SwipeBoard.BoardGeometry currentBoardGeometry;
    private TouchPlane currentTouchPlane;
    private SpatialDecoder.KeyGrid baselineKeyGrid, effectiveKeyGrid;
    private final float[] tmpTapXY = new float[2];
    private final TapWordBuffer tapBuffer = new TapWordBuffer();
    private TapSuggestions tapSuggestions;
    private LastAutocorrect lastAutocorrect;
    private PrevTapWord prevTapWord;
    private RetroactiveRepair.FinishedWord prevFinished;
    private WordProfile prevFinishedProfile;
    private InputConnection prevFinishedConnection;
    private EditorInfo prevFinishedEditor;
    private long prevFinishedAt;
    private int prevFinishedEndPos = -1;
    private LiveRetroUndo liveRetroUndo;
    private static final long RETRO_MAX_AGE_MS = 5_000L;
    private static final int RETRO_MAX_SPAN = 32;

    private static final class TapWordBuffer {
        final StringBuilder raw = new StringBuilder();
        final ArrayList<SpatialDecoder.Tap> taps = new ArrayList<>();
        final ArrayList<SpatialDecoder.Tap> baselineTaps = new ArrayList<>();
        final ArrayList<Integer> pendingEnds = new ArrayList<>();
        boolean russian, learnable;
        InputConnection connection;
        EditorInfo editor;
        int startPos = -1, expectedEnd = -1;

        void clear() {
            learnable = false;
            raw.setLength(0);
            taps.clear();
            baselineTaps.clear();
            pendingEnds.clear();
            connection = null;
            editor = null;
            startPos = -1;
            expectedEnd = -1;
        }
        int length() { return raw.length(); }
        boolean isEmpty() { return raw.length() == 0; }
        void expectEnd(int end) {
            expectedEnd = end;
            if (end >= 0) {
                if (pendingEnds.size() >= 32) pendingEnds.remove(0);
                pendingEnds.add(Integer.valueOf(end));
            }
        }
        boolean matchesSelection(int cur) {
            if (cur < 0) return false;
            if (expectedEnd < 0) return true;
            if (cur == expectedEnd) {
                pendingEnds.clear();
                return true;
            }
            for (int i = pendingEnds.size() - 1; i >= 0; i--) {
                if (pendingEnds.get(i).intValue() == cur) {
                    pendingEnds.subList(0, i + 1).clear();
                    return true;
                }
            }
            return false;
        }
        void popLast() {
            int n = raw.length();
            if (n <= 0) { clear(); return; }
            raw.setLength(n - 1);
            if (!taps.isEmpty()) taps.remove(taps.size() - 1);
            if (!baselineTaps.isEmpty()) baselineTaps.remove(baselineTaps.size() - 1);
            if (raw.length() == 0) clear();
        }
    }
    private static final class TapSuggestions {
        final InputConnection connection;
        final EditorInfo editor;
        final String raw;
        final List<String> suggestions;
        final boolean willReplace, ru;
        final int end;
        TapSuggestions(InputConnection connection, EditorInfo editor, String raw,
                       List<String> suggestions, boolean willReplace, boolean ru, int end) {
            this.connection = connection; this.editor = editor; this.raw = raw;
            this.suggestions = suggestions; this.willReplace = willReplace; this.ru = ru;
            this.end = end;
        }
    }
    private static final class LastAutocorrect {
        final InputConnection connection;
        final EditorInfo editor;
        final String typed, replaced, ending;
        final int expectedEnd;
        final WordProfile profile;
        LastAutocorrect(InputConnection connection, EditorInfo editor, String typed,
                        String replaced, String ending, int expectedEnd, WordProfile profile) {
            this.connection = connection; this.editor = editor; this.typed = typed;
            this.replaced = replaced; this.ending = ending; this.expectedEnd = expectedEnd; this.profile = profile;
        }
    }
    private static final class PrevTapWord {
        final InputConnection connection;
        final EditorInfo editor;
        final String raw, leftContextBefore;
        final ArrayList<SpatialDecoder.Tap> taps;
        final SpatialDecoder.Tap spaceTap;
        final boolean ru;
        final long atMs;
        final WordProfile profile;
        PrevTapWord(InputConnection connection, EditorInfo editor, String raw, String leftContextBefore,
                    List<SpatialDecoder.Tap> taps, SpatialDecoder.Tap spaceTap, boolean ru, long atMs, WordProfile profile) {
            this.connection = connection; this.editor = editor; this.raw = raw;
            this.leftContextBefore = leftContextBefore; this.taps = new ArrayList<>(taps);
            this.spaceTap = spaceTap; this.ru = ru; this.atMs = atMs; this.profile = profile;
        }
    }
    private static final class LiveRetroUndo {
        final InputConnection connection;
        final EditorInfo editor;
        final RetroactiveRepair.UndoUnit unit;
        final int preRetroEnd, expectedEnd;
        final WordProfile profile;
        LiveRetroUndo(InputConnection connection, EditorInfo editor,
                      RetroactiveRepair.UndoUnit unit, int preRetroEnd, int expectedEnd, WordProfile profile) {
            this.connection = connection; this.editor = editor;
            this.unit = unit; this.preRetroEnd = preRetroEnd; this.expectedEnd = expectedEnd; this.profile = profile;
        }
    }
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
        if (SwipePrefs.KEY_VIBRATION.matches(key) || SwipePrefs.SYSTEM_KEY_VIBRATION.equals(key)
                || SwipePrefs.MECHANICAL_KEY_VIBRATION.equals(key) || SwipePrefs.SYMBOL_HOLD.matches(key)) {
            if (letters != null) letters.syncPressSettings();
            return;
        }
        if (SwipePrefs.CLIPBOARD_SINCE.equals(key) || SwipePrefs.CLIPBOARD_HOURS.equals(key)) {
            configureClipboard(getCurrentInputEditorInfo());
            return;
        }
        if (SwipePrefs.THEME_MODE.equals(key)) {
            applyTheme();
            return;
        }
        if (SwipePrefs.PROFANITY_FILTER.equals(key)) {
            autocorrect.setProfanityFilter(SwipePrefs.profanityFilter(this));
            // Discard pending choices and learning from the previous policy.
            editGeneration++;
            pendingSwipe = 0;
            clearAutocorrectTransient(true);
            if (strip == Strip.FALLBACK || (strip == Strip.PRIORITY && undo == null)) {
                currentChoices = null;
                offer = null;
                clearStrip();
            }
            requestStripRefresh();
            return;
        }
        if (SwipePrefs.WORD_PERSONALIZATION.equals(key)) {
            personalize = SwipePrefs.wordPersonalization(this);
            if (personalize) {
                wordStore.warm();
                if (canOffer(getCurrentInputEditorInfo())) {
                    warmTypingModel(russian);
                    warmNextWords();
                }
            } else wordStore.flush();
            wordProfileChanged();
            return;
        }
        if (SwipePrefs.NEXT_WORD_SUGGESTIONS.equals(key)) {
            nextWordsEnabled=SwipePrefs.nextWordSuggestions(this);
            if (!nextWordsEnabled) resetNextSession();
            if (nextWordsEnabled && canOffer(getCurrentInputEditorInfo())) {
                warmTypingModel(russian);
                warmNextWords();
            }
            if (tapSuggestions != null) clearChoices();
            requestStripRefresh();
            return;
        }
        if (SwipePrefs.AUTOCORRECT.equals(key) || SwipePrefs.AUTO_YO.equals(key)
                || SwipePrefs.RETROACTIVE_REPAIR.equals(key) || SwipePrefs.ADAPTIVE_TOUCH.equals(key)
                || SwipePrefs.ADAPTIVE_SWIPE.equals(key) || SwipePrefs.ADAPTIVE_TOUCH_RESET_GEN.equals(key)) {
            syncAutocorrectPrefs();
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
        ++editGeneration;
        if (pendingSwipe!=0) { pendingSwipe=0; requestStripRefresh(); }
        if (tapSuggestions != null) clearChoices();
        warmSwipePersonal();
        if (personalize) requestStripRefresh();
        if (offer!=null) renderOffer();
        else if (currentChoices!=null) clearChoices();
    };

    @Override public void onCreate() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            setTheme(R.style.GigaImeTheme);
        }
        super.onCreate();
        SwipePrefs.initKeyVibration(this);
        theme = SwipePrefs.theme(this);
        configureNavigationBar();
        SwipeStatus.debug=(getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0;
        nextWordsEnabled=SwipePrefs.nextWordSuggestions(this);
        autocorrect.setProfanityFilter(SwipePrefs.profanityFilter(this));
        wordStore = WordProfileStore.get(this);
        learning = new WordLearning(wordStore);
        wordStore.onChange = this::wordProfileChanged;
        personalize = SwipePrefs.wordPersonalization(this);
        if (personalize) wordStore.warm();
        syncAutocorrectPrefs();
        SwipePrefs.prefs(this).registerOnSharedPreferenceChangeListener(swipePrefListener);
        PersonalDictionary.warm(this);
        PersonalDictionary.addListener(dictionaryListener);
        clipboardStore = ClipboardStore.get(this);
        clipboard = new ClipboardOffer(this, clipboardStore, present -> {
            clipboardPresent = present;
            requestStripRefresh();
        });
        configureClipboard(getCurrentInputEditorInfo());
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
        closeClipboard();
        theme = next;
        configureNavigationBar();
        if (root == null) return;
        root.setBackgroundColor(theme.kbBg);
        if (stripBg != null) stripBg.setColor(theme.kbStrip);
        if (clipboardButton != null) clipboardButton.setColorFilter(theme.tonalFg);
        styleAbortButton();
        if (indicator != null) indicator.setTheme(theme);
        if (letters != null) {
            letters.setTheme(theme);
            drawKeys();
        }
        if (currentChoices != null) showChoices(currentChoices, liveRetroUndo);
        else if (tapSuggestions != null) renderTapSuggestions(tapSuggestions);
        else if (lastAutocorrect != null) renderAutocorrectRevert(lastAutocorrect);
        else if (liveRetroUndo != null) renderRetroUndo(liveRetroUndo);
        else if (offer != null) renderOffer();
        else if (undo != null) showUndo(undo.connection, undo.editor, undo.insertion);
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
        boolean feedback = row != candidateBar && !(b instanceof MicKey);
        if (feedback) b.setOnTouchListener(keyFeedback);
        if (description != null) b.setContentDescription(description);
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(8));
        if (feedback && previewKeyColors != null && title.length() == 1 && !"⌫".equals(title)) {
            // A second Android ripple would outlast the lift during fast typing.
            b.setTag(R.id.key_preview_label, title);
            shape.setColor(previewKeyColors);
            b.setBackground(shape);
        } else {
            shape.setColor(background);
            b.setBackground(new RippleDrawable(ColorStateList.valueOf(theme.kbRipple), shape, null));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(height), weight);
        int margin = dp(KEY_MARGIN);
        lp.setMargins(margin, margin, margin, margin);
        row.addView(b, lp); b.setOnClickListener(v -> action.run());
        return b;
    }

    @Override public View onCreateInputView() {
        closeClipboard();
        theme = SwipePrefs.theme(this);
        configureNavigationBar();
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setClipChildren(false); root.setClipToPadding(false);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(theme.kbBg);
        FrameLayout strip=new FrameLayout(this);
        stripFrame = strip;
        stripBg=new GradientDrawable();
        stripBg.setColor(theme.kbStrip); stripBg.setCornerRadius(dp(8)); strip.setBackground(stripBg);
        root.addView(strip,new LinearLayout.LayoutParams(-1,dp(CHIP_HEIGHT+4)));
        candidateBar=row();
        strip.addView(candidateBar,new FrameLayout.LayoutParams(-1,-1));
        clipboardButton = new ImageView(this);
        clipboardButton.setImageResource(R.drawable.clipboard_icon);
        clipboardButton.setScaleType(ImageView.ScaleType.CENTER);
        clipboardButton.setColorFilter(theme.tonalFg);
        clipboardButton.setContentDescription(getString(R.string.clip_title));
        clipboardButton.setFocusable(true);
        clipboardButton.setVisibility(View.GONE);
        clipboardButton.setOnClickListener(v -> openClipboard());
        strip.addView(clipboardButton, new FrameLayout.LayoutParams(dp(44), -1, Gravity.START));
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
            @Override public void onLetterDown(char key) { prepareSecondLetter(key); }
            @Override public void onSwipeStart() { prepareSwipeContext(); }
            @Override public void onSwipe(List<SwipeDecoder.Point> trace, Map<Character,SwipeDecoder.Point> centers) {
                commitSwipe(trace, centers);
            }
            @Override public void onKeyboardLayout(Map<Character,SwipeDecoder.Point> centers) {
                warmSwipe(centers);
                syncBoardGeometry();
            }
            @Override public void onHoldChoice(String text) { insertText(text, true); }
            @Override public void onOverlappingTap(char key) {
                if (key == ' ') space();
                else insert(String.valueOf(shift ? Character.toUpperCase(key) : key));
            }
            @Override public void onOpenSettings() { openSettings(); }
        }, new HeldKeys.Action() {
            private long decodingSwipe;

            @Override public boolean startHold() {
                heldConnection=getCurrentInputConnection(); heldEditor=getCurrentInputEditorInfo();
                return validHold();
            }
            @Override public boolean validHold() { return heldEditorStillActive(); }
            @Override public long repeatDelete(int index) { return repeatDeleteImpl(index); }
            @Override public int startDeleteSwipe() {
                if (!canDictate(heldEditor)) return 0;
                decodingSwipe = pendingSwipe;
                if (decodingSwipe != 0) return 1;
                deletion = DeleteSwipe.start(heldConnection);
                return deletion.limit();
            }
            @Override public boolean previewDelete(int count) {
                return deletion == null || deletion.preview(heldConnection, count);
            }
            @Override public void endDeleteSwipe(boolean commit) {
                if (heldConnection != getCurrentInputConnection() || heldEditor != getCurrentInputEditorInfo()) return;
                if (!commit || !validHold()) {
                    if (deletion != null) deletion.cancel(heldConnection);
                } else if (decodingSwipe != 0) {
                    // A word that was still decoding must not cost us its predecessor.
                    if (pendingSwipe == decodingSwipe) invalidatePendingEdit();
                } else if (deletion != null && deletion.canDelete(heldConnection)) {
                    int units = deletion.unselectedUnits();
                    deleteRange(heldConnection, units == 0, units);
                }
            }
            @Override public void moveCursor(int dir) {
                clearAutocorrectTransient(true);
                edited();
                sendDownUpKeyEvents(dir<0 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT);
                if(root!=null) root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
            @Override public void showQuickSymbols() { openQuickSymbols(); }
            @Override public void hideQuickSymbols(String choice) { closeQuickSymbols(choice); }
            @Override public void endHold() {
                deletion=null; heldConnection=null; heldEditor=null; requestStripRefresh();
            }
        });
        root.addView(letters);
        drawKeys(); renderStatus();
        return root;
    }

    private void drawKeys() {
        if (letters == null) return;
        letters.resetLetters(); letters.removeAllViews();
        previewKeyColors = SwipePrefs.keyPreview(this) && canPreviewKey(getCurrentInputEditorInfo())
            ? new ColorStateList(new int[][]{{android.R.attr.state_pressed}, {}},
                new int[]{theme.kbPreviewBg, theme.kbKeyPrimary}) : null;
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
            charRow(russian ? "йцукенгшщзхъ" : "qwertyuiop", 0);
            charRow(russian ? "фывапролджэ" : "asdfghjkl", 1);
            LinearLayout r = row(); letters.addView(r);
            int shiftState = shiftLatch.locked() ? KeyIcons.SHIFT_LOCKED : shift ? KeyIcons.SHIFT_ON : KeyIcons.SHIFT_OFF;
            key(KeyIcons.shiftKey(this, shiftState, shift ? theme.kbOnAccent : theme.kbInk), r, "",
                shiftLatch.locked() ? "Caps Lock включён. Нажмите один раз для выключения" : "Shift. Дважды нажмите для Caps Lock",
                1.3f, keyH, shift ? theme.kbAccent : theme.kbKeySecondary, shift ? theme.kbOnAccent : theme.kbInk, 18, this::tapShift);
            addChars(r, russian ? "ячсмитьбю" : "zxcvbnm", 1, 2);
            letters.holdDelete(button(r, "⌫", "Удалить", 1.3f, keyH, theme.kbKeySecondary, theme.kbInk, 18, this::backspace));
        }
        LinearLayout bottom = row(); letters.addView(bottom);
        String lettersLabel = russian ? "АБВ" : "ABC";
        TextView switchPage=button(bottom, symbols ? lettersLabel : "123", "Буквы или цифры и символы", 1.2f, keyH, theme.kbKeySecondary, theme.kbInk, 15 * keyTextScale,
            () -> { edited(); symbols = !symbols; symbolPage = 1; drawKeys(); });
        if(!symbols) letters.holdSymbols(switchPage);
        TextView language = button(bottom, russian ? "RU" : "EN", "Переключить русский и английский", 1, keyH, theme.kbKeySecondary, theme.kbInk, 15 * keyTextScale,
            () -> { edited(); clearAutocorrectTransient(true); resetNextSession(); russian = !russian; symbols = false; symbolPage = 1;
                if(canOffer(getCurrentInputEditorInfo())) { warmTypingModel(russian); warmLexicon(russian); warmNextWords(); }
                updateCaps(); drawKeys(); });
        language.setOnLongClickListener(v -> {
            // Android supplies its own long-click feedback on the language button.
            v.setHapticFeedbackEnabled(letters.isHapticFeedbackEnabled());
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
        boolean micLeft = SwipePrefs.micLeft(this);
        if (micLeft) addMicKey(bottom);
        letters.holdSpace(button(bottom, "", "Пробел", 3.3f, keyH, theme.kbKeyPrimary, theme.kbInk, 14, this::space),
            SwipePrefs.spaceSwipeLanguage(this) ? language : null);
        if (!micLeft) addMicKey(bottom);
        TextView period=button(bottom, ".", null, .8f, keyH, theme.kbKeyPrimary, theme.kbInk, 19 * keyTextScale, () -> insert("."));
        if(quickSymbols) letters.quickSymbol(period,".");
        key(KeyIcons.enterKey(this, theme.kbInk), bottom, "", "Ввод", 1.15f, keyH, theme.kbKeySecondary, theme.kbInk, 19, this::enter);
        renderStatus();
    }

    private void addMicKey(LinearLayout bottom) {
        MicKey button = new MicKey(this, theme, SwipePrefs.micHighlight(this), SwipePrefs.micSoft(this));
        mic = key(button, bottom, "", "Начать диктовку",
            1.08f, keyH, theme.kbKeyPrimary, theme.kbInk, 14, this::toggleMic);
        MicGesture micGesture = new MicGesture();
        mic.setOnTouchListener((v, event) -> {
            int a = event.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                letters.vibrateOnPress();
                v.setPressed(true);
                MicGesture.State state = decoding ? MicGesture.State.DECODING :
                    active != null ? MicGesture.State.RECORDING : MicGesture.State.IDLE;
                micAct(micGesture.down(event.getEventTime(), state));
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                v.setPressed(false);
                boolean cancelled = a == MotionEvent.ACTION_CANCEL || (event.getFlags() & MotionEvent.FLAG_CANCELED) != 0;
                micAct(cancelled ? micGesture.cancel() : micGesture.up(event.getEventTime()));
            }
            return true;
        });
    }

    private void charRow(String chars) { charRow(chars, -1); }
    private void charRow(String chars, int rowIndex) {
        LinearLayout r = row(); letters.addView(r); addChars(r, chars, 1, rowIndex);
    }

    private void addChars(LinearLayout r, String chars, float weight) { addChars(r, chars, weight, -1); }
    private void addChars(LinearLayout r, String chars, float weight, int rowIndex) {
        for (int i=0; i<chars.length(); i++) {
            char c = chars.charAt(i);
            String label = String.valueOf(c);
            String[] options;
            String hint;
            if (symbols) {
                options = quickSymbols ? new String[0] : SymbolPages.alternatives(c);
                hint = options.length == 0 ? null : options[0];
            } else {
                options = LetterSymbols.options(c, russian, numberRow, letterSymbols);
                hint = LetterSymbols.hint(c, russian, numberRow, letterSymbols);
                if (shift) {
                    label = label.toUpperCase(Locale.ROOT);
                    for (int j=0; j<options.length; j++) options[j] = options[j].toUpperCase(Locale.ROOT);
                }
            }
            View key = characterKey(r, label, hint, options, weight);
            if (!symbols) letters.addLetter(c, rowIndex, key);
            if (quickSymbols) letters.quickSymbol(key, label);
            if (options.length > 0) letters.holdCharacters(key, options);
        }
    }

    private View characterKey(LinearLayout row, String label, String hint, String[] options, float weight) {
        String description = options.length == 0 ? label : label + ", удерживать для " + String.join(", ", options);
        boolean prominent = !quickSymbols && letterSymbols && prominentLetterSymbols;
        if (hint == null) {
            TextView plain = button(row, label, description, weight, keyH, theme.kbKeyPrimary, theme.kbInk,
                20 * keyTextScale, () -> insert(label));
            if (prominent) plain.setPadding(0, dp(4), 0, 0);
            return plain;
        }

        FrameLayout wrap = new FrameLayout(this);
        TextView center = new TextView(this);
        center.setText(label); center.setTextColor(theme.kbInk); center.setTextSize(20 * keyTextScale);
        center.setGravity(Gravity.CENTER); center.setSingleLine();
        if (prominent) center.setPadding(0, dp(4), 0, 0);
        center.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        wrap.addView(center, new FrameLayout.LayoutParams(-1, -1));

        TextView corner = new TextView(this);
        corner.setText(hint);
        corner.setTextColor(prominent ? theme.kbHintProminent : theme.kbHint);
        corner.setTextSize((prominent ? 11f : 9f) * keyTextScale);
        if (prominent) {
            corner.setTypeface(PROMINENT_HINT_TYPEFACE);
            corner.setIncludeFontPadding(false);
        }
        corner.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout.LayoutParams position = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT);
        position.topMargin = dp(2); position.rightMargin = dp(3);
        wrap.addView(corner, position);
        return key(wrap, row, label, description, weight, keyH, theme.kbKeyPrimary, theme.kbInk, 20, () -> insert(label));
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
        nextRequest = null;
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
    private void syncAutocorrectPrefs() {
        autocorrectEnabled = SwipePrefs.autocorrect(this);
        autoYoEnabled = SwipePrefs.autoYo(this);
        retroactiveEnabled = SwipePrefs.retroactiveRepair(this);
        boolean enableAdaptation = autocorrectEnabled && SwipePrefs.adaptiveTouch(this);
        boolean enableSwipe = SwipePrefs.adaptiveSwipe(this);
        if ((adaptiveTouchEnabled && !enableAdaptation) || (adaptiveSwipeEnabled && !enableSwipe)) {
            flushAdaptiveStore();
            clearAdaptiveInput();
        }
        adaptiveTouchEnabled = enableAdaptation;
        adaptiveSwipeEnabled = enableSwipe;
        adaptiveSwipeLabels.setProtectedField(!canAdaptSwipe(getCurrentInputEditorInfo()));
        int gen = SwipePrefs.adaptiveTouchResetGen(this);
        if (gen != adaptiveResetGen) {
            adaptiveResetGen = gen;
            adaptiveModel.reset();
            adaptiveSwipeModel.reset();
            if (adaptiveSwipeLoaded) adaptiveSwipeReady = true;
            adaptiveSwipeLabels.setProtectedField(!canAdaptSwipe(getCurrentInputEditorInfo()));
            clearAdaptiveInput();
            publishAdaptiveSummaries();
            rebuildKeyGrids();
        }
        if (autocorrectEnabled && canOffer(getCurrentInputEditorInfo())) {
            warmTypingModel(russian);
        }
        if (adaptiveTouchEnabled && !adaptiveLoaded) {
            adaptiveLoaded = true;
            int requestedGeneration = adaptiveResetGen;
            AdaptiveTouchStore.loadAsync(this, loaded -> {
                if (destroyed || loaded == null) return;
                ui.post(() -> {
                    if (!destroyed && requestedGeneration == adaptiveResetGen
                            && SwipePrefs.adaptiveTouchResetGen(this) == requestedGeneration) {
                        applyLoadedAdaptiveModel(loaded);
                    }
                });
            });
        }
        if (adaptiveSwipeEnabled && !adaptiveSwipeLoaded) {
            adaptiveSwipeLoaded = true;
            int requestedGeneration = adaptiveResetGen;
            AdaptiveSwipeStore.loadAsync(this, loaded -> {
                if (destroyed || loaded == null) return;
                ui.post(() -> {
                    if (!destroyed && requestedGeneration == adaptiveResetGen
                            && SwipePrefs.adaptiveTouchResetGen(this) == requestedGeneration) {
                        applyLoadedAdaptiveSwipeModel(loaded);
                    }
                });
            });
        }
        if (!autocorrectEnabled) {
            clearAutocorrectTransient(true);
            clearChoices();
        } else if (!adaptiveTouchEnabled) clearAdaptiveInput();
        rebuildKeyGrids();
    }

    private void wordProfileChanged() {
        learning.clear();
        tapBuffer.learnable = false;
        prevFinishedProfile = null;
        prevTapWord = null;
        // A reset or pause invalidates in-flight choices from the old profile.
        if (!personalize || wordStore.profile(russian) == null) {
            editGeneration++;
            pendingSwipe = 0;
            if (tapSuggestions != null || currentChoices != null || strip == Strip.FALLBACK) clearStrip();
            tapSuggestions = null;
            currentChoices = null;
        }
        requestStripRefresh();
    }

    private WordProfile profile(EditorInfo e) {
        if (!personalize || !canOffer(e) || ownDemo(e) || (e.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
                || (e.inputType & InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0 || addressField(e)) return null;
        WordProfile profile = wordStore.profile(russian);
        if (russian && profile != null) profile.bindRussian(autocorrect.model(true), russianFeatures);
        return profile;
    }

    private void stageWord(InputConnection c, EditorInfo e, String word, String ending, int end,
                           int weight, String rejected, String typed) {
        WordProfile profile = profile(e);
        if (profile == null) return;
        if (typed != null && !typed.equals(word) && word.contains(" ")) {
            // Choosing a split explicitly can undo a prior veto. Do not rank it as a single word.
            learning.clear();
            learning.stage(profile, c, word, ending, end, 0, null, typed);
            return;
        }
        TypingModel model = autocorrect.model(russian);
        Lexicon lexicon = builtIn.get(russian ? 0 : 1);
        String low = word.toLowerCase(Locale.ROOT);
        PersonalDictionary.LangLexicon custom = PersonalDictionary.wordsIfLoaded(russian);
        if (model == null || model.isBlocked(low) || TokenPolicy.shouldSkipToken(word, "")
                || low.length() > WordLexicon.MAX || !isScriptLetter(low.charAt(0), russian)
                || !(model.isKnownWord(low) || (lexicon != null && lexicon.words.contains(low))
                    || (custom != null && custom.contains(low)))) {
            learning.clear();
            return;
        }
        learning.stage(profile, c, word, ending, end, weight, rejected, typed);
    }

    private void rememberUndo(EditorInfo editor, String typed, String replaced, WordProfile source) {
        learning.clear();
        autocorrect.suppress(typed, replaced);
        WordProfile profile = profile(editor);
        if (profile != null && profile == source) {
            profile.reject(typed, replaced);
            wordStore.changed();
        }
    }

    private boolean canAdaptSwipe(EditorInfo editor) {
        return adaptiveSwipeEnabled && adaptiveSwipeReady && canOffer(editor) && !ownDemo(editor)
            && (editor.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) == 0;
    }

    // Explicit, read-only Preview diagnostics via Android's privileged service
    // dump. No new endpoint, disk access, editor query or general bugreport data.
    @Override protected void dump(java.io.FileDescriptor fd, java.io.PrintWriter out, String[] args) {
        if (args == null || args.length != 1 || !"--typing-summary".equals(args[0])) {
            super.dump(fd, out, args);
            return;
        }
        if (!"com.dot.gigamin.preview".equals(getPackageName())) return;
        boolean words = SwipePrefs.wordPersonalization(this);
        boolean motion = SwipePrefs.adaptiveSwipe(this);
        boolean correction = SwipePrefs.autocorrect(this);
        WordProfile ru = !words || wordStore == null ? null : wordStore.profile(true);
        AdaptiveSwipeModel.Summary swipe = motion && adaptiveSwipeReady
            ? adaptiveSwipeModel.summary() : null;
        out.println("typing swipe=" + SwipePrefs.enabled(this) + " adaptation=" + motion
            + " words=" + words + " suggestions=" + nextWordsEnabled
            + " autocorrect=" + correction + " taps=" + (correction && SwipePrefs.adaptiveTouch(this)));
        out.println("training ruWords=" + (ru == null ? -1 : ru.styleCount())
            + " swipes=" + (swipe == null ? -1 : swipe.swipes)
            + " path=" + (swipe != null && swipe.russianPath)
            + " active=" + (swipe != null && swipe.state == AdaptiveSwipeModel.Summary.STATE_ACTIVE));
    }

    private void discardMotion() {
        ui.removeCallbacks(expireMotion);
        pendingMotion = null;
        adaptiveSwipeLabels.clear();
    }

    // An editor can accept commitText yet truncate or rewrite it. Require the
    // complete prior insertion at the expected cursor before using the label.
    private boolean verifyMotion(InputConnection target, String next) {
        EditorEdit.Insertion last = pendingMotion;
        ui.removeCallbacks(expireMotion);
        pendingMotion = null;
        if (last == null || !adaptiveSwipeLabels.hasPending()
                || !new EditorEdit.Insertion(last.text + next, last.end + next.length()).canUndo(target)) {
            adaptiveSwipeLabels.clear();
            return false;
        }
        return true;
    }

    private void clearAdaptiveInput() {
        adaptiveCursorEchoes.clear();
        adaptiveLabels.clear();
        discardMotion();
    }

    private boolean expectAdaptiveEdit(int delta) {
        int pending = adaptiveCursorEchoes.size();
        if (pending >= MAX_ADAPTIVE_CURSOR_ECHOES) {
            // Resume once the editor reports a position or a new input session starts.
            adaptiveLabels.clear();
            discardMotion();
            return false;
        }
        int from = pending == 0 ? cursor : adaptiveCursorEchoes.get(pending - 1);
        if (from < 0 || from + delta < 0) {
            clearAdaptiveInput();
            return false;
        }
        if (delta != 0) adaptiveCursorEchoes.add(from + delta);
        return true;
    }

    private void updateAdaptiveSelection(int oldStart, int oldEnd, int newStart, int newEnd) {
        int last = newStart >= 0 && newStart == newEnd ? adaptiveCursorEchoes.lastIndexOf(newStart) : -1;
        if (last >= 0) {
            // An insertion followed by backspace can revisit a position in the same batch.
            adaptiveCursorEchoes.subList(0, last + 1).clear();
        } else if (newStart < 0 || newStart != newEnd || oldStart != newStart || oldEnd != newEnd) {
            clearAdaptiveInput();
        }
    }

    private AdaptiveTouchModel activeAdaptiveModel() { return adaptiveModel; }

    private void applyLoadedAdaptiveModel(AdaptiveTouchModel loaded) {
        if (loaded == null) return;
        if (SwipePrefs.adaptiveTouchResetGen(this) != adaptiveResetGen) return;
        if (adaptiveModel.tapCount(currentTouchPlane) == 0) {
            setAdaptiveModel(loaded);
        }
        publishAdaptiveSummaries();
        rebuildKeyGrids();
    }

    private void setAdaptiveModel(AdaptiveTouchModel next) {
        adaptiveModel = next != null ? next : new AdaptiveTouchModel();
        adaptiveLabels = new AdaptiveTouchLabels(adaptiveModel);
        adaptiveLabels.setProtectedField(!canOffer(getCurrentInputEditorInfo()) || ownDemo(getCurrentInputEditorInfo()));
    }

    private void applyLoadedAdaptiveSwipeModel(AdaptiveSwipeModel loaded) {
        if (loaded == null) return;
        if (SwipePrefs.adaptiveTouchResetGen(this) != adaptiveResetGen) return;
        adaptiveSwipeReady = true;
        if (adaptiveSwipeModel.anchorCount(currentTouchPlane) == 0) {
            adaptiveSwipeModel = loaded;
            adaptiveSwipeModel.startSession();
            adaptiveSwipeLabels = new AdaptiveSwipeLabels(adaptiveSwipeModel);
            adaptiveSwipeLabels.setProtectedField(!canAdaptSwipe(getCurrentInputEditorInfo()));
        }
        publishAdaptiveSummaries();
    }

    private void publishAdaptiveSummaries() {
        long geo = currentTouchPlane != null ? currentTouchPlane.geometryKey : 0L;
        if (adaptiveLoaded) AdaptiveTouchStore.publishSummary(adaptiveModel, geo);
        if (adaptiveSwipeLoaded) AdaptiveSwipeStore.publishSummary(adaptiveSwipeModel, geo);
    }

    private void warmTypingModel(boolean ru) {
        int i = ru ? 0 : 1;
        if (destroyed || typingModelRequested[i] || autocorrect.isReady(ru)) return;
        typingModelRequested[i] = true;
        swipeWorker.execute(() -> {
            try {
                TypingAssets.Bundle bundle = TypingAssets.load(this, ru);
                if (ru) autocorrect.setRussianModel(bundle.model, bundle.trigrams);
                else autocorrect.setEnglishModel(bundle.model, bundle.trigrams);
                // A private editor can warm the geometric decoder before the
                // language model is requested. Rebuild only that early snapshot
                // on the same worker, keeping the previous one live meanwhile.
                Lexicon early = builtIn.get(i);
                if (early != null) {
                    WordTable combined = SwipeDecoder.withTypingVocabulary(early.words, bundle.model);
                    builtIn.set(i, new Lexicon(combined));
                    SwipeTemplate cached = swipeCache.get(i);
                    if (cached != null) {
                        SwipeDecoder decoder = makeSwipeDecoder(ru, combined, cached.centers);
                        PersonalDictionary.LangLexicon custom = PersonalDictionary.wordsIfLoaded(ru);
                        if (custom != null) decoder.prepare(custom.base, custom.added);
                        swipeCache.set(i, new SwipeTemplate(cached.geometry, cached.centers, decoder));
                    }
                }
                ui.post(() -> {
                    if (destroyed) return;
                    if (offer != null && offer.ru == ru) renderOffer();
                    if (personalize || nextWordsEnabled) requestStripRefresh();
                });
            } catch (java.io.IOException | RuntimeException ignored) {
                ui.post(() -> typingModelRequested[i] = false);
            }
        });
    }

    private void syncBoardGeometry() {
        if (letters == null || symbols) return;
        SwipeBoard.BoardGeometry geom = letters.boardGeometry();
        if (geom == null || geom.letters.length == 0 || geom.pitchX <= 0f || geom.pitchY <= 0f) return;
        currentBoardGeometry = geom;
        String sig = (russian ? "ru" : "en") + ":" + geom.boardWidth + "x" + geom.boardHeight
            + ":" + (numberRow ? "n" : "b");
        TouchPlane.Rect[] rects = new TouchPlane.Rect[geom.keyCaps.length];
        for (int i = 0; i < geom.keyCaps.length; i++) {
            Rect r = geom.keyCaps[i];
            rects[i] = new TouchPlane.Rect(r.left, r.top, r.right, r.bottom);
        }
        TouchPlane nextPlane = TouchPlane.fromCaps(sig, geom.letters, rects, geom.keyRows);
        if (currentTouchPlane == null || currentTouchPlane.geometryKey != nextPlane.geometryKey) {
            adaptiveCursorEchoes.clear();
            adaptiveLabels.onGeometryChange(nextPlane.geometryKey);
            discardMotion();
            adaptiveSwipeLabels.onGeometryChange(nextPlane.geometryKey);
        }
        currentTouchPlane = nextPlane;
        if (adaptiveTouchEnabled || adaptiveSwipeEnabled) publishAdaptiveSummaries();
        rebuildKeyGrids();
    }

    private void rebuildKeyGrids() {
        SwipeBoard.BoardGeometry geom = currentBoardGeometry;
        TouchPlane plane = currentTouchPlane;
        if (geom == null || plane == null || geom.letters.length == 0 || geom.pitchX <= 0f || geom.pitchY <= 0f) {
            baselineKeyGrid = null;
            effectiveKeyGrid = null;
            return;
        }
        HashMap<Character, SpatialDecoder.KeyPoint> baseCenters = new HashMap<>(geom.letters.length * 2);
        double maxY = 0.0;
        for (int i = 0; i < geom.letters.length; i++) {
            Rect r = geom.keyCaps[i];
            double cx = r.exactCenterX(), cy = r.exactCenterY();
            baseCenters.put(geom.letters[i], new SpatialDecoder.KeyPoint(cx, cy));
            if (r.bottom > maxY) maxY = r.bottom;
        }
        SpatialDecoder.KeyRect spaceRect = geom.spaceRect == null ? null
            : new SpatialDecoder.KeyRect(geom.spaceRect.left, geom.spaceRect.top,
                geom.spaceRect.right, geom.spaceRect.bottom);
        SpatialDecoder.KeyGrid baseGrid = new SpatialDecoder.KeyGrid(baseCenters, geom.pitchX, geom.pitchY, spaceRect, maxY);
        baselineKeyGrid = baseGrid;

        if (adaptiveTouchEnabled && activeAdaptiveModel().isActive(plane)) {
            Map<Character, double[]> adj = activeAdaptiveModel().adjustedCenters(plane);
            HashMap<Character, SpatialDecoder.KeyPoint> effCenters = new HashMap<>(adj.size() * 2);
            for (Map.Entry<Character, double[]> entry : adj.entrySet()) {
                double[] xy = entry.getValue();
                effCenters.put(entry.getKey(), new SpatialDecoder.KeyPoint(xy[0], xy[1]));
            }
            effectiveKeyGrid = new SpatialDecoder.KeyGrid(effCenters, geom.pitchX, geom.pitchY, spaceRect, maxY);
        } else {
            effectiveKeyGrid = baseGrid;
        }
    }

    private void clearAutocorrectTransient(boolean clearPrev) {
        tapBuffer.clear();
        tapSuggestions = null;
        lastAutocorrect = null;
        liveRetroUndo = null;
        if (clearPrev) {
            learning.clear();
            prevTapWord = null;
            prevFinished = null;
            prevFinishedConnection = null;
            prevFinishedEditor = null;
            prevFinishedAt = 0L;
            prevFinishedEndPos = -1;
            clearAdaptiveInput();
            autocorrect.state(true).clearTransient();
            autocorrect.state(false).clearTransient();
        }
    }

    private void flushAdaptiveStore() {
        if (!adaptiveTouchEnabled && !adaptiveSwipeEnabled) return;
        publishAdaptiveSummaries();
        AdaptiveTouchModel model = activeAdaptiveModel();
        if (adaptiveTouchEnabled && model.isDirty()) {
            AdaptiveTouchStore.save(this, model, adaptiveResetGen, () -> SwipePrefs.adaptiveTouchResetGen(this));
        }
        if (adaptiveSwipeEnabled && adaptiveSwipeModel.isDirty()) {
            AdaptiveSwipeStore.save(this, adaptiveSwipeModel, adaptiveResetGen, () -> SwipePrefs.adaptiveTouchResetGen(this));
        }
    }

    private void insert(String key) { insertText(key, false); }

    private void insertText(String key, boolean fromHold) {
        InputConnection c = getCurrentInputConnection();
        EditorInfo e = getCurrentInputEditorInfo();
        boolean singleChar = key.length() == 1;
        char ch = singleChar ? key.charAt(0) : 0;
        boolean isWordChar = singleChar && !symbols && (Character.isLetter(ch)
            || (ch == '-' && russian && !tapBuffer.isEmpty())
            || (ch == '\'' && !russian && !tapBuffer.isEmpty()));
        boolean isBoundaryPunct = singleChar && ",.!?:;".contains(key);

        if (isBoundaryPunct && autocorrectEnabled && canOffer(e) && !tapBuffer.isEmpty()
                && c != null && unselected(c) && autocorrect.isReady(russian)) {
            if (commitAutocorrectedBoundary(c, e, key, false)) return;
        }

        boolean trim = c != null && autoSpaceTarget == c && isBoundaryPunct && unselected(c)
            && " ".contentEquals(nonNull(c.getTextBeforeCursor(1, 0)));
        if (!isWordChar) {
            clearAutocorrectTransient(!isBoundaryPunct);
            if (!isBoundaryPunct) adaptiveLabels.onNonLetter(SystemClock.uptimeMillis());
        } else {
            lastAutocorrect = null;
            liveRetroUndo = null;
        }
        edited();
        boolean committed=false;
        int endAfterCommit = -1;
        if(c!=null) {
            String text=key;
            if(",".equals(key)) {
                if(canTypeSmart(e) && !addressField(e)) {
                    CharSequence next=c.getTextAfterCursor(1,0);
                    if(next==null || next.length()==0 ||
                            (!Character.isWhitespace(next.charAt(0)) && !Character.isSpaceChar(next.charAt(0)))) text=", ";
                }
            }
            int before = (isWordChar && !tapBuffer.isEmpty() && tapBuffer.connection == c
                && tapBuffer.editor == e && tapBuffer.expectedEnd >= 0) ? tapBuffer.expectedEnd : cursor;
            c.beginBatchEdit();
            try {
                boolean trimmed=trim && c.deleteSurroundingText(1,0);
                committed=c.commitText(text,1);
                if (committed && before >= 0) endAfterCommit = before + text.length() - (trimmed ? 1 : 0);
                if(committed && ", ".equals(text)) {
                    autoSpaceTarget=c; expectedAutoSpaceCursor=endAfterCommit;
                }
            }
            finally { c.endBatchEdit(); }
        }
        refreshCaps();
        if (!committed) return;
        if (isWordChar) {
            recordTypedChar(c, e, ch, fromHold, endAfterCommit);
            if ((autocorrectEnabled || nextWordsEnabled) && canOffer(e) && autocorrect.isReady(russian)) {
                scheduleTapSuggestions(c, e);
            } else if (Character.isLetter(ch)) {
                offerWord(false);
            }
        } else if (singleChar && Character.isLetter(ch)) {
            offerWord(false);
        }
    }

    private static boolean isWordBoundaryNeighbor(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_';
    }

    private static boolean isAttachedLeft(String text, int wordStart) {
        if (wordStart <= 0) return false;
        char prev = text.charAt(wordStart - 1);
        if (isWordBoundaryNeighbor(prev)) return true;
        return (prev == '-' || prev == '\'' || prev == '\u2019')
            && wordStart >= 2 && Character.isLetter(text.charAt(wordStart - 2));
    }

    private static boolean hasWordCharAfterCursor(InputConnection c) {
        if (c == null) return false;
        CharSequence after = c.getTextAfterCursor(1, 0);
        return after != null && after.length() > 0 && isWordBoundaryNeighbor(after.charAt(0));
    }

    private static boolean isScriptLetter(char ch, boolean ru) {
        char lo = Character.toLowerCase(ch);
        return ru ? ((lo >= 'а' && lo <= 'я') || lo == 'ё') : (lo >= 'a' && lo <= 'z');
    }

    private static boolean isHydratablePrefixChar(String s, int idx, boolean ru) {
        char ch = s.charAt(idx);
        if (isScriptLetter(ch, ru)) return true;
        boolean join = ru ? (ch == '-') : (ch == '\'' || ch == '\u2019');
        return join && idx > 0 && idx + 1 < s.length()
            && isScriptLetter(s.charAt(idx - 1), ru) && isScriptLetter(s.charAt(idx + 1), ru);
    }

    /**
     * When starting a fresh {@code tapBuffer} while editing the tail of an existing word
     * (e.g. after deleting a typo at the end and retyping its suffix), hydrate the preceding
     * same-script prefix with explicit taps so suggestions/autocorrect act on the whole word
     * instead of a trailing fragment.
     *
     * @return {@code 0} for a clean word start, {@code 1} if a prefix was hydrated,
     *         {@code -1} if the cursor is attached to a non-hydratable token.
     */
    private int hydrateTapBufferPrefix(InputConnection c, char ch, int endAfterCommit) {
        CharSequence before = c.getTextBeforeCursor(WordLexicon.MAX + 2, 0);
        if (before == null) return -1;
        String s = before.toString();
        int len = s.length();
        if (len == 0 || s.charAt(len - 1) != ch) return -1;
        if (len == 1) return 0;
        if (!isAttachedLeft(s, len - 1)) {
            if (tapBuffer.learnable && TokenPolicy.hasTechnicalPrecedingContext(s.substring(0, len - 1)))
                tapBuffer.learnable = false;
            return 0;
        }
        if (!autocorrect.isReady(russian)) return -1;

        int wordStart = len - 1;
        while (wordStart > 0 && isHydratablePrefixChar(s, wordStart - 1, russian)) {
            wordStart--;
        }
        int prefixLen = (len - 1) - wordStart;
        if (prefixLen <= 0 || prefixLen + 1 > WordLexicon.MAX) return -1;
        if (wordStart == 0 && len == WordLexicon.MAX + 2) return -1;
        if (wordStart > 0 && isAttachedLeft(s, wordStart)) return -1;

        for (int i = wordStart; i < len - 1; i++) {
            char pc = s.charAt(i);
            SpatialDecoder.Tap pt = autocorrect.scoreExplicitTap(russian, Character.toLowerCase(pc));
            if (pt == null) {
                tapBuffer.clear();
                return -1;
            }
            tapBuffer.raw.append(pc);
            tapBuffer.taps.add(pt);
            tapBuffer.baselineTaps.add(pt);
        }
        tapBuffer.startPos = endAfterCommit >= prefixLen + 1 ? endAfterCommit - prefixLen - 1 : -1;
        return 1;
    }

    private void recordTypedChar(InputConnection c, EditorInfo e, char ch, boolean fromHold, int endAfterCommit) {
        if (c == null || !canOffer(e) || hasWordCharAfterCursor(c)) {
            tapBuffer.clear();
            return;
        }
        if (tapBuffer.connection != c || tapBuffer.editor != e || tapBuffer.russian != russian) {
            tapBuffer.clear();
            tapBuffer.connection = c;
            tapBuffer.editor = e;
            tapBuffer.russian = russian;
            tapBuffer.startPos = endAfterCommit >= 1 ? endAfterCommit - 1 : -1;
        } else if (tapBuffer.isEmpty() && endAfterCommit >= 1) {
            tapBuffer.startPos = endAfterCommit - 1;
        }
        boolean hydratedPrefix = false;
        if (tapBuffer.isEmpty()) {
            tapBuffer.learnable = profile(e) != null && endAfterCommit > 0;
            int status = hydrateTapBufferPrefix(c, ch, endAfterCommit);
            if (status != 0) tapBuffer.learnable = false;
            if (tapBuffer.learnable) learning.confirm(profile(e), c, String.valueOf(ch));
            else learning.clear();
            if (status < 0) {
                tapBuffer.clear();
                return;
            }
            hydratedPrefix = (status > 0);
        }
        if (tapBuffer.length() >= WordLexicon.MAX) {
            tapBuffer.clear();
            return;
        }
        char lower = Character.toLowerCase(ch);
        double tapX = Double.NaN, tapY = Double.NaN;
        boolean hasXY = !fromHold && letters != null && letters.consumeLastTap(tmpTapXY);
        if (hasXY) {
            tapX = tmpTapXY[0];
            tapY = tmpTapXY[1];
        } else if (baselineKeyGrid != null) {
            SpatialDecoder.KeyPoint p = baselineKeyGrid.centres.get(lower == 'ё' ? 'е' : lower);
            if (p != null) { tapX = p.x; tapY = p.y; }
        }

        SpatialDecoder.Tap effTap = null;
        SpatialDecoder.Tap baseTap = null;
        if (autocorrect.isReady(russian)) {
            if (fromHold || !Double.isFinite(tapX)) {
                effTap = autocorrect.scoreExplicitTap(russian, lower);
                baseTap = effTap;
            } else if (effectiveKeyGrid != null) {
                effTap = autocorrect.scoreTap(russian, effectiveKeyGrid, tapX, tapY, autoYoEnabled);
                baseTap = (baselineKeyGrid != null && baselineKeyGrid != effectiveKeyGrid)
                    ? autocorrect.scoreTap(russian, baselineKeyGrid, tapX, tapY, autoYoEnabled)
                    : effTap;
            }
        }
        if (effTap != null) {
            tapBuffer.raw.append(ch);
            tapBuffer.taps.add(effTap);
            tapBuffer.baselineTaps.add(baseTap != null ? baseTap : effTap);
            tapBuffer.expectEnd(endAfterCommit);
        } else {
            tapBuffer.clear();
        }

        if (hydratedPrefix) {
            clearAdaptiveInput();
        } else if ((adaptiveTouchEnabled || adaptiveSwipeLabels.hasPending())
                && currentTouchPlane != null && expectAdaptiveEdit(1)) {
            long nowMs = SystemClock.uptimeMillis();
            if (canAdaptSwipe(e) && adaptiveSwipeLabels.hasPending() && verifyMotion(c, String.valueOf(ch))
                    && adaptiveSwipeLabels.confirmPending(currentTouchPlane, nowMs)) {
                flushAdaptiveStore();
            }
            if (!adaptiveTouchEnabled) return;
            if (fromHold) {
                adaptiveLabels.onHoldChoice(currentTouchPlane, String.valueOf(ch), nowMs);
            } else if (hasXY) {
                adaptiveLabels.onLetterTap(currentTouchPlane, lower, tapX, tapY, nowMs);
                if (adaptiveModel.isDirty()) publishAdaptiveSummaries();
            }
        }
    }

    private void prepareSecondLetter(char key) {
        if (!russian || !nextWordsEnabled || symbols || destroyed || nextSession == null || tapBuffer.length() != 1
                || tapBuffer.connection != getCurrentInputConnection() || tapBuffer.editor != getCurrentInputEditorInfo()
                || !canOffer(tapBuffer.editor)) return;
        char first = tapBuffer.raw.charAt(0);
        long gen = editGeneration;
        TypingModel model = autocorrect.model(true);
        RussianContinuationModel.Session session = nextSession;
        nextWorker.execute(() -> {
            if (gen == editGeneration) session.preparePair(model, first, key);
        });
    }

    private void scheduleTapSuggestions(InputConnection c, EditorInfo e) {
        if (hasWordCharAfterCursor(c)) {
            tapBuffer.clear();
            tapSuggestions = null;
            clearChoices();
            offerWord(false);
            return;
        }
        if (tapBuffer.length() < 2 || !autocorrect.isReady(russian)) {
            tapSuggestions = null;
            clearChoices();
            offerWord(false);
            return;
        }
        final String raw = tapBuffer.raw.toString();
        final boolean correct = autocorrectEnabled, complete = nextWordsEnabled;
        final NextWordLexicon next = nextWords;
        final int end = tapBuffer.expectedEnd;
        final List<SpatialDecoder.Tap> tapsCopy = correct ? new ArrayList<>(tapBuffer.taps) : null;
        final boolean ru = russian;
        final boolean autoYo = autoYoEnabled;
        final long gen = editGeneration;
        CharSequence beforeRaw = c.getTextBeforeCursor(raw.length() + AutocorrectEngine.CONTEXT_WINDOW, 0);
        if (beforeRaw == null) return;
        String beforeStr = beforeRaw.toString();
        int wordStartInBuf = beforeStr.length() - raw.length();
        if (!beforeStr.endsWith(raw) || isAttachedLeft(beforeStr, wordStartInBuf)) {
            tapBuffer.clear();
            tapSuggestions = null;
            clearChoices();
            offerWord(false);
            return;
        }
        final String leftContext = beforeStr.substring(0, wordStartInBuf);
        final TypingModel typing = autocorrect.model(ru);
        final RussianContinuationModel shared = complete && ru && next != null && russianNext != null
            && russianNext.canScoreWords(typing) ? russianNext : null;
        final RussianContinuationModel.Session session = shared == null ? null : currentNextSession();
        final PersonalDictionary.LangLexicon personal = PersonalDictionary.wordsIfLoaded(ru);
        final WordTable pBase = personal != null ? personal.base : WordTable.EMPTY;
        final WordTable pAdded = personal != null ? personal.added : WordTable.EMPTY;

        WordProfile profile = profile(e);
        List<SpatialDecoder.Tap> baseline = profile != null && adaptiveTouchEnabled && effectiveKeyGrid != baselineKeyGrid
            ? new ArrayList<>(tapBuffer.baselineTaps) : null;
        swipeWorker.execute(() -> {
            if (gen != editGeneration) return;
            AutocorrectEngine.SuggestionResult correction = correct
                ? autocorrect.suggest(raw, tapsCopy, leftContext, ru, pBase, pAdded, autoYo, baseline, profile)
                : null;
            boolean willReplace = correction != null && correction.willReplaceOnSpace;
            List<String> options = new ArrayList<>(3);
            // The promised space-bar edit and the option to keep the literal stay pinned.
            if (willReplace) options.addAll(correction.suggestions);
            Lexicon lexicon = builtIn.get(ru ? 0 : 1);
            if (complete && lexicon != null && gen == editGeneration) {
                WordPredictor predictor = new WordPredictor(typing, autocorrect.trigrams(ru));
                RussianContinuationModel.Scores scores = null;
                if (session != null && !TokenPolicy.shouldSkipToken(raw, leftContext)) {
                    int[] ids = russianTokens(next, shared, typing, leftContext);
                    scores = session.evaluate(ids);
                    if (gen != editGeneration) return;
                }
                List<String> completions = predictor.complete(raw, leftContext, next, profile,
                    lexicon.words, pBase, pAdded, scores);
                if (!willReplace) options.addAll(completions);
                else for (String word : completions) {
                    if (word.equals(options.get(0))) continue;
                    if (options.size() > 2) options.set(2, word);
                    else options.add(word);
                    break;
                }
            }
            boolean completing = !willReplace && !options.isEmpty();
            if (!willReplace && correction != null) {
                for (String word : correction.suggestions) {
                    if (options.size() == 3) break;
                    if (!options.contains(word) && (!completing || !word.equals(raw))) options.add(word);
                }
            }
            ui.post(() -> {
                if (destroyed || gen != editGeneration || c != getCurrentInputConnection()
                        || e != getCurrentInputEditorInfo() || !isInputViewShown() || symbols || !canOffer(e)
                        || correct != autocorrectEnabled || complete != nextWordsEnabled || ru != russian
                        || !raw.contentEquals(tapBuffer.raw) || end != tapBuffer.expectedEnd) return;
                if (options.isEmpty() || (options.size() == 1 && options.get(0).equals(raw))) {
                    clearChoices();
                    offerWord(false);
                    return;
                }
                // A prefix can itself be a new word. Keep explicit dictionary saving available.
                String low = WordLexicon.normalize(raw, ru);
                if (completing && low != null && !lexicon.words.contains(low)
                        && personal != null && !personal.contains(low) && personal.size() < WordLexicon.CAP) {
                    offer = new AddWord(c, e, raw, low, false, ru);
                }
                tapSuggestions = new TapSuggestions(c, e, raw, options, willReplace, ru, end);
                renderTapSuggestions(tapSuggestions);
            });
        });
    }

    private void renderTapSuggestions(TapSuggestions ts) {
        if (ts == null || candidateBar == null || symbols || active != null || decoding) return;
        clearStrip();
        strip = Strip.PRIORITY;
        List<String> list = ts.suggestions;
        String leftWord = null, centerWord = null, rightWord = null;
        boolean centerBold = ts.willReplace;
        if (ts.willReplace) {
            leftWord = "\"" + ts.raw + "\"";
            centerWord = list.get(0);
            if (list.size() >= 2 && !list.get(1).equals(ts.raw)) rightWord = list.get(1);
            else if (list.size() >= 3 && !list.get(2).equals(ts.raw)) rightWord = list.get(2);
        } else {
            centerWord = list.get(0);
            if (list.size() >= 2) leftWord = list.get(1);
            if (list.size() >= 3) rightWord = list.get(2);
        }
        if (offer != null && !ts.willReplace) {
            AddWord save = offer;
            chip("+ " + save.original, "Добавить в словарь: " + save.original, true, () -> saveWord(save));
            rightWord = leftWord;
        } else if (leftWord != null) {
            final boolean isKeepLiteral = ts.willReplace;
            final String pick = isKeepLiteral ? ts.raw : leftWord;
            chip(leftWord, isKeepLiteral ? "Оставить: " + ts.raw : "Вариант: " + pick, false, () -> {
                if (isKeepLiteral) keepLiteralFromStrip(ts);
                else pickTapSuggestion(ts, pick);
            });
        } else placeholder();
        if (centerWord != null) {
            final String pick = centerWord;
            chip(centerWord, "Подсказка: " + pick, centerBold, () -> pickTapSuggestion(ts, pick));
        } else placeholder();
        if (rightWord != null) {
            final String pick = rightWord;
            chip(rightWord, "Вариант: " + pick, false, () -> pickTapSuggestion(ts, pick));
        } else placeholder();
    }

    private void keepLiteralFromStrip(TapSuggestions ts) {
        if (ts != tapSuggestions) return;
        if (!ts.suggestions.isEmpty()) autocorrect.suppress(ts.raw, ts.suggestions.get(0));
        if (adaptiveTouchEnabled && currentTouchPlane != null) {
            adaptiveLabels.onWordKeptLiteral(currentTouchPlane, ts.raw, SystemClock.uptimeMillis());
        }
        tapSuggestions = null;
        clearStrip();
        offerWord(false);
    }

    private void pickTapSuggestion(TapSuggestions ts, String chosen) {
        if (ts != tapSuggestions) return;
        InputConnection c = getCurrentInputConnection();
        EditorInfo e = getCurrentInputEditorInfo();
        if (c != ts.connection || e != ts.editor || ts.ru != russian || !canOffer(e)
                || !isInputViewShown() || !unselected(c) || hasWordCharAfterCursor(c)
                || (ts.end >= 0 && !new EditorEdit.Insertion(ts.raw, ts.end).canUndo(c))) {
            clearChoices();
            return;
        }
        CharSequence before = c.getTextBeforeCursor(ts.raw.length() + 2, 0);
        String beforeStr = nonNull(before).toString();
        int wordStart = beforeStr.length() - ts.raw.length();
        if (!beforeStr.endsWith(ts.raw) || isAttachedLeft(beforeStr, wordStart)) {
            clearChoices();
            return;
        }
        boolean learnable = tapBuffer.learnable;
        boolean completion = chosen.length() > ts.raw.length() && chosen.startsWith(ts.raw);
        CharSequence after = c.getTextAfterCursor(1, 0);
        boolean append = after != null && after.length() == 0;
        clearAutocorrectTransient(false);
        edited();
        int end;
        c.beginBatchEdit();
        try {
            end = EditorEdit.replaceSuffix(c, ts.raw, append ? chosen + " " : chosen);
            if (end >= 0 && !append && after != null && NextWordLexicon.whitespace(after.charAt(0)))
                c.setSelection(end + 1, end + 1);
        } finally { c.endBatchEdit(); }
        if (end >= 0) {
            if (append) { autoSpaceTarget = c; expectedAutoSpaceCursor = end; }
            if (learnable && append) stageWord(c, e, chosen, " ", end, WordProfile.PICKED, null,
                completion || chosen.equals(ts.raw) ? null : ts.raw);
            else learning.clear();
            if (adaptiveTouchEnabled && currentTouchPlane != null) {
                adaptiveLabels.onSuggestionPicked(currentTouchPlane, chosen, SystemClock.uptimeMillis());
            }
        } else clearAdaptiveInput();
        refreshCaps();
        flushAdaptiveStore();
    }

    private void renderAutocorrectRevert(LastAutocorrect ac) {
        if (ac == null || candidateBar == null || symbols || active != null || decoding) return;
        clearStrip();
        strip = Strip.PRIORITY;
        chip("\"" + ac.typed + "\"", "Отменить автокоррекцию: " + ac.typed, false, () -> revertLastAutocorrect(true));
        placeholder();
        placeholder();
    }

    private boolean revertLastAutocorrect(boolean keepEnding) {
        LastAutocorrect ac = lastAutocorrect;
        if (ac == null) return false;
        InputConnection c = getCurrentInputConnection();
        EditorInfo e = getCurrentInputEditorInfo();
        if (c != ac.connection || e != ac.editor || !unselected(c)) {
            lastAutocorrect = null;
            return false;
        }
        if (ac.expectedEnd >= 0 && cursor >= 0 && cursor != ac.expectedEnd) {
            lastAutocorrect = null;
            return false;
        }
        String suffix = ac.replaced + ac.ending;
        CharSequence before = c.getTextBeforeCursor(suffix.length(), 0);
        if (!suffix.contentEquals(nonNull(before))) {
            lastAutocorrect = null;
            return false;
        }
        lastAutocorrect = null;
        prevFinished = null;
        edited();
        String restored = keepEnding ? (ac.typed + ac.ending) : ac.typed;
        c.beginBatchEdit();
        try {
            // The undo already handled this key. Never delete another character on failure.
            if (EditorEdit.replaceSuffix(c, suffix, restored) < 0) return true;
        } finally { c.endBatchEdit(); }
        rememberUndo(e, ac.typed, ac.replaced, ac.profile);
        if (adaptiveTouchEnabled && currentTouchPlane != null) {
            adaptiveLabels.onWordKeptLiteral(currentTouchPlane, ac.typed, SystemClock.uptimeMillis());
        }
        refreshCaps();
        offerWord(keepEnding && " ".equals(ac.ending));
        return true;
    }

    private void renderRetroUndo(LiveRetroUndo ru) {
        if (ru == null || candidateBar == null || symbols || active != null || decoding) return;
        clearStrip();
        strip = Strip.PRIORITY;
        chip("\"" + ru.unit.originalPrev + "\"", "Отменить правку: " + ru.unit.originalPrev, false, this::revertRetroUndo);
        placeholder();
        placeholder();
    }

    private boolean revertRetroUndo() {
        LiveRetroUndo ru = liveRetroUndo;
        if (ru == null) return false;
        InputConnection c = getCurrentInputConnection();
        EditorInfo e = getCurrentInputEditorInfo();
        if (c != ru.connection || e != ru.editor || !unselected(c)) {
            liveRetroUndo = null;
            return false;
        }
        discardMotion();
        if (ru.expectedEnd >= 0 && cursor >= 0 && cursor != ru.expectedEnd) {
            liveRetroUndo = null;
            return false;
        }
        String repairedFull = RetroactiveRepair.buildRepairedText(ru.unit.repairedPrev, ru.unit.sep1, ru.unit.curWord, ru.unit.sep2);
        CharSequence before = c.getTextBeforeCursor(repairedFull.length(), 0);
        if (!repairedFull.contentEquals(nonNull(before))) {
            liveRetroUndo = null;
            return false;
        }
        liveRetroUndo = null;
        edited();
        String originalFull = RetroactiveRepair.buildRepairedText(ru.unit.originalPrev, ru.unit.sep1, ru.unit.curWord, ru.unit.sep2);
        c.beginBatchEdit();
        try {
            if (EditorEdit.replaceSuffix(c, repairedFull, originalFull) < 0) return true;
        } finally { c.endBatchEdit(); }
        rememberUndo(e, ru.unit.originalPrev, ru.unit.repairedPrev, ru.profile);
        refreshCaps();
        return true;
    }

    private boolean commitAutocorrectedBoundary(InputConnection c, EditorInfo e, String boundary, boolean isSpace) {
        String raw = tapBuffer.raw.toString();
        ArrayList<SpatialDecoder.Tap> taps = new ArrayList<>(tapBuffer.taps);
        ArrayList<SpatialDecoder.Tap> baseTaps = new ArrayList<>(tapBuffer.baselineTaps);
        boolean ru = tapBuffer.russian;
        if (raw.isEmpty() || ru != russian || c != tapBuffer.connection || e != tapBuffer.editor) {
            tapBuffer.clear();
            return false;
        }
        if (hasWordCharAfterCursor(c)) { tapBuffer.clear(); return false; }
        CharSequence beforeRaw = c.getTextBeforeCursor(raw.length() + AutocorrectEngine.CONTEXT_WINDOW, 0);
        if (beforeRaw == null) { tapBuffer.clear(); return false; }
        String beforeStr = beforeRaw.toString();
        if (!beforeStr.endsWith(raw)) { tapBuffer.clear(); return false; }
        int wordStartInBuf = beforeStr.length() - raw.length();
        if (isAttachedLeft(beforeStr, wordStartInBuf)) { tapBuffer.clear(); return false; }
        String leftContext = beforeStr.substring(0, wordStartInBuf);
        PersonalDictionary.LangLexicon personal = PersonalDictionary.wordsIfLoaded(ru);
        WordTable pBase = personal != null ? personal.base : WordTable.EMPTY;
        WordTable pAdded = personal != null ? personal.added : WordTable.EMPTY;

        WordProfile profile = profile(e);
        boolean learnable = tapBuffer.learnable;
        boolean useAdaptiveBaseline = adaptiveTouchEnabled && effectiveKeyGrid != baselineKeyGrid;
        AutocorrectEngine.BoundaryDecision decision = autocorrect.decideOnBoundary(
            raw, taps, leftContext, ru, pBase, pAdded, autoYoEnabled,
            useAdaptiveBaseline ? baseTaps : null, profile);

        String replacement = (decision.replacement != null && decision.baselineConfirmed) ? decision.replacement : null;

        // Check space-bar mistap merge when the user typed two fragments separated by a mistapped space
        String merged = null;
        PrevTapWord prevTap = prevTapWord;
        if (isSpace && replacement == null && prevTap != null && prevTap.connection == c && prevTap.editor == e
                && prevTap.ru == ru && SystemClock.uptimeMillis() - prevTap.atMs <= RETRO_MAX_AGE_MS
                && prevTap.spaceTap != null && leftContext.endsWith(prevTap.raw + " ")) {
            merged = autocorrect.tryMergeOnSpace(prevTap.raw, prevTap.taps, prevTap.spaceTap, 0.0,
                raw, taps, prevTap.leftContextBefore, ru, pBase, pAdded);
            if (merged != null && profile != null && profile.suppressed(prevTap.raw + " " + raw, merged)) merged = null;
        }

        String ending = boundary;
        if (",".equals(boundary) && canTypeSmart(e) && !addressField(e)) {
            CharSequence next = c.getTextAfterCursor(1, 0);
            if (next == null || next.length() == 0
                    || (!Character.isWhitespace(next.charAt(0)) && !Character.isSpaceChar(next.charAt(0)))) {
                ending = ", ";
            }
        }

        boolean keepOffer = offer != null && offer.target == c && !offer.spaced;
        int beforePos = tapBuffer.expectedEnd >= 0 ? tapBuffer.expectedEnd : cursor;
        tapBuffer.clear();
        tapSuggestions = null;
        ++editGeneration;
        pendingSwipe = 0;
        shiftLatch.typed();
        clearChoices();
        clearAutoSpace();

        long now = SystemClock.uptimeMillis();
        String literal = merged != null ? prevTap.raw + " " + raw : raw;
        String candidate = merged != null ? merged : replacement;
        boolean didReplace = candidate != null && !candidate.equals(literal);
        String committedWord = didReplace ? candidate : raw;
        int endAfter = -1;

        c.beginBatchEdit();
        try {
            // If the field rejects the delimiter, leave the original word alone.
            if (c.commitText(ending, 1)) {
                if (didReplace) endAfter = EditorEdit.replaceSuffix(c, literal + ending, candidate + ending);
                else if (beforePos >= 0) endAfter = beforePos + ending.length();
            }
        } finally { c.endBatchEdit(); }
        if (didReplace && endAfter < 0) {
            clearAutocorrectTransient(true);
            clearSpace();
            refreshCaps();
            return true;
        }

        if (isSpace) {
            boolean allow = canTypeSmart(e) && unselected(c);
            if (allow) {
                lastSpaceTarget = c;
                lastSpaceTime = now;
                expectedSpaceCursor = endAfter;
            } else clearSpace();
        } else if (", ".equals(ending)) {
            autoSpaceTarget = c;
            expectedAutoSpaceCursor = endAfter;
            clearSpace();
        } else {
            clearSpace();
        }

        // Capture space tap coordinates for potential next-word merge
        SpatialDecoder.Tap spaceTapObj = null;
        if (isSpace && letters != null && letters.consumeLastSpaceTap(tmpTapXY) && baselineKeyGrid != null) {
            spaceTapObj = autocorrect.scoreTap(ru, baselineKeyGrid, tmpTapXY[0], tmpTapXY[1], false);
        }
        prevTapWord = (isSpace && !didReplace && spaceTapObj != null)
            ? new PrevTapWord(c, e, raw, leftContext, taps, spaceTapObj, ru, now, learnable ? profile : null)
            : null;

        // Notify AdaptiveTouch labels
        if (adaptiveTouchEnabled && currentTouchPlane != null && endAfter >= 0 && beforePos >= 0
                && expectAdaptiveEdit(endAfter - beforePos)) {
            TypingModel tm = autocorrect.model(ru);
            boolean known = tm != null && (tm.isKnownWord(committedWord.toLowerCase(Locale.ROOT))
                || SpatialDecoder.personalContains(pBase, pAdded, committedWord.toLowerCase(Locale.ROOT)));
            adaptiveLabels.onWordCommitted(currentTouchPlane, committedWord, known, didReplace, now);
            flushAdaptiveStore();
        } else clearAdaptiveInput();

        // Stage 2: Retroactive t-1 repair using committedWord as right context
        boolean appliedRetro = false;
        if (retroactiveEnabled && !didReplace && !committedWord.contains(" ")) {
            appliedRetro = maybeApplyRetroactiveRepair(c, e, committedWord, ending, ru, now, endAfter);
        }

        if (learnable && !didReplace && !appliedRetro && endAfter >= 0)
            stageWord(c, e, raw, ending, endAfter, WordProfile.TYPED, null, null);
        else learning.clear();

        // Snapshot this committed word for potential retroactive repair when the NEXT word completes
        TypingModel tm = autocorrect.model(ru);
        if (retroactiveEnabled && isSpace && !didReplace && !appliedRetro && tm != null && !decision.retroCandidates.isEmpty()) {
            String low = committedWord.toLowerCase(Locale.ROOT);
            int wIdx = tm.indexOf(low);
            if (wIdx >= 0 && !SpatialDecoder.personalContains(pBase, pAdded, low)) {
                String[] pTwo = AutocorrectEngine.extractPreviousTwoWords(leftContext, ru);
                int p2 = pTwo[0] == null ? -1 : tm.indexOf(pTwo[0]);
                int p1 = pTwo[1] == null ? -1 : tm.indexOf(pTwo[1]);
                long ep = autocorrect.state(ru).selectionEpoch();
                prevFinishedProfile = learnable ? profile : null;
                prevFinished = new RetroactiveRepair.FinishedWord(committedWord, low, wIdx, p2, p1,
                    ending, false, ru, decision.retroCandidates, ep);
                prevFinishedConnection = c;
                prevFinishedEditor = e;
                prevFinishedAt = now;
                prevFinishedEndPos = endAfter;
            } else {
                prevFinished = null;
            }
        } else if (!appliedRetro) {
            prevFinished = null;
        }

        if (didReplace) {
            boolean ownEdit = learnable && (merged == null || prevTap.profile == profile);
            lastAutocorrect = new LastAutocorrect(c, e, literal, committedWord, ending, endAfter,
                ownEdit ? profile : null);
            renderAutocorrectRevert(lastAutocorrect);
        } else if (appliedRetro && liveRetroUndo != null) {
            renderRetroUndo(liveRetroUndo);
        } else if (isSpace && (keepOffer || !didReplace)) {
            offerWord(true);
        }

        refreshCaps();
        return true;
    }

    private boolean maybeApplyRetroactiveRepair(InputConnection c, EditorInfo e, String curWord,
                                                String sep2, boolean ru, long nowMs, int endAfterCur) {
        RetroactiveRepair.FinishedWord prev = prevFinished;
        if (prev == null || prevFinishedConnection != c || prevFinishedEditor != e || prev.russian != ru) {
            return false;
        }
        if (nowMs - prevFinishedAt > RETRO_MAX_AGE_MS || !canOffer(e) || !unselected(c)) {
            prevFinished = null;
            return false;
        }
        if (prev.selectionEpoch != autocorrect.state(ru).selectionEpoch()) {
            prevFinished = null;
            return false;
        }
        int span = RetroactiveRepair.repairSpanLength(prev, curWord, prev.separator, sep2);
        if (span > RETRO_MAX_SPAN) {
            prevFinished = null;
            return false;
        }
        String repairedPrev = autocorrect.checkRetroactive(prev, curWord, ru, autoYoEnabled);
        WordProfile profile = profile(e);
        if (repairedPrev == null || (profile != null && profile.suppressed(prev.original, repairedPrev))) return false;

        CharSequence before = c.getTextBeforeCursor(span + 2, 0);
        if (before == null || !RetroactiveRepair.validatePreFlight(before.toString(), prev, curWord, prev.separator, sep2)) {
            prevFinished = null;
            return false;
        }
        String repairedFull = RetroactiveRepair.buildRepairedText(repairedPrev, prev.separator, curWord, sep2);
        c.beginBatchEdit();
        int newEnd;
        try {
            newEnd = EditorEdit.replaceSuffix(c, before.toString().substring(before.length() - span), repairedFull);
        } finally { c.endBatchEdit(); }
        prevFinished = null;
        if (newEnd < 0) return false;
        if (adaptiveTouchEnabled || adaptiveSwipeEnabled) {
            adaptiveLabels.clear();
            discardMotion();
            expectAdaptiveEdit(repairedFull.length() - span);
        }

        RetroactiveRepair.UndoUnit unit = new RetroactiveRepair.UndoUnit(
            prev.original, repairedPrev, prev.separator, curWord, sep2, prev.selectionEpoch, ru);
        liveRetroUndo = new LiveRetroUndo(c, e, unit, endAfterCur, newEnd, prevFinishedProfile);
        return true;
    }

    private static CharSequence nonNull(CharSequence c) { return c == null ? "" : c; }

    private void space() {
        InputConnection c = getCurrentInputConnection();
        EditorInfo e = getCurrentInputEditorInfo();
        if (c == null) return;
        if (autocorrectEnabled && canOffer(e) && !tapBuffer.isEmpty() && unselected(c) && autocorrect.isReady(russian)) {
            if (commitAutocorrectedBoundary(c, e, " ", true)) return;
        }
        String typed = tapBuffer.learnable && !tapBuffer.isEmpty() && tapBuffer.connection == c
            && tapBuffer.editor == e ? tapBuffer.raw.toString() : null;
        int typedEnd = tapBuffer.expectedEnd;
        clearAutocorrectTransient(false);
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
            learning.clear();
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
                if (typed != null) stageWord(c, e, typed, " ", typedEnd + 1, WordProfile.TYPED, null, null);
                else learning.clear();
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
            var general=new InputStreamReader(getAssets().open(base+"-aosp.txt"),StandardCharsets.UTF_8);
            var modern=openOptionalAssetReader(base+"-modern.txt")) {
            WordTable table = SwipeDecoder.mergedTable(everyday, general, modern, ru);
            Lexicon words = new Lexicon(SwipeDecoder.withTypingVocabulary(table, autocorrect.model(ru)));
            builtIn.set(i,words);
            return words;
        }
    }
    private InputStreamReader openOptionalAssetReader(String path) {
        try {
            return new InputStreamReader(getAssets().open(path),StandardCharsets.UTF_8);
        } catch(java.io.IOException ignored) {
            return null;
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
                if (personalize || nextWordsEnabled) requestStripRefresh();
            });
        });
    }
    private ContextModel readContextModel(String lang) {
        if ("ru".equals(lang) && russianFeatures != null) return russianFeatures;
        try (var source = getAssets().open("typing/" + lang + ".context")) {
            boolean ru = "ru".equals(lang);
            ContextModel model = ContextModel.read(source, ru);
            if (ru) {
                try (var input = getAssets().open("typing/ru.style")) {
                    model.loadStyle(input);
                } catch (java.io.IOException unavailable) {
                    // Counts and the base predictors remain usable on their own.
                }
                russianFeatures = model;
            }
            return model;
        } catch (java.io.IOException unavailable) {
            return null; // Still offer the original ranked rows.
        }
    }

    private void warmNextWords() {
        if (destroyed) return;
        if (!nextWordsEnabled) {
            // Learn the user's Russian choices without enabling next-word
            // suggestions or loading the large transformer on their behalf.
            if (russian && personalize && !featuresRequested && !nextWordsRequested) {
                featuresRequested = true;
                swipeWorker.execute(() -> readContextModel("ru"));
            }
            return;
        }
        if (russian && !russianNextRequested) {
            russianNextRequested = true;
            nextWorker.execute(() -> {
                try {
                    RussianContinuationModel model = TypingAssets.loadRussianNext(getAssets());
                    ui.post(() -> {
                        if (destroyed) return;
                        russianNext = model;
                        requestStripRefresh();
                    });
                } catch (java.io.IOException | RuntimeException unavailable) {
                    // The small model and the built-in continuation table remain usable.
                }
            });
        }
        if(nextWordsRequested) return;
        nextWordsRequested=true;
        swipeWorker.execute(() -> {
            try(var source=getAssets().open("dictionaries/next-words.bin")) {
                NextWordLexicon loaded=NextWordLexicon.read(source, readContextModel("ru"), readContextModel("en"));
                ui.post(() -> {
                    if(destroyed) return;
                    nextWords=loaded;
                    requestStripRefresh();
                });
            } catch(java.io.IOException ignored) {}
        });
    }
    private SwipeDecoder makeSwipeDecoder(boolean ru, WordTable words, Map<Character,SwipeDecoder.Point> centers) {
        // Private editors use geometry alone. Enforce the switch even on a cold
        // start, without reading editor context or loading a language model.
        TypingModel.NeverSuggest loaded = autocorrect.swipeFilter(ru);
        TypingModel.NeverSuggest rules = loaded != null ? loaded : TypingAssets.loadFilter(getAssets(), ru);
        return new SwipeDecoder(words, centers, gestureModel,
            word -> rules != null && rules.isBlocked(word, autocorrect.filterProfanity()));
    }
    private SwipeDecoder decoder(boolean ru,String layout,Map<Character,SwipeDecoder.Point> centers) throws java.io.IOException {
        int i=ru?0:1;
        SwipeTemplate current=swipeCache.get(i);
        if(current!=null && layout.equals(current.geometry)) return current.decoder;
        if (gestureModel == null) {
            try (var source = getAssets().open("typing/gesture.bin")) {
                gestureModel = GestureModel.read(source);
            } catch (java.io.IOException unavailable) {
                // A damaged optional model must not disable geometric swipe recognition.
            }
        }
        if (ru && gestureModel != null && !russianGestureAttempted) {
            russianGestureAttempted = true;
            try (var source = getAssets().open("typing/ru.swipe")) {
                gestureModel = gestureModel.withRussian(source);
            } catch (java.io.IOException unavailable) {
                // Keep both original gesture networks when the extension is unavailable.
            }
        }
        SwipeDecoder result=makeSwipeDecoder(ru, lexicon(ru).words, centers);
        swipeCache.set(i,new SwipeTemplate(layout, centers, result));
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
    private static int[] russianTokens(NextWordLexicon next, RussianContinuationModel model,
                                       TypingModel typing, String left) {
        if (left.isEmpty()) return null;
        NextWordLexicon.History h = next.history(left, left.length(), left.length() < NextWordLexicon.CONTEXT,
            true, typing, true);
        return h == null ? null : model.encode(h.phrase);
    }

    // A previous swipe can leave alternatives in the strip, so its following
    // word may not have been computed yet. Start when the gesture is captured.
    private void prepareSwipeContext() {
        if (destroyed || symbols || !russian || !swipeEnabled || !nextWordsEnabled || nextWords == null ||
                russianNext == null || !canOffer(getCurrentInputEditorInfo())) return;
        TypingModel typing = autocorrect.model(true);
        InputConnection target = getCurrentInputConnection();
        if (target == null || !russianNext.canScoreWords(typing)) return;
        CharSequence left = target.getTextBeforeCursor(NextWordLexicon.CONTEXT, 0);
        if (left == null) return;
        int[] ids = russianTokens(nextWords, russianNext, typing, left.toString());
        if (ids != null && currentNextSession().cached(ids) == null) requestRussianNext(ids);
    }

    private void commitSwipe(List<SwipeDecoder.Point> trace, Map<Character, SwipeDecoder.Point> centers) {
        final InputConnection target = getCurrentInputConnection();
        final EditorInfo editor = getCurrentInputEditorInfo();
        if (destroyed || symbols || !swipeEnabled) return;
        if (target == null || !canTypeSmart(editor)) {
            SwipeStatus.set(this,R.string.settings_swipe_unsupported);
            return;
        }
        clearAutocorrectTransient(false);
        adaptiveLabels.onSwipe();
        clearSpace(); clearAutoSpace(); clearChoices(); shiftLatch.breakTapSequence();
        final long ticket=++editGeneration;
        pendingSwipe=ticket;
        final boolean ru=russian, capital=shift, allCaps=shiftLatch.locked();
        final String layout=layoutId(ru,centers);
        final String lang=ru ? "RU" : "EN";
        final int samples=trace.size();
        final boolean allowPersonal=canOffer(editor);
        final WordProfile profile = profile(editor);
        final PersonalDictionary.LangLexicon loadedPersonal=allowPersonal
            ? PersonalDictionary.wordsIfLoaded(ru)
            : PersonalDictionary.LangLexicon.EMPTY;
        final CharSequence beforeCtxRaw = allowPersonal ? target.getTextBeforeCursor(AutocorrectEngine.CONTEXT_WINDOW, 0) : null;
        final String leftContext = beforeCtxRaw == null ? "" : beforeCtxRaw.toString();
        final TypingModel tm = allowPersonal ? autocorrect.model(ru) : null;
        final TrigramModel tri = allowPersonal ? autocorrect.trigrams(ru) : null;
        int p2 = -1, p1 = -1;
        if (tm != null && !leftContext.isEmpty()) {
            String[] prevTwo = AutocorrectEngine.extractPreviousTwoWords(leftContext, ru);
            if (prevTwo[0] != null) p2 = tm.indexOf(prevTwo[0]);
            if (prevTwo[1] != null) p1 = tm.indexOf(prevTwo[1]);
        }
        final int prev2Idx = p2, prev1Idx = p1;
        // Never block finger release on the transformer. Match the live editor
        // context again, even if a different gesture just populated the cache.
        boolean useContext = nextWordsEnabled && nextWords != null && allowPersonal;
        RussianContinuationModel.Scores ready = null;
        if (useContext && ru && nextSession != null && russianNext != null && russianNext.canScoreWords(tm)) {
            ready = nextSession.cached(russianTokens(nextWords, russianNext, tm, leftContext));
        }
        final ContextModel.Query swipeQuery = useContext ? nextWords.swipeContext(leftContext, ru, tm, ready) : null;
        if (currentTouchPlane == null || currentBoardGeometry == null) syncBoardGeometry();
        final TouchPlane swipePlane = currentTouchPlane;
        final SwipeBoard.BoardGeometry swipeGeom = currentBoardGeometry;
        final double swipeScale = (swipeGeom != null && swipeGeom.boardWidth > 0) ? (10.0 / swipeGeom.boardWidth) : 0.0;
        final List<SwipeDecoder.Point> rawTrace = trace;
        final List<SwipeDecoder.Point> decodeTrace = (canAdaptSwipe(editor) && swipePlane != null && swipeScale > 0.0)
            ? adaptiveSwipeModel.rectifyTrace(swipePlane, swipeScale, rawTrace)
            : rawTrace;
        SwipeStatus.set(this,R.string.settings_swipe_searching,lang,samples);
        SwipeTemplate warm=swipeCache.get(ru ? 0 : 1);
        if(warm!=null && layout.equals(warm.geometry) && loadedPersonal!=null
                && warm.decoder.isPrepared(loadedPersonal.base,loadedPersonal.added)) {
            // A prepared dictionary is a bounded in-memory operation. Commit in this input turn
            // before Android can deliver a selection callback from another touch.
            finishSwipe(ticket,target,editor,lang,samples,
                warm.decoder.rankWithContext(decodeTrace,loadedPersonal.base,loadedPersonal.added,tm,tri,prev2Idx,prev1Idx,profile,swipeQuery),
                false,capital,allCaps,ru,prev2Idx,prev1Idx,rawTrace,swipePlane,swipeScale);
            return;
        }
        swipeWorker.execute(() -> {
            SwipeDecoder.Result match=SwipeDecoder.Result.EMPTY;
            boolean loadFailed=false;
            try {
                PersonalDictionary.LangLexicon saved=allowPersonal
                    ? PersonalDictionary.wordsBlocking(this,ru)
                    : PersonalDictionary.LangLexicon.EMPTY;
                SwipeDecoder dec=decoder(ru,layout,centers);
                dec.prepare(saved.base,saved.added);
                match=dec.rankWithContext(decodeTrace,saved.base,saved.added,tm,tri,prev2Idx,prev1Idx,profile,swipeQuery);
            }
            catch(java.io.IOException ex) { loadFailed=true; }
            final SwipeDecoder.Result candidate=match; final boolean error=loadFailed;
            ui.post(() -> finishSwipe(ticket,target,editor,lang,samples,candidate,error,capital,allCaps,ru,prev2Idx,prev1Idx,rawTrace,swipePlane,swipeScale));
        });
    }
    private void finishSwipe(long ticket,InputConnection target,EditorInfo editor,String language,
                             int samples,SwipeDecoder.Result result,boolean error,boolean capital,
                             boolean allCaps,boolean ru,int prev2Idx,int prev1Idx,
                             List<SwipeDecoder.Point> rawTrace,TouchPlane swipePlane,double swipeScale) {
        if(pendingSwipe==ticket) { pendingSwipe=0; requestStripRefresh(); }
        if(destroyed || ticket!=editGeneration || target!=getCurrentInputConnection()
            || editor!=getCurrentInputEditorInfo() || !isInputViewShown()) {
            SwipeStatus.trace("commit cancelled: destroyed="+destroyed+" generation="+(ticket==editGeneration)+
                " sameConnection="+(target==getCurrentInputConnection())+" sameEditor="+(editor==getCurrentInputEditorInfo())+
                " visible="+isInputViewShown());
            if(pendingSwipe==0) SwipeStatus.set(this,R.string.settings_swipe_cancelled);
            return;
        }
        String[] candidates = result == null ? new String[0] : result.stripWords;
        if(candidates.length==0) {
            SwipeStatus.set(this,error ? R.string.settings_swipe_load_failed : R.string.settings_swipe_no_match,language,samples);
            swipeHint(error ? R.string.swipe_hint_load_failed : R.string.swipe_hint_no_match);
            return;
        }
        boolean allowSwipeExtras = autocorrectEnabled && canOffer(editor);
        boolean applySwipeYo = allowSwipeExtras && autoYoEnabled;
        ArrayList<String> formatted = new ArrayList<>(candidates.length);
        for (int i = 0; i < candidates.length; i++) {
            String w = allowSwipeExtras
                ? autocorrect.formatSwipeWord(candidates[i], ru, capital, allCaps, true, applySwipeYo)
                : caseWord(candidates[i], capital, allCaps);
            if (w != null && !w.isEmpty() && !formatted.contains(w)) formatted.add(w);
        }
        // Restoring an unambiguous ё may merge two spellings into one
        // chip. Fill only those vacancies, keeping the primary and the
        // original repair candidates intact. Ambiguous forms stay separate.
        if (ru && applySwipeYo && !formatted.isEmpty() && formatted.size() < candidates.length) {
            for (int i = 0; i < result.runnerUps.length && formatted.size() < candidates.length; i++) {
                if (result.runnerUpDeltas[i] > SwipeDecoder.STRIP_MARGIN) continue;
                String other = autocorrect.formatSwipeWord(result.runnerUps[i], true, capital, allCaps, true, true);
                if (other != null && !other.isEmpty() && !formatted.contains(other)) formatted.add(other);
            }
        }
        if (formatted.isEmpty()) return;
        String[] words = formatted.toArray(new String[0]);
        String word=words[0];
        CharSequence before=cursor<0 ? "" : nonNull(target.getTextBeforeCursor(1,0));
        String prefix=before.length()!=0 && Character.isLetterOrDigit(before.charAt(0)) ? " " : "";
        int pos=cursor<0 ? -1 : cursor+prefix.length()+word.length()+1;
        if(target.commitText(prefix+word+" ",1)) {
            boolean learnSwipe = canAdaptSwipe(editor) && swipePlane != null && swipeScale > 0.0
                && expectAdaptiveEdit(prefix.length() + word.length() + 1);
            autoSpaceTarget=target; expectedAutoSpaceCursor=pos; shiftLatch.typed();
            SwipeStatus.set(this,R.string.settings_swipe_inserted,language,samples);
            refreshCaps();
            long now = SystemClock.uptimeMillis();
            boolean retroApplied = false;
            LiveRetroUndo appliedUndo = null;
            if (autocorrectEnabled && retroactiveEnabled && canOffer(editor) && prefix.isEmpty()) {
                retroApplied = maybeApplyRetroactiveRepair(target, editor, word, " ", ru, now, pos);
                if (retroApplied && liveRetroUndo != null) {
                    appliedUndo = liveRetroUndo;
                    pos = appliedUndo.expectedEnd;
                    expectedAutoSpaceCursor = pos;
                }
            }
            if (learnSwipe && !retroApplied && pos >= 0) {
                verifyMotion(target, prefix + word + " ");
                if (adaptiveSwipeLabels.onSwipeCommitted(swipePlane, swipeScale, rawTrace, word, now)) {
                    flushAdaptiveStore();
                }
                if (adaptiveSwipeLabels.hasPending()) {
                    pendingMotion = new EditorEdit.Insertion(word + " ", pos);
                    ui.postDelayed(expireMotion, AdaptiveSwipeLabels.MAX_AGE_MS);
                }
            } else {
                discardMotion();
            }
            TypingModel tm = autocorrect.model(ru);
            if (!retroApplied && autocorrectEnabled && retroactiveEnabled && canOffer(editor)
                    && tm != null && result.runnerUps.length > 0) {
                String low = word.toLowerCase(Locale.ROOT);
                int wIdx = tm.indexOf(low);
                if (wIdx < 0 && ru && low.indexOf('ё') >= 0) wIdx = tm.indexOf(low.replace('ё', 'е'));
                if (wIdx >= 0) {
                    List<RetroactiveRepair.Candidate> rc = RetroactiveRepair.snapshotSwipeCandidates(
                        low, result.runnerUps, result.runnerUpDeltas, tm);
                    if (!rc.isEmpty()) {
                        long ep = autocorrect.state(ru).selectionEpoch();
                        prevFinishedProfile = profile(editor);
                        prevFinished = new RetroactiveRepair.FinishedWord(word, low, wIdx, prev2Idx, prev1Idx,
                            " ", false, ru, rc, ep);
                        prevFinishedConnection = target;
                        prevFinishedEditor = editor;
                        prevFinishedAt = now;
                        prevFinishedEndPos = pos;
                    } else prevFinished = null;
                } else prevFinished = null;
            } else if (!retroApplied) {
                prevFinished = null;
            }
            // The automatic primary may supply context but never votes for itself.
            if (prefix.isEmpty() && !retroApplied) stageWord(target, editor, word, " ", pos, 0, null, null);
            else learning.clear();
            showChoices(new SwipeChoices(target,editor,words,pos<0 ? -1 : pos-word.length()-1,pos), appliedUndo);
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
        currentChoices=null; offer=null; undo=null; tapSuggestions=null;
        lastAutocorrect=null; liveRetroUndo=null;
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
    private boolean clipboardField(EditorInfo editor) {
        // Address bars often disable word suggestions. Private browsing still blocks the clipboard.
        return canOffer(editor) || (canTypeSmart(editor)
            && (editor.inputType & InputType.TYPE_MASK_VARIATION) == InputType.TYPE_TEXT_VARIATION_URI
            && (editor.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) == 0);
    }

    private void configureClipboard(EditorInfo editor) {
        // A non-editable window can have TYPE_NULL while the user is copying in another app.
        boolean restricted = editor != null && !clipboardField(editor)
            && (editor.inputType != InputType.TYPE_NULL
                || (editor.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0);
        clipboard.configure(SwipePrefs.clipboardSince(this), restricted);
        clipboardPresent = null;
        if (!clipboard.available()) {
            closeClipboard();
            showClipboardButton(false);
        }
        requestStripRefresh();
    }

    private void showClipboardButton(boolean show) {
        if (clipboardButton == null || show == (clipboardButton.getVisibility() == View.VISIBLE)) return;
        clipboardButton.setVisibility(show ? View.VISIBLE : View.GONE);
        candidateBar.setPaddingRelative(show ? dp(44) : 0, 0, 0, 0);
    }

    private boolean clipboardAllowed(InputConnection target, EditorInfo editor) {
        return clipboard.available() && stripVisible() && active == null && !decoding && pendingSwipe == 0
            && heldConnection == null && clipboardField(editor) && strip != Strip.PENDING && undo == null
            && target != null && target == getCurrentInputConnection() && editor == getCurrentInputEditorInfo();
    }

    private void openClipboard() {
        InputConnection target = getCurrentInputConnection();
        EditorInfo editor = getCurrentInputEditorInfo();
        if (clipboardPanel != null || !clipboardAllowed(target, editor)) return;
        int height = stripFrame.getHeight() + letters.getHeight();
        if (height <= 0) return;
        clipboardStore.refresh();
        clipboardPresent = clipboard.capture();
        clipboardPanel = new ClipboardPanel(this, theme, clipboardStore, new ClipboardPanel.Actions() {
            @Override public void close() { closeClipboard(); }
            @Override public void paste(List<String> items, String separator) {
                if (!clipboardAllowed(target, editor) || items.isEmpty()) { close(); return; }
                clipboardStore.refresh();
                for (String item : items) if (!clipboardStore.history().contains(item)) return;
                if (!insertClipboard(target, String.join(separator, items))) {
                    Toast.makeText(GigaKeyboard.this, R.string.clip_failed, Toast.LENGTH_SHORT).show();
                    return;
                }
                clipboard.pastedFromHistory(items);
                clipboardPresent = null;
                close();
                refreshCaps();
            }
        });
        clipboardStore.addListener(historyListener);
        stripFrame.setVisibility(View.GONE);
        letters.setVisibility(View.GONE);
        root.addView(clipboardPanel, new LinearLayout.LayoutParams(-1, height));
    }

    private void closeClipboard() {
        if (clipboardPanel == null) return;
        clipboardStore.removeListener(historyListener);
        root.removeView(clipboardPanel);
        clipboardPanel = null;
        stripFrame.setVisibility(View.VISIBLE);
        letters.setVisibility(View.VISIBLE);
        requestStripRefresh();
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && clipboardPanel != null) return true;
        return super.onKeyDown(keyCode, event);
    }

    @Override public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && clipboardPanel != null) {
            if (!event.isCanceled()) clipboardPanel.back();
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }
    private void stopStrip() {
        resetNextSession();
        inputViewActive=false;
        if(stripQueued) candidateBar.removeCallbacks(stripRefresh);
        stripQueued=false;
        closeClipboard();
        showClipboardButton(false);
        clipboardPresent=null;
        clearStrip();
    }
    private boolean stripVisible() {
        return inputViewActive && !destroyed && candidateBar!=null && isInputViewShown()
            && root.isShown() && root.getWindowVisibility()==View.VISIBLE;
    }
    private void refreshStrip() {
        stripQueued=false;
        if (clipboardPanel != null) return;
        if(stripVisible() && active==null && !decoding && heldConnection==null) {
            EditorInfo editor=getCurrentInputEditorInfo();
            maybeShowPending(editor);
            InputConnection target=getCurrentInputConnection();
            boolean canPaste=clipboardAllowed(target,editor);
            showClipboardButton(canPaste);
            boolean offerWords=canOffer(editor);
            if(strip!=Strip.PRIORITY && strip!=Strip.PENDING && pendingSwipe==0 && target!=null
                    && (offerWords || canPaste)) {
                renderFallbacks(target,editor,offerWords);
                return;
            }
        } else showClipboardButton(false);
        if(strip==Strip.FALLBACK) clearStrip();
    }
    private void renderFallbacks(InputConnection target,EditorInfo editor,boolean offerWords) {
        if(clipboardPresent==null) clipboardPresent=clipboard.available() && clipboard.capture();
        boolean paste=clipboardPresent;
        Prediction prediction=offerWords ? predictionAt(target) : null;
        String[] words=prediction==null ? null : prediction.words;
        String[] previous=shownPrediction==null ? null : shownPrediction.words;
        int casing=shiftLatch.locked() ? 2 : shift ? 1 : 0;
        if(strip==Strip.FALLBACK && paste==pasteShown && Arrays.equals(words,previous) && (words==null || casing==shownCase)) {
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
    private void resetNextSession() {
        nextRequest = null;
        nextSession = null;
    }

    private RussianContinuationModel.Session currentNextSession() {
        if (nextSession == null) nextSession = russianNext.new Session();
        return nextSession;
    }

    // Only token IDs cross to the worker. On completion, refreshStrip reads the
    // current editor again. A result can only be used for the same live prefix.
    private NextRequest requestRussianNext(int[] tokens) {
        NextRequest current = nextRequest;
        if (current != null && Arrays.equals(current.tokens, tokens)) return current;
        RussianContinuationModel.Session session = currentNextSession();
        NextRequest request = new NextRequest(tokens);
        nextRequest = request;
        nextWorker.execute(() -> {
            if (nextRequest != request) return;
            RussianContinuationModel.Scores scores;
            try {
                scores = session.evaluate(tokens);
            } catch (RuntimeException | LinkageError unavailable) {
                scores = null;
            }
            RussianContinuationModel.Scores result = scores;
            ui.post(() -> {
                if (destroyed || nextRequest != request) return;
                request.scores = result;
                request.finished = true;
                requestStripRefresh();
            });
        });
        // Give the fast path a chance to finish without flashing two sets of
        // chips. Slow devices still get the small-model result promptly.
        ui.postDelayed(() -> {
            if (nextRequest == request && !request.finished) {
                request.timedOut = true;
                requestStripRefresh();
            }
        }, 65);
        return request;
    }

    private String[] continuations(CharSequence before, int end, boolean fieldStart) {
        WordProfile profile = profile(getCurrentInputEditorInfo());
        Lexicon lexicon = builtIn.get(russian ? 0 : 1);
        TypingModel model = autocorrect.model(russian);
        TrigramModel trigrams = autocorrect.trigrams(russian);
        if (model == null) return null; // No unfiltered table output while loading the policy.
        boolean rich = russian && russianNext != null && russianNext.matches(model);
        NextWordLexicon.History history = nextWords.history(before, end, fieldStart, russian, model, rich);
        int[] tokens = rich && history != null ? russianNext.encode(history.phrase) : null;
        RussianContinuationModel.Scores scores = null;
        if (tokens != null) {
            NextRequest pending = requestRussianNext(tokens);
            if (!pending.finished && !pending.timedOut) return null;
            scores = pending.scores;
        } else nextRequest = null;
        if (profile == null || lexicon == null)
            return nextWords.rank(history, scores, russian, null, model, trigrams);
        PersonalDictionary.LangLexicon custom = PersonalDictionary.wordsIfLoaded(russian);
        if (custom == null) custom = PersonalDictionary.LangLexicon.EMPTY;
        return nextWords.rank(history, scores, russian, profile, model, trigrams,
            lexicon.words, custom.base, custom.added);
    }

    private Prediction predictionAt(InputConnection target) {
        if(!nextWordsEnabled || symbols || nextWords==null) return null;
        if(Build.VERSION.SDK_INT>=31) {
            SurroundingText surrounding=target.getSurroundingText(NextWordLexicon.CONTEXT,1,0);
            if(surrounding==null || surrounding.getSelectionStart()!=surrounding.getSelectionEnd()) return null;
            int end=surrounding.getSelectionEnd();
            CharSequence text=surrounding.getText();
            int position=surrounding.getOffset()<0 ? cursor : surrounding.getOffset()+end;
            return prediction(continuations(text,end,surrounding.getOffset()==0),position,
                end==text.length() ? -1 : text.charAt(end));
        }
        if(cursor<0) return null;
        CharSequence before=target.getTextBeforeCursor(NextWordLexicon.CONTEXT,0);
        if(before==null) return null;
        String[] words=continuations(before,before.length(),before.length()<NextWordLexicon.CONTEXT);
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
        if(shown==null || !Arrays.equals(shown.words,words) || shownCase!=casing || !fallbackStillCurrent(target,editor)) return;
        Prediction live=predictionAt(target);
        if(live==null || !Arrays.equals(live.words,words) || live.position!=shown.position || live.following!=shown.following) {
            requestStripRefresh();
            return;
        }
        edited();
        boolean append=live.following<0;
        String text=append ? word+" " : word;
        int advance=!append && NextWordLexicon.whitespace((char)live.following) ? 2 : 1;
        boolean committed = target.commitText(text, advance);
        if (committed && append) {
            autoSpaceTarget=target;
            expectedAutoSpaceCursor=live.position+text.length();
            stageWord(target, editor, word, " ", expectedAutoSpaceCursor, WordProfile.PICKED, null, null);
        } else learning.clear();
        if (!committed || !append) discardMotion();
        else if (canAdaptSwipe(editor) && currentTouchPlane != null && verifyMotion(target, text)
                && adaptiveSwipeLabels.confirmPending(currentTouchPlane, SystemClock.uptimeMillis())) {
            flushAdaptiveStore();
        }
        refreshCaps();
    }
    private boolean insertClipboard(InputConnection target, String text) {
        clearAutocorrectTransient(true);
        edited();
        return target.commitText(text, 1);
    }
    private void pasteClipboard(InputConnection target,EditorInfo editor) {
        if(clipboardPanel != null || !pasteShown || strip!=Strip.FALLBACK || !clipboardAllowed(target,editor)) return;
        if(clipboard.paste(text -> insertClipboard(target,text))) {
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
    private void showChoices(SwipeChoices choices) { showChoices(choices, null); }
    private void showChoices(SwipeChoices choices, LiveRetroUndo retro) {
        clearChoices();
        if(candidateBar==null || symbols) return;
        clearStrip();
        strip=Strip.PRIORITY;
        currentChoices=choices;
        liveRetroUndo=retro;
        if(retro!=null) {
            chip("\""+retro.unit.originalPrev+"\"","Отменить правку: "+retro.unit.originalPrev,false,this::revertRetroUndo);
            chip(choices.words[0],"Основной вариант: "+choices.words[0],true,()->chooseSwipeWord(choices,0));
            if(choices.words.length>1) {
                String second=choices.words[1];
                chip(second,"Второй вариант: "+second,false,()->chooseSwipeWord(choices,1));
            } else placeholder();
            return;
        }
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
        prevFinished = null;
        if(index>=choices.words.length || choices.connection!=getCurrentInputConnection()
            || choices.editor!=getCurrentInputEditorInfo() || !isInputViewShown()) return;
        InputConnection c=choices.connection;
        String suffix=choices.words[0]+" ";
        CharSequence before=c.getTextBeforeCursor(suffix.length(),0);
        if(!suffix.contentEquals(nonNull(before)) || !unselected(c)) return;
        // Replace only if Android can confirm the insertion's original cursor.
        int end=choices.end;
        if(end<0 || (cursor!=end && cursor!=choices.start)) return;
        if (index == 0) {
            learning.pickPrimary(profile(choices.editor), choices.words[0], end);
            return;
        }
        int start=end-suffix.length();
        if(start<0) return;
        final String replacement=choices.words[index]+" ";
        edited();
        boolean replaced = false;
        c.beginBatchEdit();
        try {
            if(c.setSelection(start,end)) {
                if(c.commitText(replacement,1)) {
                    autoSpaceTarget=c; expectedAutoSpaceCursor=start+replacement.length();
                    replaced = true;
                } else c.setSelection(end,end);
            }
        } finally { c.endBatchEdit(); }
        if (replaced) stageWord(c, choices.editor, choices.words[index], " ", start + replacement.length(),
            WordProfile.ALTERNATIVE, choices.words[0], null);
        else learning.clear();
        if (replaced && canAdaptSwipe(choices.editor) && currentTouchPlane != null
                && new EditorEdit.Insertion(replacement, start + replacement.length()).canUndo(c)) {
            if (adaptiveSwipeLabels.onAlternativePicked(currentTouchPlane, choices.words[index], SystemClock.uptimeMillis())) {
                flushAdaptiveStore();
            }
        }
        discardMotion();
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

    private void backspace() {
        if (revertLastAutocorrect(false)) return;
        if (revertRetroUndo()) return;
        deleteOne();
    }
    private boolean deleteOne() {
        learning.clear();
        InputConnection c = getCurrentInputConnection();
        EditorInfo e = getCurrentInputEditorInfo();
        boolean hadActiveTap = c != null && !symbols && !tapBuffer.isEmpty()
            && tapBuffer.connection == c && tapBuffer.editor == e && tapBuffer.russian == russian;
        edited();
        if (c == null) { tapBuffer.clear(); return false; }
        boolean deleted;
        boolean singleCharDeleted = false;
        CharSequence selected = c.getSelectedText(0);
        if (selected != null && selected.length() > 0) {
            deleted = c.commitText("", 1);
        } else {
            // Use a grapheme boundary for ordinary editors, so emoji / combining marks are not torn apart.
            // Do not request surrounding content from a password or incognito text field.
            CharSequence before = canDictate(e) ? c.getTextBeforeCursor(96, 0) : null;
            if (before != null && before.length() == 0) {
                tapBuffer.clear();
                refreshCaps();
                return false;
            }
            int units = 0;
            if (before != null && before.length() > 0) {
                BreakIterator boundaries = BreakIterator.getCharacterInstance(Locale.ROOT);
                boundaries.setText(before.toString());
                boundaries.last();
                int boundary = boundaries.previous();
                if (boundary != BreakIterator.DONE) units = before.length() - boundary;
            }
            deleted = units > 0 && c.deleteSurroundingText(units, 0);
            if (deleted) singleCharDeleted = (units == 1);
            if (!deleted) {
                deleted = c.deleteSurroundingTextInCodePoints(1, 0);
                if (deleted) singleCharDeleted = true;
            }
            if (!deleted) {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL);
                deleted = true;
                singleCharDeleted = true;
            }
        }
        if (deleted) {
            discardMotion();
            if (hadActiveTap && singleCharDeleted) {
                int prevExpected = tapBuffer.expectedEnd;
                tapBuffer.popLast();
                if (!tapBuffer.isEmpty() && prevExpected > 0) tapBuffer.expectEnd(prevExpected - 1);
            } else {
                tapBuffer.clear();
                prevTapWord = null;
                prevFinished = null;
            }
            if (singleCharDeleted && adaptiveTouchEnabled && canOffer(e) && expectAdaptiveEdit(-1))
                adaptiveLabels.onBackspace(SystemClock.uptimeMillis());
            else clearAdaptiveInput();
        }
        refreshCaps();
        if (deleted) {
            if (!tapBuffer.isEmpty() && (autocorrectEnabled || nextWordsEnabled) && canOffer(e) && autocorrect.isReady(russian)) {
                scheduleTapSuggestions(c, e);
            } else {
                offerWord(false);
            }
        }
        return deleted;
    }
    private long repeatDeleteImpl(int index) {
        if (deleteWords && index >= 10 && deleteWord()) {
            return Math.max(120, Math.round(300 * Math.pow(0.85, index - 10)));
        }
        return deleteOne() ? HeldKeys.DELETE_INTERVAL : 0;
    }
    private boolean deleteWord() {
        InputConnection c = getCurrentInputConnection();
        EditorInfo e = getCurrentInputEditorInfo();
        if (c == null || !canDictate(e)) return false;
        boolean selected = !unselected(c);
        int units = 0;
        if (!selected) {
            CharSequence before = c.getTextBeforeCursor(256, 0);
            if (before == null || before.length() == 0) return false;
            units = DeleteRule.wordUnits(before);
        }
        return deleteRange(c, selected, units);
    }

    private boolean deleteRange(InputConnection c, boolean selected, int units) {
        clearAutocorrectTransient(true);
        edited();
        boolean deleted;
        c.beginBatchEdit();
        try {
            deleted = selected ? c.commitText("", 1) : c.deleteSurroundingText(units, 0);
        } finally { c.endBatchEdit(); }
        if (!deleted) return false;
        refreshCaps();
        offerWord(false);
        return true;
    }
    private void enter() {
        clearAutocorrectTransient(true);
        discardMotion();
        if (adaptiveTouchEnabled) adaptiveLabels.onNonLetter(SystemClock.uptimeMillis());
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
        // Local swipe remains available in incognito. Personal data requires stricter checks.
        return e != null && allowsVoice(e.inputType);
    }
    private boolean canDictate(EditorInfo e) {
        return canTypeSmart(e)
            && (ownDemo(e) || (e.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) == 0);
    }
    private boolean canPreviewKey(EditorInfo e) {
        if (e == null || (!ownDemo(e) && (e.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0))
            return false;
        int type = e.inputType & InputType.TYPE_MASK_CLASS;
        if (type == InputType.TYPE_CLASS_TEXT) return canTypeSmart(e);
        if (type == InputType.TYPE_CLASS_NUMBER)
            return (e.inputType & InputType.TYPE_MASK_VARIATION) != InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        return type == InputType.TYPE_CLASS_PHONE || type == InputType.TYPE_CLASS_DATETIME;
    }
    private void renderStatus() {
        if (mic == null || indicator == null) return;
        boolean allowed = canDictate(getCurrentInputEditorInfo());
        int state = decoding ? VoiceIndicator.DECODING : active != null ? VoiceIndicator.RECORDING : 0;
        if (state != 0) {
            closeClipboard();
            showClipboardButton(false);
        }
        mic.setEnabled(allowed);
        mic.setAlpha(1f);
        mic.setState(state);
        mic.setContentDescription(!allowed ? "Диктовка недоступна в этом поле" :
            decoding ? "Распознавание…" :
            active != null ? "Закончить и вставить" : "Начать диктовку. Удерживайте, чтобы говорить, пока держите");
        indicator.show(state);
        candidateBar.setVisibility(state==0?View.VISIBLE:View.INVISIBLE);
        if (abortDictation != null) abortDictation.setVisibility(state==0?View.GONE:View.VISIBLE);
        if (letters != null) letters.reservePreviewRight(state == 0 ? 0 : dp(CHIP_HEIGHT+4));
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
        EditorInfo editor = getCurrentInputEditorInfo();
        learning.clear();
        tapBuffer.learnable = false;
        EditorEdit.Insertion inserted = EditorEdit.insertDictation(c, transcript);
        if (inserted == null) return false;
        discardMotion();
        clearChoices();
        if (inserted.end >= 0) showUndo(c, editor, inserted);
        return true;
    }
    private void showUndo(InputConnection c, EditorInfo e, EditorEdit.Insertion inserted) {
        undo = new DictationUndo(c, e, inserted);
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
        if (c != u.connection || getCurrentInputEditorInfo() != u.editor) return;
        c.beginBatchEdit();
        try {
            if (u.insertion.canUndo(c)) c.deleteSurroundingText(u.insertion.text.length(), 0);
        } finally { c.endBatchEdit(); }
        clearChoices();
    }

    @Override public void onStartInput(EditorInfo info, boolean restarting) {
        stopStrip();
        cancelHeldKeys();
        super.onStartInput(info, restarting);
        configureClipboard(info);
        cursor = info.initialSelStart == info.initialSelEnd ? info.initialSelStart : -1;
        clearAutocorrectTransient(true);
        adaptiveLabels.onFieldChange(!canOffer(info) || ownDemo(info));
        adaptiveSwipeLabels.onFieldChange(!canAdaptSwipe(info));
        if (!restarting) {
            autocorrect.clearSuppressions();
            autocorrect.state(true).resetAll();
            autocorrect.state(false).resetAll();
        }
        edited(); detach();
    }
    @Override public void onStartInputView(EditorInfo info, boolean restarting) {
        closeClipboard();
        cancelHeldKeys();
        super.onStartInputView(info, restarting);
        inputViewActive=true;
        configureClipboard(info);
        clipboardStore.refresh();
        swipeEnabled=SwipePrefs.enabled(this);
        syncAutocorrectPrefs();
        symbolPage=1;
        int type = info.inputType & InputType.TYPE_MASK_CLASS;
        symbols = type == InputType.TYPE_CLASS_NUMBER || type == InputType.TYPE_CLASS_PHONE || type == InputType.TYPE_CLASS_DATETIME;
        adaptiveLabels.setProtectedField(!canOffer(info) || ownDemo(info));
        adaptiveSwipeLabels.setProtectedField(!canAdaptSwipe(info));
        if(canOffer(info)) {
            if (autocorrectEnabled || swipeEnabled || personalize || nextWordsEnabled) warmTypingModel(russian);
            warmLexicon(russian);
            warmNextWords();
            if (adaptiveTouchEnabled) adaptiveModel.startSession();
            if (canAdaptSwipe(info)) adaptiveSwipeModel.startSession();
        }
        applyTheme();
        updateCaps(); drawKeys(); renderStatus();
    }
    @Override public void onUpdateSelection(int oldStart, int oldEnd, int newStart, int newEnd,
                                            int candidatesStart, int candidatesEnd) {
        super.onUpdateSelection(oldStart, oldEnd, newStart, newEnd, candidatesStart, candidatesEnd);
        // A temporary highlight must not discard the user's corrections or undo on cancellation.
        if (deletion != null && deletion.isPreview(newStart, newEnd) && heldEditorStillActive()) return;
        cursor = newStart == newEnd ? newStart : -1;
        learning.selection(cursor);
        if (adaptiveTouchEnabled || adaptiveSwipeEnabled) updateAdaptiveSelection(oldStart,oldEnd,newStart,newEnd);
        if(offer!=null && (cursor<0 || !stillCurrent(offer))) clearChoices();
        boolean isPreRetroEcho = liveRetroUndo != null && liveRetroUndo.preRetroEnd >= 0
            && cursor == liveRetroUndo.preRetroEnd;
        SwipeChoices candidates=currentChoices;
        if(candidates!=null && candidates.end>=0 && cursor!=candidates.end && cursor!=candidates.start && !isPreRetroEcho) {
            clearChoices();
        }
        if(undo!=null && cursor!=undo.insertion.end) clearChoices();
        if (!tapBuffer.isEmpty() && !tapBuffer.matchesSelection(cursor)) {
            InputConnection ic = getCurrentInputConnection();
            boolean resynced = false;
            if (cursor >= 0 && ic != null && ic == tapBuffer.connection && !hasWordCharAfterCursor(ic)
                    && tapBuffer.expectedEnd >= 0 && Math.abs(cursor - tapBuffer.expectedEnd) <= 2) {
                CharSequence b = ic.getTextBeforeCursor(tapBuffer.length() + 2, 0);
                String bs = b == null ? "" : b.toString();
                int ws = bs.length() - tapBuffer.length();
                if (bs.endsWith(tapBuffer.raw.toString()) && !isAttachedLeft(bs, ws)) {
                    tapBuffer.expectedEnd = cursor;
                    tapBuffer.pendingEnds.clear();
                    resynced = true;
                }
            }
            if (!resynced) {
                tapBuffer.clear();
                if (tapSuggestions != null) clearChoices();
            }
        }
        if (lastAutocorrect != null && (cursor < 0 || (lastAutocorrect.expectedEnd >= 0 && cursor != lastAutocorrect.expectedEnd))) {
            clearChoices();
        }
        if (liveRetroUndo != null && (cursor < 0 || (liveRetroUndo.expectedEnd >= 0
                && cursor != liveRetroUndo.expectedEnd && !isPreRetroEcho))) {
            clearChoices();
        }
        if (prevFinished != null) {
            boolean jumped = newStart != newEnd
                || (prevFinishedEndPos >= 0 && newStart < prevFinishedEndPos)
                || (tapBuffer.isEmpty() && prevFinishedEndPos >= 0 && newStart != prevFinishedEndPos)
                || (prevFinishedEndPos < 0 && oldStart >= 0 && newStart >= 0 && Math.abs(newStart - oldStart) > 2);
            if (jumped) {
                prevFinished = null;
                prevTapWord = null;
                autocorrect.state(russian).bumpSelectionEpoch();
            }
        }
        if (lastSpaceTarget != null && expectedSpaceCursor >= 0 && cursor != expectedSpaceCursor) clearSpace();
        if (autoSpaceTarget != null && expectedAutoSpaceCursor >= 0 && cursor != expectedAutoSpaceCursor) clearAutoSpace();
        if (oldStart >= 0 && oldEnd >= 0 && (oldStart != newStart || oldEnd != newEnd)) {
            if (pendingSwipe != 0) { ++editGeneration; pendingSwipe = 0; }
        }
        requestStripRefresh();
    }
    @Override public void onFinishInputView(boolean finishingInput) {
        clearAutocorrectTransient(true);
        flushAdaptiveStore();
        wordStore.flush();
        stopStrip(); cancelHeldKeys(); edited(); detach(); super.onFinishInputView(finishingInput);
    }
    @Override public void onFinishInput() {
        clearAutocorrectTransient(true);
        flushAdaptiveStore();
        wordStore.flush();
        stopStrip(); cancelHeldKeys(); edited(); detach(); super.onFinishInput();
        if (!destroyed) configureClipboard(null);
    }
    @Override public void onWindowHidden() {
        clearAutocorrectTransient(true);
        flushAdaptiveStore();
        wordStore.flush();
        stopStrip(); cancelHeldKeys(); edited(); detach(); super.onWindowHidden();
    }
    @Override public void onDestroy() {
        destroyed = true;
        wordStore.onChange = null;
        WordProfile ru = wordStore.profile(true);
        if (ru != null) ru.detachRussian(russianFeatures);
        clipboard.stop();
        clearAutocorrectTransient(true);
        flushAdaptiveStore();
        wordStore.flush();
        stopStrip();
        cancelHeldKeys();
        SwipePrefs.prefs(this).unregisterOnSharedPreferenceChangeListener(swipePrefListener);
        PersonalDictionary.removeListener(dictionaryListener);
        edited(); discard(); pendingDictation = null; swipeWorker.shutdownNow(); nextWorker.shutdownNow();
        if (idleRelease != null) idleRelease.cancel(false);
        worker.execute(this::releaseEngine);
        worker.shutdown(); super.onDestroy();
    }

    private void toggleMic() { if (active != null) stopDictation(); else startDictation(); }
    private void micAct(MicGesture.Act act) {
        if (act == MicGesture.Act.START) startDictation();
        else if (act == MicGesture.Act.STOP) stopDictation();
        else if (act == MicGesture.Act.DISCARD && active != null && !decoding) discard();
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
