package com.dot.gigafixture;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.graphics.Rect;
import android.text.InputFilter;
import android.content.Intent;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.net.Uri;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

public final class ImeFlowTest extends Instrumentation {
    private static final String PASTE = "Вставить из буфера", NEXT_WORD = "Следующее слово: ";
    private static final String[] CLIP_SETTINGS = {"История буфера обмена", "Clipboard history"};
    private static final String[] CLIP_OPEN = {"Буфер обмена", "Clipboard"};
    private static final String[] KEY_VIBRATION = {"Виброотклик при нажатии клавиш", "Vibrate on keypress"};
    private static final String[] SYSTEM_VIBRATION = {"Системный", "System"};
    private static final String[] MANUAL_VIBRATION = {"Ручной", "Manual"};
    private static final String[] MECHANICAL_VIBRATION = {"Механические клавиши", "Mechanical keys"};
    private static final String[] VIBRATION_DURATION = {"Длительность вибрации", "Vibration duration"};
    private static final String MIC_IDLE = "Начать диктовку. Удерживайте, чтобы говорить, пока держите";
    private boolean clipboardSuite, micKey, deleteSlide;
    private UiAutomation ui;
    private FixtureActivity app;
    private boolean holds, symbols, choices, comma, suggestions, autocorrect, learning;
    private boolean overlap, spaceLanguage, filters, dictationEdits, personalization, keyPress, keyVibration;
    private boolean nextWordsOff, completions, profanity, swipeOnly, phrases, keyPreview, keyGaps;
    private String acMode;
    private EditText field;
    @Override public void onCreate(Bundle args) {
        super.onCreate(args); holds=args!=null && "holds".equals(args.getString("suite"));
        deleteSlide=args!=null && "delete-slide".equals(args.getString("suite"));
        symbols=args!=null && "symbols".equals(args.getString("suite"));
        choices=args!=null && "choices".equals(args.getString("suite"));
        comma=args!=null && "comma".equals(args.getString("suite"));
        suggestions=args!=null && "suggestions".equals(args.getString("suite"));
        clipboardSuite=args!=null && "clipboard".equals(args.getString("suite"));
        autocorrect=args!=null && "autocorrect".equals(args.getString("suite"));
        learning=args!=null && "learning".equals(args.getString("suite"));
        phrases=args!=null && "phrases".equals(args.getString("suite"));
        swipeOnly=args!=null && "swipe-only".equals(args.getString("suite"));
        completions=args!=null && "completions".equals(args.getString("suite"));
        profanity=args!=null && "profanity".equals(args.getString("suite"));
        personalization=args!=null && "personalization".equals(args.getString("suite"));
        overlap=args!=null && "overlap".equals(args.getString("suite"));
        keyGaps=args!=null && "key-gaps".equals(args.getString("suite"));
        spaceLanguage=args!=null && "space-language".equals(args.getString("suite"));
        keyPress=args!=null && "key-press".equals(args.getString("suite"));
        keyPreview=args!=null && "key-preview".equals(args.getString("suite"));
        keyVibration=args!=null && "key-vibration".equals(args.getString("suite"));
        micKey=args!=null && "mic-key".equals(args.getString("suite"));
        filters=args!=null && "filters".equals(args.getString("suite"));
        dictationEdits=args!=null && "dictation-edits".equals(args.getString("suite"));
        acMode=args!=null && args.getString("mode")!=null ? args.getString("mode") : "on";
        nextWordsOff=args!=null && "off".equals(args.getString("nextWords")); start();
    }

    @Override public void onStart() {
        Bundle out=new Bundle();
        try {
            ui=getUiAutomation();
            AccessibilityServiceInfo settings=ui.getServiceInfo();
            settings.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
            ui.setServiceInfo(settings);
            Intent intent=new Intent(getTargetContext(),FixtureActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            app=(FixtureActivity)startActivitySync(intent);
            if(dictationEdits) {
                Throwable[] failure={null};
                runOnMainSync(()->{
                    try { com.dot.gigaime.EditorEditTest.run(app.normal); }
                    catch(Throwable ex) { failure[0]=ex; }
                });
                if(failure[0]!=null) throw new AssertionError(failure[0]);
                out.putString("stream","\nPASS: dictation ranges, both selection directions, moved cursor and truncated input.\n");
                finish(-1,out); return;
            }
            if(micKey) {
                testMicKey();
                out.putString("stream","\nPASS: microphone position, regular/bright/soft colors, saved intensity, RU/EN, both symbol pages, space and protected fields.\n");
                finish(-1,out); return;
            }
            if(keyVibration) {
                testKeyVibration();
                out.putString("stream","\nPASS: system, mechanical, manual and off, saved duration, single taps and holds on letters, space, 123 and comma.\n");
                finish(-1,out); return;
            }
            if(keyPreview) {
                testKeyPreview();
                out.putString("stream","\nPASS: key previews, tap, cancel, edge keys, RU/EN, symbols, protected fields and toggle.\n");
                finish(-1,out); return;
            }
            if(keyPress) {
                testKeyPress();
                out.putString("stream","\nPASS: independent keypress settings, saved durations, character popups and system delay.\n");
                finish(-1,out); return;
            }
            if(spaceLanguage) {
                testSpaceLanguage();
                out.putString("stream","\nPASS: space swipes, cursor hint before and during drag, cancellation, taps and settings switch.\n");
                finish(-1,out); return;
            }
            if(keyGaps) {
                testKeyGaps();
                out.putString("stream","\nPASS: horizontal and vertical gaps, RU/EN, overlapping taps, cancel, hold, space, delete and symbols.\n");
                finish(-1,out); return;
            }
            if(overlap || filters) {
                if(overlap) testOverlap();
                else testFilters();
                out.putString("stream",overlap
                    ? "\nPASS: overlapping taps, both release orders, auto caps, cancellation and space drag.\n"
                    : "\nPASS: filtered autocorrection, length limits, surrounding text and undo.\n");
                finish(-1,out); return;
            }
            if(symbols) {
                focus(app.privateText);
                testSymbolPages();
                out.putString("stream","\nPASS: ABC/АБВ on both symbol pages and return to EN/RU letters, corner hints, tap, hold, slide, cancel and accessibility selection.\n");
                finish(-1,out); return;
            }
            if(deleteSlide) {
                testDeleteSlide();
                out.putString("stream","\nPASS: eight-word delete selection, reverse drag, release, cancellation, stale cursor/text, symbols and emoji.\n");
                finish(-1,out); return;
            }
            if(holds) {
                resetAndFocus(app.normal);
                testHolds();
                testDeleteSwipe();
                testDeleteSwipeSetting();
                out.putString("stream","\nPASS: tap, repeat and swipe delete, swipe switch on/off, cancellation, selections, protected fields, 123 hold-and-slide, letter-hold popup (ё, @).\n");
                finish(-1,out);
                return;
            }
            if(choices) {
                resetAndFocus(app.normal);
                testIdleLamp();
                focus(app.privateText);
                testChoices();
                out.putString("stream","\nPASS: idle LED, three ranked slots, Russian ambiguous and exact swipes, alternative replaces only the last word.\n");
                finish(-1,out); return;
            }
            if(comma) {
                testComma();
                out.putString("stream","\nPASS: comma spacing, existing spaces, swipe punctuation and password fields.\n");
                finish(-1,out); return;
            }
            if(clipboardSuite) {
                testClipboardPanel();
                out.putString("stream","\nPASS: clipboard opt-in, web links, address bars, privacy, selection, multiple paste, pins and deletion.\n");
                finish(-1,out); return;
            }
            if(suggestions) {
                testSuggestions();
                out.putString("stream",nextWordsOff
                    ? "\nPASS: next words disabled; swipe and clipboard still work.\n"
                    : "\nPASS: RU/EN next words, Russian fallback, English texting continuation and capital I, live clipboard filtering and explicit selection paste, private editors and stale cursor/editor isolation.\n");
                finish(-1,out); return;
            }
            if(profanity) {
                testProfanity(acMode);
                out.putString("stream","\nPASS: RU/EN profanity filter ("+acMode+").\n");
                finish(-1,out); return;
            }
            if(completions) {
                testCompletions(acMode);
                out.putString("stream","\nPASS: completions ("+acMode+").\n");
                finish(-1,out); return;
            }
            if(personalization) {
                testPersonalization();
                out.putString("stream","\nPASS: word personalization opt-in, private fields, learned continuation, pause, two undos across editors and reset.\n");
                finish(-1,out); return;
            }
            if (phrases) {
                testLearnedPhrases(acMode);
                out.putString("stream","\nPASS: personal completions and three phrase endings ("+acMode+").\n");
                finish(-1,out); return;
            }
            if (swipeOnly) {
                out.putString("stream",testSwipeOnlyLearning());
                finish(-1,out); return;
            }
            if(learning) {
                out.putString("stream",testLearning());
                finish(-1,out); return;
            }
            if(autocorrect) {
                testAutocorrect(acMode);
                out.putString("stream","\nPASS: Android 15 live autocorrect ("+acMode+") verified.\n");
                finish(-1,out); return;
            }
            // Wait for the keyboard to settle before sampling the first gesture's coordinates.
            resetAndFocus(app.privateText);
            if(findNode("RU","EN").getText().toString().equals("EN")) tap("EN");
            for(String ru:new String[]{"да","привет"}) {
                glide(ru); expect(ru+" "); clear();
            }
            glide("чтото"); expect("что-то ");
            glide("почемуто"); expect("что-то почему-то ");
            tap(","); expect("что-то почему-то, ");
            clear();
            tap("RU");
            for(String en:new String[]{"go","hello"}) {
                glide(en); expect(en+" "); clear();
            }
            tap("EN");
            resetAndFocus(app.normal);
            glide("чтото"); expect("Что-то ");
            glide("почемуто"); expect("Что-то почему-то ");
            android.util.Log.i("GigaImeTest","PASS RU/EN swipe and insertion");
            out.putString("stream","\nPASS: 8 RU/EN swipes, including что-то почему-то in normal and private editors, capitals and punctuation.\n");
            finish(-1,out);
        } catch(Throwable error) {
            out.putString("stream","\nFAIL: "+error+"\nWindows: "+windows()+"\n"+android.util.Log.getStackTraceString(error));
            finish(0,out);
        }
    }
    private void focus(EditText editor) {
        field=editor;
        runOnMainSync(editor::requestFocus);
        InputMethodManager keyboard=app.getSystemService(InputMethodManager.class);
        long cutoff=SystemClock.uptimeMillis()+3000;
        boolean[] served={false};
        do {
            runOnMainSync(() -> {
                served[0]=editor.hasWindowFocus() && keyboard.isActive(editor);
                if(served[0]) keyboard.showSoftInput(editor,InputMethodManager.SHOW_IMPLICIT);
            });
            if(served[0]) return;
            SystemClock.sleep(40);
        } while(SystemClock.uptimeMillis()<cutoff);
        throw new AssertionError("The focused editor did not connect to the keyboard");
    }
    private void setText(String text) {
        runOnMainSync(() -> { field.getText().replace(0,field.length(),text); field.setSelection(text.length()); });
        SystemClock.sleep(450);
    }
    private void clear() { setText(""); }
    private String readText(EditText editor) {
        final String[] actual={""};
        runOnMainSync(() -> actual[0]=editor.getText().toString());
        return actual[0];
    }
    private void pointers(long down, int action, Rect[] keys, int... ids) {
        MotionEvent.PointerProperties[] props=new MotionEvent.PointerProperties[ids.length];
        MotionEvent.PointerCoords[] coords=new MotionEvent.PointerCoords[ids.length];
        for(int i=0;i<ids.length;i++) {
            props[i]=new MotionEvent.PointerProperties();
            props[i].id=ids[i]; props[i].toolType=MotionEvent.TOOL_TYPE_FINGER;
            coords[i]=new MotionEvent.PointerCoords();
            coords[i].x=keys[ids[i]].exactCenterX(); coords[i].y=keys[ids[i]].exactCenterY();
            coords[i].pressure=1; coords[i].size=.08f;
        }
        MotionEvent event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,ids.length,
            props,coords,0,0,1,1,0,0,InputDevice.SOURCE_TOUCHSCREEN,0);
        try { if(!ui.injectInputEvent(event,true)) throw new AssertionError("Touch rejected"); }
        finally { event.recycle(); }
    }

    private void overlap(Rect first, Rect second, int firstUp) {
        long down=SystemClock.uptimeMillis();
        Rect[] keys={first,second};
        pointers(down,MotionEvent.ACTION_DOWN,keys,0);
        SystemClock.sleep(42);
        pointers(down,MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),keys,0,1);
        SystemClock.sleep(25);
        if(firstUp<0) {
            pointers(down,MotionEvent.ACTION_CANCEL,keys,0,1);
            return;
        }
        pointers(down,MotionEvent.ACTION_POINTER_UP | (firstUp << MotionEvent.ACTION_POINTER_INDEX_SHIFT),keys,0,1);
        SystemClock.sleep(42);
        pointers(down,MotionEvent.ACTION_UP,keys,1-firstUp);
    }

    private static Rect point(int x, int y) { return new Rect(x,y,x,y); }

    private void testKeyGaps() {
        resetAndFocus(app.privateText);
        if ("EN".contentEquals(findNode("RU","EN").getText())) tap("EN");
        Rect e=findLetterKey("е"), n=findLetterKey("н"), p=findLetterKey("п");
        int dx=n.left-e.right, dy=p.top-e.bottom;
        if (dx<2 || dy<2) throw new AssertionError("Expected visible gaps between keys");
        Rect left=point(e.right+dx/4,e.centerY()), right=point(n.left-dx/4,n.centerY());
        gesture(new Rect[]{left},40);
        gesture(new Rect[]{right},40);
        expect("ен");
        clear();

        int x=(Math.max(e.left,p.left)+Math.min(e.right,p.right))/2;
        gesture(new Rect[]{point(x,e.bottom+dy/4)},40);
        gesture(new Rect[]{point(x,p.top-dy/4)},40);
        expect("еп");
        // Above the middle of п, between the bottom corners of е and н.
        gesture(new Rect[]{point((e.right+n.left)/2,(e.bottom+p.top)/2)},40);
        expect("епп");
        clear();
        gesture(new Rect[]{point((e.right+n.left)/2,e.centerY())},40);
        expect("е");
        overlap(left,right,1);
        expect("еен");
        long down=SystemClock.uptimeMillis();
        inject(down,MotionEvent.ACTION_DOWN,left.centerX(),left.centerY());
        inject(down,MotionEvent.ACTION_CANCEL,left.centerX(),left.centerY());
        expectQuiet("cancelled gap tap","еен");
        clear();
        gesture(new Rect[]{left},Math.max(1100,ViewConfiguration.getLongPressTimeout()+200));
        expect("ё");

        Rect space=find("Пробел"), delete=find("Удалить");
        gesture(new Rect[]{point(space.left-dx/4,space.centerY())},40);
        expect("ё ");
        gesture(new Rect[]{point(delete.left-dx/4,delete.centerY())},40);
        expect("ё");
        clear();
        Rect numbers=find("123");
        gesture(new Rect[]{point(numbers.right+dx/4,numbers.centerY())},40);
        find("АБВ");
        Rect one=find("1");
        gesture(new Rect[]{point(one.right+dx/4,one.centerY())},40);
        expect("1");
        tap("АБВ");
        tap("RU");
        Rect r=findLetterKey("r");
        gesture(new Rect[]{point(r.left-dx/4,r.centerY())},40);
        expect("1r");
        tap("EN");
    }

    private void testOverlap() {
        resetAndFocus(app.normal);
        if("EN".contentEquals(findNode("RU","EN").getText())) tap("EN");
        for(int firstUp:new int[]{0,1}) {
            resetAndFocus(app.normal);
            overlap(findLetterKey("м"),findLetterKey("а"),firstUp);
            expect("Ма");
            overlap(find("Пробел"),findLetterKey("д"),firstUp);
            expect("Ма д");
            overlap(findLetterKey("а"),find("Пробел"),firstUp);
            expect("Ма да ");
        }
        overlap(find("Пробел"), findLetterKey("а"), -1);
        expectQuiet("cancelled pair","Ма да ");
        dragSpace(-48,0,400,MotionEvent.ACTION_UP);
        expectQuiet("space drag","Ма да ");
        boolean[] moved={false};
        runOnMainSync(()->moved[0]=field.getSelectionStart()<field.length());
        if(!moved[0]) throw new AssertionError("Cursor did not move");
        resetAndFocus(app.privateText);
        tap("RU");
        overlap(findLetterKey("g"),findLetterKey("o"),0);
        overlap(find("Пробел"),findLetterKey("a"),1);
        expect("go a");
        tap("EN");
    }

    private void dragSpace(int dxDp, int dyDp, long holdMs, int endAction) {
        dragKey("Пробел",dxDp,dyDp,holdMs,endAction);
    }

    private void dragKey(String label,int dxDp,int dyDp,long holdMs,int endAction) {
        Rect key=find(label);
        float x=key.exactCenterX(), y=key.exactCenterY();
        float density=app.getResources().getDisplayMetrics().density;
        long down=SystemClock.uptimeMillis();
        inject(down,MotionEvent.ACTION_DOWN,x,y);
        SystemClock.sleep(holdMs);
        for(int i=1;i<=4;i++) {
            SystemClock.sleep(18);
            inject(down,MotionEvent.ACTION_MOVE,x+dxDp*density*i/4,y+dyDp*density*i/4);
        }
        inject(down,endAction,x+dxDp*density,y+dyDp*density);
    }

    private void testCursorHint(String seed) throws IOException {
        Rect key=find("Пробел");
        Rect letter=findLetterKey("м");
        float x=key.exactCenterX(), y=key.exactCenterY();
        float density=app.getResources().getDisplayMetrics().density;
        String[] hint={"Курсор","Cursor"};
        // A swipe begun before the hold threshold stays a swipe even if the finger pauses.
        long down=SystemClock.uptimeMillis();
        inject(down,MotionEvent.ACTION_DOWN,x,y);
        inject(down,MotionEvent.ACTION_MOVE,x+48*density,y);
        SystemClock.sleep(430);
        if(visibleImeNode(keyboardWindows(),hint)!=null) throw new AssertionError("Cursor hint during language swipe");
        inject(down,MotionEvent.ACTION_CANCEL,x+48*density,y);

        down=SystemClock.uptimeMillis();
        inject(down,MotionEvent.ACTION_DOWN,x,y);
        SystemClock.sleep(430);
        if(visibleImeNode(keyboardWindows(),hint)==null) throw new AssertionError("No cursor hint before movement");
        if(!letter.equals(findLetterKey("м"))) throw new AssertionError("Cursor hint moved letter keys");
        saveScreenshot("space-cursor.png");
        inject(down,MotionEvent.ACTION_MOVE,x-12*density,y);
        inject(down,MotionEvent.ACTION_MOVE,x-38*density,y);
        if(visibleImeNode(keyboardWindows(),hint)==null) throw new AssertionError("Hint lost while dragging");
        inject(down,MotionEvent.ACTION_UP,x-38*density,y);
        expectQuiet("cursor hint after release",seed,hint);

        down=SystemClock.uptimeMillis();
        inject(down,MotionEvent.ACTION_DOWN,x,y);
        SystemClock.sleep(350);
        inject(down,MotionEvent.ACTION_CANCEL,x,y);
        expectQuiet("cancelled cursor hold",seed,hint);
    }

    private void testSpaceLanguage() throws IOException {
        resetAndFocus(app.normal);
        if("EN".contentEquals(findNode("RU","EN").getText())) tap("EN");
        String seed="abcdefghi";
        setText(seed);
        testCursorHint(seed);
        runOnMainSync(()->field.setSelection(4));
        dragSpace(-48,0,0,MotionEvent.ACTION_UP);
        findLetterKey("q");
        int[] cursor={-1};
        runOnMainSync(()->cursor[0]=field.getSelectionStart());
        if(cursor[0]!=4) throw new AssertionError("Left swipe moved the cursor to "+cursor[0]);
        dragSpace(48,0,0,MotionEvent.ACTION_UP);
        findLetterKey("й");
        dragSpace(-48,0,0,MotionEvent.ACTION_CANCEL);
        find("RU");
        dragSpace(16,0,0,MotionEvent.ACTION_UP);
        find("RU");
        dragSpace(48,-56,0,MotionEvent.ACTION_UP);
        expectQuiet("space gestures",seed,"EN");
        runOnMainSync(()->cursor[0]=field.getSelectionStart());
        if(cursor[0]!=4) throw new AssertionError("Space swipe moved the cursor to "+cursor[0]);
        setText(seed);
        touchKey("Пробел"); expect(seed+" ");
        touchKey("Пробел"); expect(seed+". ");

        String[] labels={"Смена языка свайпом по пробелу","Swipe on the space bar to switch languages"};
        try {
            setSetupSwitch(false,labels);
            resetAndFocus(app.normal);
            setText(seed);
            dragSpace(-48,0,0,MotionEvent.ACTION_UP);
            expectQuiet("disabled space swipe",seed,"EN");
            runOnMainSync(()->cursor[0]=field.getSelectionStart());
            if(cursor[0]<0 || cursor[0]>=seed.length()) throw new AssertionError("Disabled switch should restore immediate cursor drag");
            tap("RU"); findLetterKey("q"); tap("EN");
        } finally {
            setSetupSwitch(true,labels);
        }
        resetAndFocus(app.normal);
        tap("123");
        dragSpace(48,0,0,MotionEvent.ACTION_UP);
        findLetterKey("q");
        expectQuiet("swipe from symbols","");
        tap("EN");
    }

    private void testFilters() {
        try {
            setSetupSwitch(true,"Автокоррекция","Autocorrect");
            resetAndFocus(app.normal);
            if("EN".contentEquals(findNode("RU","EN").getText())) tap("EN");
            SystemClock.sleep(1000);
            touchWord("мы"); touchKey("Пробел");
            for(int limit:new int[]{5,6}) {
                clear();
                runOnMainSync(()->field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)}));
                touchWord("чтото"); expect("чтото"); touchKey("Пробел");
                expectQuiet("length "+limit,limit==5 ? "чтото" : "чтото ","Отменить автокоррекцию: ");
            }
            clear();
            InputFilter noSpaces=(src,start,end,dest,lo,hi)->
                src.subSequence(start,end).toString().contains(" ") ? "" : null;
            runOnMainSync(()->field.setFilters(new InputFilter[]{noSpaces}));
            touchWord("чтото"); touchKey("Пробел");
            expectQuiet("space rejected","чтото","Отменить автокоррекцию: ");
            runOnMainSync(()->field.setFilters(new InputFilter[0]));
            setText("мы ");
            touchWord("чтото"); touchKey("Пробел"); expect("мы что-то ");
            setText("мы  тут");
            runOnMainSync(()->field.setSelection(3));
            SystemClock.sleep(200);
            touchWord("чтото"); touchKey(".");
            expect("мы что-то. тут");
            touchKey("Удалить");
            expect("мы чтото тут");
        } finally {
            if(field!=null) runOnMainSync(()->field.setFilters(new InputFilter[0]));
            setSetupSwitch(false,"Автокоррекция","Autocorrect");
        }
    }
    // Android 15 emulator only. Count each request, excluding the aggregated history.
    private List<String> keyboardVibrations() throws IOException {
        List<String> events=new ArrayList<>();
        try(BufferedReader lines=new BufferedReader(new InputStreamReader(
                new ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("dumpsys vibrator_manager"))))) {
            boolean recent=false;
            for(String line; (line=lines.readLine())!=null;) {
                if(line.contains("Recent vibrations:")) recent=true;
                if(line.contains("Aggregated vibration history:")) recent=false;
                if(recent && line.contains("com.dot.gigamin.preview (uid=")) events.add(line);
            }
        }
        return events;
    }

    private void selectVibration(String... mode) {
        AccessibilityNodeInfo button=setupControl(mode);
        if(!button.isSelected()) {
            if(!button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                throw new AssertionError("Could not select "+mode[0]);
            SystemClock.sleep(250);
            if(!setupControl(mode).isSelected()) throw new AssertionError("Not selected: "+mode[0]);
        }
    }

    private void testKeyVibration() throws IOException {
        String systemPress="performHapticFeedback(constant=3)";
        // Check the IME before opening SetupActivity on a new preview installation.
        if("fresh".equals(acMode)) checkKeyVibrations(systemPress);
        try {
            setSetupSwitch(true,KEY_VIBRATION);
            openSetup();
            selectVibration(MANUAL_VIBRATION);
            setDuration(37,1,VIBRATION_DURATION);
            selectVibration(SYSTEM_VIBRATION);
            for(AccessibilityWindowInfo w:keyboardWindows())
                if(walk(w.getRoot(),VIBRATION_DURATION)!=null)
                    throw new AssertionError("System mode still shows the manual slider");
            returnToFixture();
            checkKeyVibrations(systemPress);
            openSetup();
            selectVibration(MECHANICAL_VIBRATION);
            returnToFixture();
            checkKeyVibrations("usage: PHYSICAL_EMULATION");
            setSetupSwitch(false,KEY_VIBRATION);
            checkKeyVibrations(null);
            setSetupSwitch(true,KEY_VIBRATION);
            openSetup();
            if(!setupControl(MECHANICAL_VIBRATION).isSelected()) throw new AssertionError("Lost mechanical mode");
            selectVibration(MANUAL_VIBRATION);
            setupControl("37 мс","37 ms");
            returnToFixture();
            checkKeyVibrations("original: Step=37ms");
        } finally {
            setSetupSwitch(false,KEY_VIBRATION);
        }
    }

    private void expectVibration(List<String> before, String key, String expected) throws IOException {
        SystemClock.sleep(180);
        List<String> added=keyboardVibrations();
        added.removeAll(before);
        if(expected==null) {
            if(!added.isEmpty()) throw new AssertionError(key+": expected silence, got "+added);
        } else if(added.size()!=1 || !added.get(0).contains(expected) || !added.get(0).contains("finished")) {
            throw new AssertionError(key+": expected one "+expected+", got "+added);
        }
    }

    private void checkKeyVibrations(String press) throws IOException {
        resetAndFocus(app.privateText);
        if("EN".contentEquals(findNode("EN","RU").getText())) tap("EN");
        List<String> beforeTap=keyboardVibrations();
        touchKey("е");
        expectVibration(beforeTap,"tap",press);
        expect("е");
        for(String label:new String[]{"е","Пробел","123",","}) {
            Rect key=find(label);
            List<String> before=keyboardVibrations();
            long down=SystemClock.uptimeMillis();
            inject(down,MotionEvent.ACTION_DOWN,key.exactCenterX(),key.exactCenterY());
            SystemClock.sleep(650);
            // Cancel after the hold fires so the comma does not open settings.
            inject(down,MotionEvent.ACTION_CANCEL,key.exactCenterX(),key.exactCenterY());
            expectVibration(before,label,press!=null ? press : "performHapticFeedback(constant=0)");
        }
    }

    private void setDuration(int millis, int stepMs, String... labels) {
        AccessibilityNodeInfo slider=setupControl(labels);
        float progress=(float)millis/stepMs;
        // Android rejects ACTION_SET_PROGRESS when the saved value already matches.
        if(slider.getRangeInfo().getCurrent()!=progress) {
            Bundle args=new Bundle();
            args.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,progress);
            if(!slider.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(),args))
                throw new AssertionError("Could not move slider: "+labels[0]);
            SystemClock.sleep(200);
        }
        setupControl(millis+" мс",millis+" ms");
    }

    // Sample the row above the key, outside Android's normal press ripple.
    private void checkKeyPreview(Rect key, boolean visible, int endAction) {
        SystemClock.sleep(250);
        float x=key.exactCenterX(), y=key.exactCenterY();
        android.graphics.Bitmap idle=ui.takeScreenshot();
        long down=SystemClock.uptimeMillis();
        inject(down,MotionEvent.ACTION_DOWN,x,y);
        SystemClock.sleep(105);
        android.graphics.Bitmap pressed=ui.takeScreenshot();
        inject(down,endAction,x,y);
        SystemClock.sleep(180);
        android.graphics.Bitmap released=ui.takeScreenshot();
        try {
            int changed=0, remaining=0, total=0;
            for(int j=key.top-key.height()/2;j<key.top-key.height()/6;j+=3)
                for(int i=key.left+key.width()/5;i<key.right-key.width()/5;i+=3) {
                    if(idle.getPixel(i,j)!=pressed.getPixel(i,j)) changed++;
                    if(idle.getPixel(i,j)!=released.getPixel(i,j)) remaining++;
                    total++;
                }
            if((changed>total/2)!=visible || remaining>total/3)
                throw new AssertionError("Expected preview="+visible+", changed="+changed+", remaining="+remaining+" of "+total);
            if(visible) {
                // The raised letter replaces the one at the base. A second, dimmed glyph
                // would break the horizontal uniformity of the gradient here.
                for(int j=key.centerY()-key.height()/8;j<key.centerY()+key.height()/5;j+=2) {
                    int min=255,max=0;
                    for(int i=key.left+key.width()/5;i<key.right-key.width()/5;i+=2) {
                        int value=android.graphics.Color.green(pressed.getPixel(i,j));
                        min=Math.min(min,value);
                        max=Math.max(max,value);
                    }
                    if(max-min>25) throw new AssertionError("The original character is still visible under the raised key");
                }
            }
        } finally {
            idle.recycle(); pressed.recycle(); released.recycle();
        }
    }

    // Dedicated emulator with previews off and corner symbols enabled.
    private void testKeyPreview() {
        String[] setting={"Увеличение клавиш при нажатии","Key preview on press"};
        String[] symbols={"Символы на буквах (удержание)","Hold letters for symbols"};
        resetAndFocus(app.normal);
        if("EN".contentEquals(findNode("EN","RU").getText())) tap("EN");
        checkKeyPreview(findLetterKey("ъ"),false,MotionEvent.ACTION_CANCEL);
        try {
            // A screenshot on a slow emulator can take longer than the symbol hold delay.
            setSetupSwitch(false,symbols);
            setSetupSwitch(true,setting);
            resetAndFocus(app.normal);
            checkKeyPreview(findLetterKey("й"),true,MotionEvent.ACTION_CANCEL);
            expect("");
            touchWord("п");
            checkKeyPreview(findLetterKey("р"),true,MotionEvent.ACTION_UP);
            expect("Пр");
            tap("RU");
            checkKeyPreview(findLetterKey("g"),true,MotionEvent.ACTION_UP);
            expect("Прg");
            tap("123");
            checkKeyPreview(find("2"),true,MotionEvent.ACTION_CANCEL);
            tap("ABC");
            tap("EN");
            for(EditText editor:new EditText[]{app.privateText,app.password}) {
                resetAndFocus(editor);
                checkKeyPreview(findLetterKey("р"),false,MotionEvent.ACTION_CANCEL);
                expect("");
            }
        } finally {
            setSetupSwitch(false,setting);
            setSetupSwitch(true,symbols);
        }
        resetAndFocus(app.normal);
        checkKeyPreview(findLetterKey("ъ"),false,MotionEvent.ACTION_CANCEL);
    }

    // Dedicated emulator with the standard Android long-press timeout.
    private void testKeyPress() {
        String[] hold={"Время удержания для символов","Custom symbol delay"};
        String[] delay={"Задержка появления символов","Symbol delay"};
        setSetupSwitch(false,KEY_VIBRATION);
        openSetup();
        if(setupControl(KEY_VIBRATION).isChecked() || setupControl(hold).isChecked())
            throw new AssertionError("Expected both keypress options to be off");
        returnToFixture();
        try {
            setSetupSwitch(true,KEY_VIBRATION);
            openSetup();
            selectVibration(MANUAL_VIBRATION);
            setDuration(36,1,VIBRATION_DURATION);
            setDuration(37,1,VIBRATION_DURATION);
            if(setupControl(hold).isChecked()) throw new AssertionError("Vibration changed the hold setting");
            returnToFixture();
            resetAndFocus(app.privateText);
            if("EN".contentEquals(findNode("EN","RU").getText())) tap("EN");
            gesture(new Rect[]{findLetterKey("е")},230); expect("е");

            setSetupSwitch(true,hold);
            openSetup();
            setupControl("37 мс","37 ms");
            setDuration(100,10,delay);
            returnToFixture();
            resetAndFocus(app.privateText);
            gesture(new Rect[]{findLetterKey("е")},230); expect("ё");
            gesture(new Rect[]{findLetterKey("ф")},230); expect("ё@");
            gesture(new Rect[]{find(",")},230); expect("ё@, ");
            tap("123");
            gesture(new Rect[]{find("$")},230); expect("ё@, ₽");
            tap("АБВ");

            setSetupSwitch(false,KEY_VIBRATION);
            openSetup();
            setupControl("100 мс","100 ms");
            setDuration(1000,10,delay);
            returnToFixture();
            resetAndFocus(app.privateText);
            gesture(new Rect[]{findLetterKey("е")},650); expect("е");
            gesture(new Rect[]{findLetterKey("е")},1200); expect("её");
        } finally {
            setSetupSwitch(false,hold);
            setSetupSwitch(false,KEY_VIBRATION);
        }
        resetAndFocus(app.privateText);
        gesture(new Rect[]{findLetterKey("е")},ViewConfiguration.getLongPressTimeout()+180); expect("ё");
    }

    private void swipeDelete() {
        dragKey("Удалить",-60,0,0,MotionEvent.ACTION_UP);
    }

    private void testDeleteSwipeSetting() {
        String[] labels={"Удаление слов свайпом","Swipe to delete words"};
        String seed="раз два три";
        try {
            setSetupSwitch(false,labels);
            resetAndFocus(app.normal);
            setText(seed);
            swipeDelete(); expectQuiet("delete swipe off",seed);
            tap("123");
            swipeDelete(); expectQuiet("delete swipe off on symbols",seed);
            touchKey("Удалить"); expect("раз два тр");
            gesture(new Rect[]{find("Удалить")},650);
            SystemClock.sleep(200);
            String shorter=readText(field);
            if(shorter.length()>=seed.length()-2 || !seed.startsWith(shorter))
                throw new AssertionError("Turning off swipe also disabled repeat delete");
        } finally {
            setSetupSwitch(true,labels);
        }
        resetAndFocus(app.normal);
        setText(seed);
        swipeDelete(); expect("раз два ");
    }

    private void testDeleteSwipe() {
        setText("мы ");
        touchWord("дома"); expect("мы дома");
        swipeDelete(); expect("мы ");
        glide("чтото"); expect("мы что-то ");
        swipeDelete(); expect("мы ");
        tap("RU");
        setText("we don't  go");
        runOnMainSync(()->field.setSelection(10));
        swipeDelete(); expect("we go");
        tap("123");
        setText("hello 👩‍💻 ");
        swipeDelete(); expect("hello ");
        tap("ABC");
        tap("EN");

        String seed="раз два три";
        setText(seed);
        dragKey("Удалить",-16,0,0,MotionEvent.ACTION_UP);
        dragKey("Удалить",-48,-54,0,MotionEvent.ACTION_UP);
        dragKey("Удалить",-72,0,0,MotionEvent.ACTION_CANCEL);
        expectQuiet("short, diagonal and cancelled delete swipes",seed);

        Rect key=find("Удалить");
        float x=key.exactCenterX(), y=key.exactCenterY();
        float left=x-80*app.getResources().getDisplayMetrics().density;
        long down=SystemClock.uptimeMillis();
        inject(down,MotionEvent.ACTION_DOWN,x,y);
        inject(down,MotionEvent.ACTION_MOVE,left,y);
        SystemClock.sleep(500);
        expect(seed); // Crossing the hold timeout mid-swipe must not start repeating.
        inject(down,MotionEvent.ACTION_MOVE,x,y);
        inject(down,MotionEvent.ACTION_UP,x,y);
        expectQuiet("return to delete key",seed);

        Rect[] pair={key,findLetterKey("м")};
        down=SystemClock.uptimeMillis();
        pointers(down,MotionEvent.ACTION_DOWN,pair,0);
        inject(down,MotionEvent.ACTION_MOVE,left,y);
        pointers(down,MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),pair,0,1);
        pointers(down,MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),pair,0,1);
        inject(down,MotionEvent.ACTION_UP,left,y);
        expectQuiet("second finger cancels delete swipe",seed);

        dragKey("Удалить",-60,4,0,MotionEvent.ACTION_UP);
        expect("раз два ");
        runOnMainSync(()->field.setSelection(4,7));
        swipeDelete(); expect("раз  ");
        runOnMainSync(()->field.setSelection(0));
        swipeDelete(); expectQuiet("at start of editor","раз  ");

        setText("тест абвгдежзийклмнопрст");
        dragKey("Удалить",-60,0,520,MotionEvent.ACTION_UP);
        SystemClock.sleep(250);
        String repeated=readText(field);
        if(!repeated.startsWith("тест абв") || repeated.endsWith("ст"))
            throw new AssertionError("Swipe after repeat must not delete the whole word: "+repeated);

        for(EditText editor:new EditText[]{app.privateText,app.password}) {
            resetAndFocus(editor);
            setText(seed);
            swipeDelete(); expectQuiet("protected editor",seed);
        }
    }

    private void expectRange(String text,int start,int end) {
        int[] range=new int[2];
        long deadline=SystemClock.uptimeMillis()+1200;
        do {
            if(!text.equals(readText(field))) throw new AssertionError("Delete preview changed the text");
            runOnMainSync(()->{
                range[0]=field.getSelectionStart();
                range[1]=field.getSelectionEnd();
            });
            if(Math.min(range[0],range[1])==start && Math.max(range[0],range[1])==end) return;
            SystemClock.sleep(24);
        } while(SystemClock.uptimeMillis()<deadline);
        throw new AssertionError("Expected range "+start+".."+end+", got "+range[0]+".."+range[1]);
    }

    private void slideTo(long down,float from,float to,float y) {
        // Give Android real samples to interpolate, including the stationary finger.
        // A single large MOVE immediately after DOWN can be extrapolated past a divider.
        for(int i=1;i<=7;i++) {
            SystemClock.sleep(18);
            inject(down,MotionEvent.ACTION_MOVE,from+(to-from)*Math.min(i,6)/6f,y);
        }
    }

    private void testDeleteSlide() throws IOException {
        resetAndFocus(app.normal);
        if("RU".contentEquals(findNode("RU","EN").getText())) tap("RU");
        String phrase="See you Friday after work";
        setText(phrase);
        Rect key=find("Удалить"), letter=findLetterKey("m");
        float x=key.exactCenterX(), y=key.exactCenterY();
        float step=app.getResources().getDisplayMetrics().widthPixels/9f;
        long down=SystemClock.uptimeMillis();
        inject(down,MotionEvent.ACTION_DOWN,x,y);
        slideTo(down,x,x-step,y);
        expectRange(phrase,phrase.indexOf("work"),phrase.length());
        SystemClock.sleep(300);
        for(int i=1;i<=12;i++) {
            inject(down,MotionEvent.ACTION_MOVE,x-step*(1+i/6f),y);
            SystemClock.sleep(25);
        }
        SystemClock.sleep(400);
        expectRange(phrase,phrase.indexOf("Friday"),phrase.length());
        saveScreenshot("delete-three.png");
        slideTo(down,x-3*step,x-2*step,y);
        expectRange(phrase,phrase.indexOf("after"),phrase.length());
        SystemClock.sleep(250);
        saveScreenshot("delete-two.png");
        inject(down,MotionEvent.ACTION_UP,x-2*step,y);
        expect("See you Friday ");
        SystemClock.sleep(360);
        if(!letter.equals(findLetterKey("m"))) throw new AssertionError("Delete animation moved keys");
        saveScreenshot("delete-released.png");
        tap("EN");

        String nine="мы бы ещё раз зашли к ним на чай";
        setText(nine);
        key=find("Удалить");
        x=key.exactCenterX(); y=key.exactCenterY();
        down=SystemClock.uptimeMillis();
        inject(down,MotionEvent.ACTION_DOWN,x,y);
        slideTo(down,x,x-8*step,y);
        expectRange(nine,nine.indexOf("бы"),nine.length());
        SystemClock.sleep(250);
        saveScreenshot("delete-eight.png");
        slideTo(down,x-8*step,x-5*step,y);
        expectRange(nine,nine.indexOf("зашли"),nine.length());
        slideTo(down,x-5*step,x-8*step,y);
        expectRange(nine,nine.indexOf("бы"),nine.length());
        inject(down,MotionEvent.ACTION_UP,x-8*step,y);
        expect("мы ");

        String seed="раз два три конец";
        setText(seed);
        key=find("Удалить");
        x=key.exactCenterX(); y=key.exactCenterY();
        for(int pass=0;pass<5;pass++) {
            runOnMainSync(()->field.setSelection(12));
            down=SystemClock.uptimeMillis();
            inject(down,MotionEvent.ACTION_DOWN,x,y);
            slideTo(down,x,x-2*step,y);
            expectRange(seed,4,12);
            if(pass==0) {
                slideTo(down,x-2*step,x,y);
                expectRange(seed,12,12);
                inject(down,MotionEvent.ACTION_UP,x,y);
                expectQuiet("return to origin",seed);
            } else if(pass==1) {
                inject(down,MotionEvent.ACTION_CANCEL,x-2*step,y);
                expectRange(seed,12,12);
            } else if(pass==2) {
                runOnMainSync(()->field.setSelection(0,3));
                inject(down,MotionEvent.ACTION_UP,x-2*step,y);
                expectQuiet("external selection",seed);
                expectRange(seed,0,3);
            } else if(pass==3) {
                runOnMainSync(()->{
                    field.getText().replace(4,7,"XXX");
                    field.setSelection(4,12);
                });
                inject(down,MotionEvent.ACTION_UP,x-2*step,y);
                expectQuiet("changed preview","раз XXX три конец");
                setText(seed);
            } else {
                inject(down,MotionEvent.ACTION_UP,x-2*step,y);
                expect("раз конец");
            }
        }
        setText("мы дома 👩‍💻 ");
        tap("123");
        key=find("Удалить");
        x=key.exactCenterX(); y=key.exactCenterY();
        down=SystemClock.uptimeMillis();
        inject(down,MotionEvent.ACTION_DOWN,x,y);
        slideTo(down,x,x-2*step,y);
        expectRange("мы дома 👩‍💻 ",3,"мы дома 👩‍💻 ".length());
        inject(down,MotionEvent.ACTION_UP,x-2*step,y);
        expect("мы ");
        tap("АБВ");
    }

    private void testHolds() {
        if ("EN".contentEquals(findNode("RU","EN").getText())) tap("EN");
        String seed="abcdefghijklmnop";
        setText(seed);
        gesture(new Rect[]{find("Удалить")},60);
        expect("abcdefghijklmno");
        Rect del=find("Удалить");
        long down=SystemClock.uptimeMillis();
        inject(down,MotionEvent.ACTION_DOWN,del.exactCenterX(),del.exactCenterY());
        SystemClock.sleep(1000);
        inject(down,MotionEvent.ACTION_UP,del.exactCenterX(),del.exactCenterY());
        SystemClock.sleep(260);
        String shortened=readText(field);
        if(shortened.length()>=14 || !seed.startsWith(shortened))
            throw new AssertionError("Hold did not remove multiple characters individually: ["+shortened+"]");
        SystemClock.sleep(380); expect(shortened);
        setText("a👩‍💻");
        gesture(new Rect[]{find("Удалить")},60);
        expect("a");
        clear();
        Rect opener=find("123");
        down=SystemClock.uptimeMillis();
        inject(down,MotionEvent.ACTION_DOWN,opener.exactCenterX(),opener.exactCenterY());
        SystemClock.sleep(1850);
        Rect sign;
        if(Build.VERSION.SDK_INT>=34) sign=find("@");
        else {
            // Android 9's accessibility cache can be stale while a pointer is still down.
            int ry=Math.round(opener.exactCenterY()-2*(opener.exactCenterY()-del.exactCenterY()));
            sign=new Rect(opener.left,ry,opener.left+Math.round(opener.width()*.69f),ry+1);
        }
        for(int i=1;i<=4;i++) {
            float f=i/4f;
            inject(down,MotionEvent.ACTION_MOVE,opener.exactCenterX()*(1-f)+sign.exactCenterX()*f,
                opener.exactCenterY()*(1-f)+sign.exactCenterY()*f);
        }
        inject(down,MotionEvent.ACTION_UP,sign.exactCenterX(),sign.exactCenterY());
        expect("@");
        opener=find("123"); // Quick overlay must be gone.
        down=SystemClock.uptimeMillis();
        inject(down,MotionEvent.ACTION_DOWN,opener.exactCenterX(),opener.exactCenterY());
        SystemClock.sleep(1850); // Hold matured; lift on the original (non-symbol) position.
        inject(down,MotionEvent.ACTION_UP,opener.exactCenterX(),opener.exactCenterY());
        find("123"); expect("@");
        gesture(new Rect[]{find("123")},60);
        find("5"); // Short 123 still opens page 1.
        expect("@");
        tap("АБВ"); // Back to the letter page.
        clear();
        Rect letter=find("е");
        down=SystemClock.uptimeMillis();
        inject(down,MotionEvent.ACTION_DOWN,letter.exactCenterX(),letter.exactCenterY());
        SystemClock.sleep(1400);
        inject(down,MotionEvent.ACTION_UP,letter.exactCenterX(),letter.exactCenterY());
        expect("ё");
        clear();
        letter=find("ф");
        down=SystemClock.uptimeMillis();
        inject(down,MotionEvent.ACTION_DOWN,letter.exactCenterX(),letter.exactCenterY());
        SystemClock.sleep(1400);
        inject(down,MotionEvent.ACTION_UP,letter.exactCenterX(),letter.exactCenterY());
        expect("@");
    }
    private Rect symbolWithHint(String description, String hint) {
        AccessibilityNodeInfo key=findNode(description);
        AccessibilityNodeInfo corner=walk(key,hint);
        if(corner==null) throw new AssertionError("Missing corner hint "+hint+" on "+description);
        Rect bounds=new Rect(), label=new Rect();
        key.getBoundsInScreen(bounds);
        corner.getBoundsInScreen(label);
        if(!bounds.contains(label) || label.centerX()<=bounds.centerX() || label.centerY()>=bounds.centerY())
            throw new AssertionError("Hint outside top right corner: "+label+" in "+bounds);
        return bounds;
    }

    private void symbolHold(Rect key,int cells,int endAction,String screenshotName) throws IOException {
        float x=key.exactCenterX(), y=cells==0 ? key.bottom-2 : key.exactCenterY();
        long down=SystemClock.uptimeMillis();
        inject(down,MotionEvent.ACTION_DOWN,x,y);
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout()+200);
        x+=cells*key.width();
        if(cells!=0) y=key.top-key.height()/3f;
        inject(down,MotionEvent.ACTION_MOVE,x,y);
        if(screenshotName!=null) {
            SystemClock.sleep(120);
            saveScreenshot(screenshotName);
        }
        inject(down,endAction,x,y);
    }

    private void saveScreenshot(String name) throws IOException {
        android.graphics.Bitmap screenshot=ui.takeScreenshot();
        if(screenshot==null) throw new AssertionError("No screenshot for "+name);
        try(FileOutputStream file=new FileOutputStream(new File(app.getExternalFilesDir(null),name))) {
            if(!screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,file))
                throw new IOException("Could not save "+name);
        } finally { screenshot.recycle(); }
    }

    private void testSymbolPages() throws IOException {
        if ("RU".contentEquals(findNode("RU","EN").getText())) tap("RU");
        gesture(new Rect[]{find("123")},60);
        find("ABC");
        Rect dollar=symbolWithHint("$, удерживать для ₽, €, £, ¢, ¥","₽");
        gesture(new Rect[]{dollar},60); expect("$");
        symbolHold(dollar,0,MotionEvent.ACTION_UP,null); expect("$₽");
        symbolHold(dollar,1,MotionEvent.ACTION_UP,"symbols-currency.png"); expect("$₽€");
        symbolHold(dollar,2,MotionEvent.ACTION_CANCEL,null); expect("$₽€");
        Rect bracket=symbolWithHint("), удерживать для ], }, >","]");
        symbolHold(bracket,0,MotionEvent.ACTION_UP,null); expect("$₽€]");
        symbolHold(bracket,-1,MotionEvent.ACTION_UP,null); expect("$₽€]}");
        Rect plus=symbolWithHint("+, удерживать для ±","±");
        symbolHold(plus,0,MotionEvent.ACTION_UP,null); expect("$₽€]}±");
        gesture(new Rect[]{find("@")},ViewConfiguration.getLongPressTimeout()+200); expect("$₽€]}±@");

        tap("Дополнительные символы");
        tap("ABC");
        find("q");
        tap("EN");
        tap("123");
        find("АБВ");
        tap("Дополнительные символы");
        find("АБВ");
        Rect bullet=symbolWithHint("•, удерживать для ·, ✓, ©, ®, ™","·");
        symbolHold(bullet,4,MotionEvent.ACTION_UP,"symbols-bullet.png"); expect("$₽€]}±@™");
        AccessibilityNodeInfo pi=findNode("π, удерживать для Π, Ω, µ");
        for(AccessibilityNodeInfo.AccessibilityAction action:pi.getActionList()) {
            if("Ω".contentEquals(action.getLabel()==null ? "" : action.getLabel())) {
                if(!pi.performAction(action.getId())) throw new AssertionError("Symbol action rejected");
                break;
            }
        }
        expect("$₽€]}±@™Ω");
        tap("Назад к цифрам");
        symbolWithHint("$, удерживать для ₽, €, £, ¢, ¥","₽");
        tap("АБВ");
        find("й");
    }

    private enum MicColor { REGULAR, BRIGHT, SOFT }

    // Dedicated emulator with all microphone switches initially off.
    private void testMicKey() throws IOException {
        String[] left={"Слева от пробела","Left of the space bar"};
        String[] highlight={"Оранжевый фон","Orange background"};
        String[] soft={"Менее яркая кнопка","Softer color"};
        resetAndFocus(app.normal);
        checkMicKey(false,MicColor.REGULAR,true);
        openSetup();
        if(setupControl(soft).isEnabled()) throw new AssertionError("Intensity must require orange background");
        returnToFixture();
        try {
            setSetupSwitch(true,left);
            resetAndFocus(app.normal);
            checkMicKey(true,MicColor.REGULAR,true);
            setSetupSwitch(true,highlight);
            resetAndFocus(app.normal);
            if("EN".contentEquals(findNode("EN","RU").getText())) tap("EN");
            checkMicKey(true,MicColor.BRIGHT,true);
            testIdleLamp();
            saveScreenshot("mic-left-highlighted.png");
            setSetupSwitch(true,soft);
            resetAndFocus(app.normal);
            checkMicKey(true,MicColor.SOFT,true);
            testIdleLamp();
            saveScreenshot("mic-left-soft.png");
            touchKey("Пробел"); expect(" ");
            tap("RU");
            checkMicKey(true,MicColor.SOFT,true);
            tap("123");
            checkMicKey(true,MicColor.SOFT,true);
            tap("Дополнительные символы");
            checkMicKey(true,MicColor.SOFT,true);
            tap("ABC");
            tap("EN");
            for(EditText editor:new EditText[]{app.privateText,app.password}) {
                resetAndFocus(editor);
                checkMicKey(true,MicColor.REGULAR,false);
            }
            setSetupSwitch(false,left);
            resetAndFocus(app.normal);
            checkMicKey(false,MicColor.SOFT,true);
            setSetupSwitch(false,highlight);
            resetAndFocus(app.normal);
            checkMicKey(false,MicColor.REGULAR,true);
            setSetupSwitch(true,highlight);
            resetAndFocus(app.normal);
            checkMicKey(false,MicColor.SOFT,true);
            setSetupSwitch(false,soft);
            resetAndFocus(app.normal);
            checkMicKey(false,MicColor.BRIGHT,true);
        } finally {
            setSetupSwitch(false,left);
            setSetupSwitch(false,soft);
            setSetupSwitch(false,highlight);
        }
        resetAndFocus(app.normal);
        checkMicKey(false,MicColor.REGULAR,true);
    }

    private void checkMicKey(boolean left, MicColor expected, boolean enabled) {
        AccessibilityNodeInfo node=findNode(enabled ? MIC_IDLE : "Диктовка недоступна в этом поле");
        Rect mic=new Rect(), space=find("Пробел");
        node.getBoundsInScreen(mic);
        int gap=left ? space.left-mic.right : mic.left-space.right;
        if(node.isEnabled()!=enabled || mic.centerY()!=space.centerY() || gap<0 || gap>mic.width()/2)
            throw new AssertionError("Unexpected microphone position or state: "+mic+" next to "+space);
        android.graphics.Bitmap screenshot=ui.takeScreenshot();
        if(screenshot==null) throw new AssertionError("No microphone screenshot");
        try {
            // Sample the flat part of the key, away from the icon, lamp and rounded corners.
            int fill=screenshot.getPixel(mic.left+mic.width()/5,mic.centerY());
            int regular=screenshot.getPixel(space.centerX(),space.centerY());
            int red=android.graphics.Color.red(fill), green=android.graphics.Color.green(fill), blue=android.graphics.Color.blue(fill);
            boolean bright=red>230 && green>75 && green<180 && blue<80;
            boolean soft=red>green+35 && green>blue && !bright && fill!=regular;
            if((expected==MicColor.REGULAR && fill!=regular) || (expected==MicColor.BRIGHT && !bright)
                    || (expected==MicColor.SOFT && !soft))
                throw new AssertionError("Expected "+expected+" microphone, got "+Integer.toHexString(fill));
        } finally { screenshot.recycle(); }
    }

    private void testIdleLamp() {
        float d=app.getResources().getDisplayMetrics().density;
        long end=SystemClock.uptimeMillis()+3000;
        int matches;
        do {
            Rect mic=find(MIC_IDLE);
            android.graphics.Bitmap screenshot=ui.takeScreenshot();
            if(screenshot==null) throw new AssertionError("No screenshot");
            int x=Math.round(mic.right-9f*d), y=Math.round(mic.bottom-9f*d);
            matches=0;
            // Accessibility can expose the key before the IME has slid onto the screen.
            if(x>=4 && y>=4 && x+4<screenshot.getWidth() && y+4<screenshot.getHeight()) {
                for(int dx=-4;dx<=4;dx++) for(int dy=-4;dy<=4;dy++) {
                    int p=screenshot.getPixel(x+dx,y+dy);
                    int r=android.graphics.Color.red(p),g=android.graphics.Color.green(p),b=android.graphics.Color.blue(p);
                    if(r>=80&&r<=175&&g>=95&&g<=185&&b>=110&&b<=200) matches++;
                }
            }
            screenshot.recycle();
            if(matches>=4) return;
            SystemClock.sleep(85);
        } while(SystemClock.uptimeMillis()<end);
        throw new AssertionError("No recognizable idle LED, gray pixels="+matches);
    }
    private void testChoices() {
        if(findNode("RU","EN").getText().toString().equals("EN")) tap("EN");
        find("RU");
        clear();
        glide("да"); expect("да ");
        AccessibilityNodeInfo left=findNode("Второй вариант: ");
        AccessibilityNodeInfo center=findNode("Основной вариант: ");
        AccessibilityNodeInfo right=findNode("Третий вариант: ");
        Rect l=new Rect(),m=new Rect(),r=new Rect();
        left.getBoundsInScreen(l); center.getBoundsInScreen(m); right.getBoundsInScreen(r);
        if(!(l.centerX()<m.centerX()&&m.centerX()<r.centerX()&&l.centerY()==m.centerY()&&m.centerY()==r.centerY()))
            throw new AssertionError("Candidate slots not left/center/right");
        String replacement=left.getText().toString();
        if(!left.performAction(AccessibilityNodeInfo.ACTION_CLICK)) throw new AssertionError("Alternative not clickable");
        expect(replacement+" ");

        clear();
        Rect start=find("н"), e=find("е"), k=find("к");
        // A curved swipe ending just past the midpoint of е and к.
        int x=Math.round(e.exactCenterX()+0.55f*(k.exactCenterX()-e.exactCenterX()));
        int y=e.centerY();
        int mx=(x+start.centerX())/2, my=(y+start.centerY())/2+Math.round(.30f*e.height());
        gesture(new Rect[]{start, new Rect(mx,my,mx,my), new Rect(x,y,x,y)},220);
        expect("не ");
        tap("Второй вариант: нек");
        expect("нек ");
        clear();
        glide("нек");
        expect("нек ");
    }
    private void testComma() {
        // Let the IME connect before seeding the field and changing its selection.
        resetAndFocus(app.normal);
        setText("слово");
        tap(","); expect("слово, ");
        tap("Пробел"); expect("слово, ");
        setText("слово дальше");
        runOnMainSync(() -> field.setSelection("слово".length()));
        tap(","); expect("слово, дальше");
        focus(app.privateText);
        clear();
        if(findNode("RU","EN").getText().toString().equals("EN")) tap("EN");
        glide("да"); expect("да ");
        tap(","); expect("да, ");
        focus(app.password);
        setText("word");
        tap(","); expect("word,");
    }
    private void testClipboardPanel() {
        resetAndFocus(app.normal);
        setClipboard(clipboardText("before opt-in"));
        expectQuiet("off by default","",PASTE,CLIP_OPEN[0],CLIP_OPEN[1]);
        setSetupSwitch(true,CLIP_SETTINGS);
        try {
            resetAndFocus(app.normal);
            tap(CLIP_OPEN);
            findNode("История пока пуста","No recent clips");
            tap("К клавиатуре","Back to keyboard");
            for(EditText privateField:new EditText[]{app.privateText,app.password,app.privateUrl}) {
                focus(privateField);
                expectQuiet("blocked field","",PASTE,CLIP_OPEN[0],CLIP_OPEN[1]);
                setClipboard(privateField==app.privateUrl ? clipboardLink("https://private.example/")
                    : clipboardText("blocked in private"));
                expectQuiet("private copy","",PASTE,CLIP_OPEN[0],CLIP_OPEN[1]);
            }
            focus(app.normal);
            expectQuiet("private clip must not resurface","",PASTE);
            ClipData sensitive=clipboardText("do not keep");
            PersistableBundle extras=new PersistableBundle();
            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE,true);
            sensitive.getDescription().setExtras(extras);
            setClipboard(sensitive);
            expectQuiet("sensitive text","",PASTE);
            ClipData sensitiveLink=clipboardLink("https://private.example/token");
            sensitiveLink.getDescription().setExtras(extras);
            setClipboard(sensitiveLink);
            expectQuiet("sensitive link","",PASTE);
            setClipboard(clipboardLink("content://com.dot.gigafixture/image/1"));
            expectQuiet("content URI","",PASTE);
            setClipboard(clipboardLink("https:///no-host"));
            expectQuiet("missing web host","",PASTE);
            tap(CLIP_OPEN);
            findNode("История пока пуста","No recent clips");
            tap("К клавиатуре","Back to keyboard");
            testClipboardLinks();
            resetAndFocus(app.normal);
            tap(CLIP_OPEN);
            setClipboard(clipboardText("first fragment"));
            findNode("first fragment");
            setClipboard(clipboardText("second fragment"));
            findNode("second fragment");
            tap("Действия с фрагментом 2","Actions for clip 2");
            tap("Закрепить","Pin");
            tap("Закреплённые","Pinned");
            findNode("first fragment");
            tap("Выбрать","Select");
            tap("first fragment");
            tap("Недавние","Recent");
            tap("second fragment");
            tap("Вставить (2)","Paste (2)");
            expect("first fragment\nsecond fragment");
            expectQuiet("quick paste hidden after using newest","first fragment\nsecond fragment",PASTE);
            setText("left old right");
            runOnMainSync(()->field.setSelection(8,5));
            tap(CLIP_OPEN);
            tap("first fragment"); expect("left first fragment right");
            if(!"second fragment".contentEquals(app.getSystemService(ClipboardManager.class)
                    .getPrimaryClip().getItemAt(0).getText())) throw new AssertionError("History replaced the system clip");
            tap(CLIP_OPEN);
            tap("Закреплённые","Pinned");
            if(!findNode("first fragment").performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
                throw new AssertionError("Cannot open full clip");
            tap("Удалить","Delete");
            tap("Удалить","Delete");
            findNode("Нет закреплённых","No pinned clips");
            focus(app.privateText);
            expectQuiet("closed when editor changed","",PASTE,CLIP_OPEN[0],CLIP_OPEN[1],"second fragment");
        } finally {
            setClipboard(clipboardText(""));
            setSetupSwitch(false,CLIP_SETTINGS);
        }
        resetAndFocus(app.normal);
        setClipboard(clipboardText("after disabling"));
        expectQuiet("disabled again","",PASTE,CLIP_OPEN[0],CLIP_OPEN[1]);
        setClipboard(clipboardText(""));
    }

    private static ClipData clipboardLink(String address) {
        return ClipData.newRawUri("IME fixture",Uri.parse(address));
    }

    private void testClipboardLinks() {
        String link="https://example.org/a%2Fb?q=тест&x=1+2#top";
        setClipboard(clipboardLink(link));
        tap(PASTE);
        expect(link);
        expectQuiet("link pasted once",link,PASTE);
        ClipData original=app.getSystemService(ClipboardManager.class).getPrimaryClip();
        if(original==null || !Uri.parse(link).equals(original.getItemAt(0).getUri()))
            throw new AssertionError("Paste replaced the original URI");

        focus(app.url);
        findNode(CLIP_OPEN);
        expectQuiet("address bar has no word suggestions","",NEXT_WORD,PASTE);
        tap(CLIP_OPEN);
        findNode(link);
        tap("К клавиатуре","Back to keyboard");
        setText("old");
        runOnMainSync(()->field.selectAll());
        String other="http://example.org:8080/path";
        setClipboard(new ClipData("IME fixture",new String[]{ClipDescription.MIMETYPE_TEXT_URILIST},
            new ClipData.Item(other)));
        tap(PASTE);
        expect(other);
        expectQuiet("paste in address bar",other,PASTE,NEXT_WORD);
        clear();
        setClipboard(clipboardLink(link));
        findNode(PASTE);
        tap(CLIP_OPEN);
        tap(link);
        expect(link);
        expectQuiet("history paste consumes the quick offer",link,PASTE,NEXT_WORD);
        clear();
        setClipboard(clipboardText(other));
        tap(PASTE);
        expect(other);
    }

    private void testSuggestions() {
        setSetupSwitch(!nextWordsOff, "Подсказки следующего слова", "Next-word suggestions");
        setSetupSwitch(true,CLIP_SETTINGS);
        setClipboard(clipboardText(""));
        try {
            EditText[] second={null};
            runOnMainSync(() -> {
                EditText editor=new EditText(app);
                editor.setInputType(app.normal.getInputType());
                editor.setHint("Second normal editor");
                ((LinearLayout)app.normal.getParent()).addView(editor);
                second[0]=editor;
            });
            if(nextWordsOff) {
                focus(app.normal);
                if(findNode("RU","EN").getText().toString().equals("RU")) tap("RU");
                spaceAfter("we");
                glide("go"); expect("we go ");
                spaceAfter("hello");
                expectQuiet("next-word suggestions disabled","hello ",NEXT_WORD,"everyone");
                focus(second[0]);
            } else testNextWords(second[0]);
            testClipboard(second[0]);
        } finally {
            setClipboard(clipboardText(""));
            setSetupSwitch(false,CLIP_SETTINGS);
        }
    }
    private void testNextWords(EditText second) {
        focus(app.normal);
        if(findNode("RU","EN").getText().toString().equals("EN")) tap("EN");
        spaceAfter("привет");
        tap(NEXT_WORD+"всем","всем"); expect("привет всем ");
        spaceAfter("с днём");
        tap(NEXT_WORD+"рождения","рождения"); expect("с днём рождения ");
        tap("RU");
        spaceAfter("hello");
        tap(NEXT_WORD+"everyone","everyone"); expect("hello everyone ");
        spaceAfter("send a text");
        tap(NEXT_WORD+"message","message"); expect("send a text message ");
        spaceAfter("you and");
        tap(NEXT_WORD+"I"); expect("you and I ");

        spaceAfter("hello");
        findNode(NEXT_WORD+"everyone","everyone");
        runOnMainSync(() -> field.setSelection(0));
        expectQuiet("cursor moved off the prediction context","hello ",NEXT_WORD,"everyone");

        spaceAfter("hello");
        findNode(NEXT_WORD+"everyone","everyone");
        focus(second);
        // Empty fields have their own start-of-sentence row. No continuation of "hello" may leak.
        findNode(NEXT_WORD+"I");
        expectQuiet("switched normal editors","",PASTE,NEXT_WORD+"everyone",NEXT_WORD+"there",NEXT_WORD+"to");
        if(!"hello ".equals(readText(app.normal)))
            throw new AssertionError("Changing editor modified the old prediction context");
    }
    private void testClipboard(EditText second) {
        ClipData sensitive=clipboardText("Sensitive fixture text");
        PersistableBundle flags=new PersistableBundle();
        flags.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE,true);
        sensitive.getDescription().setExtras(flags);
        expectBlockedClipboard("empty text",clipboardText(""));
        expectBlockedClipboard("intent-only",ClipData.newIntent("Non-text fixture",
            new Intent("com.dot.gigafixture.CLIPBOARD_FIXTURE")));
        expectBlockedClipboard("sensitive text",sensitive);
        ClipData sensitiveHtml=ClipData.newHtmlText("IME fixture","Sensitive formatted text",
            "<b>Sensitive formatted text</b>");
        sensitiveHtml.getDescription().setExtras(flags);
        expectBlockedClipboard("sensitive formatted text",sensitiveHtml);

        setClipboard(clipboardText("Previous fixture text"));
        findNode(PASTE);
        focus(app.normal);
        setText("left old right");
        runOnMainSync(() -> field.setSelection(5,8));
        findNode(PASTE);
        expectQuiet("selected replacement range","left old right");
        setClipboard(clipboardText("latest fixture text"));
        expectQuiet("clipboard updated with keyboard shown","left old right");
        tap(PASTE); expect("left latest fixture text right");
        if(!readText(second).isEmpty()) throw new AssertionError("Paste modified the previous editor");

        ClipboardManager clipboard=app.getSystemService(ClipboardManager.class);
        ClipData formatted=ClipData.newHtmlText("IME fixture"," and formatted text"," <b>and formatted text</b>");
        setClipboard(formatted);
        long copiedAt=clipboard.getPrimaryClipDescription().getTimestamp();
        expectQuiet("formatted clipboard updated with keyboard shown","left latest fixture text right");
        tap(PASTE); expect("left latest fixture text and formatted text right");
        expectQuiet("paste hidden after insertion","left latest fixture text and formatted text right",PASTE);
        ClipData remaining=clipboard.getPrimaryClip();
        if(remaining==null || remaining.getDescription().getTimestamp()!=copiedAt ||
                !" and formatted text".equals(String.valueOf(remaining.getItemAt(0).getText())))
            throw new AssertionError("Paste changed the clipboard");

        focus(second);
        expectQuiet("same clip after switching editors","",PASTE);
        setClipboard(formatted);
        tap(PASTE); expect(" and formatted text");
        expectQuiet("same text copied and pasted again"," and formatted text",PASTE);

        for(EditText editor:new EditText[]{app.privateText,app.password}) {
            String kind=editor==app.privateText ? "incognito" : "password";
            focus(second);
            // The editor can become active before the IME has left private
            // mode. Issue the copy only once the normal clipboard UI is back.
            findNode(CLIP_OPEN);
            setClipboard(clipboardText("Visible in normal editor"));
            findNode(PASTE);
            focus(editor);
            expectQuiet("entered "+kind,"",PASTE,NEXT_WORD,"everyone");
            spaceAfter("hello");
            expectQuiet("completed word in "+kind,"hello ",PASTE,NEXT_WORD,"everyone");
            setClipboard(clipboardText("Changed in private editor"));
            expectQuiet("clipboard updated in "+kind,"hello ",PASTE,NEXT_WORD,"everyone");
        }
    }
    private void expectBlockedClipboard(String kind,ClipData blocked) {
        setClipboard(clipboardText("Previous fixture text"));
        findNode(PASTE);
        expectQuiet("valid clipboard before "+kind,"");
        setClipboard(blocked);
        expectQuiet("blocked clipboard: "+kind,"",PASTE);
    }
    private void touchKey(String label) {
        Rect r=find(label);
        gesture(new Rect[]{r}, 40);
        SystemClock.sleep(70);
    }
    private void touchWord(String word) {
        for(int i=0;i<word.length();i++) {
            String ch=word.substring(i,i+1);
            AccessibilityNodeInfo node=visibleImeNode(keyboardWindows(), ch, ch.toUpperCase(java.util.Locale.ROOT));
            if(node==null) node=findNode(ch, ch.toUpperCase(java.util.Locale.ROOT));
            Rect r=new Rect(); node.getBoundsInScreen(r);
            gesture(new Rect[]{r}, 40);
            SystemClock.sleep(70);
        }
    }
    private AccessibilityNodeInfo findAnyWindowNode(String... substrings) {
        for(AccessibilityWindowInfo w : keyboardWindows()) {
            AccessibilityNodeInfo hit = walkContains(w.getRoot(), substrings);
            if(hit != null) return hit;
        }
        return null;
    }
    private AccessibilityNodeInfo walkContains(AccessibilityNodeInfo node, String... substrings) {
        if(node == null) return null;
        if(node.isVisibleToUser()) {
            CharSequence t = node.getText();
            if(t != null) {
                String s = t.toString();
                for(String sub : substrings) if(s.contains(sub)) return node;
            }
        }
        for(int i=0;i<node.getChildCount();i++) {
            AccessibilityNodeInfo hit = walkContains(node.getChild(i), substrings);
            if(hit != null) return hit;
        }
        return null;
    }
    private AccessibilityNodeInfo findSwitchNear(int midY) {
        AccessibilityNodeInfo best = null;
        int bestD = 160;
        for(AccessibilityWindowInfo w : keyboardWindows()) {
            best = walkSwitchNear(w.getRoot(), midY, best, bestD);
            if(best != null) {
                Rect r = new Rect(); best.getBoundsInScreen(r);
                bestD = Math.abs(r.centerY() - midY);
            }
        }
        return best;
    }
    private AccessibilityNodeInfo walkSwitchNear(AccessibilityNodeInfo node, int midY,
                                                 AccessibilityNodeInfo best, int bestD) {
        if(node == null) return best;
        if(node.isVisibleToUser() && node.getClassName() != null
                && node.getClassName().toString().contains("Switch")) {
            Rect r = new Rect(); node.getBoundsInScreen(r);
            int d = Math.abs(r.centerY() - midY);
            if(d < bestD) { best = node; bestD = d; }
        }
        for(int i=0;i<node.getChildCount();i++) {
            best = walkSwitchNear(node.getChild(i), midY, best, bestD);
            if(best != null) {
                Rect r = new Rect(); best.getBoundsInScreen(r);
                bestD = Math.abs(r.centerY() - midY);
            }
        }
        return best;
    }
    private void openSetup() {
        Intent i = new Intent();
        i.setClassName("com.dot.gigamin.preview", "com.dot.gigaime.SetupActivity");
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        getTargetContext().startActivity(i);
        SystemClock.sleep(1000);
    }
    private void returnToFixture() {
        Intent back = new Intent(getTargetContext(), FixtureActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        getTargetContext().startActivity(back);
        SystemClock.sleep(700);
    }
    private void scrollSettings() {
        gesture(new Rect[]{new Rect(540,1600,540,1600), new Rect(540,700,540,700)}, 220);
        SystemClock.sleep(350);
    }
    private void setSetupSwitch(boolean wantChecked, String... labels) {
        openSetup();
        for(int s=0; s<10; s++) {
            AccessibilityNodeInfo label = findAnyWindowNode(labels);
            if(label != null) {
                Rect lr = new Rect(); label.getBoundsInScreen(lr);
                AccessibilityNodeInfo sw = findSwitchNear(lr.centerY());
                if(sw != null) {
                    if(sw.isChecked() != wantChecked) {
                        if(!sw.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                            Rect sr = new Rect(); sw.getBoundsInScreen(sr);
                            gesture(new Rect[]{sr}, 40);
                        }
                        SystemClock.sleep(450);
                        if(labels==CLIP_SETTINGS && !wantChecked) {
                            AccessibilityNodeInfo confirm=findAnyWindowNode("Выключить","Turn off","ВЫКЛЮЧИТЬ","TURN OFF");
                            if(confirm!=null && confirm.isClickable()) {
                                confirm.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                                SystemClock.sleep(400);
                            }
                        }
                    }
                    returnToFixture();
                    return;
                }
            }
            scrollSettings();
        }
        throw new AssertionError("SetupActivity Switch not found: " + String.join("/", labels));
    }
    private void resetAndFocus(EditText target) {
        runOnMainSync(() -> {
            target.clearFocus();
            target.setText("");
        });
        SystemClock.sleep(150);
        focus(target);
        // Also tap the EditText center so Android 15 reliably brings up the IME window after Activity switch.
        int[] loc = new int[2];
        runOnMainSync(() -> target.getLocationOnScreen(loc));
        gesture(new Rect[]{new Rect(loc[0] + 40, loc[1] + 20, loc[0] + 40, loc[1] + 20)}, 40);
        SystemClock.sleep(500);
    }
    private int savedCount(String... labels) {
        for (int i=0; i<10; i++) {
            AccessibilityNodeInfo value=findAnyWindowNode(labels);
            if (value!=null) return Integer.parseInt(value.getText().toString().replaceAll("[^0-9]",""));
            scrollSettings();
        }
        throw new AssertionError("Missing saved sample count: "+String.join("/",labels));
    }
    private int[] learningCounts() {
        setSetupSwitch(false, "Автокоррекция", "Autocorrect");
        openSetup();
        try {
            return new int[]{savedCount("Сохранено нажатий", "Saved taps"),
                savedCount("Сохранено свайпов", "Saved swipes")};
        } finally { returnToFixture(); }
    }
    private void learningSample(EditText editor, boolean swipe, boolean moveCursor) {
        resetAndFocus(editor);
        if ("EN".contentEquals(findNode("EN","RU").getText())) tap("EN");
        setText("тест"); touchKey("Пробел");
        if (swipe) glide("привет");
        else {
            // TextView can acknowledge the letters and the delimiter in a single cursor update.
            runOnMainSync(editor::beginBatchEdit);
            try { touchWord("мама"); touchKey("Пробел"); }
            finally { runOnMainSync(editor::endBatchEdit); }
        }
        expect(swipe ? "тест привет " : "тест мама ");
        if (moveCursor) {
            // Return to the *start* of the committed word, including for a swipe.
            runOnMainSync(() -> field.setSelection(5));
            SystemClock.sleep(250);
        }
        touchWord("а");
    }
    private void correctNeighbor() {
        resetAndFocus(app.normal);
        setText("тест"); touchKey("Пробел");
        Rect key=find("к");
        int x=key.centerX()+Math.round(key.width()*0.37f), y=key.centerY();
        gesture(new Rect[]{new Rect(x,y,x,y)},40);
        touchKey("Удалить"); touchWord("е"); touchKey("Пробел");
        expect("тест е ");
    }
    // Run after the legacy learning suite on the disposable emulator. This records
    // an explicit choice for swipe adaptation, overriding the inherited setting.
    private String testSwipeOnlyLearning() throws IOException {
        String[] adaptation = {"Адаптация свайпа", "Adaptive swipe"};
        setSetupSwitch(false, "Автокоррекция", "Autocorrect");
        try {
            setSetupSwitch(false, adaptation);
            int[] initial = learningCounts();
            setSetupSwitch(true, adaptation);
            learningSample(app.normal, true, false);
            learningSample(app.normal, false, false);
            learningSample(app.normal, true, true);
            learningSample(app.privateText, true, false);
            openSetup();
            if (!setupControl(adaptation).isChecked()) throw new AssertionError("Swipe setting not saved");
            SystemClock.sleep(300);
            saveScreenshot("swipe-only.png");
            returnToFixture();
            setSetupSwitch(false, adaptation);
            int[] learned = learningCounts();
            learningSample(app.normal, true, false);
            int[] paused = learningCounts();
            String counts = "swipe without autocorrect, taps/swipes " + java.util.Arrays.toString(initial)
                + " -> " + java.util.Arrays.toString(learned) + " -> paused " + java.util.Arrays.toString(paused);
            if (initial[0] != learned[0] || learned[1] != initial[1] + 1
                    || !java.util.Arrays.equals(learned, paused)) throw new AssertionError(counts);
            return "\nPASS: " + counts + "\n";
        } finally {
            setSetupSwitch(false, adaptation);
        }
    }

    private String testLearning() {
        try {
            setSetupSwitch(true, "Автокоррекция", "Autocorrect");
            setSetupSwitch(true, "Адаптивное касание", "Adaptive touch");
            learningSample(app.normal,false,false);
            learningSample(app.normal,true,false);
            int[] initial=learningCounts();

            correctNeighbor();
            learningSample(app.normal,true,false);
            int[] disabled=learningCounts();

            setSetupSwitch(true, "Автокоррекция", "Autocorrect");
            setSetupSwitch(false, "Адаптивное касание", "Adaptive touch");
            correctNeighbor();
            learningSample(app.normal,true,false);
            int[] childOff=learningCounts();

            setSetupSwitch(true, "Автокоррекция", "Autocorrect");
            setSetupSwitch(true, "Адаптивное касание", "Adaptive touch");
            learningSample(app.privateText,false,false);
            learningSample(app.privateText,true,false);
            learningSample(app.normal,false,true);
            learningSample(app.normal,true,true);
            int[] moved=learningCounts();

            setSetupSwitch(true, "Автокоррекция", "Autocorrect");
            learningSample(app.normal,false,false);
            learningSample(app.normal,true,false);
            correctNeighbor();
            int[] resumed=learningCounts();
            String counts="taps/swipes: "+java.util.Arrays.toString(initial)+" -> off "
                +java.util.Arrays.toString(disabled)+" -> adaptation off "+java.util.Arrays.toString(childOff)
                +" -> private/cursor "+java.util.Arrays.toString(moved)
                +" -> resumed "+java.util.Arrays.toString(resumed);
            if (!java.util.Arrays.equals(initial,disabled) || !java.util.Arrays.equals(disabled,childOff)
                    || !java.util.Arrays.equals(childOff,moved) || resumed[0]!=moved[0]+5 || resumed[1]!=moved[1]+1)
                throw new AssertionError(counts);
            return "\nPASS: "+counts+"\n";
        } finally {
            setSetupSwitch(true, "Автокоррекция", "Autocorrect");
            setSetupSwitch(false, "Адаптивное касание", "Adaptive touch");
            setSetupSwitch(false, "Автокоррекция", "Autocorrect");
        }
    }
    private AccessibilityNodeInfo setupControl(String... labels) {
        for(int i=0;i<10;i++) {
            for(AccessibilityWindowInfo w:keyboardWindows()) {
                AccessibilityNodeInfo node=walk(w.getRoot(),labels);
                if(node!=null) return node;
            }
            scrollSettings();
        }
        throw new AssertionError("Setup control not found: "+String.join("/",labels));
    }

    // Fresh preview profile. Restart the IME between save and restore.
    private void testProfanity(String mode) {
        String[] filter={"Цензура мата","Profanity filter"};
        String[] next={"Подсказки следующего слова","Next-word suggestions"};
        boolean restore="restore".equals(mode);
        openSetup();
        if(setupControl(filter).isChecked()==restore) throw new AssertionError("Unexpected filter state");
        returnToFixture();
        if(!restore) {
            setSetupSwitch(true,next);
            resetAndFocus(app.normal);
            if("EN".contentEquals(findNode("EN","RU").getText())) tap("EN");
            spaceAfter("тест");
            touchWord("пизд");
            expectQuiet("default filter","тест пизд","пиздец");
            touchWord("ец"); touchKey("Пробел"); expect("тест пиздец ");
            setSetupSwitch(false,filter);
        }
        resetAndFocus(app.normal);
        if("EN".contentEquals(findNode("EN","RU").getText())) tap("EN");
        spaceAfter("тест");
        touchWord("пизд"); tap("пиздец"); expect("тест пиздец ");
        tap("RU");
        spaceAfter("test");
        touchWord("fuc"); tap("fuck"); expect("test fuck ");
        resetAndFocus(app.privateText);
        touchWord("fuc"); expectQuiet("private prefix","fuc","fuck");
        if(restore) {
            setSetupSwitch(true,filter);
            resetAndFocus(app.normal);
            spaceAfter("test");
            touchWord("fuc"); expectQuiet("filter back on","test fuc","fuck");
            tap("EN");
            spaceAfter("тест");
            touchWord("пизд"); expectQuiet("cached Russian model","тест пизд","пиздец");
            setSetupSwitch(false,next);
        }
    }

    // Disposable emulator. Run once with "save", restart the preview IME, then run with "restore".
    private void testCompletions(String mode) throws IOException {
        String[] next={"Подсказки следующего слова","Next-word suggestions"};
        String[] correction={"Автокоррекция","Autocorrect"};
        setSetupSwitch(false,correction);
        setSetupSwitch(true,next);
        resetAndFocus(app.normal);
        if("EN".contentEquals(findNode("EN","RU").getText())) tap("EN");
        if("restore".equals(mode)) {
            spaceAfter("мы");
            touchWord("фдя"); tap("фдяшник"); expect("мы фдяшник ");
            resetAndFocus(app.normal); glide("фдяшник"); expect("Фдяшник ");
            setSetupSwitch(false,next);
            return;
        }
        spaceAfter("с днём");
        touchWord("рож"); expect("с днём рож");
        findNode("рождения");
        SystemClock.sleep(350);
        saveScreenshot("completion-ru.png");
        tap("рождения"); expect("с днём рождения ");
        touchKey(","); expect("с днём рождения, ");
        touchWord("клавиат"); findNode("клавиатура");
        touchKey("Удалить"); expect("с днём рождения, клавиа");
        findNode("клавиатура");
        runOnMainSync(()->field.setSelection(0));
        expectQuiet("cursor moved off the partial word","с днём рождения, клавиа","клавиатура");
        resetAndFocus(app.normal);
        touchWord("клавиат"); findNode("Клавиатура");
        touchKey("Пробел"); expect("Клавиат ");
        spaceAfter("мы");
        touchWord("фдяшник");
        tap("Добавить в словарь: фдяшник");
        clear();
        tap("RU");
        spaceAfter("send a text");
        touchWord("mes"); findNode("message");
        SystemClock.sleep(350);
        saveScreenshot("completion-en.png");
        tap("message"); expect("send a text message ");
        resetAndFocus(app.privateText);
        touchWord("keyboar"); expectQuiet("private prefix","keyboar","keyboard","Добавить в словарь: ");
        resetAndFocus(app.normal);
        touchKey("Shift. Дважды нажмите для Caps Lock");
        setText("https://");
        touchWord("keyboar"); expectQuiet("technical prefix","https://keyboar","keyboard");
        setSetupSwitch(false,next);
        resetAndFocus(app.normal);
        spaceAfter("a");
        touchWord("keyboar"); expectQuiet("completions off","a keyboar","keyboard");
        tap("EN");
    }

    // The test editor can see the final character before the IME has read
    // back the completed word. Wait for a round trip to the keyboard's UI
    // thread before the fixture replaces the entire field for the next sample.
    private void confirmTrainingWord(String followingLetter) {
        touchWord(followingLetter);
        findNode("Пробел").refresh();
    }

    // Disposable emulator. Run save and restore with a process restart between them.
    private void testLearnedPhrases(String mode) throws IOException {
        boolean restore = "restore".equals(mode);
        String[] profile = {"Персонализация слов","Word personalization"};
        String[] next = {"Подсказки следующего слова","Next-word suggestions"};
        if (!restore) {
            setSetupSwitch(false, "Автокоррекция", "Autocorrect");
            setSetupSwitch(true, next);
            setSetupSwitch(true, profile);
        }
        resetAndFocus(app.normal);
        if ("EN".contentEquals(findNode("EN","RU").getText())) tap("EN");
        if (!restore) {
            // The profile should recover the prefix after two actual confirmations.
            for (int i = 0; i < 2; i++) {
                clear();
                touchWord("созвон"); touchKey("Пробел"); confirmTrainingWord("а");
            }
            for (int i = 0; i < 2; i++) {
                for (String end : new String[]{"файл", "адрес", "ссылку"}) {
                    clear();
                    touchWord("скинь"); touchKey("Пробел");
                    touchWord("мне"); touchKey("Пробел");
                    touchWord(end); touchKey("Пробел"); confirmTrainingWord("а");
                    expect("скинь мне " + end + " а");
                }
            }
        }
        spaceAfter("скинь мне");
        for (String word : new String[]{"файл", "адрес", "ссылку"}) findNode(NEXT_WORD + word);
        SystemClock.sleep(350);
        saveScreenshot("learned-phrase-" + mode + ".png");
        resetAndFocus(app.normal);
        touchWord("со");
        findNode("Созвон");
        SystemClock.sleep(350);
        saveScreenshot("learned-prefix-" + mode + ".png");
        tap("Созвон"); expect("Созвон ");
        if (restore) {
            setSetupSwitch(false, profile);
            resetAndFocus(app.normal);
            touchWord("со"); expectQuiet("paused personal completion", "Со", "Созвон");
            setSetupSwitch(false, next);
        }
    }

    private void trainContinuation(EditText editor) {
        resetAndFocus(editor);
        for(int i=0;i<3;i++) {
            clear();
            touchWord("средний"); touchKey("Пробел");
            touchWord("балл"); touchKey("Пробел");
            confirmTrainingWord("ф");
            if(!"средний балл ф".equalsIgnoreCase(readText(editor)))
                throw new AssertionError("Failed to type the training phrase");
        }
    }

    private void stockContinuation(String step) {
        resetAndFocus(app.normal);
        spaceAfter("средний");
        findNode(NEXT_WORD+"возраст");
        expectQuiet(step,"средний ",NEXT_WORD+"балл");
    }

    private void typoInNewSession(String expected) {
        // Change editors to clear the original, session-only suppression list.
        resetAndFocus(app.privateText);
        resetAndFocus(app.normal);
        touchWord("привкт"); touchKey("Пробел");
        expect(expected);
    }

    // Use a dedicated test emulator with an empty word profile. This suite resets it.
    private void testPersonalization() {
        String[] profile={"Персонализация слов","Word personalization"};
        String[] next={"Подсказки следующего слова","Next-word suggestions"};
        String[] correction={"Автокоррекция","Autocorrect"};
        openSetup();
        boolean previousNext=setupControl(next).isChecked();
        if(setupControl(profile).isChecked()) throw new AssertionError("Expected opt-in to be off");
        boolean previousCorrection=setupControl(correction).isChecked();
        returnToFixture();
        try {
            setSetupSwitch(false,correction);
            setSetupSwitch(true,next);
            resetAndFocus(app.normal);
            if("EN".contentEquals(findNode("EN","RU").getText())) tap("EN");
            stockContinuation("initial");
            setSetupSwitch(true,profile);
            trainContinuation(app.privateText);
            stockContinuation("incognito must not train");
            resetAndFocus(app.normal);
            glide("бал"); expect("Бал ");
            tap("Второй вариант: Балл"); expect("Балл ");
            touchWord("ф"); expect("Балл ф");
            resetAndFocus(app.privateText); resetAndFocus(app.normal);
            glide("бал"); expect("Балл ");
            spaceAfter("выпускной");
            glide("бал"); expect("выпускной бал ");
            trainContinuation(app.normal);
            spaceAfter("средний");
            tap(NEXT_WORD+"балл"); expect("средний балл ");
            resetAndFocus(app.privateText);
            spaceAfter("средний");
            expectQuiet("no private predictions","средний ",NEXT_WORD);

            setSetupSwitch(false,profile);
            stockContinuation("paused");
            setSetupSwitch(true,profile);
            resetAndFocus(app.normal);
            spaceAfter("средний"); findNode(NEXT_WORD+"балл");
            setSetupSwitch(true,correction);
            typoInNewSession("Привет ");
            touchKey("Удалить"); expect("Привкт");
            typoInNewSession("Привет ");
            tap("Отменить автокоррекцию: Привкт"); expect("Привкт ");
            typoInNewSession("Привкт ");
            expectQuiet("suppressed in a fresh editor","Привкт ","Отменить автокоррекцию: ");

            openSetup();
            if(!setupControl("Сбросить персонализацию слов","Reset word personalization")
                    .performAction(AccessibilityNodeInfo.ACTION_CLICK)) throw new AssertionError("Cannot reset profile");
            SystemClock.sleep(450);
            if(!setupControl("Сбросить","Reset","СБРОСИТЬ","RESET")
                    .performAction(AccessibilityNodeInfo.ACTION_CLICK)) throw new AssertionError("Cannot confirm reset");
            SystemClock.sleep(450);
            returnToFixture();
            typoInNewSession("Привет ");
            stockContinuation("reset");
        } finally {
            setSetupSwitch(false,profile);
            setSetupSwitch(previousCorrection,correction);
            setSetupSwitch(previousNext,next);
        }
    }

    private void touchWordJittered(String word) {
        float[] ox = {0.26f, -0.24f, 0.22f, -0.28f, 0.25f, -0.20f, 0.27f, -0.25f};
        float[] oy = {-0.20f, 0.22f, -0.18f, 0.24f, -0.22f, 0.19f, -0.21f, 0.20f};
        for (int i = 0; i < word.length(); i++) {
            String ch = word.substring(i, i + 1);
            AccessibilityNodeInfo node = visibleImeNode(keyboardWindows(), ch, ch.toUpperCase(java.util.Locale.ROOT));
            if (node == null) node = findNode(ch, ch.toUpperCase(java.util.Locale.ROOT));
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            int x = r.centerX() + Math.round(r.width() * ox[i % ox.length]);
            int y = r.centerY() + Math.round(r.height() * oy[i % oy.length]);
            gesture(new Rect[]{new Rect(x, y, x, y)}, 35);
            SystemClock.sleep(25);
        }
    }
    private void testAutocorrect(String mode) {
        try {
            // 1. Default / OFF state
            setSetupSwitch(false, "Автокоррекция", "Autocorrect");
            resetAndFocus(app.normal);
            if(findNode("RU","EN").getText().toString().equals("EN")) tap("EN");
            touchWord("привкт"); touchKey("Пробел");
            expect("Привкт ");

            // 2. Autocorrect ON, auto_yo OFF
            setSetupSwitch(true, "Автокоррекция", "Autocorrect");
            setSetupSwitch(false, "Восстанавливать «ё»", "Restore");
            resetAndFocus(app.normal);
            if(findNode("RU","EN").getText().toString().equals("EN")) tap("EN");
            SystemClock.sleep(1200); // allow background AssetManager.openFd() mmap load

            touchWord("привкт"); touchKey("Пробел");
            expect("Привет ");
            swipeDelete(); expect("");
            touchWord("привкт"); touchKey("Пробел");
            expect("Привет ");
            touchKey("Удалить");
            expect("Привкт");

            clear();
            touchWord("чтото"); touchKey("Пробел");
            touchWord("еще"); touchKey("Пробел");
            expect("что-то еще ");

            // 2a. Truncated high-frequency RU typo ("Приве как дела" -> "Привет как дела ")
            //     and swipe priority "ввод" > "вод" on identical path "в-о-д"
            resetAndFocus(app.normal);
            if(findNode("RU","EN").getText().toString().equals("EN")) tap("EN");
            touchWordJittered("приве"); touchKey("Пробел");
            touchWord("как"); touchKey("Пробел");
            touchWord("дела"); touchKey("Пробел");
            expect("Привет как дела ");

            clear();
            glide("вод");
            expect("ввод ");

            setText("тестирую ");
            glide("вод");
            expect("тестирую ввод ");

            // 2b. Real off-center fast taps on modern word omission ("нейронкй" -> "нейронкой")
            //     and manual tail/mid-word edit without bogus 2-letter fragment suggestions ("оф"/"ой"/"тц")
            setText("Привет, тестирую ввод ");
            touchWordJittered("нейронкй");
            touchKey("Пробел");
            expect("Привет, тестирую ввод нейронкой ");

            setText("Привет, тестирую ввод нейронкй");
            touchKey("Удалить");
            touchWordJittered("ой");
            expectQuiet("manual tail edit нейронкой", "Привет, тестирую ввод нейронкой",
                "оф", "ой", "тц", "рф", "+ нейронкой");

            setText("Привет, тестирую ввод нейронкй");
            runOnMainSync(() -> field.setSelection(field.length() - 1));
            SystemClock.sleep(250);
            touchWordJittered("о");
            expectQuiet("manual mid-word edit нейронкой", "Привет, тестирую ввод нейронкой",
                "оф", "ой", "тц", "рф", "+ нейронкой");

            tap("RU");
            SystemClock.sleep(1200); // warm EN mmap
            clear();
            touchWord("teh"); touchKey("Пробел");
            touchWord("dont"); touchKey("Пробел");
            expect("the don't ");

            tap("EN");
            SystemClock.sleep(300);
            resetAndFocus(app.privateText);
            touchWord("привкт"); touchKey("Пробел");
            expect("привкт ");

            // 3. Autocorrect ON + auto_yo ON: unambiguous 'еще'->'ещё', homograph 'все' preserved
            setSetupSwitch(true, "Восстанавливать «ё»", "Restore");
            resetAndFocus(app.normal);
            if(findNode("RU","EN").getText().toString().equals("EN")) tap("EN");
            touchWord("еще"); touchKey("Пробел");
            touchWord("все"); touchKey("Пробел");
            expect("Ещё все ");
        } finally {
            setSetupSwitch(false, "Восстанавливать «ё»", "Restore");
            setSetupSwitch(false, "Автокоррекция", "Autocorrect");
        }
    }
    private void spaceAfter(String word) {
        setText(word);
        gesture(new Rect[]{find("Пробел")},60);
        expect(word+" ");
    }
    private static ClipData clipboardText(String text) {
        return ClipData.newPlainText("IME fixture",text);
    }
    private void setClipboard(ClipData clip) {
        ClipDescription description=clip.getDescription();
        PersistableBundle extras=description.getExtras();
        if(extras==null) extras=new PersistableBundle();
        // Keep the emulator's SystemUI clipboard overlay out of the IME observation.
        extras.putBoolean("com.android.systemui.SUPPRESS_CLIPBOARD_OVERLAY",true);
        description.setExtras(extras);
        runOnMainSync(() -> app.getSystemService(ClipboardManager.class).setPrimaryClip(clip));
    }
    private void expectQuiet(String step,String text,String... absent) {
        long end=SystemClock.uptimeMillis()+3000, quietSince=-1;
        boolean spaceVisible=false;
        AccessibilityNodeInfo forbidden=null;
        do {
            String actual=readText(field);
            if(!text.equals(actual)) throw new AssertionError(step+": expected unchanged ["+text+"], got ["+actual+"]");
            List<AccessibilityWindowInfo> current=keyboardWindows();
            spaceVisible=visibleImeNode(current,"Пробел")!=null;
            forbidden=visibleImeNode(current,absent);
            if(spaceVisible && forbidden==null) {
                long now=SystemClock.uptimeMillis();
                if(quietSince<0) quietSince=now;
                if(now-quietSince>=750) return;
            } else quietSince=-1;
            SystemClock.sleep(85);
        } while(SystemClock.uptimeMillis()<end);
        throw new AssertionError(step+": IME did not settle (space key "+(spaceVisible?"present":"absent")
            +(absent.length==0 ? "" : "; forbidden ["+String.join(" / ",absent)+"] "
                +(forbidden==null ? "absent" : "present: "+forbidden.getContentDescription()+" / "+forbidden.getText()))+")");
    }
    private void expect(String text) {
        long end=SystemClock.uptimeMillis()+4500;
        String[] actual={""};
        do {
            runOnMainSync(() -> actual[0]=field.getText().toString());
            if(text.equals(actual[0])) return;
            SystemClock.sleep(85);
        } while(SystemClock.uptimeMillis()<end);
        throw new AssertionError("Expected ["+text+"], got ["+actual[0]+"]");
    }
    private String windows() {
        if(ui==null) return "no UI";
        StringBuilder out=new StringBuilder();
        for(AccessibilityWindowInfo w:ui.getWindows()) out.append(w.getType()).append(' ').append(w.getTitle()).append(';');
        return out.toString();
    }
    private AccessibilityNodeInfo walk(AccessibilityNodeInfo node,String... labels) {
        if(node==null) return null;
        if(node.isVisibleToUser()) {
            CharSequence t=node.getText(), d=node.getContentDescription();
            for(String label:labels) {
                if(label.contentEquals(t==null ? "" : t) || (label.endsWith(": ") ? d!=null && d.toString().startsWith(label) : label.contentEquals(d==null ? "" : d)))
                    return node;
            }
        }
        for(int i=0;i<node.getChildCount();i++) {
            AccessibilityNodeInfo candidate=walk(node.getChild(i),labels);
            if(candidate!=null) return candidate;
        }
        return null;
    }
    private AccessibilityNodeInfo visibleImeNode(List<AccessibilityWindowInfo> windows,String... labels) {
        if(labels.length==0) return null;
        for(AccessibilityWindowInfo w:windows) {
            if(w.getType()!=AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
            AccessibilityNodeInfo n=walk(w.getRoot(),labels);
            if(n!=null) return n;
        }
        return null;
    }
    private List<AccessibilityWindowInfo> keyboardWindows() {
        if(Build.VERSION.SDK_INT>=34) ui.clearCache();
        return ui.getWindows();
    }
    private AccessibilityNodeInfo findNode(String... labels) {
        long end=SystemClock.uptimeMillis()+10000;
        do {
            AccessibilityNodeInfo n=visibleImeNode(keyboardWindows(),labels);
            if(n!=null) return n;
            SystemClock.sleep(120);
        } while(SystemClock.uptimeMillis()<end);
        throw new AssertionError("Keyboard key not found: "+String.join(" or ",labels));
    }
    private Rect find(String label) {
        Rect r=new Rect(); findNode(label).getBoundsInScreen(r); return r;
    }
    private void tap(String... labels) {
        if(!findNode(labels).performAction(AccessibilityNodeInfo.ACTION_CLICK))
            throw new AssertionError("Accessibility click rejected: "+String.join(" or ",labels));
        SystemClock.sleep(450);
    }
    private AccessibilityNodeInfo walkKey(AccessibilityNodeInfo node, String ch) {
        if (node == null) return null;
        if (node.isVisibleToUser()) {
            CharSequence t = node.getText(), d = node.getContentDescription();
            String ds = d == null ? "" : d.toString();
            boolean isChip = ds.startsWith(NEXT_WORD) || ds.contains("вариант");
            if (!isChip && t != null && (ch.contentEquals(t) || ch.toUpperCase(java.util.Locale.ROOT).contentEquals(t)))
                return node;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo c = walkKey(node.getChild(i), ch);
            if (c != null) return c;
        }
        return null;
    }
    private Rect findLetterKey(String ch) {
        long end = SystemClock.uptimeMillis() + 10000;
        do {
            for (AccessibilityWindowInfo w : keyboardWindows()) {
                if (w.getType() != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
                AccessibilityNodeInfo n = walkKey(w.getRoot(), ch);
                if (n != null) { Rect r = new Rect(); n.getBoundsInScreen(r); return r; }
            }
            SystemClock.sleep(120);
        } while (SystemClock.uptimeMillis() < end);
        throw new AssertionError("Keyboard letter key not found: " + ch);
    }
    private void glide(String word) {
        Rect[] path=new Rect[word.length()];
        for(int i=0;i<word.length();i++) path[i]=findLetterKey(word.substring(i,i+1));
        gesture(path,450);
    }
    private void inject(long down,int action,float x,float y) {
        MotionEvent e=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try { if(!ui.injectInputEvent(e,true)) throw new AssertionError("MotionEvent rejected"); }
        finally { e.recycle(); }
    }
    private void gesture(Rect[] path,long duration) {
        long down=SystemClock.uptimeMillis();
        inject(down,MotionEvent.ACTION_DOWN,path[0].exactCenterX(),path[0].exactCenterY());
        if(path.length==1) SystemClock.sleep(duration);
        for (int i=1;i<path.length;i++) {
            Rect a=path[i-1], b=path[i];
            for(int j=1;j<=4;j++) {
                float t=j/4f;
                SystemClock.sleep(Math.max(8,duration/(4*(path.length-1))));
                inject(down,MotionEvent.ACTION_MOVE,a.exactCenterX()*(1-t)+b.exactCenterX()*t,a.exactCenterY()*(1-t)+b.exactCenterY()*t);
            }
        }
        Rect last=path[path.length-1];
        inject(down,MotionEvent.ACTION_UP,last.exactCenterX(),last.exactCenterY());
    }
}
