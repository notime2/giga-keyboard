package com.dot.gigaime;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Intercepts a moving finger only after it has started on a letter. Normal taps and holds stay native. */
final class SwipeBoard extends LinearLayout {
    interface Listener {
        void onSwipe(List<SwipeDecoder.Point> trace, Map<Character, SwipeDecoder.Point> keyCenters);
        void onKeyboardLayout(Map<Character, SwipeDecoder.Point> keyCenters);
    }
    private final Listener listener;
    private final HeldKeys held;
    private final HashMap<Character, View> letters = new HashMap<>();
    private final ArrayList<SwipeDecoder.Point> points = new ArrayList<>();
    private final Paint trail = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float density;
    private final GlideMotion motion;
    private boolean captured, swiping, enabled = true;
    private int pointer;
    private float lastX, lastY;

    SwipeBoard(Context context, Listener listener, HeldKeys.Action heldAction) {
        super(context);
        this.listener = listener;
        this.held=new HeldKeys(this,heldAction);
        setOrientation(VERTICAL);
        density = getResources().getDisplayMetrics().density;
        motion = new GlideMotion(Math.max(ViewConfiguration.get(context).getScaledTouchSlop(), 8 * density));
        trail.setColor(0xBA4059D0); trail.setStrokeWidth(4*density);
        trail.setStyle(Paint.Style.STROKE); trail.setStrokeCap(Paint.Cap.ROUND);
        trail.setStrokeJoin(Paint.Join.ROUND);
    }
    void setSwipeEnabled(boolean enabled) { this.enabled = enabled; if (!enabled) cancelTrace(); }
    void resetLetters() { cancelTrace(); letters.clear(); held.clearKeys(); }
    void holdDelete(View key) { held.deleteKey(key); }
    void holdSymbols(View key) { held.quickKey(key); }
    void quickSymbol(View key,String symbol) { held.symbolKey(key,symbol); }
    void cancelHeld() { held.cancel(); }
    void addLetter(char c, View key) { letters.put(c, key); }
    void cancelTrace() {
        motion.reset(); swiping = false;
        points.clear(); path.reset(); invalidate();
    }

    private Rect bounds(View v) {
        // Touch dispatch, nested weighted rows and the IME window must use the same origin.
        int[] window=new int[2], child=new int[2];
        getLocationOnScreen(window);
        v.getLocationOnScreen(child);
        int x=child[0]-window[0], y=child[1]-window[1];
        return new Rect(x,y,x+v.getWidth(),y+v.getHeight());
    }
    private float rawOffsetX(MotionEvent e) {
        int[] board=new int[2]; getLocationOnScreen(board);
        return e.getRawX()-e.getX(0)-board[0];
    }
    private float rawOffsetY(MotionEvent e) {
        int[] board=new int[2]; getLocationOnScreen(board);
        return e.getRawY()-e.getY(0)-board[1];
    }
    private char keyAt(float x,float y) {
        float nearest=Float.POSITIVE_INFINITY;
        char match=0;
        int gap=Math.max(1,Math.round(2.8f*density));
        for(Map.Entry<Character,View> entry:letters.entrySet()) {
            Rect r=bounds(entry.getValue());
            if(r.isEmpty()) continue;
            if(r.contains((int)x,(int)y)) return entry.getKey();
            if(x>=r.left-gap && x<r.right+gap && y>=r.top-gap && y<r.bottom+gap) {
                float dx=x-r.exactCenterX(),dy=y-r.exactCenterY(), score=dx*dx+dy*dy;
                if(score<nearest) { nearest=score; match=entry.getKey(); }
            }
        }
        return match;
    }
    private void begin(MotionEvent e) {
        cancelTrace(); captured = false;
        pointer = e.getPointerId(0);
        lastX=e.getX()+rawOffsetX(e); lastY=e.getY()+rawOffsetY(e);
        motion.down(lastX,lastY,keyAt(lastX,lastY),enabled && getWidth()>0);
        SwipeStatus.trace("down: board enabled="+enabled+" armed="+motion.armed()+" letters="+letters.size()+" width="+getWidth());
        if(SwipeStatus.debug) {
            View sample=letters.get('д');
            SwipeStatus.trace("test coordinates converted "+lastX+","+lastY+" local "+e.getX()+","+e.getY()+
                " reference bounds "+(sample==null ? "-" : bounds(sample)));
        }
        if (motion.armed()) {
            points.add(new SwipeDecoder.Point(lastX,lastY)); path.moveTo(lastX,lastY);
        }
    }
    private boolean add(float x, float y) {
        float dx=x-lastX, dy=y-lastY;
        if (points.size()<400 && dx*dx+dy*dy >= 2*density * 2*density) {
            points.add(new SwipeDecoder.Point(x,y)); path.lineTo(x,y); lastX=x; lastY=y;
        }
        return motion.update(x,y,keyAt(x,y));
    }
    private boolean sample(MotionEvent e,int index) {
        boolean crossed=false;
        float dx=rawOffsetX(e),dy=rawOffsetY(e);
        for(int h=0;h<e.getHistorySize();h++)
            crossed |= add(e.getHistoricalX(index,h)+dx,e.getHistoricalY(index,h)+dy);
        return add(e.getX(index)+dx,e.getY(index)+dy) || crossed;
    }
    private void cancelChild(MotionEvent e) {
        MotionEvent cancel = MotionEvent.obtain(e);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        try { super.dispatchTouchEvent(cancel); } finally { cancel.recycle(); }
    }
    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        int action=e.getActionMasked();
        if(held.handle(e)) {
            if(action==MotionEvent.ACTION_DOWN) {
                cancelTrace(); captured=false;
                if(getParent()!=null) getParent().requestDisallowInterceptTouchEvent(true);
            }
            return true;
        }
        if (action==MotionEvent.ACTION_DOWN) {
            begin(e);
            return super.dispatchTouchEvent(e) || motion.armed();
        }
        if (action==MotionEvent.ACTION_CANCEL || action==MotionEvent.ACTION_POINTER_DOWN) {
            SwipeStatus.trace("touch interrupted: "+action+" captured="+captured);
            cancelTrace();
            if (captured) {
                if (action==MotionEvent.ACTION_CANCEL) captured=false;
                return true;
            }
            return super.dispatchTouchEvent(e);
        }
        if (!motion.armed()) {
            if (captured) {
                if (action==MotionEvent.ACTION_UP) captured=false;
                return true;
            }
            return super.dispatchTouchEvent(e);
        }
        int index=e.findPointerIndex(pointer);
        if (index<0) {
            cancelTrace();
            return captured || super.dispatchTouchEvent(e);
        }
        if (action==MotionEvent.ACTION_MOVE || action==MotionEvent.ACTION_UP) {
            boolean crossed=sample(e,index);
            if (!captured && crossed) {
                captured=true; swiping=true;
                SwipeStatus.set("Жест захвачен. Отпусти палец на последней букве.");
                cancelChild(e);
                if(getParent()!=null) getParent().requestDisallowInterceptTouchEvent(true);
            }
            if (captured) {
                invalidate();
                if (action==MotionEvent.ACTION_UP) {
                    float scale=10f/getWidth();
                    Map<Character,SwipeDecoder.Point> keys=centers();
                    ArrayList<SwipeDecoder.Point> trace=new ArrayList<>(points.size());
                    for (SwipeDecoder.Point p:points) trace.add(new SwipeDecoder.Point(p.x*scale,p.y*scale));
                    captured=false; cancelTrace();
                    listener.onSwipe(trace,keys);
                }
                return true;
            }
        }
        if (action==MotionEvent.ACTION_UP) {
            SwipeStatus.trace("uncaptured up: samples="+points.size());
            if(points.size()>2) SwipeStatus.set("Движение было, но оно не перешло на другую буквенную клавишу.");
            cancelTrace();
        }
        return super.dispatchTouchEvent(e);
    }
    private Map<Character,SwipeDecoder.Point> centers() {
        HashMap<Character,SwipeDecoder.Point> keys=new HashMap<>();
        if(getWidth()==0) return keys;
        float scale=10f/getWidth();
        for(Map.Entry<Character,View> entry:letters.entrySet()) {
            Rect r=bounds(entry.getValue());
            if(!r.isEmpty()) keys.put(entry.getKey(), new SwipeDecoder.Point(r.exactCenterX()*scale, r.exactCenterY()*scale));
        }
        return keys;
    }
    @Override protected void onLayout(boolean changed,int l,int t,int r,int b) {
        super.onLayout(changed,l,t,r,b);
        if (enabled && !letters.isEmpty()) listener.onKeyboardLayout(centers());
        held.refreshHighlight();
    }

    @Override protected void onDetachedFromWindow() {
        held.cancel();
        super.onDetachedFromWindow();
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (swiping) canvas.drawPath(path, trail);
    }
}
