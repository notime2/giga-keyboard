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
        boolean repeatDelete();
        void showQuickSymbols();
        void hideQuickSymbols(String choice);
        void endHold();
    }

    private static final long DELETE_DELAY = 360, DELETE_INTERVAL = 76, SYMBOL_DELAY = 190;
    private final View board;
    private final Action action;
    private final int slop;
    private final Map<View,String> symbols = new LinkedHashMap<>();
    private View deleteKey, quickKey, originalKey, highlighted;
    private Rect originalBounds;
    private boolean owns, deleting, repeating, expanded;
    private int pointer;
    private float x,y;
    private final int[] location = new int[2];
    private final Runnable timer = this::onTimer;

    HeldKeys(View board, Action action) {
        this.board=board; this.action=action;
        slop=ViewConfiguration.get(board.getContext()).getScaledTouchSlop();
    }
    void clearKeys() {
        highlight(null);
        deleteKey=null; quickKey=null; symbols.clear();
    }
    void deleteKey(View key) { deleteKey=key; }
    void quickKey(View key) { quickKey=key; }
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
            if(action.repeatDelete()) board.postDelayed(timer,DELETE_INTERVAL);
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
            View key=hit(deleteKey,x,y) ? deleteKey : hit(quickKey,x,y) ? quickKey : null;
            if(SwipeStatus.debug) SwipeStatus.trace("held down: key="+(key==null ? "none" : key==deleteKey ? "delete" : "123")+" raw="+x+","+y);
            if(key==null || !action.startHold()) return false;
            pointer=event.getPointerId(0); owns=true;
            originalKey=key; originalBounds=bounds(key); deleting=key==deleteKey;
            key.setPressed(true);
            board.postDelayed(timer,deleting ? DELETE_DELAY : SYMBOL_DELAY);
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
            if(expanded) refreshHighlight();
            else if(originalKey!=null && !inside(originalBounds,x,y,slop)) finish(null,false);
        } else if(type==MotionEvent.ACTION_UP) {
            if(expanded) finish(symbols.get(chosen()),false);
            else {
                boolean tap=originalKey!=null && !repeating && inside(originalBounds,x,y,slop);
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
        if(original!=null) original.setPressed(false);
        highlight(null);
        if(wasExpanded) action.hideQuickSymbols(choice);
        else if(tap && original!=null && action.validHold()) original.performClick();
        action.endHold();
    }
    void cancel() { if(originalKey!=null || expanded) finish(null,false); }
}
