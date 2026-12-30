package com.dot.gigaime;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Handles swipe typing and press-and-slide choices while leaving ordinary taps to the keys. */
final class SwipeBoard extends LinearLayout {
    interface Listener {
        void onLetterDown(char key);
        void onSwipeStart();
        void onSwipe(List<SwipeDecoder.Point> trace, Map<Character, SwipeDecoder.Point> keyCenters);
        void onKeyboardLayout(Map<Character, SwipeDecoder.Point> keyCenters);
        void onHoldChoice(String text);
        void onOverlappingTap(char key);
        void onOpenSettings();
    }

    static final class BoardGeometry {
        final int boardWidth, boardHeight;
        final float pitchX, pitchY;
        final Rect spaceRect;
        final char[] letters;
        final Rect[] keyCaps;
        final int[] keyRows;

        BoardGeometry(int boardWidth, int boardHeight, float pitchX, float pitchY,
                Rect spaceRect, char[] letters, Rect[] keyCaps, int[] keyRows) {
            this.boardWidth = boardWidth;
            this.boardHeight = boardHeight;
            this.pitchX = pitchX;
            this.pitchY = pitchY;
            this.spaceRect = spaceRect;
            this.letters = letters;
            this.keyCaps = keyCaps;
            this.keyRows = keyRows;
        }
    }

    private static final long TAP_MAX_AGE_MS = 1500L;
    private final Listener listener;
    private final HeldKeys held;
    private Runnable keyPulse;
    private int symbolHoldMs;
    private final LinkedHashMap<Character, View> letters = new LinkedHashMap<>();
    private final HashMap<Character, Integer> letterRows = new HashMap<>();
    private final Map<View, String[]> holdKeys = new HashMap<>();
    private static final int[] HOLD_ACTIONS = {AccessibilityNodeInfo.ACTION_LONG_CLICK,
        R.id.hold_option_2, R.id.hold_option_3, R.id.hold_option_4, R.id.hold_option_5};
    private final AccessibilityDelegate holdAccessibility = new AccessibilityDelegate() {
        @Override public void onInitializeAccessibilityNodeInfo(View key, AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(key, info);
            String[] options = holdKeys.get(key);
            if (options == null) return;
            info.setLongClickable(true);
            for (int i=0; i<options.length && i<HOLD_ACTIONS.length; i++)
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(HOLD_ACTIONS[i], options[i]));
        }
        @Override public boolean performAccessibilityAction(View key, int action, Bundle args) {
            String[] options = holdKeys.get(key);
            if (options != null) {
                for (int i=0; i<options.length && i<HOLD_ACTIONS.length; i++) {
                    if (action == HOLD_ACTIONS[i]) {
                        listener.onHoldChoice(options[i]);
                        return true;
                    }
                }
            }
            return super.performAccessibilityAction(key, action, args);
        }
    };
    private final ArrayList<SwipeDecoder.Point> points = new ArrayList<>();
    private final Paint trail = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float density;
    private final GlideMotion motion;
    private final int slopPx;
    private boolean captured, swiping, enabled = true;
    private final ArrayList<PendingTap> overlapping = new ArrayList<>(2);
    private int pointer;
    private float lastX, lastY;
    private float lastDownX, lastDownY;
    private float lastTapX, lastTapY;
    private boolean hasLastTap;
    private long lastTapAt;
    private float lastSpaceTapX, lastSpaceTapY;
    private boolean hasLastSpaceTap, spaceTouchActive;
    private long lastSpaceTapAt;
    private View holdKey, settingsKey, spaceKey;
    private String[] holdOpts;
    private int holdSel = -1, holdDefault;
    private boolean holding, holdSettings;
    private MotionEvent downEvent;
    private final RectF popup = new RectF();
    private float cellW, cellH, holdKeyBottom;
    private final Runnable holdTimer = this::fireHold;
    private final Paint popupFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint popupText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint popupIcon = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final KeyLift preview;
    private int reservedRight;
    private final Paint cursorText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF cursorBadge = new RectF();
    private View cursorKey;
    private CharSequence spaceDescription;
    private String cursorLabel;
    private long cursorShownAt;
    private DeleteRuler deleteRuler;
    private ThemePalette theme;

    SwipeBoard(Context context, ThemePalette theme, Listener listener, HeldKeys.Action heldAction) {
        super(context);
        this.theme = theme;
        this.listener = listener;
        this.held=new HeldKeys(this,heldAction);
        syncPressSettings();
        setOrientation(VERTICAL);
        density = getResources().getDisplayMetrics().density;
        preview = new KeyLift(getResources());
        slopPx = ViewConfiguration.get(context).getScaledTouchSlop();
        motion = new GlideMotion(Math.max(slopPx, 8 * density));
        popupText.setTextAlign(Paint.Align.CENTER);
        cursorText.setTextAlign(Paint.Align.CENTER);
        cursorText.setTextSize(15*density);
        cursorText.setFakeBoldText(true);
        trail.setColor(theme.kbSwipeTrail); trail.setStrokeWidth(4*density);
        trail.setStyle(Paint.Style.STROKE); trail.setStrokeCap(Paint.Cap.ROUND);
        trail.setStrokeJoin(Paint.Join.ROUND);
    }
    void syncPressSettings() {
        int pulseMs = SwipePrefs.KEY_VIBRATION.activeMillis(getContext());
        keyPulse = KeyVibration.pulse(this, pulseMs);
        // Both popup and HeldKeys long presses use this view. Cursor steps use the root view.
        setHapticFeedbackEnabled(pulseMs == 0);
        symbolHoldMs = SwipePrefs.SYMBOL_HOLD.activeMillis(getContext());
    }
    void vibrateOnPress() { keyPulse.run(); }
    void setTheme(ThemePalette next) {
        hidePreview();
        this.theme = next;
        trail.setColor(next.kbSwipeTrail);
        invalidate();
    }
    void setSwipeEnabled(boolean enabled) { this.enabled = enabled; if (!enabled) cancelTrace(); }
    void resetLetters() {
        cancelTrace();
        letters.clear();
        letterRows.clear();
        holdKeys.clear();
        settingsKey = null;
        spaceKey = null;
        spaceTouchActive = false;
        hasLastTap = false;
        hasLastSpaceTap = false;
        held.clearKeys();
        cancelHold();
    }
    void holdDelete(View key) { held.deleteKey(key, SwipePrefs.swipeDeleteWord(getContext())); }
    void holdSpace(View key, View languageKey) { spaceKey = key; held.spaceKey(key, languageKey); }
    void holdSymbols(View key) { held.quickKey(key); }
    void holdSettings(View key) { settingsKey = key; }
    void quickSymbol(View key,String symbol) { held.symbolKey(key,symbol); }
    void cancelHeld() {
        hidePreview();
        overlapping.clear();
        spaceTouchActive = false;
        hasLastSpaceTap = false;
        held.cancel();
        cancelHold();
    }
    void addLetter(char c, View key) { addLetter(c, -1, key); }
    void addLetter(char c, int row, View key) {
        letters.put(c, key);
        if (row >= 0) letterRows.put(c, row);
        else letterRows.remove(c);
    }
    void holdCharacters(View key, String[] options) {
        holdKeys.put(key, options);
        key.setAccessibilityDelegate(holdAccessibility);
    }
    void cancelTrace() {
        motion.reset(); swiping = false;
        points.clear(); path.reset(); invalidate();
    }

    float lastDownX() { return lastDownX; }
    float lastDownY() { return lastDownY; }

    boolean consumeLastTap(float[] outXY) {
        if (!hasLastTap) return false;
        hasLastTap = false;
        if (SystemClock.uptimeMillis() - lastTapAt > TAP_MAX_AGE_MS) return false;
        if (outXY != null && outXY.length >= 2) {
            outXY[0] = lastTapX;
            outXY[1] = lastTapY;
        }
        return true;
    }

    boolean consumeLastSpaceTap(float[] outXY) {
        if (!hasLastSpaceTap) return false;
        hasLastSpaceTap = false;
        if (SystemClock.uptimeMillis() - lastSpaceTapAt > TAP_MAX_AGE_MS) return false;
        if (outXY != null && outXY.length >= 2) {
            outXY[0] = lastSpaceTapX;
            outXY[1] = lastSpaceTapY;
        }
        return true;
    }

    BoardGeometry boardGeometry() {
        int bw = getWidth(), bh = getHeight();
        int[] boardLoc = new int[2], childLoc = new int[2];
        getLocationOnScreen(boardLoc);
        Rect spRect = null;
        if (spaceKey != null && spaceKey.isShown() && spaceKey.getWidth() > 0 && spaceKey.getHeight() > 0) {
            Rect sr = boundsFrom(spaceKey, boardLoc, childLoc);
            if (!sr.isEmpty()) spRect = sr;
        }
        if (bw <= 0 || bh <= 0 || letters.isEmpty()) {
            return new BoardGeometry(bw, bh, 0f, 0f, spRect, new char[0], new Rect[0], new int[0]);
        }
        int cap = letters.size();
        char[] rawLetters = new char[cap];
        Rect[] rawCaps = new Rect[cap];
        int[] rawRows = new int[cap];
        int n = 0;
        boolean missingRow = false;
        for (Map.Entry<Character, View> entry : letters.entrySet()) {
            View v = entry.getValue();
            if (v == null || v.getWidth() <= 0 || v.getHeight() <= 0) continue;
            Rect r = boundsFrom(v, boardLoc, childLoc);
            if (r.isEmpty()) continue;
            rawLetters[n] = entry.getKey();
            rawCaps[n] = r;
            Integer explicit = letterRows.get(entry.getKey());
            if (explicit != null) {
                rawRows[n] = explicit;
            } else {
                rawRows[n] = -1;
                missingRow = true;
            }
            n++;
        }
        if (n == 0) {
            return new BoardGeometry(bw, bh, 0f, 0f, spRect, new char[0], new Rect[0], new int[0]);
        }
        final char[] outLetters = n == cap ? rawLetters : Arrays.copyOf(rawLetters, n);
        final Rect[] outCaps = n == cap ? rawCaps : Arrays.copyOf(rawCaps, n);
        final int[] outRows = n == cap ? rawRows : Arrays.copyOf(rawRows, n);

        if (missingRow) {
            Integer[] byY = new Integer[n];
            for (int i = 0; i < n; i++) byY[i] = i;
            Arrays.sort(byY, (a, b) -> Float.compare(outCaps[a].exactCenterY(), outCaps[b].exactCenterY()));
            int row = 0, bandCount = 1;
            float bandY = outCaps[byY[0]].exactCenterY();
            if (outRows[byY[0]] < 0) outRows[byY[0]] = 0;
            for (int k = 1; k < n; k++) {
                int idx = byY[k];
                float cy = outCaps[idx].exactCenterY();
                float tol = Math.max(1f, outCaps[idx].height() * 0.5f);
                if (Math.abs(cy - bandY) > tol) {
                    row++;
                    bandY = cy;
                    bandCount = 1;
                } else {
                    bandY = (bandY * bandCount + cy) / (++bandCount);
                }
                if (outRows[idx] < 0) outRows[idx] = row;
            }
        }

        int maxRow = 0;
        for (int i = 0; i < n; i++) if (outRows[i] > maxRow) maxRow = outRows[i];

        float pitchX = rowPitchX(outCaps, outRows, 1);
        if (pitchX <= 0f) pitchX = rowPitchX(outCaps, outRows, 0);
        if (pitchX <= 0f) {
            for (int r = 2; r <= maxRow && pitchX <= 0f; r++) pitchX = rowPitchX(outCaps, outRows, r);
        }
        if (pitchX <= 0f) {
            float[] widths = new float[n];
            for (int i = 0; i < n; i++) widths[i] = outCaps[i].width();
            pitchX = median(widths, n);
        }

        float[] rowSumY = new float[maxRow + 1];
        int[] rowCnt = new int[maxRow + 1];
        for (int i = 0; i < n; i++) {
            int r = outRows[i];
            if (r >= 0) {
                rowSumY[r] += outCaps[i].exactCenterY();
                rowCnt[r]++;
            }
        }
        float[] rowCenters = new float[maxRow + 1];
        int rc = 0;
        for (int r = 0; r <= maxRow; r++) {
            if (rowCnt[r] > 0) rowCenters[rc++] = rowSumY[r] / rowCnt[r];
        }
        float pitchY = 0f;
        if (rc >= 2) {
            Arrays.sort(rowCenters, 0, rc);
            float[] dy = new float[rc - 1];
            int dc = 0;
            for (int i = 1; i < rc; i++) {
                float diff = rowCenters[i] - rowCenters[i - 1];
                if (diff > 0f) dy[dc++] = diff;
            }
            pitchY = median(dy, dc);
        }
        if (pitchY <= 0f) {
            float[] heights = new float[n];
            for (int i = 0; i < n; i++) heights[i] = outCaps[i].height();
            pitchY = median(heights, n);
        }

        return new BoardGeometry(bw, bh, pitchX, pitchY, spRect, outLetters, outCaps, outRows);
    }

    private static float rowPitchX(Rect[] caps, int[] rows, int targetRow) {
        float[] xs = new float[caps.length];
        int count = 0;
        for (int i = 0; i < caps.length; i++) {
            if (rows[i] == targetRow) xs[count++] = caps[i].exactCenterX();
        }
        if (count < 2) return 0f;
        Arrays.sort(xs, 0, count);
        float[] dx = new float[count - 1];
        int dc = 0;
        for (int i = 1; i < count; i++) {
            float diff = xs[i] - xs[i - 1];
            if (diff > 0f) dx[dc++] = diff;
        }
        return median(dx, dc);
    }

    private static float median(float[] values, int len) {
        if (len <= 0) return 0f;
        Arrays.sort(values, 0, len);
        return (len & 1) == 1 ? values[len / 2] : 0.5f * (values[len / 2 - 1] + values[len / 2]);
    }

    private static Rect boundsFrom(View v, int[] boardLoc, int[] childLoc) {
        v.getLocationOnScreen(childLoc);
        int x = childLoc[0] - boardLoc[0], y = childLoc[1] - boardLoc[1];
        return new Rect(x, y, x + v.getWidth(), y + v.getHeight());
    }

    private Rect bounds(View v) {
        // Touch dispatch, nested weighted rows and the IME window must use the same origin.
        int[] window=new int[2], child=new int[2];
        getLocationOnScreen(window);
        return boundsFrom(v, window, child);
    }
    private float rawOffsetX(MotionEvent e) {
        int[] board=new int[2]; getLocationOnScreen(board);
        return e.getRawX()-e.getX(0)-board[0];
    }
    private float rawOffsetY(MotionEvent e) {
        int[] board=new int[2]; getLocationOnScreen(board);
        return e.getRawY()-e.getY(0)-board[1];
    }
    // Measure to the edges so a wide key such as Space gets its share of the gap.
    // A tie goes to the first key in layout order.
    private View pressTarget(float x, float y) {
        if (x < 0 || y < 0 || x >= getWidth() || y >= getHeight()) return null;
        View nearest = null;
        float best = Float.POSITIVE_INFINITY;
        for (int i = 0; i < getChildCount(); i++) {
            LinearLayout row = (LinearLayout) getChildAt(i);
            if (row.getVisibility() != VISIBLE) continue;
            float rx = x - row.getLeft(), ry = y - row.getTop();
            for (int j = 0; j < row.getChildCount(); j++) {
                View key = row.getChildAt(j);
                if (key.getVisibility() != VISIBLE || key.getWidth() == 0 || key.getHeight() == 0) continue;
                if (rx >= key.getLeft() && rx < key.getRight() && ry >= key.getTop() && ry < key.getBottom())
                    return key.isEnabled() ? key : null;
                if (!key.isEnabled()) continue;
                float dx = Math.max(0, Math.max(key.getLeft() - rx, rx - key.getRight()));
                float dy = Math.max(0, Math.max(key.getTop() - ry, ry - key.getBottom()));
                float distance = dx * dx + dy * dy;
                if (distance < best) {
                    nearest = key;
                    best = distance;
                }
            }
        }
        return nearest;
    }

    private char letterFor(View key) {
        for (Map.Entry<Character, View> entry : letters.entrySet())
            if (entry.getValue() == key) return entry.getKey();
        return 0;
    }

    private boolean dispatchKeyDown(MotionEvent e, View key) {
        if (key == null) return super.dispatchTouchEvent(e);
        Rect r = bounds(key);
        if (r.contains((int)e.getX(), (int)e.getY())) return super.dispatchTouchEvent(e);
        // Only Android's initial child lookup needs a point inside the key. Keep real
        // coordinates for swipe traces, tap correction and all subsequent events.
        MotionEvent down = MotionEvent.obtain(e);
        down.setLocation(Math.max(r.left, Math.min(lastDownX, r.right - 1)),
                         Math.max(r.top, Math.min(lastDownY, r.bottom - 1)));
        try { return super.dispatchTouchEvent(down); }
        finally { down.recycle(); }
    }
    private void recordTap(MotionEvent e, int index) {
        if ((e.getFlags() & MotionEvent.FLAG_CANCELED) != 0 || index < 0 || index >= e.getPointerCount()) {
            hasLastTap = false;
            return;
        }
        rememberTap(false, e.getX(index) + rawOffsetX(e), e.getY(index) + rawOffsetY(e));
    }

    private void rememberTap(boolean space, float x, float y) {
        if (space) {
            lastSpaceTapX = x;
            lastSpaceTapY = y;
            lastSpaceTapAt = SystemClock.uptimeMillis();
            hasLastSpaceTap = true;
        } else {
            lastTapX = x;
            lastTapY = y;
            lastTapAt = SystemClock.uptimeMillis();
            hasLastTap = true;
        }
    }
    private char swipeLetterAt(float x,float y) {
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
    private void begin(MotionEvent e, View target) {
        cancelTrace(); captured = false;
        pointer = e.getPointerId(0);
        lastX=lastDownX; lastY=lastDownY;
        char key = letterFor(target);
        motion.down(lastX,lastY,key,enabled && getWidth()>0);
        if (key != 0) listener.onLetterDown(key);
        SwipeStatus.trace("down: board enabled="+enabled+" armed="+motion.armed()+" letters="+letters.size()+" width="+getWidth());
        if(SwipeStatus.debug) {
            View sample=letters.get('д');
            SwipeStatus.trace("test coordinates converted "+lastX+","+lastY+" local "+e.getX()+","+e.getY()+
                " reference bounds "+(sample==null ? "-" : bounds(sample)));
        }
        if (motion.armed()) {
            points.add(new SwipeDecoder.Point(lastX,lastY,0)); path.moveTo(lastX,lastY);
        }
    }
    private boolean add(float x, float y, long elapsedMs) {
        float dx=x-lastX, dy=y-lastY;
        if (points.size()<400 && dx*dx+dy*dy >= 2*density * 2*density) {
            int time = elapsedMs >= 0 && elapsedMs <= 8000 ? (int) elapsedMs : -1;
            points.add(new SwipeDecoder.Point(x,y,time)); path.lineTo(x,y); lastX=x; lastY=y;
        }
        return motion.update(x,y,swipeLetterAt(x,y));
    }
    private boolean sample(MotionEvent e,int index) {
        boolean crossed=false;
        float dx=rawOffsetX(e),dy=rawOffsetY(e);
        for(int h=0;h<e.getHistorySize();h++)
            crossed |= add(e.getHistoricalX(index,h)+dx,e.getHistoricalY(index,h)+dy,
                e.getHistoricalEventTime(h) - e.getDownTime());
        return add(e.getX(index)+dx,e.getY(index)+dy,e.getEventTime() - e.getDownTime()) || crossed;
    }
    private void cancelChild(MotionEvent e) {
        MotionEvent cancel = MotionEvent.obtain(e);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        try { super.dispatchTouchEvent(cancel); } finally { cancel.recycle(); }
    }
    void reservePreviewRight(int pixels) {
        if (reservedRight != pixels) hidePreview();
        reservedRight = pixels;
    }

    private void showPreview(View key, int pointerId) {
        String label = (String) key.getTag(R.id.key_preview_label);
        if (label == null) return;
        preview.show(this, bounds(key), label, pointerId, theme, reservedRight);
        invalidate();
    }

    private void releasePreview() {
        preview.release();
        invalidate();
    }

    // Swipes and long presses cancel the same child touch stream.
    void previewTouch(View key, MotionEvent e) {
        int action = e.getActionMasked();
        int id = e.getPointerId(0);
        if (action == MotionEvent.ACTION_DOWN) {
            showPreview(key, id);
        } else if (preview.owns(id)) {
            if (action == MotionEvent.ACTION_CANCEL || (e.getFlags() & MotionEvent.FLAG_CANCELED) != 0
                    || e.getX() < -slopPx || e.getX() >= key.getWidth() + slopPx
                    || e.getY() < -slopPx || e.getY() >= key.getHeight() + slopPx) {
                hidePreview();
            } else if (action == MotionEvent.ACTION_UP) {
                releasePreview();
            }
        }
    }

    private void hidePreview() {
        if (!preview.visible()) return;
        preview.cancel();
        invalidate();
    }

    private void armHold(MotionEvent e, View key) {
        if (key == null || (key != settingsKey && !holdKeys.containsKey(key))) return;
        holdKey = key;
        holdOpts = holdKeys.get(key);
        holdSettings = key == settingsKey;
        downEvent = MotionEvent.obtain(e);
        postDelayed(holdTimer, !holdSettings && symbolHoldMs > 0 ? symbolHoldMs : ViewConfiguration.getLongPressTimeout());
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
        hasLastTap=false;
        if(downEvent!=null) cancelChild(downEvent);
        cancelTrace();
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        Rect r=bounds(holdKey);
        holdKeyBottom=r.bottom;
        cellH=40*density;
        if(holdSettings) {
            cellW=Math.max(r.width(), 40*density);
            float left=Math.max(0, Math.min(getWidth()-cellW, r.exactCenterX()-cellW/2f));
            float top=Math.max(r.top-cellH-2*density, -getTop());
            popup.set(left, top, left+cellW, top+cellH);
        } else {
            cellW=r.width();
            float w=cellW*holdOpts.length, left=r.left;
            if(left+w>getWidth()) {
                // Grow left at the screen edge so the hinted choice stays above the held key.
                left=Math.max(0,r.right-w);
                holdOpts=holdOpts.clone();
                Collections.reverse(Arrays.asList(holdOpts));
                holdSel=holdOpts.length-1;
            }
            float top=Math.max(r.top-cellH-2*density,-getTop());
            popup.set(left,top,left+w,top+cellH);
        }
        holdDefault = holdSel;
        invalidate();
    }
    private boolean handleHold(MotionEvent e,int action) {
        int idx=e.findPointerIndex(pointer);
        if((action==MotionEvent.ACTION_MOVE || action==MotionEvent.ACTION_UP) && idx>=0) {
            float px=e.getX(idx)+rawOffsetX(e), py=e.getY(idx)+rawOffsetY(e);
            boolean inHeight=py>=popup.top-cellH && py<=Math.max(holdKeyBottom,popup.bottom+cellH);
            if(holdSettings) {
                holdSel=inHeight && px>=popup.left-cellW && px<=popup.right+cellW ? 0 : -1;
            } else if (py >= popup.bottom && pressTarget(px, py) == holdKey) {
                // The key's share of a gap may lie directly below the next popup option.
                holdSel = holdDefault;
            } else {
                holdSel=inHeight ? Math.min(holdOpts.length-1,Math.max(0,(int)((px-popup.left)/cellW))) : -1;
            }
            if(action==MotionEvent.ACTION_MOVE) {
                invalidate();
                return true;
            }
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
    // Keep the key identity across a shift redraw. Resolve its case when the tap is committed.
    private static final class PendingTap {
        final int pointer;
        final char key;
        final Rect bounds;
        boolean released, cancelled;
        float x, y;

        PendingTap(int pointer, char key, Rect bounds) {
            this.pointer = pointer;
            this.key = key;
            this.bounds = bounds;
        }
    }

    private PendingTap tapAt(int id, float x, float y) {
        View view = pressTarget(x, y);
        if (view == null) return null;
        char ch = view == spaceKey ? ' ' : letterFor(view);
        if (ch == 0) return null;
        Rect r = bounds(view);
        r.inset(-slopPx, -slopPx);
        return new PendingTap(id, ch, r);
    }

    private boolean handleOverlap(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) overlapping.clear();
        if (overlapping.isEmpty() && (action != MotionEvent.ACTION_POINTER_DOWN
                || e.getPointerCount() != 2 || holding || captured || letters.isEmpty())) return false;
        if (action == MotionEvent.ACTION_CANCEL) {
            overlapping.clear();
            return true;
        }
        float dx = rawOffsetX(e), dy = rawOffsetY(e);
        int index = e.getActionIndex();
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            PendingTap next = tapAt(e.getPointerId(index), e.getX(index)+dx, e.getY(index)+dy);
            if (overlapping.isEmpty()) {
                PendingTap first = tapAt(e.getPointerId(1-index), lastDownX, lastDownY);
                if (first == null || next == null) return false;
                if (first.key == ' ') {
                    if (!held.canTapSpace()) return false;
                    held.cancel();
                    spaceTouchActive = false;
                } else {
                    cancelChild(e);
                    cancelHold();
                    cancelTrace();
                }
                overlapping.add(first);
            }
            if (next != null) {
                overlapping.add(next);
                vibrateOnPress();
                if (next.key != ' ') showPreview(letters.get(next.key), next.pointer);
            }
        }
        for (PendingTap tap : overlapping) {
            if (tap.released) continue;
            int i = e.findPointerIndex(tap.pointer);
            if (i < 0) continue;
            tap.x = e.getX(i)+dx;
            tap.y = e.getY(i)+dy;
            if (!tap.bounds.contains((int)tap.x, (int)tap.y)) tap.cancelled = true;
            if (i == index && (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP)) {
                tap.released = true;
                if ((e.getFlags() & MotionEvent.FLAG_CANCELED) != 0) tap.cancelled = true;
            }
            if (preview.owns(tap.pointer)) {
                if (tap.cancelled) hidePreview();
                else if (tap.released) releasePreview();
            }
        }
        // Fingers can lift in the opposite order. Never commit the later tap first.
        while (!overlapping.isEmpty() && overlapping.get(0).released) {
            PendingTap tap = overlapping.remove(0);
            if (tap.cancelled) continue;
            rememberTap(tap.key == ' ', tap.x, tap.y);
            listener.onOverlappingTap(tap.key);
            hasLastTap = hasLastSpaceTap = false;
        }
        if (action == MotionEvent.ACTION_UP) overlapping.clear();
        return true;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        int action=e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN
                || action == MotionEvent.ACTION_CANCEL) hidePreview();
        if(action==MotionEvent.ACTION_DOWN && deleteRuler!=null) {
            deleteRuler=null;
            invalidate();
        }
        if (handleOverlap(e)) return true;
        View target = null;
        if (action == MotionEvent.ACTION_DOWN) {
            lastDownX = e.getX() + rawOffsetX(e);
            lastDownY = e.getY() + rawOffsetY(e);
            target = pressTarget(lastDownX, lastDownY);
            spaceTouchActive = false;
            hasLastSpaceTap = false;
        }
        if (spaceTouchActive) {
            if (action == MotionEvent.ACTION_UP) {
                if ((e.getFlags() & MotionEvent.FLAG_CANCELED) == 0) {
                    int idx = e.getActionIndex();
                    rememberTap(true, e.getX(idx) + rawOffsetX(e), e.getY(idx) + rawOffsetY(e));
                } else {
                    hasLastSpaceTap = false;
                }
                spaceTouchActive = false;
            } else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
                spaceTouchActive = false;
                hasLastSpaceTap = false;
            }
        }
        if(held.handle(e, target)) {
            if(action==MotionEvent.ACTION_DOWN) {
                vibrateOnPress();
                spaceTouchActive = target == spaceKey;
                cancelTrace(); captured=false;
                if(getParent()!=null) getParent().requestDisallowInterceptTouchEvent(true);
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                    || action == MotionEvent.ACTION_POINTER_DOWN) {
                hasLastSpaceTap = false;
                spaceTouchActive = false;
            }
            return true;
        }
        hasLastSpaceTap = false;
        spaceTouchActive = false;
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
            begin(e, target);
            armHold(e, target);
            return dispatchKeyDown(e, target) || motion.armed();
        }
        if (action==MotionEvent.ACTION_CANCEL || action==MotionEvent.ACTION_POINTER_DOWN) {
            SwipeStatus.trace("touch interrupted: "+action+" captured="+captured);
            cancelTrace();
            if (action == MotionEvent.ACTION_CANCEL) hasLastTap = false;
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
            boolean isUp = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP;
            if (isUp) recordTap(e, e.getActionIndex());
            boolean handled = super.dispatchTouchEvent(e);
            if (isUp && !handled) hasLastTap = false;
            return handled;
        }
        int index=e.findPointerIndex(pointer);
        if (index<0) {
            cancelTrace();
            if (captured) return true;
            boolean isUp = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP;
            if (isUp) recordTap(e, e.getActionIndex());
            boolean handled = super.dispatchTouchEvent(e);
            if (isUp && !handled) hasLastTap = false;
            return handled;
        }
        if (action==MotionEvent.ACTION_MOVE || action==MotionEvent.ACTION_UP) {
            boolean crossed=sample(e,index);
            if (!captured && crossed) {
                captured=true; swiping=true;
                hasLastTap=false;
                cancelHoldTimer();
                SwipeStatus.set(getContext(), R.string.settings_swipe_captured);
                cancelChild(e);
                if (action == MotionEvent.ACTION_MOVE) listener.onSwipeStart();
                if(getParent()!=null) getParent().requestDisallowInterceptTouchEvent(true);
            }
            if (captured) {
                invalidate();
                if (action==MotionEvent.ACTION_UP) {
                    float scale=10f/getWidth();
                    Map<Character,SwipeDecoder.Point> keys=centers();
                    ArrayList<SwipeDecoder.Point> trace=new ArrayList<>(points.size());
                    for (SwipeDecoder.Point p:points)
                        trace.add(new SwipeDecoder.Point(p.x*scale,p.y*scale,p.elapsedMs));
                    captured=false; cancelTrace();
                    listener.onSwipe(trace,keys);
                }
                return true;
            }
        }
        boolean isUp = action == MotionEvent.ACTION_UP;
        if (isUp) {
            SwipeStatus.trace("uncaptured up: samples="+points.size());
            if(points.size()>2) SwipeStatus.set(getContext(), R.string.settings_swipe_uncaptured);
            recordTap(e, index);
            cancelTrace();
        }
        boolean handled = super.dispatchTouchEvent(e);
        if (isUp && !handled) hasLastTap = false;
        return handled;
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
        if (!letters.isEmpty()) listener.onKeyboardLayout(centers());
        held.refreshHighlight();
    }

    @Override protected void onDetachedFromWindow() {
        cancelHeld();
        deleteRuler=null;
        hasLastTap = false;
        super.onDetachedFromWindow();
    }

    void showDeleteRuler(Rect screenKey, float step, int limit) {
        int[] location=new int[2];
        getLocationOnScreen(location);
        Rect key=new Rect(screenKey);
        key.offset(-location[0],-location[1]);
        deleteRuler=new DeleteRuler(key,density,step,limit,theme.kbBg);
    }

    void moveDeleteRuler(float distance) {
        deleteRuler.move(distance);
        invalidate();
    }

    void hideDeleteRuler() {
        if(deleteRuler!=null) deleteRuler.close();
        invalidate();
    }

    void showCursorHint(View key) {
        if(cursorKey!=null) return;
        cursorKey=key;
        spaceDescription=key.getContentDescription();
        String label=getResources().getString(R.string.cursor_control);
        key.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        key.setContentDescription(label);
        // Keep the label above the thumb, without replacing suggestions or resizing the rows.
        cursorLabel="←   "+label+"   →";
        Rect r=bounds(key);
        float cx=r.exactCenterX(), half=cursorText.measureText(cursorLabel)/2+14*density;
        float bottom=r.top-9*density;
        cursorBadge.set(cx-half,bottom-34*density,cx+half,bottom);
        cursorShownAt=SystemClock.uptimeMillis();
        invalidate();
    }

    void hideCursorHint() {
        if(cursorKey==null) return;
        cursorKey.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_NONE);
        cursorKey.setContentDescription(spaceDescription);
        cursorKey=null;
        invalidate();
    }

    private void drawCursorHint(Canvas canvas) {
        float t=ValueAnimator.areAnimatorsEnabled()
            ? Math.min(1f,(SystemClock.uptimeMillis()-cursorShownAt)/120f) : 1f;
        int save=canvas.save();
        canvas.translate(0,6*density*(1-t)*(1-t));
        float radius=cursorBadge.height()/2;
        popupFill.setStyle(Paint.Style.FILL);
        popupFill.setColor(theme.kbAccent);
        canvas.drawRoundRect(cursorBadge,radius,radius,popupFill);
        cursorText.setColor(theme.kbOnAccent);
        float baseline=cursorBadge.centerY()-(cursorText.ascent()+cursorText.descent())/2;
        canvas.drawText(cursorLabel,cursorBadge.centerX(),baseline,cursorText);
        canvas.restoreToCount(save);
        if(t<1f) postInvalidateOnAnimation();
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (preview.visible() && preview.draw(canvas, theme)) postInvalidateOnAnimation();
        if(deleteRuler!=null) {
            if(deleteRuler.draw(canvas,theme)) postInvalidateOnAnimation();
            else if(deleteRuler.isClosing()) deleteRuler=null;
        }
        if(cursorKey!=null) drawCursorHint(canvas);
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
