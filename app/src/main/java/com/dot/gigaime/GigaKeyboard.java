package com.dot.gigaime;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.inputmethodservice.InputMethodService;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.icu.text.BreakIterator;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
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
    private static final int BG = Color.rgb(231,235,247), INK = Color.rgb(24,34,60);
    private static final int WHITE = Color.WHITE, ACCENT = Color.rgb(54,76,180);
    private static final int SECONDARY = Color.rgb(207,216,240);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> idleRelease;
    private LinearLayout root,candidateBar;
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
    private Session active;
    private GigaEngine engine; // worker-thread only

    private final SharedPreferences.OnSharedPreferenceChangeListener swipePrefListener = (prefs, key) -> {
        if (destroyed) return;
        swipeEnabled=SwipePrefs.enabled(this);
        if(!swipeEnabled && pendingSwipe!=0) { ++editGeneration; pendingSwipe=0; }
        renderStatus();
        if(letters!=null) letters.requestLayout();
    };
    private final PersonalDictionary.Listener dictionaryListener = () -> {
        if (destroyed) return;
        if (pendingSwipe!=0) { ++editGeneration; pendingSwipe=0; }
        warmSwipePersonal();
        if (offer!=null) renderOffer();
        else if (currentChoices!=null) clearChoices();
    };

    @Override public void onCreate() {
        super.onCreate();
        SwipeStatus.debug=(getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0;
        SwipePrefs.prefs(this).registerOnSharedPreferenceChangeListener(swipePrefListener);
        PersonalDictionary.warm(this);
        PersonalDictionary.addListener(dictionaryListener);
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
                            int height, int background, int color, int sp, Runnable action) {
        return key(new TextView(this), row, title, description, weight, height, background, color, sp, action);
    }
    private <T extends View> T key(T b, LinearLayout row, String title, String description,
            float weight, int height, int background, int color, int sp, Runnable action) {
        if(b instanceof TextView) {
            TextView tv=(TextView)b;
            tv.setText(title); tv.setTextColor(color); tv.setTextSize(sp);
            tv.setGravity(Gravity.CENTER); tv.setSingleLine();
        }
        b.setClickable(true); b.setFocusable(true);
        if (description != null) b.setContentDescription(description);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(background); shape.setCornerRadius(dp(8));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x273C52CA), shape, null));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(height), weight);
        lp.setMargins(dp(2), dp(2), dp(2), dp(2));
        row.addView(b, lp); b.setOnClickListener(v -> action.run());
        return b;
    }

    @Override public View onCreateInputView() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(3), dp(4), dp(3), dp(4));
        root.setBackgroundColor(BG);
        FrameLayout strip=new FrameLayout(this);
        GradientDrawable tint=new GradientDrawable();
        tint.setColor(0xFFE0E6F6); tint.setCornerRadius(dp(8)); strip.setBackground(tint);
        root.addView(strip,new LinearLayout.LayoutParams(-1,dp(CHIP_HEIGHT+4)));
        candidateBar=row();
        strip.addView(candidateBar,new FrameLayout.LayoutParams(-1,-1));
        indicator=new VoiceIndicator(this);
        strip.addView(indicator,new FrameLayout.LayoutParams(-1,-1));
        swipeEnabled = SwipePrefs.enabled(this);
        letters = new SwipeBoard(this, new SwipeBoard.Listener() {
            @Override public void onSwipe(List<SwipeDecoder.Point> trace, Map<Character,SwipeDecoder.Point> centers) {
                commitSwipe(trace, centers);
            }
            @Override public void onKeyboardLayout(Map<Character,SwipeDecoder.Point> centers) { warmSwipe(centers); }
        }, new HeldKeys.Action() {
            @Override public boolean startHold() {
                heldConnection=getCurrentInputConnection(); heldEditor=getCurrentInputEditorInfo();
                return validHold();
            }
            @Override public boolean validHold() { return heldEditorStillActive(); }
            @Override public boolean repeatDelete() { return deleteOne(); }
            @Override public void showQuickSymbols() { openQuickSymbols(); }
            @Override public void hideQuickSymbols(String choice) { closeQuickSymbols(choice); }
            @Override public void endHold() { heldConnection=null; heldEditor=null; }
        });
        root.addView(letters);
        drawKeys(); renderStatus();
        return root;
    }

    private void drawKeys() {
        if (letters == null) return;
        letters.resetLetters(); letters.removeAllViews();
        if (symbols) {
            String[] rows=SymbolPages.rows(symbolPage);
            charRow(rows[0]); charRow(rows[1]);
            LinearLayout r=row(); letters.addView(r);
            button(r, symbolPage==1 ? "=\\<" : "123", symbolPage==1 ? "Дополнительные символы" : "Назад к цифрам",
                1.45f,43,SECONDARY,INK,14,() -> { edited(); symbolPage=symbolPage==1 ? 2 : 1; drawKeys(); });
            addChars(r,rows[2],1);
            letters.holdDelete(button(r,"⌫","Удалить",1.4f,43,SECONDARY,INK,18,this::backspace));
        } else {
            charRow(russian ? "йцукенгшщзхъ" : "qwertyuiop");
            charRow(russian ? "фывапролджэ" : "asdfghjkl");
            LinearLayout r = row(); letters.addView(r);
            button(r, shiftLatch.locked() ? "⇪" : shift ? "⬆" : "⇧",
                shiftLatch.locked() ? "Caps Lock включён. Дважды нажмите для выключения" : "Shift. Дважды нажмите для Caps Lock",
                1.3f, 43, shift ? ACCENT : SECONDARY, shift ? WHITE : INK, 18, this::tapShift);
            addChars(r, russian ? "ячсмитьбю" : "zxcvbnm", 1);
            letters.holdDelete(button(r, "⌫", "Удалить", 1.3f, 43, SECONDARY, INK, 18, this::backspace));
        }
        LinearLayout bottom = row(); letters.addView(bottom);
        TextView switchPage=button(bottom, symbols ? "АБВ" : "123", "Буквы или цифры и символы", 1.2f, 43, SECONDARY, INK, 15,
            () -> { edited(); symbols = !symbols; symbolPage = 1; drawKeys(); });
        if(!symbols) letters.holdSymbols(switchPage);
        TextView language = button(bottom, russian ? "RU" : "EN", "Переключить русский и английский", 1, 43, SECONDARY, INK, 15,
            () -> { edited(); russian = !russian; symbols = false; symbolPage = 1;
                if(canOffer(getCurrentInputEditorInfo())) warmLexicon(russian);
                updateCaps(); drawKeys(); });
        language.setOnLongClickListener(v -> {
            getSystemService(InputMethodManager.class).showInputMethodPicker(); return true;
        });
        TextView comma=button(bottom, ",", null, .8f, 43, WHITE, INK, 19, () -> insert(","));
        if(quickSymbols) letters.quickSymbol(comma,",");
        button(bottom, "", "Пробел", 3.3f, 43, WHITE, INK, 14, this::space);
        mic = key(new MicKey(this), bottom, "", "Начать диктовку", 1.08f, 43, WHITE, INK, 14, this::toggleMic);
        mic.setOnLongClickListener(v -> {
            if (active == null) return false;
            discard(); return true;
        });
        TextView period=button(bottom, ".", null, .8f, 43, WHITE, INK, 19, () -> insert("."));
        if(quickSymbols) letters.quickSymbol(period,".");
        button(bottom, "↵", "Ввод", 1.15f, 43, SECONDARY, INK, 19, this::enter);
        renderStatus();
    }

    private void charRow(String chars) {
        LinearLayout r = row(); letters.addView(r); addChars(r, chars, 1);
    }
    private void addChars(LinearLayout r, String chars, float weight) {
        for (int i=0; i<chars.length(); i++) {
            String lower = String.valueOf(chars.charAt(i));
            String key = shift && !symbols ? lower.toUpperCase(Locale.ROOT) : lower;
            boolean hasYo = !symbols && russian && lower.equals("е");
            TextView v = button(r, key, hasYo ? key + ", удерживать для " + (shift ? "Ё" : "ё") : null,
                weight, 43, WHITE, INK, 20, () -> insert(key));
            if (!symbols) letters.addLetter(lower.charAt(0), v);
            else {
                if(quickSymbols) letters.quickSymbol(v,key);
                String alternatives = SymbolPages.alternatives(lower.charAt(0));
                if (!alternatives.isEmpty()) v.setOnLongClickListener(anchor -> {
                    PopupMenu menu = new PopupMenu(this,anchor);
                    for(int j=0;j<alternatives.length();j++) menu.getMenu().add(alternatives.substring(j,j+1));
                    menu.setOnMenuItemClickListener(item -> { insert(item.getTitle().toString()); return true; });
                    menu.show(); return true;
                });
            }
            if (hasYo) {
                String yo = shift ? "Ё" : "ё";
                v.setOnLongClickListener(ignored -> { letters.cancelTrace(); insert(yo); return true; });
            }
        }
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
        if (active != null) discard();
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
        if (active != null) discard();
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
    private void swipeHint(String text) {
        long now=SystemClock.uptimeMillis();
        if(now-lastSwipeHint<2800) return;
        lastSwipeHint=now;
        Toast.makeText(this,text,Toast.LENGTH_SHORT).show();
    }
    private void commitSwipe(List<SwipeDecoder.Point> trace, Map<Character, SwipeDecoder.Point> centers) {
        if (active != null) discard();
        final InputConnection target = getCurrentInputConnection();
        final EditorInfo editor = getCurrentInputEditorInfo();
        if (destroyed || symbols || !swipeEnabled) return;
        if (target == null || !canTypeSmart(editor)) {
            SwipeStatus.set("Жест получен, но это поле не принимает свайп.");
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
        SwipeStatus.set(lang + ": жест получен (" + samples + " точек), ищу слово…");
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
        if(pendingSwipe==ticket) pendingSwipe=0;
        if(destroyed || ticket!=editGeneration || target!=getCurrentInputConnection()
            || editor!=getCurrentInputEditorInfo() || !isInputViewShown()) {
            SwipeStatus.trace("commit cancelled: destroyed="+destroyed+" generation="+(ticket==editGeneration)+
                " sameConnection="+(target==getCurrentInputConnection())+" sameEditor="+(editor==getCurrentInputEditorInfo())+
                " visible="+isInputViewShown());
            if(pendingSwipe==0) SwipeStatus.set("Жест отменён: активное поле или позиция ввода изменились.");
            return;
        }
        String detail=language + " · " + samples + " точек. ";
        if(candidates.length==0) {
            SwipeStatus.set(detail + (error ? "Не удалось загрузить встроенный словарь." : "Жест получен, подходящего слова нет."));
            swipeHint(error ? "Не удалось открыть словарь свайпа" :
                "Слово не распознано. Веди от буквы к букве без отрыва.");
            return;
        }
        String[] words=candidates.clone();
        for(int i=0;i<words.length;i++) {
            String w=words[i];
            words[i]=allCaps ? w.toUpperCase(Locale.ROOT) :
                capital ? w.substring(0,1).toUpperCase(Locale.ROOT)+w.substring(1) : w;
        }
        String word=words[0];
        CharSequence before=cursor<0 ? "" : nonNull(target.getTextBeforeCursor(1,0));
        String prefix=before.length()!=0 && Character.isLetterOrDigit(before.charAt(0)) ? " " : "";
        int pos=cursor<0 ? -1 : cursor+prefix.length()+word.length()+1;
        if(target.commitText(prefix+word+" ",1)) {
            autoSpaceTarget=target; expectedAutoSpaceCursor=pos; shiftLatch.typed();
            SwipeStatus.set(detail + "Слово вставлено.");
            refreshCaps();
            showChoices(new SwipeChoices(target,editor,words,pos<0 ? -1 : pos-word.length()-1,pos));
        } else {
            SwipeStatus.set(detail + "Слово найдено, но приложение не приняло вставку.");
            swipeHint("Это поле не приняло слово");
        }
    }
    private void clearChoices() {
        currentChoices=null; offer=null;
        if(candidateBar!=null && candidateBar.getChildCount()!=0) candidateBar.removeAllViews();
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
        candidateBar.removeAllViews();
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
    private void chip(String title,String desc,boolean main,Runnable action) {
        TextView option=button(candidateBar,title,desc,1,CHIP_HEIGHT, main?SECONDARY:WHITE,INK,14,action);
        option.setEllipsize(TextUtils.TruncateAt.END);
        option.setPadding(dp(5),0,dp(5),0);
        if(main) option.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
    }
    private void showChoices(SwipeChoices choices) {
        clearChoices();
        if(candidateBar==null || symbols) return;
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
        if(active!=null) discard();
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
        if (active != null) discard();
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
    private void enter() {
        if (active != null) discard();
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
        mic.setEnabled(allowed); // Long-hold can cancel recognition too.
        mic.setAlpha(1f);
        mic.setState(state);
        mic.setContentDescription(!allowed ? "Диктовка недоступна в этом поле" :
            decoding ? "Распознавание, удерживать для отмены" :
            active != null ? "Вставить диктовку, удерживать для отмены" : "Начать диктовку");
        indicator.show(state);
        candidateBar.setVisibility(state==0?View.VISIBLE:View.INVISIBLE);
        if (letters != null) letters.setSwipeEnabled(swipeEnabled && canTypeSmart(getCurrentInputEditorInfo()) && !symbols);
    }

    @Override public void onStartInput(EditorInfo info, boolean restarting) {
        cancelHeldKeys();
        super.onStartInput(info, restarting);
        cursor = info.initialSelStart == info.initialSelEnd ? info.initialSelStart : -1;
        edited(); discard();
    }
    @Override public void onStartInputView(EditorInfo info, boolean restarting) {
        cancelHeldKeys();
        super.onStartInputView(info, restarting);
        swipeEnabled=SwipePrefs.enabled(this);
        symbolPage=1;
        int type = info.inputType & InputType.TYPE_MASK_CLASS;
        symbols = type == InputType.TYPE_CLASS_NUMBER || type == InputType.TYPE_CLASS_PHONE || type == InputType.TYPE_CLASS_DATETIME;
        if(canOffer(info)) warmLexicon(russian);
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
        if (lastSpaceTarget != null && expectedSpaceCursor >= 0 && cursor != expectedSpaceCursor) clearSpace();
        if (autoSpaceTarget != null && expectedAutoSpaceCursor >= 0 && cursor != expectedAutoSpaceCursor) clearAutoSpace();
        if (oldStart >= 0 && oldEnd >= 0 && (oldStart != newStart || oldEnd != newEnd)) {
            if (pendingSwipe != 0) { ++editGeneration; pendingSwipe = 0; }
            if (active != null) discard();
        }
    }
    @Override public void onFinishInputView(boolean finishingInput) { cancelHeldKeys(); edited(); discard(); super.onFinishInputView(finishingInput); }
    @Override public void onFinishInput() { cancelHeldKeys(); edited(); discard(); super.onFinishInput(); }
    @Override public void onWindowHidden() { cancelHeldKeys(); edited(); discard(); super.onWindowHidden(); }
    @Override public void onDestroy() {
        destroyed = true;
        cancelHeldKeys();
        SwipePrefs.prefs(this).unregisterOnSharedPreferenceChangeListener(swipePrefListener);
        PersonalDictionary.removeListener(dictionaryListener);
        edited(); discard(); swipeWorker.shutdownNow();
        if (idleRelease != null) idleRelease.cancel(false);
        worker.execute(this::releaseEngine);
        worker.shutdown(); super.onDestroy();
    }

    private void toggleMic() {
        edited();
        if (active != null) {
            if (!decoding) {
                active.stop = true; decoding = true; message = "Распознавание на устройстве…"; renderStatus();
            }
            return;
        }
        EditorInfo e = getCurrentInputEditorInfo();
        InputConnection c = getCurrentInputConnection();
        if(c==null || !canDictate(e)) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
            || !ModelStore.ready(this)) {
            startActivity(new Intent(this, SetupActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        Session session = new Session(c,e);
        active = session; message = "Слушаю… до " + ModelSpec.MAX_SECONDS + " секунд"; renderStatus();
        if (idleRelease != null) idleRelease.cancel(false);
        worker.execute(() -> capture(session));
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
            long nextLevel = 0;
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
        if (peak < 160) { Arrays.fill(pcm, 0); finish(s, null, "Не слышно речи. Проверьте микрофон."); return; }
        ui.post(() -> {
            if (active == s) { decoding = true; message = "Распознавание на устройстве…"; renderStatus(); }
        });
        float[] samples = Arrays.copyOf(pcm, n);
        Arrays.fill(pcm, 0);
        try {
            if (engine == null) engine = new GigaEngine(ModelStore.dir(this));
            if (s.cancelled) { finish(s, null, ""); return; }
            String result = engine.decode(samples);
            finish(s, result, result.isEmpty() ? "Речь не распознана." : "");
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
            if (transcript != null && !transcript.isEmpty() && current != null && current == session.target
                && currentInfo == session.editor && isInputViewShown() && canDictate(currentInfo)) {
                CharSequence selected = current.getSelectedText(0);
                CharSequence before = current.getTextBeforeCursor(1, 0);
                String prefix = (selected == null || selected.length() == 0) && before != null && before.length() > 0
                    && Character.isLetterOrDigit(before.charAt(before.length()-1))
                    && Character.isLetterOrDigit(transcript.charAt(0)) ? " " : "";
                if (!current.commitText(prefix + transcript, 1)) message = "Приложение не приняло текст.";
            }
            if (!message.isEmpty()) Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
            updateCaps(); drawKeys(); renderStatus();
        });
    }
}
