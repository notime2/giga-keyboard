package com.dot.gigaime;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.os.SystemClock;

/** Draw over the existing row so neither its height nor its touch targets change. */
final class DeleteRuler {
    private static final long OPEN_MS = 180, CLOSE_MS = 270;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edge = new Paint();
    private final Rect key;
    private final float density, step, travel;
    private final int limit;
    private final long opened = SystemClock.uptimeMillis();
    private final boolean animate = ValueAnimator.areAnimatorsEnabled();
    private long closing;
    private float distance;

    DeleteRuler(Rect key, float density, float step, int limit, int background) {
        this.key = key;
        this.density = density;
        this.step = step;
        this.limit = limit;
        travel = key.left - Math.round(2 * density);
        // Fade the letters ahead of the track's leading edge, then reveal them in reverse.
        edge.setShader(new LinearGradient(-step, 0, -1, 0, background & 0x00ffffff,
            background, Shader.TileMode.CLAMP));
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(Math.min(19 * density, key.width() * .60f));
    }

    void move(float left) { distance = Math.min(left, Math.min(travel, limit * step)); }
    void close() { closing = SystemClock.uptimeMillis(); }
    boolean isClosing() { return closing != 0; }

    private static float ease(float t) {
        t = 1 - Math.min(1, Math.max(0, t));
        return 1 - t * t * t;
    }

    /** Returns true only while another animation frame is needed. */
    boolean draw(Canvas canvas, ThemePalette theme) {
        long now = SystemClock.uptimeMillis();
        boolean returning = closing != 0;
        float exit = returning ? (now - closing) / (float) CLOSE_MS : 0;
        if (returning && (!animate || exit >= 1)) return false;
        float openedFor = ((returning ? closing : now) - opened) / (float) OPEN_MS;
        // A quick flick may finish before the track is fully open.
        float span = animate ? Math.max(distance, travel * ease(openedFor)) : travel;
        float offset = distance * (1 - ease(exit * 1.15f));
        float left = key.left - span * (1 - exit * exit * (3 - 2 * exit));
        float cx = key.exactCenterX() - offset, cy = key.exactCenterY();
        float radius = 8 * density;
        float fade = Math.min(1, (1 - exit) * 4);

        int save = canvas.save();
        canvas.translate(left, 0);
        edge.setAlpha(Math.round(255 * fade));
        canvas.drawRect(-step, key.top, key.right - left, key.bottom, edge);
        canvas.restoreToCount(save);
        paint.setColor(ThemePalette.lerpRgb(theme.kbKeySecondary, theme.kbHint, .14f));
        paint.setAlpha(Math.round(255 * fade));
        canvas.drawRoundRect(left, key.top, key.right, key.bottom, radius, radius, paint);
        paint.setColor(ThemePalette.lerpRgb(theme.kbKeySecondary, theme.kbAccent, theme.dark ? .54f : .23f));
        paint.setAlpha(Math.round(255 * fade));
        canvas.drawRoundRect(cx, key.top, key.right, key.bottom, radius, radius, paint);

        // One short tick between word marks keeps the denser scale readable.
        for (int i = 0; i <= 2 * DeleteRule.MAX_STEPS; i++) {
            float x = key.exactCenterX() - i * step / 2;
            if (x < left + radius) break;
            boolean major = i % 2 == 0;
            float h = key.height() * (major ? .17f : .075f);
            paint.setColor(x > cx ? theme.tonalFg : theme.kbHint);
            paint.setAlpha(Math.round((i <= limit * 2 ? 235 : 72) * fade));
            paint.setStrokeWidth((major ? 1.8f : 1.2f) * density);
            canvas.drawLine(x, cy - h, x, cy + h, paint);
        }

        float half = key.width() * .5f;
        paint.setColor(theme.kbAccent);
        paint.setAlpha(Math.round(255 * fade));
        canvas.drawRoundRect(cx - half, key.top, cx + half, key.bottom, radius, radius, paint);
        paint.setColor(theme.kbOnAccent);
        paint.setAlpha(Math.round(255 * fade));
        canvas.drawText("⌫", cx, cy - (paint.ascent() + paint.descent()) / 2, paint);
        return animate && (returning || openedFor < 1);
    }
}
