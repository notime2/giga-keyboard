package com.dot.gigaime;

import android.graphics.Rect;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import java.util.LinkedHashMap;
import java.util.Map;

/** Receives the entire gesture even when the keyboard replaces its rows. */
final class HeldKeys {
    interface Action {
        boolean startHold();
        boolean validHold();
        long repeatDelete(int index);
        void moveCursor(int dir);
        void showQuickSymbols();
        void hideQuickSymbols(String choice);
        void endHold();
    }

    static final long DELETE_DELAY = 360, DELETE_INTERVAL = 76, SYMBOL_DELAY = 190;
    private final View board;
    private final Action action;
    private final int slop;
    private final float step;
    private final Map<View,String> symbols = new LinkedHashMap<>();
    private View deleteKey, quickKey, spaceKey, originalKey, highlighted;
    private Rect originalBounds;
    private boolean owns, deleting, repeating, expanded, spacing, cursorMode;
    private int pointer, repeats;
    private float x,y,downX,lastStep;
    private final int[] location = new int[2];
    private final Runnable timer = this::onTimer;

    HeldKeys(View board, Action action) {
        this.board=board; this.action=action;
        slop=ViewConfiguration.get(board.getContext()).getScaledTouchSlop();
        step=10*board.getResources().getDisplayMetrics().density;
    }
    void clearKeys() {
        highlight(null);
        deleteKey=null; quickKey=null; spaceKey=null; symbols.clear();
    }
    void deleteKey(View key) { deleteKey=key; }
    void quickKey(View key) { quickKey=key; }
    void spaceKey(View key) { spaceKey=key; }
    void symbolKey(View key,String text) { symbols.put(key,text); }
    boolean expanded() { return expanded; }

    private Rect bounds(View v) {
        v.getLocationOnScreen(location);
        return new Rect(location[0],location[1],location[0]+v.getWidth(),location[1]+v.getHeight());
    }
    private static boolean inside(Rect r,float x,float y,int delta) {
        return x>=r.left-delta && y>=r.top-delta && x<r.right+delta && y<r.bottom+delta;
    }
    private boolean hit(View view,float x,float y) {
        return view!=null && view.isShown() && view.isEnabled() && view.getWidth()>0 && inside(bounds(view),x,y,0);
    }
    private View chosen() {
        for(View view:symbols.keySet()) if(hit(view,x,y)) return view;
        return null;
    }
    private void highlight(View next) {
        if(highlighted==next) return;
        if(highlighted!=null) highlighted.setPressed(false);
        highlighted=next;
        if(highlighted!=null) highlighted.setPressed(true);
    }
    void refreshHighlight() { if(expanded) highlight(chosen()); }

    private void onTimer() {
        SwipeStatus.trace("held timer: owns="+owns+" original="+(originalKey!=null)+" valid="+action.validHold()+" deleting="+deleting);
        if(!owns || originalKey==null || !action.validHold()) {
            finish(null,false);
            return;
        }
        if(deleting) {
            repeating=true;
            long next=action.repeatDelete(repeats++);
            if(next>0) board.postDelayed(timer,next);
            else finish(null,false);
        } else {
            expanded=true;
            originalKey.setPressed(false);
            board.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            action.showQuickSymbols();
            SwipeStatus.trace("held quick page active, targets="+symbols.size());
            board.post(this::refreshHighlight);
        }
    }

    boolean handle(MotionEvent event) {
        int type=event.getActionMasked();
        if(type==MotionEvent.ACTION_DOWN) {
            cancel();
            owns=false; x=event.getRawX(); y=event.getRawY();
            View key=hit(deleteKey,x,y) ? deleteKey : hit(quickKey,x,y) ? quickKey : hit(spaceKey,x,y) ? spaceKey : null;
            if(SwipeStatus.debug) SwipeStatus.trace("held down: key="+(key==null ? "none" : key==deleteKey ? "delete" : key==spaceKey ? "space" : "123")+" raw="+x+","+y);
            if(key==null || !action.startHold()) return false;
            pointer=event.getPointerId(0); owns=true;
            originalKey=key; originalBounds=bounds(key); deleting=key==deleteKey; spacing=key==spaceKey;
            downX=x; repeats=0; cursorMode=false;
            key.setPressed(true);
            if(deleting) board.postDelayed(timer,DELETE_DELAY);
            else if(key==quickKey) board.postDelayed(timer,SYMBOL_DELAY);
            return true;
        }
        if(!owns) return false;
        if(type==MotionEvent.ACTION_CANCEL || type==MotionEvent.ACTION_POINTER_DOWN ||
                event.findPointerIndex(pointer)<0 || !action.validHold()) {
            finish(null,false);
            if(type==MotionEvent.ACTION_CANCEL || type==MotionEvent.ACTION_UP) owns=false;
            return true;
        }
        // Single pointer is guaranteed; multi-touch disarms the entire stream.
        x=event.getRawX(); y=event.getRawY();
        if(type==MotionEvent.ACTION_MOVE) {
            if(spacing) {
                if(!cursorMode && Math.abs(x-downX)>slop) {
                    cursorMode=true; lastStep=x;
                    if(originalKey!=null) originalKey.setPressed(false);
                }
                if(cursorMode) {
                    float dx=x-lastStep;
                    while(Math.abs(dx)>=step) {
                        int dir=dx>0 ? 1 : -1;
                        action.moveCursor(dir);
                        lastStep+=dir*step; dx=x-lastStep;
                    }
                } else if(originalKey!=null && !inside(originalBounds,x,y,slop)) finish(null,false);
            }
            else if(expanded) refreshHighlight();
            else if(originalKey!=null && !inside(originalBounds,x,y,slop)) finish(null,false);
        } else if(type==MotionEvent.ACTION_UP) {
            if(expanded) finish(symbols.get(chosen()),false);
            else {
                boolean tap=originalKey!=null && !repeating && !cursorMode && inside(originalBounds,x,y,slop);
                finish(null,tap);
            }
            owns=false;
        }
        return true;
    }
    private void finish(String choice,boolean tap) {
        board.removeCallbacks(timer);
        SwipeStatus.trace("held end: expanded="+expanded+" chosen="+(choice!=null)+" tap="+tap);
        View original=originalKey;
        boolean wasExpanded=expanded;
        originalKey=null; originalBounds=null; expanded=false; deleting=false; repeating=false;
        spacing=false; cursorMode=false;
        if(original!=null) original.setPressed(false);
        highlight(null);
        if(wasExpanded) action.hideQuickSymbols(choice);
        else if(tap && original!=null && action.validHold()) original.performClick();
        action.endHold();
    }
    void cancel() { if(originalKey!=null || expanded) finish(null,false); }
}
