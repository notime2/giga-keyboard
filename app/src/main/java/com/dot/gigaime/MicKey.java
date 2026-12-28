package com.dot.gigaime;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;

/** Native key, with a separate status lamp so the background never covers it. */
final class MicKey extends FrameLayout {
    private final ImageView iconView;
    private final View lamp;
    private final GradientDrawable lens=new GradientDrawable();
    private final MicIcon icon=new MicIcon();
    private final ThemePalette theme;
    private final boolean highlight;
    private final int ink;
    private ValueAnimator animation;
    private float lit;
    private int state;

    private int px(float dp) { return Math.round(dp*getResources().getDisplayMetrics().density); }
    MicKey(Context context, ThemePalette theme, boolean highlight, boolean soft) {
        super(context);
        this.theme=theme;
        this.highlight=highlight;
        if (highlight) {
            int fill = soft ? theme.kbMicSoft : ThemePalette.MIC_HIGHLIGHT;
            ink = soft ? theme.kbMicSoftInk : ThemePalette.MIC_HIGHLIGHT_INK;
            setBackgroundTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_enabled}, {}},
                new int[]{fill, theme.kbKeyPrimary}));
        } else ink = theme.kbInk;
        iconView=new ImageView(context); iconView.setImageDrawable(icon);
        iconView.setScaleType(ImageView.ScaleType.FIT_XY);
        iconView.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(iconView,new LayoutParams(px(23),px(23),Gravity.CENTER));
        lamp=new View(context);
        lens.setShape(GradientDrawable.OVAL); lamp.setBackground(lens);
        lamp.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        LayoutParams p=new LayoutParams(px(8),px(8),Gravity.RIGHT|Gravity.BOTTOM);
        p.rightMargin=px(5); p.bottomMargin=px(5);
        addView(lamp,p);
    }
    void setState(int next) {
        boolean changed=(state!=0)!=(next!=0);
        state=next; icon.invalidateSelf();
        if(!changed) {
            // The editor can disable the key while the lamp stays idle.
            renderLamp(lit);
            return;
        }
        if(animation!=null) animation.cancel();
        float end=next!=0 ? 1 : 0;
        if(!ValueAnimator.areAnimatorsEnabled() || !isLaidOut()) {
            renderLamp(end); return;
        }
        animation=ValueAnimator.ofFloat(lit,end);
        animation.setDuration(220);
        animation.addUpdateListener(a->renderLamp((float)a.getAnimatedValue()));
        animation.start();
    }
    private void renderLamp(float t) {
        lit=t;
        lens.setColor(ThemePalette.lerpRgb(theme.ledIdleFill,theme.ledLitFill,t));
        int stroke = t>.35f ? theme.ledLitStroke : theme.ledIdleStroke;
        if (highlight && isEnabled()) stroke = ThemePalette.MIC_HIGHLIGHT_INK;
        lens.setStroke(Math.max(1,px(.75f)), stroke);
        lamp.invalidate();
    }
    @Override protected void onDetachedFromWindow() {
        if(animation!=null) animation.cancel();
        super.onDetachedFromWindow();
    }

    private final class MicIcon extends Drawable {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        @Override public void draw(Canvas canvas) {
            Rect bounds=getBounds();
            int stack=canvas.save();
            canvas.translate(bounds.exactCenterX(),bounds.exactCenterY());
            canvas.scale(bounds.width()/23f,bounds.height()/23f);
            paint.setColor(isEnabled() ? ink : theme.kbMicDisabled);
            paint.setStyle(Paint.Style.FILL);
            if(state==VoiceIndicator.RECORDING) {
                canvas.drawRoundRect(-6,-6,6,6,2,2,paint);
            } else if(state==VoiceIndicator.DECODING) {
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1.6f); paint.setStrokeCap(Paint.Cap.ROUND);
                canvas.drawArc(-6,-6,6,6,-90,255,false,paint);
            } else {
                canvas.drawRoundRect(-3.2f,-9,3.2f,2.5f,3.2f,3.2f,paint);
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1.6f); paint.setStrokeCap(Paint.Cap.ROUND);
                canvas.drawArc(-6,-5,6,6,0,180,false,paint);
                canvas.drawLine(0,6,0,9,paint); canvas.drawLine(-3,9,3,9,paint);
            }
            canvas.restoreToCount(stack);
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
