package com.dot.gigafixture;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.os.Build;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.graphics.Rect;
import android.content.Intent;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;

public final class ImeFlowTest extends Instrumentation {
    private static final String PASTE = "Вставить из буфера", NEXT_WORD = "Следующее слово: ";
    private UiAutomation ui;
    private FixtureActivity app;
    private boolean holds, symbols, choices, comma, suggestions, autocorrect, learning;
    private boolean nextWordsOff;
    private String acMode;
    private EditText field;
    @Override public void onCreate(Bundle args) {
        super.onCreate(args); holds=args!=null && "holds".equals(args.getString("suite"));
        symbols=args!=null && "symbols".equals(args.getString("suite"));
        choices=args!=null && "choices".equals(args.getString("suite"));
        comma=args!=null && "comma".equals(args.getString("suite"));
        suggestions=args!=null && "suggestions".equals(args.getString("suite"));
        autocorrect=args!=null && "autocorrect".equals(args.getString("suite"));
        learning=args!=null && "learning".equals(args.getString("suite"));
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
            if(symbols) {
                focus(app.privateText);
                testSymbolPages();
                out.putString("stream","\nPASS: ABC/АБВ on both symbol pages and return to EN/RU letters, corner hints, tap, hold, slide, cancel and accessibility selection.\n");
                finish(-1,out); return;
            }
            if(holds) {
                focus(app.normal);
                testHolds();
                out.putString("stream","\nPASS: short and repeating delete, grapheme delete, 123 hold-and-slide, cancelled release, normal 123 tap, letter-hold popup (ё, @).\n");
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
            if(suggestions) {
                testSuggestions();
                out.putString("stream",nextWordsOff
                    ? "\nPASS: next words disabled; swipe and clipboard still work.\n"
                    : "\nPASS: RU/EN next words, Russian fallback, English texting continuation and capital I, live clipboard filtering and explicit selection paste, private editors and stale cursor/editor isolation.\n");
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
            focus(app.privateText);
            if(findNode("RU","EN").getText().toString().equals("EN")) tap("EN");
            for(String ru:new String[]{"да","привет"}) {
                glide(ru); expect(ru+" "); clear();
            }
            tap("RU");
            for(String en:new String[]{"go","hello"}) {
                glide(en); expect(en+" "); clear();
            }
            android.util.Log.i("GigaImeTest","PASS RU/EN swipe and insertion");
            out.putString("stream","\nPASS: 4 continuous Android touch paths (да, привет, go, hello) typed via IME into a separate app with no-personalized-learning set.\n");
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
            android.graphics.Bitmap screenshot=ui.takeScreenshot();
            if(screenshot==null) throw new AssertionError("No symbol popup screenshot");
            try(FileOutputStream file=new FileOutputStream(new File(app.getExternalFilesDir(null),screenshotName))) {
                if(!screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,file))
                    throw new IOException("Could not save "+screenshotName);
            } finally { screenshot.recycle(); }
        }
        inject(down,endAction,x,y);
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

    private void testIdleLamp() {
        float d=app.getResources().getDisplayMetrics().density;
        long end=SystemClock.uptimeMillis()+3000;
        int matches;
        do {
            Rect mic=find("Начать диктовку. Удерживайте, чтобы говорить, пока держите");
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
        focus(app.normal);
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
    private void testSuggestions() {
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
                expectQuiet("next-word suggestions disabled","hello ",NEXT_WORD,"world");
                focus(second[0]);
            } else testNextWords(second[0]);
            testClipboard(second[0]);
        } finally {
            setClipboard(clipboardText(""));
        }
    }
    private void testNextWords(EditText second) {
        focus(app.normal);
        if(findNode("RU","EN").getText().toString().equals("EN")) tap("EN");
        spaceAfter("привет");
        tap(NEXT_WORD+"как","как"); expect("привет как ");
        spaceAfter("с днём");
        tap(NEXT_WORD+"рождения","рождения"); expect("с днём рождения ");
        tap("RU");
        spaceAfter("hello");
        tap(NEXT_WORD+"world","world"); expect("hello world ");
        spaceAfter("can you text");
        tap(NEXT_WORD+"me","me"); expect("can you text me ");
        spaceAfter("you and");
        tap(NEXT_WORD+"I"); expect("you and I ");

        spaceAfter("hello");
        findNode(NEXT_WORD+"world","world");
        runOnMainSync(() -> field.setSelection(0));
        expectQuiet("cursor moved off the prediction context","hello ",NEXT_WORD,"world");

        spaceAfter("hello");
        findNode(NEXT_WORD+"world","world");
        focus(second);
        expectQuiet("switched normal editors","",PASTE,NEXT_WORD,"world");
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
            setClipboard(clipboardText("Visible in normal editor"));
            findNode(PASTE);
            focus(editor);
            expectQuiet("entered "+kind,"",PASTE,NEXT_WORD,"world");
            spaceAfter("hello");
            expectQuiet("completed word in "+kind,"hello ",PASTE,NEXT_WORD,"world");
            setClipboard(clipboardText("Changed in private editor"));
            expectQuiet("clipboard updated in "+kind,"hello ",PASTE,NEXT_WORD,"world");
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
