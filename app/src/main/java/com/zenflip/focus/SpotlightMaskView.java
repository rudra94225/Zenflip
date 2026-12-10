package com.zenflip.focus;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

public class SpotlightMaskView extends View {

    private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint innerRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outerHaloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path scrimPath = new Path();

    private final RectF currentHole = new RectF();
    private final RectF startHole = new RectF();
    private final RectF targetHole = new RectF();
    private float holeRadiusPx;
    private boolean hasHole = false;

    private ValueAnimator morphAnimator;
    private ValueAnimator pulseAnimator;
    private float pulsePhase = 0f;

    public SpotlightMaskView(Context context) {
        this(context, null);
    }

    public SpotlightMaskView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public SpotlightMaskView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        float d = context.getResources().getDisplayMetrics().density;
        holeRadiusPx = 22f * d;

        scrimPaint.setColor(Color.parseColor("#CC000000"));
        scrimPaint.setStyle(Paint.Style.FILL);

        innerRimPaint.setColor(Color.parseColor("#70FFFFFF"));
        innerRimPaint.setStyle(Paint.Style.STROKE);
        innerRimPaint.setStrokeWidth(1.5f * d);

        outerHaloPaint.setColor(Color.parseColor("#2AFFFFFF"));
        outerHaloPaint.setStyle(Paint.Style.STROKE);
        outerHaloPaint.setStrokeWidth(7f * d);

        scrimPath.setFillType(Path.FillType.EVEN_ODD);
        startPulseLoop();
    }

    private void startPulseLoop() {
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f);
        pulseAnimator.setDuration(1400L);
        pulseAnimator.setRepeatMode(ValueAnimator.REVERSE);
        pulseAnimator.setRepeatCount(ValueAnimator.INFINITE);
        pulseAnimator.addUpdateListener(anim -> {
            pulsePhase = (float) anim.getAnimatedValue();
            if (hasHole) invalidate();
        });
        pulseAnimator.start();
    }

    public void setSpotlightRect(RectF rect, float radiusPx, boolean animate) {
        this.holeRadiusPx = radiusPx;
        if (rect == null || rect.isEmpty()) {
            hasHole = false;
            invalidate();
            return;
        }

        if (!hasHole || !animate) {
            hasHole = true;
            currentHole.set(rect);
            targetHole.set(rect);
            invalidate();
            return;
        }

        if (morphAnimator != null) morphAnimator.cancel();
        startHole.set(currentHole);
        targetHole.set(rect);

        morphAnimator = ValueAnimator.ofFloat(0f, 1f);
        morphAnimator.setDuration(300L);
        morphAnimator.setInterpolator(new DecelerateInterpolator(1.8f));
        morphAnimator.addUpdateListener(anim -> {
            float f = (float) anim.getAnimatedValue();
            currentHole.set(
                    lerp(startHole.left, targetHole.left, f),
                    lerp(startHole.top, targetHole.top, f),
                    lerp(startHole.right, targetHole.right, f),
                    lerp(startHole.bottom, targetHole.bottom, f)
            );
            invalidate();
        });
        morphAnimator.start();
    }

    private float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        scrimPath.reset();
        scrimPath.addRect(0f, 0f, w, h, Path.Direction.CW);
        if (hasHole && !currentHole.isEmpty()) {
            scrimPath.addRoundRect(currentHole, holeRadiusPx, holeRadiusPx, Path.Direction.CW);
        }
        canvas.drawPath(scrimPath, scrimPaint);

        if (hasHole && !currentHole.isEmpty()) {
            outerHaloPaint.setAlpha((int) (26 + pulsePhase * 34));
            canvas.drawRoundRect(currentHole, holeRadiusPx, holeRadiusPx, outerHaloPaint);

            innerRimPaint.setAlpha((int) (95 + pulsePhase * 45));
            canvas.drawRoundRect(currentHole, holeRadiusPx, holeRadiusPx, innerRimPaint);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (morphAnimator != null) morphAnimator.cancel();
        if (pulseAnimator != null) pulseAnimator.cancel();
        super.onDetachedFromWindow();
    }
}
