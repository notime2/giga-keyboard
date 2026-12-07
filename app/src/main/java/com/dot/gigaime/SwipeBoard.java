package com.dot.gigaime;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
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
        String[] holdOptions(char c);
        void onHoldChoice(String text);
        void onOpenSettings();
    }
    private final Listener listener;
    private final HeldKeys held;
    private final HashMap<Character, View> letters = new HashMap<>();
    private final ArrayList<SwipeDecoder.Point> points = new ArrayList<>();
    private final Paint trail = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float density;
    private final GlideMotion motion;
    private final int slopPx;
    private boolean captured, swiping, enabled = true;
    private int pointer;
    private float lastX, lastY;
    private View holdKey, settingsKey;
    private String[] holdOpts;
    private int holdSel = -1;
    private boolean holding, holdSettings;
    private MotionEvent downEvent;
    private final RectF popup = new RectF();
    private float cellW, cellH;
    private final Runnable holdTimer = this::fireHold;
    private final Paint popupFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint popupText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint popupIcon = new Paint(Paint.ANTI_ALIAS_FLAG);
    private ThemePalette theme;

    SwipeBoard(Context context, ThemePalette theme, Listener listener, HeldKeys.Action heldAction) {
        super(context);
        this.theme = theme;
        this.listener = listener;
        this.held=new HeldKeys(this,heldAction);
        setOrientation(VERTICAL);
        density = getResources().getDisplayMetrics().density;
        slopPx = ViewConfiguration.get(context).getScaledTouchSlop();
        motion = new GlideMotion(Math.max(slopPx, 8 * density));
        popupText.setTextAlign(Paint.Align.CENTER);
        trail.setColor(theme.kbSwipeTrail); trail.setStrokeWidth(4*density);
        trail.setStyle(Paint.Style.STROKE); trail.setStrokeCap(Paint.Cap.ROUND);
        trail.setStrokeJoin(Paint.Join.ROUND);
    }
    void setTheme(ThemePalette next) {
        this.theme = next;
        trail.setColor(next.kbSwipeTrail);
        invalidate();
    }
    void setSwipeEnabled(boolean enabled) { this.enabled = enabled; if (!enabled) cancelTrace(); }
    void resetLetters() { cancelTrace(); letters.clear(); settingsKey = null; held.clearKeys(); cancelHold(); }
    void holdDelete(View key) { held.deleteKey(key); }
    void holdSpace(View key) { held.spaceKey(key); }
    void holdSymbols(View key) { held.quickKey(key); }
    void holdSettings(View key) { settingsKey = key; }
    void quickSymbol(View key,String symbol) { held.symbolKey(key,symbol); }
    void cancelHeld() { held.cancel(); cancelHold(); }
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
    private void armHold(MotionEvent e) {
        float px=e.getX()+rawOffsetX(e), py=e.getY()+rawOffsetY(e);
        for(Map.Entry<Character,View> entry:letters.entrySet()) {
            Rect r=bounds(entry.getValue());
            if(r.isEmpty() || !r.contains((int)px,(int)py)) continue;
            String[] opts=listener.holdOptions(entry.getKey());
            if(opts==null || opts.length==0) return;
            holdKey=entry.getValue(); holdOpts=opts; holdSettings=false;
            downEvent=MotionEvent.obtain(e);
            postDelayed(holdTimer,ViewConfiguration.get(getContext()).getLongPressTimeout());
            return;
        }
        if(settingsKey!=null && settingsKey.isShown()) {
            Rect r=bounds(settingsKey);
            if(!r.isEmpty() && r.contains((int)px,(int)py)) {
                holdKey=settingsKey; holdOpts=null; holdSettings=true;
                downEvent=MotionEvent.obtain(e);
                postDelayed(holdTimer,ViewConfiguration.get(getContext()).getLongPressTimeout());
            }
        }
    }
    private void cancelHoldTimer() {
        removeCallbacks(holdTimer);
        holdKey=null; holdOpts=null; holdSettings=false;
        if(downEvent!=null) { downEvent.recycle(); downEvent=null; }
    }
    private void cancelHold() { cancelHoldTimer(); holding=false; holdSel=-1; invalidate(); }
    private void fireHold() {
        if(holdKey==null) return;
        holding=true; holdSel=0;
        if(downEvent!=null) cancelChild(downEvent);
        cancelTrace();
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        Rect r=bounds(holdKey);
        cellH=40*density;
        if(holdSettings) {
            cellW=Math.max(r.width(), 40*density);
            float left=Math.max(0, Math.min(getWidth()-cellW, r.exactCenterX()-cellW/2f));
            float top=Math.max(r.top-cellH-2*density, -getTop());
            popup.set(left, top, left+cellW, top+cellH);
        } else {
            cellW=r.width();
            float w=cellW*holdOpts.length, left=r.left;
            if(left+w>getWidth()) left=Math.max(0,getWidth()-w);
            float top=Math.max(r.top-cellH-2*density,-getTop());
            popup.set(left,top,left+w,top+cellH);
        }
        invalidate();
    }
    private boolean handleHold(MotionEvent e,int action) {
        int idx=e.findPointerIndex(pointer);
        if(action==MotionEvent.ACTION_MOVE && idx>=0) {
            float px=e.getX(idx)+rawOffsetX(e), py=e.getY(idx)+rawOffsetY(e);
            if(holdSettings) {
                holdSel=py>=popup.top-cellH && py<=popup.bottom+cellH
                    && px>=popup.left-cellW && px<=popup.right+cellW ? 0 : -1;
            } else {
                holdSel=py>=popup.top-cellH && py<=popup.bottom+cellH
                    ? Math.min(holdOpts.length-1,Math.max(0,(int)((px-popup.left)/cellW))) : -1;
            }
            invalidate();
            return true;
        }
        if(action==MotionEvent.ACTION_UP) {
            boolean openSettings=holdSettings && holdSel==0;
            String pick=!holdSettings && holdOpts!=null && holdSel>=0 && holdSel<holdOpts.length
                ? holdOpts[holdSel] : null;
            cancelHold();
            if(openSettings) listener.onOpenSettings();
            else if(pick!=null) listener.onHoldChoice(pick);
            return true;
        }
        if(action==MotionEvent.ACTION_CANCEL || action==MotionEvent.ACTION_POINTER_DOWN) { cancelHold(); return true; }
        return true;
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
        if(holding) return handleHold(e,action);
        if(holdKey!=null) {
            if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL
                    || action==MotionEvent.ACTION_POINTER_DOWN) cancelHoldTimer();
            else if(action==MotionEvent.ACTION_MOVE) {
                int idx=e.findPointerIndex(pointer);
                if(idx>=0) {
                    float px=e.getX(idx)+rawOffsetX(e), py=e.getY(idx)+rawOffsetY(e);
                    Rect r=bounds(holdKey);
                    if(px<r.left-slopPx || py<r.top-slopPx || px>=r.right+slopPx || py>=r.bottom+slopPx)
                        cancelHoldTimer();
                }
            }
        }
        if (action==MotionEvent.ACTION_DOWN) {
            begin(e);
            armHold(e);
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
                cancelHoldTimer();
                SwipeStatus.set(getContext(), R.string.settings_swipe_captured);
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
            if(points.size()>2) SwipeStatus.set(getContext(), R.string.settings_swipe_uncaptured);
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
        cancelHold();
        super.onDetachedFromWindow();
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (swiping) canvas.drawPath(path, trail);
        if (!holding || (!holdSettings && holdOpts == null)) return;
        float radius=8*density;
        popupFill.setStyle(Paint.Style.FILL); popupFill.setColor(theme.kbPopupBg);
        canvas.drawRoundRect(popup,radius,radius,popupFill);
        if(holdSel>=0) {
            popupFill.setColor(theme.kbAccent);
            canvas.drawRoundRect(popup.left+holdSel*cellW,popup.top,
                popup.left+(holdSel+1)*cellW,popup.bottom,radius,radius,popupFill);
        }
        popupFill.setStyle(Paint.Style.STROKE); popupFill.setStrokeWidth(density);
        popupFill.setColor(theme.kbPopupStroke);
        canvas.drawRoundRect(popup,radius,radius,popupFill);
        if(holdSettings) {
            KeyIcons.drawGear(canvas, popupIcon, popup.centerX(), popup.centerY(),
                21.5f * density, holdSel == 0 ? theme.kbOnAccent : theme.kbInk, 1.65f);
            return;
        }
        popupText.setTextSize(18*density);
        float ty=popup.centerY()-(popupText.ascent()+popupText.descent())/2;
        for(int i=0;i<holdOpts.length;i++) {
            popupText.setColor(i==holdSel ? theme.kbOnAccent : theme.kbInk);
            canvas.drawText(holdOpts[i],popup.left+(i+.5f)*cellW,ty,popupText);
        }
    }
}
