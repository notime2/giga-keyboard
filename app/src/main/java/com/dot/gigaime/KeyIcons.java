package com.dot.gigaime;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/** Crisp vector key glyphs matching MicIcon's 1.6dp round-cap geometry. */
final class KeyIcons {
    static final int SHIFT_OFF = 0, SHIFT_ON = 1, SHIFT_LOCKED = 2;

    private static final Path GEAR_PATH = buildGearPath(6, 9.1f, 6.45f, 10.5f, 17.5f, -90f, 1.15f);
    private static final Path SHIFT_ARROW = buildShiftArrow(0f, 19.0f);
    private static final Path CAPS_ARROW = buildShiftArrow(-1.2f, 16.4f);
    private static final Path ENTER_STEM = buildEnterStem();
    private static final Path ENTER_HEAD = buildEnterHead();

    private KeyIcons() {}

    static FrameLayout shiftKey(Context context, int state, int color) {
        return iconKey(context, new ShiftDrawable(state, color), 23);
    }

    static FrameLayout enterKey(Context context, int color) {
        return iconKey(context, new EnterDrawable(color), 23);
    }

    static CommaKey commaKey(Context context, int hintColor, float hintDp, boolean showHint, boolean prominent) {
        return new CommaKey(context, hintColor, hintDp, showHint, prominent);
    }

    private static FrameLayout iconKey(Context context, Drawable icon, int sizeDp) {
        FrameLayout wrap = new FrameLayout(context);
        ImageView view = new ImageView(context);
        view.setImageDrawable(icon);
        view.setScaleType(ImageView.ScaleType.FIT_XY);
        view.setImportantForAccessibility(FrameLayout.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int sizePx = Math.round(sizeDp * context.getResources().getDisplayMetrics().density);
        wrap.addView(view, new FrameLayout.LayoutParams(sizePx, sizePx, Gravity.CENTER));
        return wrap;
    }

    static void drawGear(Canvas canvas, Paint paint, float cx, float cy, float sizePx, int color, float strokeUnits) {
        int save = canvas.save();
        float scale = sizePx / 24f;
        canvas.translate(cx - sizePx / 2f, cy - sizePx / 2f);
        canvas.scale(scale, scale);
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(strokeUnits);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        canvas.drawPath(GEAR_PATH, paint);
        canvas.drawCircle(12f, 12f, 2.75f, paint);
        canvas.restoreToCount(save);
    }

    /** Comma key kept as a clickable TextView with text "," so accessibility and tests match directly. */
    static final class CommaKey extends TextView {
        private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int hintColor;
        private final float hintDp;
        private final boolean showHint;

        CommaKey(Context context, int hintColor, float hintDp, boolean showHint, boolean prominent) {
            super(context);
            this.hintColor = hintColor;
            this.hintDp = hintDp;
            this.showHint = showHint;
            if (prominent && showHint) {
                int topPad = Math.round(3f * context.getResources().getDisplayMetrics().density);
                setPadding(0, topPad, 0, 0);
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (!showHint) return;
            float d = getResources().getDisplayMetrics().density;
            float size = hintDp * d;
            // TextView.setSingleLine() centers text in a VERY_WIDE layout via scrollX.
            float cx = getScrollX() + getWidth() - 1.5f * d - size / 2f;
            float cy = getScrollY() + 1.2f * d + size / 2f;
            drawGear(canvas, iconPaint, cx, cy, size, hintColor, 1.95f);
        }
    }

    private static final class ShiftDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int state, color;

        ShiftDrawable(int state, int color) {
            this.state = state;
            this.color = color;
        }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            int save = canvas.save();
            canvas.translate(b.left, b.top);
            canvas.scale(b.width() / 24f, b.height() / 24f);
            paint.setColor(color);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            if (state == SHIFT_OFF) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.75f);
                canvas.drawPath(SHIFT_ARROW, paint);
            } else {
                Path arrow = state == SHIFT_LOCKED ? CAPS_ARROW : SHIFT_ARROW;
                paint.setStyle(Paint.Style.FILL_AND_STROKE);
                paint.setStrokeWidth(0.7f);
                canvas.drawPath(arrow, paint);
                if (state == SHIFT_LOCKED) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(2.0f);
                    canvas.drawLine(8.2f, 19.6f, 15.8f, 19.6f, paint);
                }
            }
            canvas.restoreToCount(save);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static final class EnterDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int color;

        EnterDrawable(int color) {
            this.color = color;
        }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            int save = canvas.save();
            canvas.translate(b.left, b.top);
            canvas.scale(b.width() / 24f, b.height() / 24f);
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.8f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            canvas.drawPath(ENTER_STEM, paint);
            canvas.drawPath(ENTER_HEAD, paint);
            canvas.restoreToCount(save);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static Path buildGearPath(int teeth, float rOut, float rIn,
            float tipHalfDeg, float baseHalfDeg, float startDeg, float fillet) {
        float[] xs = new float[teeth * 4];
        float[] ys = new float[teeth * 4];
        float[] radii = new float[teeth * 4];
        float step = 360f / teeth;
        int n = 0;
        for (int k = 0; k < teeth; k++) {
            float c = startDeg + k * step;
            float[] degs = { c - baseHalfDeg, c - tipHalfDeg, c + tipHalfDeg, c + baseHalfDeg };
            float[] rs = { rIn, rOut, rOut, rIn };
            for (int j = 0; j < 4; j++) {
                double rad = Math.toRadians(degs[j]);
                xs[n] = 12f + (float) (rs[j] * Math.cos(rad));
                ys[n] = 12f + (float) (rs[j] * Math.sin(rad));
                radii[n] = fillet;
                n++;
            }
        }
        return roundedPolygon(xs, ys, radii);
    }

    private static Path buildShiftArrow(float shiftY, float baseY) {
        float tipY = 4.4f + shiftY;
        float wingY = 12.0f + shiftY;
        float[] xs = { 12.0f, 19.6f, 15.5f, 15.5f, 8.5f, 8.5f, 4.4f };
        float[] ys = { tipY, wingY, wingY, baseY, baseY, wingY, wingY };
        float[] radii = { 0.9f, 0.9f, 0.45f, 0.95f, 0.95f, 0.45f, 0.9f };
        return roundedPolygon(xs, ys, radii);
    }

    private static Path buildEnterStem() {
        Path p = new Path();
        p.moveTo(19.0f, 6.4f);
        p.lineTo(19.0f, 12.4f);
        p.quadTo(19.0f, 14.2f, 17.2f, 14.2f);
        p.lineTo(5.4f, 14.2f);
        return p;
    }

    private static Path buildEnterHead() {
        Path p = new Path();
        p.moveTo(9.8f, 9.8f);
        p.lineTo(5.4f, 14.2f);
        p.lineTo(9.8f, 18.6f);
        return p;
    }

    private static Path roundedPolygon(float[] xs, float[] ys, float[] fillets) {
        Path path = new Path();
        int n = xs.length;
        for (int i = 0; i < n; i++) {
            int prev = (i - 1 + n) % n;
            int next = (i + 1) % n;
            float v1x = xs[prev] - xs[i], v1y = ys[prev] - ys[i];
            float v2x = xs[next] - xs[i], v2y = ys[next] - ys[i];
            float d1 = (float) Math.hypot(v1x, v1y);
            float d2 = (float) Math.hypot(v2x, v2y);
            float t = Math.min(fillets[i], Math.min(d1 * 0.45f, d2 * 0.45f));
            float ax = xs[i] + (v1x / d1) * t, ay = ys[i] + (v1y / d1) * t;
            float bx = xs[i] + (v2x / d2) * t, by = ys[i] + (v2y / d2) * t;
            if (i == 0) path.moveTo(ax, ay);
            else path.lineTo(ax, ay);
            path.quadTo(xs[i], ys[i], bx, by);
        }
        path.close();
        return path;
    }
}
