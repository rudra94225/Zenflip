package com.zenflip.focus;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Camera;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;

import java.util.Locale;

public class FlipDigitView extends View {

    private final Paint cardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cardStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint topHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hingeBevelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint digitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hingePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Rect textBounds = new Rect();
    private final RectF cardRect = new RectF();
    private final Path cardClipPath = new Path();
    private final Camera camera = new Camera();
    private final Matrix matrix = new Matrix();

    private int currentValue = -1;
    private String currentText = "00";
    private String nextText = "00";
    private float flipProgress = 1f;
    private ValueAnimator animator;

    private final float cornerRadius;
    private final float hingeHalfThickness;
    private final float strokeInset;
    private final float density;
    private float baselineY = 0f;

    public FlipDigitView(Context context) {
        this(context, null);
    }

    public FlipDigitView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public FlipDigitView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = context.getResources().getDisplayMetrics().density;
        cornerRadius = 24f * density;
        hingeHalfThickness = 1.4f * density;
        strokeInset = 0.75f * density;

        cardPaint.setColor(Color.parseColor("#131419"));
        cardPaint.setStyle(Paint.Style.FILL);

        cardStrokePaint.setColor(Color.parseColor("#2AFFFFFF"));
        cardStrokePaint.setStyle(Paint.Style.STROKE);
        cardStrokePaint.setStrokeWidth(1.0f * density);

        topHighlightPaint.setColor(Color.parseColor("#0DFFFFFF"));
        topHighlightPaint.setStyle(Paint.Style.FILL);

        hingeBevelPaint.setColor(Color.parseColor("#14FFFFFF"));
        hingeBevelPaint.setStyle(Paint.Style.FILL);

        digitPaint.setColor(Color.parseColor("#D0D3DB"));
        digitPaint.setTextAlign(Paint.Align.CENTER);
        digitPaint.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        digitPaint.setSubpixelText(true);
        digitPaint.setLetterSpacing(-0.03f);
        digitPaint.setFontFeatureSettings("tnum");

        hingePaint.setColor(Color.BLACK);
        hingePaint.setStyle(Paint.Style.FILL);

        shadePaint.setColor(Color.BLACK);
        shadePaint.setStyle(Paint.Style.FILL);
    }

    public void setValue(int value, boolean animate) {
        int clamped = Math.max(0, Math.min(99, value));
        String formatted = String.format(Locale.US, "%02d", clamped);
        if (clamped == currentValue && formatted.equals(currentText)) {
            return;
        }

        if (!animate || currentValue == -1) {
            currentValue = clamped;
            currentText = formatted;
            nextText = formatted;
            flipProgress = 1f;
            if (animator != null) animator.cancel();
            invalidate();
            return;
        }

        currentValue = clamped;
        nextText = formatted;
        if (animator != null) animator.cancel();

        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(350L);
        animator.setInterpolator(new AccelerateDecelerateInterpolator());
        animator.addUpdateListener(anim -> {
            flipProgress = (float) anim.getAnimatedValue();
            if (flipProgress >= 1f) {
                currentText = nextText;
            }
            invalidate();
        });
        animator.start();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;

        cardRect.set(strokeInset, strokeInset, w - strokeInset, h - strokeInset);
        float effectiveRadius = Math.min(cornerRadius, Math.min(w, h) * 0.16f);
        cardClipPath.reset();
        cardClipPath.addRoundRect(cardRect, effectiveRadius, effectiveRadius, Path.Direction.CW);

        cardPaint.setShader(new LinearGradient(
                0f, 0f, 0f, h,
                Color.parseColor("#181A22"),
                Color.parseColor("#0F1015"),
                Shader.TileMode.CLAMP
        ));

        cardStrokePaint.setShader(new LinearGradient(
                0f, 0f, 0f, h,
                new int[]{
                        Color.parseColor("#38FFFFFF"),
                        Color.parseColor("#16FFFFFF"),
                        Color.parseColor("#0AFFFFFF")
                },
                new float[]{0f, 0.45f, 1f},
                Shader.TileMode.CLAMP
        ));

        topHighlightPaint.setShader(new LinearGradient(
                0f, 0f, 0f, h * 0.5f,
                Color.parseColor("#12FFFFFF"),
                Color.parseColor("#04FFFFFF"),
                Shader.TileMode.CLAMP
        ));

        computeOptimalTextSize(w, h);
    }

    private void computeOptimalTextSize(int w, int h) {
        float refSize = 100f;
        digitPaint.setTextSize(refSize);
        digitPaint.getTextBounds("88", 0, 2, textBounds);

        float refW = Math.max(1f, textBounds.width());
        float refH = Math.max(1f, textBounds.height());

        float scaleW = (w * 0.78f) / refW;
        float scaleH = (h * 0.72f) / refH;
        float finalSize = refSize * Math.min(scaleW, scaleH);
        digitPaint.setTextSize(finalSize);

        digitPaint.getTextBounds("00", 0, 2, textBounds);
        baselineY = (h / 2f) - textBounds.exactCenterY();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float cx = w / 2f;
        float midY = h / 2f;

        if (flipProgress >= 0.999f) {
            drawStaticCard(canvas, w, h, cx, midY, currentText);
            return;
        }

        canvas.save();
        canvas.clipPath(cardClipPath);

        canvas.save();
        canvas.clipRect(0f, 0f, w, midY);
        canvas.drawRect(0f, 0f, w, midY, cardPaint);
        canvas.drawRect(0f, 0f, w, midY, topHighlightPaint);
        canvas.drawText(nextText, cx, baselineY, digitPaint);
        canvas.restore();

        canvas.save();
        canvas.clipRect(0f, midY, w, h);
        canvas.drawRect(0f, midY, w, h, cardPaint);
        canvas.drawText(currentText, cx, baselineY, digitPaint);
        canvas.restore();

        if (flipProgress < 0.5f) {
            float phase = flipProgress * 2f;
            float deg = -90f * phase;

            canvas.save();
            camera.save();
            camera.setLocation(0f, 0f, -20f);
            camera.rotateX(deg);
            camera.getMatrix(matrix);
            camera.restore();
            matrix.preTranslate(-cx, -midY);
            matrix.postTranslate(cx, midY);
            canvas.concat(matrix);

            canvas.clipRect(0f, 0f, w, midY);
            canvas.drawRect(0f, 0f, w, midY, cardPaint);
            canvas.drawRect(0f, 0f, w, midY, topHighlightPaint);
            canvas.drawText(currentText, cx, baselineY, digitPaint);

            shadePaint.setAlpha((int) (phase * 165f));
            canvas.drawRect(0f, 0f, w, midY, shadePaint);
            canvas.restore();
        } else {
            float phase = (flipProgress - 0.5f) * 2f;
            float deg = 90f * (1f - phase);

            canvas.save();
            camera.save();
            camera.setLocation(0f, 0f, -20f);
            camera.rotateX(deg);
            camera.getMatrix(matrix);
            camera.restore();
            matrix.preTranslate(-cx, -midY);
            matrix.postTranslate(cx, midY);
            canvas.concat(matrix);

            canvas.clipRect(0f, midY, w, h);
            canvas.drawRect(0f, midY, w, h, cardPaint);
            canvas.drawText(nextText, cx, baselineY, digitPaint);

            shadePaint.setAlpha((int) ((1f - phase) * 155f));
            canvas.drawRect(0f, midY, w, h, shadePaint);
            canvas.restore();
        }

        drawHinge(canvas, w, midY);
        canvas.restore();

        canvas.drawPath(cardClipPath, cardStrokePaint);
    }

    private void drawStaticCard(Canvas canvas, int w, int h, float cx, float midY, String text) {
        canvas.save();
        canvas.clipPath(cardClipPath);

        canvas.drawRect(0f, 0f, w, h, cardPaint);
        canvas.drawRect(0f, 0f, w, midY, topHighlightPaint);
        canvas.drawText(text, cx, baselineY, digitPaint);
        drawHinge(canvas, w, midY);

        canvas.restore();
        canvas.drawPath(cardClipPath, cardStrokePaint);
    }

    private void drawHinge(Canvas canvas, int w, float midY) {
        canvas.drawRect(0f, midY - hingeHalfThickness, w, midY + hingeHalfThickness, hingePaint);
        canvas.drawRect(0f, midY + hingeHalfThickness, w, midY + hingeHalfThickness + (0.75f * density), hingeBevelPaint);
    }
}
