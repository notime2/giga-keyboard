package com.dot.gigaime;

import android.graphics.Rect;
import android.os.SystemClock;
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
        int startDeleteSwipe();
        boolean previewDelete(int count);
        void endDeleteSwipe(boolean commit);
        void moveCursor(int dir);
        void showQuickSymbols();
        void hideQuickSymbols(String choice);
        void endHold();
    }

    static final long DELETE_DELAY = 360, DELETE_INTERVAL = 76, SYMBOL_DELAY = 190;
    private static final long SPACE_HOLD_MS = 250;
    private enum SpaceMode { NONE, TAP, SWIPE, CURSOR }
    private enum DeleteMode { NONE, TAP, SWIPE, REPEAT }
    private final SwipeBoard board;
    private final Action action;
    private final int slop;
    private final float step, swipeDistance;
    private final Map<View,String> symbols = new LinkedHashMap<>();
    private View deleteKey, quickKey, spaceKey, languageKey, originalKey, highlighted;
    private Rect originalBounds;
    private boolean owns, expanded;
    private SpaceMode spaceMode=SpaceMode.NONE;
    private DeleteMode deleteMode=DeleteMode.NONE;
    private boolean deleteSwipeEnabled;
    private int deleteLimit, deleteCount;
    private float deleteStep;
    private int pointer, repeats;
    private float x,y,downX,downY,lastStep;
    private final int[] location = new int[2];
    private final Runnable timer = this::onTimer;

    HeldKeys(SwipeBoard board, Action action) {
        this.board=board; this.action=action;
        slop=ViewConfiguration.get(board.getContext()).getScaledTouchSlop();
        float density=board.getResources().getDisplayMetrics().density;
        step=10*density;
        swipeDistance=32*density;
    }
    void clearKeys() {
        highlight(null);
        deleteKey=null; quickKey=null; spaceKey=null; languageKey=null; symbols.clear();
    }
    void deleteKey(View key, boolean swipeEnabled) { deleteKey=key; deleteSwipeEnabled=swipeEnabled; }
    void quickKey(View key) { quickKey=key; }
    void spaceKey(View key, View language) { spaceKey=key; languageKey=language; }
    void symbolKey(View key,String text) { symbols.put(key,text); }
    boolean expanded() { return expanded; }
    boolean canTapSpace() { return spaceMode==SpaceMode.TAP && originalKey!=null && action.validHold(); }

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
        SwipeStatus.trace("held timer: owns="+owns+" original="+(originalKey!=null)+" valid="+action.validHold()+" delete="+deleteMode);
        if(!owns || originalKey==null || !action.validHold()) {
            finish(null,null);
            return;
        }
        if(spaceMode!=SpaceMode.NONE) {
            if(spaceMode==SpaceMode.TAP) {
                board.showCursorHint(originalKey);
                board.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            }
        } else if(deleteMode!=DeleteMode.NONE) {
            if(deleteMode==DeleteMode.SWIPE) return;
            deleteMode=DeleteMode.REPEAT;
            long next=action.repeatDelete(repeats++);
            if(next>0) board.postDelayed(timer,next);
            else finish(null,null);
        } else {
            expanded=true;
            originalKey.setPressed(false);
            board.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            action.showQuickSymbols();
            SwipeStatus.trace("held quick page active, targets="+symbols.size());
            board.post(this::refreshHighlight);
        }
    }

    boolean handle(MotionEvent event, View downKey) {
        int type=event.getActionMasked();
        if(type==MotionEvent.ACTION_DOWN) {
            cancel();
            owns=false; x=event.getRawX(); y=event.getRawY();
            View key = downKey != null && (downKey == deleteKey || downKey == quickKey || downKey == spaceKey)
                ? downKey : null;
            if(SwipeStatus.debug) SwipeStatus.trace("held down: key="+(key==null ? "none" : key==deleteKey ? "delete" : key==spaceKey ? "space" : "123")+" raw="+x+","+y);
            if(key==null || !action.startHold()) return false;
            pointer=event.getPointerId(0); owns=true;
            originalKey=key; originalBounds=bounds(key);
            deleteMode=key==deleteKey ? DeleteMode.TAP : DeleteMode.NONE;
            spaceMode=key==spaceKey ? SpaceMode.TAP : SpaceMode.NONE;
            downX=x; downY=y; repeats=0;
            key.setPressed(true);
            if(deleteMode==DeleteMode.TAP) board.postDelayed(timer,DELETE_DELAY);
            else if(key==quickKey) board.postDelayed(timer,SYMBOL_DELAY);
            else if(key==spaceKey) {
                long remaining=event.getDownTime()+SPACE_HOLD_MS-SystemClock.uptimeMillis();
                board.postDelayed(timer,Math.max(0,remaining));
            }
            return true;
        }
        if(!owns) return false;
        if(type==MotionEvent.ACTION_CANCEL || type==MotionEvent.ACTION_POINTER_DOWN ||
                (type==MotionEvent.ACTION_UP && (event.getFlags() & MotionEvent.FLAG_CANCELED)!=0) ||
                event.findPointerIndex(pointer)<0 || !action.validHold()) {
            finish(null,null);
            if(type==MotionEvent.ACTION_CANCEL || type==MotionEvent.ACTION_UP) owns=false;
            return true;
        }
        // Single pointer is guaranteed; multi-touch disarms the entire stream.
        x=event.getRawX(); y=event.getRawY();
        if(spaceMode!=SpaceMode.NONE) {
            handleSpace(event);
        } else if(deleteMode!=DeleteMode.NONE) {
            handleDelete(type);
        } else if(type==MotionEvent.ACTION_MOVE) {
            if(expanded) refreshHighlight();
            else if(originalKey!=null && !inside(originalBounds,x,y,slop)) finish(null,null);
        } else if(type==MotionEvent.ACTION_UP) {
            if(expanded) finish(symbols.get(chosen()),null);
            else {
                boolean tap=originalKey!=null && inside(originalBounds,x,y,slop);
                finish(null,tap ? originalKey : null);
            }
        }
        if(type==MotionEvent.ACTION_UP) owns=false;
        return true;
    }

    private void handleDelete(int type) {
        float left=downX-x;
        // Once the finger starts sliding, neither a pause nor a return to the key may delete a character.
        if(deleteSwipeEnabled && deleteMode==DeleteMode.TAP && left>slop) {
            board.removeCallbacks(timer);
            deleteMode=DeleteMode.SWIPE;
            originalKey.setPressed(false);
        }
        if(deleteMode==DeleteMode.SWIPE) {
            boolean horizontal=left>=2*Math.abs(y-downY);
            if(deleteLimit==0 && horizontal && left>slop) {
                deleteLimit=action.startDeleteSwipe();
                if(deleteLimit==0) {
                    finish(null,null);
                    return;
                }
                deleteStep=board.getWidth()/(DeleteRule.MAX_STEPS+1f);
                board.showDeleteRuler(originalBounds,deleteStep,deleteLimit);
            }
            if(deleteLimit>0) {
                float distance=horizontal ? left : 0;
                int next=x>=originalBounds.left ? 0 : Math.min(deleteLimit,
                    DeleteRule.swipeCount(distance,swipeDistance,deleteStep,deleteCount));
                if(next!=deleteCount) {
                    if(!action.previewDelete(next)) {
                        finish(null,null);
                        return;
                    }
                    deleteCount=next;
                    if(type!=MotionEvent.ACTION_UP) board.vibrateOnPress();
                }
                board.moveDeleteRuler(distance);
            }
            if(type==MotionEvent.ACTION_UP) finish(null,null,deleteCount>0);
        } else if(!inside(originalBounds,x,y,slop)) {
            finish(null,null);
        } else if(type==MotionEvent.ACTION_UP) {
            finish(null,deleteMode==DeleteMode.TAP ? originalKey : null);
        }
    }

    private void handleSpace(MotionEvent event) {
        float dx=Math.abs(x-downX);
        // Lock the gesture on the first deliberate movement, even if the finger lifts much later.
        if(spaceMode==SpaceMode.TAP && dx>slop) {
            board.removeCallbacks(timer);
            boolean held=event.getEventTime()-event.getDownTime()>=SPACE_HOLD_MS;
            spaceMode=languageKey!=null && !held ? SpaceMode.SWIPE : SpaceMode.CURSOR;
            if(spaceMode==SpaceMode.CURSOR) board.showCursorHint(originalKey);
            else board.hideCursorHint();
            lastStep=x;
            originalKey.setPressed(false);
        }
        if(spaceMode==SpaceMode.TAP && !inside(originalBounds,x,y,slop)) {
            finish(null,null);
        } else if(event.getActionMasked()==MotionEvent.ACTION_UP) {
            View click=spaceMode==SpaceMode.TAP ? originalKey : null;
            if(spaceMode==SpaceMode.SWIPE && dx>=swipeDistance && dx>=2*Math.abs(y-downY)) click=languageKey;
            finish(null,click);
        } else if(spaceMode==SpaceMode.CURSOR) {
            while(Math.abs(x-lastStep)>=step) {
                int dir=x>lastStep ? 1 : -1;
                action.moveCursor(dir);
                lastStep+=dir*step;
            }
        }
    }

    private void finish(String choice,View click) {
        finish(choice,click,false);
    }

    private void finish(String choice,View click,boolean commitDelete) {
        board.removeCallbacks(timer);
        if(spaceMode!=SpaceMode.NONE) board.hideCursorHint();
        SwipeStatus.trace("held end: expanded="+expanded+" chosen="+(choice!=null)+" tap="+(click!=null));
        View original=originalKey;
        boolean wasExpanded=expanded;
        originalKey=null; originalBounds=null; expanded=false;
        deleteMode=DeleteMode.NONE;
        spaceMode=SpaceMode.NONE;
        if(original!=null) original.setPressed(false);
        highlight(null);
        if(deleteLimit>0) {
            deleteLimit=deleteCount=0;
            board.hideDeleteRuler();
            action.endDeleteSwipe(commitDelete);
        }
        if(wasExpanded) action.hideQuickSymbols(choice);
        else if(click!=null && action.validHold()) click.performClick();
        action.endHold();
    }
    void cancel() { if(originalKey!=null || expanded) finish(null,null); }
}
