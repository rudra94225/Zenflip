package com.zenflip.focus;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.SpringAnimation;

import java.util.ArrayList;
import java.util.List;

public class SlidingPillBar extends FrameLayout {

    public interface OnItemSelectedListener {
        void onItemSelected(int index);
    }

    private final View indicatorView;
    private final LinearLayout itemsContainer;
    private final List<TextView> itemViews = new ArrayList<>();
    private final boolean isVertical;

    private int selectedIndex = 0;
    private OnItemSelectedListener listener;
    private SpringAnimation springX;
    private SpringAnimation springY;
    private ValueAnimator sizeAnimator;

    public SlidingPillBar(Context context) {
        this(context, null);
    }

    public SlidingPillBar(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public SlidingPillBar(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        this.isVertical = "vertical".equals(getTag());
        setClipChildren(false);
        setClipToPadding(false);

        indicatorView = new View(context);
        indicatorView.setBackgroundResource(R.drawable.bg_white_pill);
        LayoutParams indLp = new LayoutParams(0, 0);
        addView(indicatorView, indLp);

        itemsContainer = new LinearLayout(context);
        itemsContainer.setOrientation(isVertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        itemsContainer.setGravity(Gravity.CENTER);
        addView(itemsContainer, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));
    }

    public void setItems(String[] labels, OnItemSelectedListener listener) {
        this.listener = listener;
        itemsContainer.removeAllViews();
        itemViews.clear();

        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView tv = new TextView(getContext());
            tv.setText(labels[i]);
            tv.setGravity(Gravity.CENTER);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, isVertical ? 9.5f : 11f);
            tv.setLetterSpacing(isVertical ? 0.08f : 0.14f);
            tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            tv.setSingleLine(true);

            LinearLayout.LayoutParams lp = isVertical
                    ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                    : new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            tv.setLayoutParams(lp);

            ZenMotion.attachSpringPress(tv, 0.94f, false);
            tv.setOnClickListener(v -> {
                if (idx != selectedIndex) {
                    ZenMotion.performTickHaptic(v);
                    setSelectedIndex(idx, true);
                    if (this.listener != null) {
                        this.listener.onItemSelected(idx);
                    }
                }
            });

            itemsContainer.addView(tv);
            itemViews.add(tv);
        }

        post(() -> setSelectedIndex(selectedIndex, false));
    }

    public void setSelectedIndex(int index, boolean animate) {
        if (itemViews.isEmpty()) {
            selectedIndex = index;
            return;
        }
        int clamped = Math.max(0, Math.min(itemViews.size() - 1, index));
        int prevIndex = selectedIndex;
        selectedIndex = clamped;
        updateTextColors(animate && prevIndex != clamped, prevIndex);

        TextView target = itemViews.get(clamped);
        if (target.getWidth() == 0 || target.getHeight() == 0) {
            post(() -> snapOrSlideTo(itemViews.get(selectedIndex), false));
        } else {
            snapOrSlideTo(target, animate);
        }
    }

    private void updateTextColors(boolean animate, int prevIndex) {
        int activeColor = Color.BLACK;
        int inactiveColor = Color.parseColor("#8E94A3");
        for (int i = 0; i < itemViews.size(); i++) {
            TextView tv = itemViews.get(i);
            if (!animate) {
                tv.setTextColor(i == selectedIndex ? activeColor : inactiveColor);
            } else if (i == selectedIndex) {
                animateTextColor(tv, inactiveColor, activeColor);
            } else if (i == prevIndex) {
                animateTextColor(tv, activeColor, inactiveColor);
            } else {
                tv.setTextColor(inactiveColor);
            }
        }
    }

    private void animateTextColor(TextView tv, int from, int to) {
        ValueAnimator va = ValueAnimator.ofObject(new ArgbEvaluator(), from, to);
        va.setDuration(200L);
        va.addUpdateListener(a -> tv.setTextColor((int) a.getAnimatedValue()));
        va.start();
    }

    private void snapOrSlideTo(View target, boolean animate) {
        float targetX = target.getLeft();
        float targetY = target.getTop();
        int targetW = target.getWidth();
        int targetH = target.getHeight();

        if (!animate || indicatorView.getWidth() == 0) {
            cancelRunningAnimations();
            LayoutParams lp = (LayoutParams) indicatorView.getLayoutParams();
            lp.width = targetW;
            lp.height = targetH;
            indicatorView.setLayoutParams(lp);
            indicatorView.setTranslationX(targetX);
            indicatorView.setTranslationY(targetY);
            return;
        }

        cancelRunningAnimations();

        springX = new SpringAnimation(indicatorView, DynamicAnimation.TRANSLATION_X, targetX);
        springX.getSpring().setStiffness(480f).setDampingRatio(0.74f);
        springX.start();

        springY = new SpringAnimation(indicatorView, DynamicAnimation.TRANSLATION_Y, targetY);
        springY.getSpring().setStiffness(480f).setDampingRatio(0.74f);
        springY.start();

        final int startW = indicatorView.getWidth();
        final int startH = indicatorView.getHeight();
        if (startW != targetW || startH != targetH) {
            sizeAnimator = ValueAnimator.ofFloat(0f, 1f);
            sizeAnimator.setDuration(220L);
            sizeAnimator.addUpdateListener(anim -> {
                float f = (float) anim.getAnimatedValue();
                LayoutParams lp = (LayoutParams) indicatorView.getLayoutParams();
                int newW = Math.max(1, (int) (startW + (targetW - startW) * f));
                int newH = Math.max(1, (int) (startH + (targetH - startH) * f));
                if (lp.width != newW || lp.height != newH) {
                    lp.width = newW;
                    lp.height = newH;
                    indicatorView.setLayoutParams(lp);
                }
            });
            sizeAnimator.start();
        }
    }

    private void cancelRunningAnimations() {
        if (springX != null) springX.cancel();
        if (springY != null) springY.cancel();
        if (sizeAnimator != null) sizeAnimator.cancel();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (!itemViews.isEmpty()) {
            post(() -> snapOrSlideTo(itemViews.get(selectedIndex), false));
        }
    }
}
