package com.zenflip.focus;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.OverScroller;

import java.util.Locale;

/**
 * Pure AMOLED mechanical wheel/dial scroller with center fade, wrap-around scrolling,
 * low-latency SoundPool mechanical detent tick, and subtle haptic feedback.
 */
public class WheelPickerView extends View {

    public interface OnValueChangedListener {
        void onValueChanged(int value);
    }

    private static SoundPool sharedSoundPool;
    private static int sharedTickSoundId = 0;
    private static boolean soundLoaded = false;

    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final OverScroller scroller;
    private final int maxFlingVelocity;
    private final int minFlingVelocity;
    private final float itemHeightPx;

    private VelocityTracker velocityTracker;
    private int minValue = 0;
    private int maxValue = 59;
    private float scrollOffsetPx = 0f;
    private int lastReportedValue = 0;
    private float lastTouchY = 0f;
    private boolean isDragging = false;
    private OnValueChangedListener listener;

    public WheelPickerView(Context context) {
        this(context, null);
    }

    public WheelPickerView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public WheelPickerView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        float density = context.getResources().getDisplayMetrics().density;
        itemHeightPx = 46f * density;
        scroller = new OverScroller(context);

        ViewConfiguration vc = ViewConfiguration.get(context);
        maxFlingVelocity = vc.getScaledMaximumFlingVelocity();
        minFlingVelocity = vc.getScaledMinimumFlingVelocity();

        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        textPaint.setTextSize(26f * density);

        ensureSoundPool(context);
    }

    private static synchronized void ensureSoundPool(Context context) {
        if (sharedSoundPool != null) return;
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        sharedSoundPool = new SoundPool.Builder()
                .setMaxStreams(4)
                .setAudioAttributes(attrs)
                .build();
        sharedSoundPool.setOnLoadCompleteListener((sp, sampleId, status) -> {
            if (status == 0) soundLoaded = true;
        });
        sharedTickSoundId = sharedSoundPool.load(context.getApplicationContext(), R.raw.wheel_tick, 1);
    }

    public void setRange(int min, int max) {
        this.minValue = min;
        this.maxValue = Math.max(min, max);
        setValue(Math.max(min, Math.min(max, lastReportedValue)));
    }

    public void setValue(int value) {
        int clamped = Math.max(minValue, Math.min(maxValue, value));
        lastReportedValue = clamped;
        scrollOffsetPx = (clamped - minValue) * itemHeightPx;
        scroller.abortAnimation();
        invalidate();
    }

    public int getValue() {
        int count = getItemCount();
        int rawIndex = Math.round(scrollOffsetPx / itemHeightPx);
        int wrapped = ((rawIndex % count) + count) % count;
        return minValue + wrapped;
    }

    public void setOnValueChangedListener(OnValueChangedListener listener) {
        this.listener = listener;
    }

    private int getItemCount() {
        return Math.max(1, maxValue - minValue + 1);
    }

    private void playTickFeedback() {
        if (sharedSoundPool != null && soundLoaded && sharedTickSoundId != 0) {
            sharedSoundPool.play(sharedTickSoundId, 0.72f, 0.72f, 1, 0, 1.0f);
        }
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK,
                HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
    }

    private void checkValueChanged() {
        int current = getValue();
        if (current != lastReportedValue) {
            lastReportedValue = current;
            playTickFeedback();
            if (listener != null) {
                listener.onValueChanged(current);
            }
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float cx = w / 2f;
        float cy = h / 2f;
        int count = getItemCount();
        float centerFloatIndex = scrollOffsetPx / itemHeightPx;
        int centerIndex = Math.round(centerFloatIndex);

        for (int delta = -3; delta <= 3; delta++) {
            int drawIdx = centerIndex + delta;
            int wrapped = ((drawIdx % count) + count) % count;
            int displayVal = minValue + wrapped;

            float distItems = drawIdx - centerFloatIndex;
            float itemY = cy + distItems * itemHeightPx;
            float absDist = Math.abs(distItems);

            if (absDist > 2.6f) continue;

            float alpha = Math.max(0.08f, 1f - absDist * 0.42f);
            float scale = Math.max(0.70f, 1f - absDist * 0.12f);

            int c = absDist < 0.45f ? Color.parseColor("#F4F4F4") : Color.parseColor("#9A9A9A");
            textPaint.setColor(c);
            textPaint.setAlpha((int) (alpha * 255f));

            canvas.save();
            canvas.translate(cx, itemY);
            canvas.scale(scale, scale);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float baseline = -(fm.ascent + fm.descent) / 2f;
            canvas.drawText(String.format(Locale.US, "%02d", displayVal), 0f, baseline, textPaint);
            canvas.restore();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (getParent() != null) {
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        if (velocityTracker == null) {
            velocityTracker = VelocityTracker.obtain();
        }
        velocityTracker.addMovement(event);

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                scroller.abortAnimation();
                lastTouchY = event.getY();
                isDragging = true;
                return true;

            case MotionEvent.ACTION_MOVE:
                float dy = lastTouchY - event.getY();
                lastTouchY = event.getY();
                scrollOffsetPx += dy;
                checkValueChanged();
                invalidate();
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                isDragging = false;
                velocityTracker.computeCurrentVelocity(1000, maxFlingVelocity);
                int vy = (int) velocityTracker.getYVelocity();
                velocityTracker.recycle();
                velocityTracker = null;

                if (Math.abs(vy) > minFlingVelocity) {
                    scroller.fling(0, Math.round(scrollOffsetPx), 0, -vy,
                            0, 0, Integer.MIN_VALUE / 2, Integer.MAX_VALUE / 2);
                    postInvalidateOnAnimation();
                } else {
                    snapToNearest();
                }
                return true;
        }
        return super.onTouchEvent(event);
    }

    private void snapToNearest() {
        float target = Math.round(scrollOffsetPx / itemHeightPx) * itemHeightPx;
        int dy = Math.round(target - scrollOffsetPx);
        if (dy != 0) {
            scroller.startScroll(0, Math.round(scrollOffsetPx), 0, dy, 180);
            postInvalidateOnAnimation();
        }
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollOffsetPx = scroller.getCurrY();
            checkValueChanged();
            invalidate();
            if (scroller.isFinished() && !isDragging) {
                snapToNearest();
            } else {
                postInvalidateOnAnimation();
            }
        }
    }
}
