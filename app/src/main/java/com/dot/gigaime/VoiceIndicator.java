package com.dot.gigaime;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;

final class VoiceIndicator extends View {
    static final int RECORDING = 1, DECODING = 2;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private ThemePalette theme;
    private int state;
    private long start;
    private float level;

    VoiceIndicator(Context context, ThemePalette theme) {
        super(context);
        this.theme = theme;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        setVisibility(GONE);
    }
    void setTheme(ThemePalette next) {
        this.theme = next;
        invalidate();
    }
    void show(int next) {
        if (state != next) {
            state = next; start = SystemClock.uptimeMillis(); level = 0;
            setContentDescription(next == RECORDING ? "Запись речи" : next == DECODING ? "Распознавание речи" : null);
        }
        setVisibility(next == 0 ? GONE : VISIBLE);
        invalidate();
    }
    void setLevel(float value) { if (state == RECORDING) level = Math.max(0, Math.min(1, value)); }
    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        if (state == 0) return;
        float d = getResources().getDisplayMetrics().density, mid = getWidth()/2f, y = getHeight()/2f;
        double t = (SystemClock.uptimeMillis()-start)/125.0;
        for (int i=-10; i<=10; i++) {
            float falloff = 1f - Math.abs(i)/16f;
            float amp = state == RECORDING ? 3 + 13*level : 7;
            float h = (3 + amp * falloff * (.45f + .55f*(float)Math.abs(Math.sin(t*.69 + i*.48)))) * d;
            paint.setColor(state == RECORDING ? theme.kbVoiceRec : theme.kbVoiceDec);
            paint.setAlpha(255 - 6*Math.abs(i));
            float x = mid + i*5f*d;
            c.drawRoundRect(x-1.25f*d,y-h/2,x+1.25f*d,y+h/2,1.25f*d,1.25f*d,paint);
        }
        if (isShown()) postInvalidateOnAnimation();
    }
}
