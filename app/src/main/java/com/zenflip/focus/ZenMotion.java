package com.zenflip.focus;

import android.annotation.SuppressLint;
import android.os.Build;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;

import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

public final class ZenMotion {

    private ZenMotion() {
    }

    public static void attachSpringPress(View view) {
        attachSpringPress(view, 0.96f, true);
    }

    @SuppressLint("ClickableViewAccessibility")
    public static void attachSpringPress(View view, float pressedScale, boolean withHaptic) {
        if (view == null) return;
        view.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                springToScale(v, pressedScale, 600f, SpringForce.DAMPING_RATIO_NO_BOUNCY);
            } else if (action == MotionEvent.ACTION_UP) {
                springToScale(v, 1f, 440f, 0.58f);
                if (withHaptic) {
                    performTapHaptic(v);
                }
            } else if (action == MotionEvent.ACTION_CANCEL) {
                springToScale(v, 1f, 440f, 0.65f);
            }
            return false;
        });
    }

    public static void springToScale(View view, float targetScale, float stiffness, float dampingRatio) {
        if (view == null) return;
        SpringAnimation sx = new SpringAnimation(view, DynamicAnimation.SCALE_X, targetScale);
        sx.getSpring().setStiffness(stiffness).setDampingRatio(dampingRatio);
        sx.start();

        SpringAnimation sy = new SpringAnimation(view, DynamicAnimation.SCALE_Y, targetScale);
        sy.getSpring().setStiffness(stiffness).setDampingRatio(dampingRatio);
        sy.start();
    }

    public static void popBadge(View view) {
        if (view == null) return;
        view.setScaleX(0.76f);
        view.setScaleY(0.76f);
        view.setAlpha(0.6f);

        view.animate()
                .alpha(1f)
                .setDuration(180L)
                .setInterpolator(new DecelerateInterpolator())
                .start();

        SpringAnimation sx = new SpringAnimation(view, DynamicAnimation.SCALE_X, 1f);
        sx.getSpring().setStiffness(380f).setDampingRatio(0.48f);
        sx.start();

        SpringAnimation sy = new SpringAnimation(view, DynamicAnimation.SCALE_Y, 1f);
        sy.getSpring().setStiffness(380f).setDampingRatio(0.48f);
        sy.start();

        performConfirmHaptic(view);
    }

    public static void shakeHorizontal(View view) {
        if (view == null) return;
        float density = view.getResources().getDisplayMetrics().density;
        view.setTranslationX(12f * density);
        SpringAnimation anim = new SpringAnimation(view, DynamicAnimation.TRANSLATION_X, 0f);
        anim.getSpring()
                .setStiffness(900f)
                .setDampingRatio(0.28f);
        anim.start();
        performRejectHaptic(view);
    }

    public static void animateTabEnter(View view) {
        if (view == null) return;
        float density = view.getResources().getDisplayMetrics().density;
        view.animate().cancel();
        view.setAlpha(0f);
        view.setTranslationY(14f * density);

        view.animate()
                .alpha(1f)
                .setDuration(220L)
                .setInterpolator(new DecelerateInterpolator())
                .start();

        SpringAnimation slide = new SpringAnimation(view, DynamicAnimation.TRANSLATION_Y, 0f);
        slide.getSpring()
                .setStiffness(420f)
                .setDampingRatio(0.82f);
        slide.start();
    }

    public static void animateStaggeredChildren(ViewGroup container, long baseDelayMs, long stepDelayMs) {
        if (container == null) return;
        float density = container.getResources().getDisplayMetrics().density;
        int count = container.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = container.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) continue;
            child.setAlpha(0f);
            child.setTranslationY(18f * density);
            long delay = baseDelayMs + (i * stepDelayMs);
            child.postDelayed(() -> {
                child.animate()
                        .alpha(1f)
                        .setDuration(240L)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
                SpringAnimation ty = new SpringAnimation(child, DynamicAnimation.TRANSLATION_Y, 0f);
                ty.getSpring().setStiffness(360f).setDampingRatio(0.78f);
                ty.start();
            }, delay);
        }
    }

    public static void animateFloatingCardIn(View card) {
        if (card == null) return;
        float density = card.getResources().getDisplayMetrics().density;
        card.animate().cancel();
        card.setAlpha(0f);
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        card.setTranslationY(12f * density);

        card.animate()
                .alpha(1f)
                .setDuration(200L)
                .setInterpolator(new DecelerateInterpolator())
                .start();

        SpringAnimation ty = new SpringAnimation(card, DynamicAnimation.TRANSLATION_Y, 0f);
        ty.getSpring().setStiffness(420f).setDampingRatio(0.75f);
        ty.start();

        springToScale(card, 1f, 420f, 0.72f);
    }

    public static void performTapHaptic(View view) {
        if (view == null) return;
        try {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        } catch (Exception ignored) {
        }
    }

    public static void performTickHaptic(View view) {
        if (view == null) return;
        try {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        } catch (Exception ignored) {
        }
    }

    public static void performConfirmHaptic(View view) {
        if (view == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
            } else {
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            }
        } catch (Exception ignored) {
        }
    }

    public static void performRejectHaptic(View view) {
        if (view == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                view.performHapticFeedback(HapticFeedbackConstants.REJECT);
            } else {
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            }
        } catch (Exception ignored) {
        }
    }
}
