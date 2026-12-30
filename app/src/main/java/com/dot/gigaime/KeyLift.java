package com.dot.gigaime;

import android.animation.ValueAnimator;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.TypedValue;

/** One non-interactive overlay, independent of the key views rebuilt by Shift. */
final class KeyLift {
    private final float dp;
    private final KeyLiftMotion motion = new KeyLiftMotion();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path outline = new Path();
    private final Rect key = new Rect();
    private String label;
    private int pointer;
    private float top, centerX, centerY, baselineOffset;
    private long firstFrame;

    KeyLift(Resources resources) {
        dp = resources.getDisplayMetrics().density;
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setStrokeWidth(.55f * dp);
    }

    boolean visible() { return label != null; }
    boolean owns(int id) { return visible() && pointer == id; }
    void cancel() { label = null; }
    void release() {
        pointer = -1;
        motion.release(SystemClock.uptimeMillis());
    }

    void show(SwipeBoard board, Rect bounds, String character, int id, ThemePalette theme, int reservedRight) {
        key.set(bounds);
        float width = Math.min(41*dp, Math.max(34*dp, key.width()+4*dp));
        float inset = width/2 + dp;
        centerX = Math.max(inset, Math.min(board.getWidth()-inset, key.exactCenterX()));
        top = Math.max(-board.getTop()+dp, key.top-43*dp);
        // Keep the dictation cancel control visible. The pressed key still changes color.
        if (top < 0 && reservedRight > 0 && centerX+inset > board.getWidth()-reservedRight) return;
        label = character;
        pointer = id;
        float join = key.top-4*dp;
        centerY = (top+join)/2;
        buildOutline(centerX-width/2, centerX+width/2, join);
        fill.setShader(new LinearGradient(0, top+.38f*(key.bottom-top), 0, key.bottom,
            theme.kbPreviewBg, theme.kbKeyPrimary, Shader.TileMode.CLAMP));

        // The first row has only the suggestion strip above it. Fit wide glyphs
        // such as Щ independently of Android's current font scale.
        float size = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 26,
            board.getResources().getDisplayMetrics());
        paint.setTextSize(Math.min(size, (join-top)*.81f));
        float measured = paint.measureText(label);
        if (measured > width-5*dp) paint.setTextSize(paint.getTextSize()*(width-5*dp)/measured);
        baselineOffset = -(paint.ascent()+paint.descent())/2;
        firstFrame = SystemClock.uptimeMillis();
        motion.press(firstFrame, ValueAnimator.areAnimatorsEnabled());
    }

    private void buildOutline(float left, float right, float join) {
        float l=key.left, r=key.right, y=key.top, bottom=key.bottom;
        float cap=9*dp, base=8*dp, neck=3*dp;
        outline.rewind();
        outline.moveTo(left+cap, top);
        outline.lineTo(right-cap, top);
        outline.quadTo(right, top, right, top+cap);
        outline.lineTo(right, join-7*dp);
        outline.cubicTo(right, join+dp, r-neck, join-dp, r-neck, y+2*dp);
        outline.cubicTo(r-neck, y+9*dp, r, y+8*dp, r, y+16*dp);
        outline.lineTo(r, bottom-base);
        outline.quadTo(r, bottom, r-base, bottom);
        outline.lineTo(l+base, bottom);
        outline.quadTo(l, bottom, l, bottom-base);
        outline.lineTo(l, y+16*dp);
        outline.cubicTo(l, y+8*dp, l+neck, y+9*dp, l+neck, y+2*dp);
        outline.cubicTo(l+neck, join-dp, left, join+dp, left, join-7*dp);
        outline.lineTo(left, top+cap);
        outline.quadTo(left, top, left+cap, top);
        outline.close();
    }

    /** Returns true while the board needs another frame. */
    boolean draw(Canvas canvas, ThemePalette theme) {
        // Always draw the starting pose, even for a down/up pair in one frame.
        // Subsequent frames use the real clock so this never adds a hold delay.
        long now = firstFrame >= 0 ? firstFrame : SystemClock.uptimeMillis();
        firstFrame = -1;
        float alpha = motion.opacity(now);
        if (alpha <= 0f) {
            cancel();
            return false;
        }
        float stretch = 1f - motion.offsetDp(now)*dp/(key.bottom-top);
        int opacity = Math.round(255*alpha);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(theme.kbBg);
        paint.setAlpha(opacity);
        canvas.drawRoundRect(key.left, key.top, key.right, key.bottom, 8*dp, 8*dp, paint);

        // Anchor the base at the original key, without stretching the glyph.
        int save = canvas.save();
        canvas.scale(1f, stretch, centerX, key.bottom);
        paint.setColor(0xFF000000);
        paint.setAlpha(Math.round(32*alpha));
        canvas.translate(0, dp);
        canvas.drawPath(outline, paint);
        canvas.translate(0, -dp);
        fill.setAlpha(opacity);
        canvas.drawPath(outline, fill);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(theme.kbPreviewEdge);
        paint.setAlpha(Math.round(140*alpha));
        canvas.drawPath(outline, paint);
        canvas.restoreToCount(save);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(theme.kbInk);
        paint.setAlpha(opacity);
        float y = key.bottom+(centerY-key.bottom)*stretch;
        canvas.drawText(label, centerX, y+baselineOffset, paint);
        return motion.needsFrame(now);
    }
}
