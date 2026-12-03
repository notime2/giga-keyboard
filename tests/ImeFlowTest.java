package com.dot.gigafixture;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.os.Bundle;
import android.os.SystemClock;
import android.graphics.Rect;
import android.content.Intent;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;

public final class ImeFlowTest extends Instrumentation {
    private UiAutomation ui;
    private FixtureActivity app;
    private boolean holds, choices, comma;
    private EditText field;
    @Override public void onCreate(Bundle args) {
        super.onCreate(args); holds=args!=null && "holds".equals(args.getString("suite"));
        choices=args!=null && "choices".equals(args.getString("suite"));
        comma=args!=null && "comma".equals(args.getString("suite")); start();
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
            if(holds) {
                focus(app.normal);
                testHolds();
                out.putString("stream","\nPASS: short and repeating delete, grapheme delete, 123 hold-and-slide, cancelled release, normal 123 tap, letter-hold popup (ё, @).\n");
                finish(-1,out);
                return;
            }
            if(choices) {
                focus(app.normal);
                testIdleLamp();
                focus(app.privateText);
                testChoices();
                out.putString("stream","\nPASS: visible idle LED, three ranked slots, alternative replaces only the last swipe word.\n");
                finish(-1,out); return;
            }
            if(comma) {
                testComma();
                out.putString("stream","\nPASS: comma spacing, existing spaces, swipe punctuation and password fields.\n");
                finish(-1,out); return;
            }
            focus(app.privateText);
            if(findEither("RU","EN").getText().toString().equals("EN")) tap("EN");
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
    private String readText() {
        final String[] actual={""};
        runOnMainSync(() -> actual[0]=field.getText().toString());
        return actual[0];
    }
    private void testHolds() {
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
        String shortened=readText();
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
        // Android 9's accessibility cache can be stale while a pointer is still down.
        SystemClock.sleep(1850);
        int ry=Math.round(opener.exactCenterY()-2*(opener.exactCenterY()-del.exactCenterY()));
        Rect sign=new Rect(opener.left,ry,opener.left+Math.round(opener.width()*.69f),ry+1);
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
    private void testIdleLamp() {
        Rect mic=find("Начать диктовку. Удерживайте, чтобы говорить, пока держите");
        android.graphics.Bitmap screenshot=ui.takeScreenshot();
        if(screenshot==null) throw new AssertionError("No screenshot");
        float d=app.getResources().getDisplayMetrics().density;
        int x=Math.round(mic.right-9f*d), y=Math.round(mic.bottom-9f*d), matches=0;
        for(int dx=-4;dx<=4;dx++) for(int dy=-4;dy<=4;dy++) {
            int p=screenshot.getPixel(x+dx,y+dy);
            int r=android.graphics.Color.red(p),g=android.graphics.Color.green(p),b=android.graphics.Color.blue(p);
            if(r>=80&&r<=175&&g>=95&&g<=185&&b>=110&&b<=200) matches++;
        }
        if(matches<4) throw new AssertionError("No recognizable idle LED, gray pixels="+matches);
        android.util.Log.i("GigaImeTest","PASS idle microphone LED, gray pixels="+matches);
    }
    private void testChoices() {
        if(findEither("RU","EN").getText().toString().equals("EN")) tap("EN");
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
        if(findEither("RU","EN").getText().toString().equals("EN")) tap("EN");
        glide("да"); expect("да ");
        tap(","); expect("да, ");
        focus(app.password);
        setText("word");
        tap(","); expect("word,");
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
    private AccessibilityNodeInfo walk(AccessibilityNodeInfo node,String label) {
        if(node==null) return null;
        CharSequence t=node.getText(), d=node.getContentDescription();
        if(node.isVisibleToUser() && (label.contentEquals(t==null ? "" : t) || (label.endsWith(": ") ? d!=null && d.toString().startsWith(label) : label.contentEquals(d==null ? "" : d))))
            return node;
        for(int i=0;i<node.getChildCount();i++) {
            AccessibilityNodeInfo candidate=walk(node.getChild(i),label);
            if(candidate!=null) return candidate;
        }
        return null;
    }
    private AccessibilityNodeInfo findEither(String first,String second) {
        long end=SystemClock.uptimeMillis()+10000;
        do {
            for(AccessibilityWindowInfo w:ui.getWindows()) {
                if(w.getType()!=AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
                AccessibilityNodeInfo n=walk(w.getRoot(),first);
                if(n==null) n=walk(w.getRoot(),second);
                if(n!=null) return n;
            }
            SystemClock.sleep(120);
        } while(SystemClock.uptimeMillis()<end);
        throw new AssertionError("Neither language key is visible");
    }
    private AccessibilityNodeInfo findNode(String label) {
        long end=SystemClock.uptimeMillis()+10000;
        do {
            for(AccessibilityWindowInfo w:ui.getWindows()) {
                if(w.getType()!=AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
                AccessibilityNodeInfo n=walk(w.getRoot(),label);
                if(n!=null) return n;
            }
            SystemClock.sleep(120);
        } while(SystemClock.uptimeMillis()<end);
        throw new AssertionError("Keyboard key not found: "+label);
    }
    private Rect find(String label) {
        Rect r=new Rect(); findNode(label).getBoundsInScreen(r); return r;
    }
    private void tap(String landmark) {
        if(!findNode(landmark).performAction(AccessibilityNodeInfo.ACTION_CLICK))
            throw new AssertionError("Accessibility click rejected: "+landmark);
        SystemClock.sleep(450);
    }
    private void glide(String word) {
        Rect[] path=new Rect[word.length()];
        for(int i=0;i<word.length();i++) path[i]=find(word.substring(i,i+1));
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
