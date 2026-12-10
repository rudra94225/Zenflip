package com.zenflip.focus;

import android.app.Activity;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.SpringAnimation;

import java.util.Arrays;
import java.util.List;

public class SpotlightTutorialOverlay {

    public interface HostCallbacks {
        void onSelectTabForTutorial(int tabIndex);
        View onFindTutorialTarget(int targetViewId);
        void onTutorialFinished();
    }

    private static class Step {
        final int tabIndex;
        final int targetViewId;
        final String stepBadge;
        final String headline;
        final String description;
        final float paddingDp;
        final float cornerDp;

        Step(int tabIndex, int targetViewId, String stepBadge, String headline, String description,
             float paddingDp, float cornerDp) {
            this.tabIndex = tabIndex;
            this.targetViewId = targetViewId;
            this.stepBadge = stepBadge;
            this.headline = headline;
            this.description = description;
            this.paddingDp = paddingDp;
            this.cornerDp = cornerDp;
        }
    }

    private static final List<Step> STEPS = Arrays.asList(
            new Step(0, R.id.flipClockContainer, "CLOCK  •  1 OF 6",
                    "Tap Clock to Set Time",
                    "Dial any custom duration with tactile clicks, or switch to Counter mode above.",
                    8f, 24f),
            new Step(0, R.id.btnStartPause, "ZEN MODE  •  2 OF 6",
                    "Auto-Hides Into Zen Mode",
                    "Hit Start and hands off—controls fade away in 2 seconds for pure focus.",
                    10f, 26f),
            new Step(1, R.id.cardShieldToggles, "SHIELD  •  3 OF 6",
                    "Kill Shorts, Keep Chats",
                    "Block YouTube Shorts and Instagram Reels without ever losing your DMs or feed.",
                    6f, 24f),
            new Step(1, R.id.shieldAppsSearchRow, "APP LIMITS  •  4 OF 6",
                    "Block Apps & Set Limits",
                    "Lock distracting apps completely or cap daily screen time per app.",
                    8f, 20f),
            new Step(2, R.id.cardStudyControls, "STUDY ENGINE  •  5 OF 6",
                    "Auto-Focus on Study Videos",
                    "Works online and offline—tracks lectures automatically and pauses non-study videos.",
                    6f, 24f),
            new Step(3, R.id.btnRankProfile, "RANK  •  6 OF 6",
                    "Climb the Live Board",
                    "Race live scholars with cloud sync. Tap MY ID anytime to replay this guide.",
                    10f, 20f)
    );

    private final Activity activity;
    private final ViewGroup rootHost;
    private final HostCallbacks callbacks;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float density;

    private View overlayRoot;
    private SpotlightMaskView maskView;
    private View tooltipCard;
    private TextView tvStepBadge;
    private TextView tvHeadline;
    private TextView tvDescription;
    private LinearLayout dotsContainer;
    private TextView btnSkip;
    private TextView btnNext;

    private int currentStep = 0;
    private boolean showing = false;
    private int safeTopInset = 0;
    private int safeBottomInset = 0;

    public SpotlightTutorialOverlay(Activity activity, ViewGroup rootHost, HostCallbacks callbacks) {
        this.activity = activity;
        this.rootHost = rootHost;
        this.callbacks = callbacks;
        this.density = activity.getResources().getDisplayMetrics().density;
    }

    public boolean isShowing() {
        return showing;
    }

    public void setSafeInsets(int topPx, int bottomPx) {
        this.safeTopInset = topPx;
        this.safeBottomInset = bottomPx;
    }

    public void start() {
        if (showing || rootHost == null) return;
        showing = true;
        currentStep = 0;

        overlayRoot = LayoutInflater.from(activity).inflate(R.layout.overlay_spotlight_tutorial, rootHost, false);
        maskView = overlayRoot.findViewById(R.id.spotlightMaskView);
        tooltipCard = overlayRoot.findViewById(R.id.spotlightTooltipCard);
        tvStepBadge = overlayRoot.findViewById(R.id.tvTutorialStepBadge);
        tvHeadline = overlayRoot.findViewById(R.id.tvTutorialHeadline);
        tvDescription = overlayRoot.findViewById(R.id.tvTutorialDesc);
        dotsContainer = overlayRoot.findViewById(R.id.tutorialDotsContainer);
        btnSkip = overlayRoot.findViewById(R.id.btnTutorialSkip);
        btnNext = overlayRoot.findViewById(R.id.btnTutorialNext);

        ZenMotion.attachSpringPress(btnNext);
        ZenMotion.attachSpringPress(btnSkip, 0.94f, true);

        btnSkip.setOnClickListener(v -> finishTutorial());
        btnNext.setOnClickListener(v -> {
            if (currentStep + 1 < STEPS.size()) {
                currentStep++;
                renderStep(true);
            } else {
                ZenMotion.performConfirmHaptic(v);
                finishTutorial();
            }
        });

        overlayRoot.setOnClickListener(v -> {
            if (currentStep + 1 < STEPS.size()) {
                currentStep++;
                renderStep(true);
            } else {
                finishTutorial();
            }
        });
        tooltipCard.setOnClickListener(v -> {});

        rootHost.addView(overlayRoot, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        overlayRoot.setAlpha(0f);
        overlayRoot.animate().alpha(1f).setDuration(220L).start();

        renderStep(false);
    }

    private void renderStep(boolean animateTransition) {
        if (!showing || currentStep < 0 || currentStep >= STEPS.size()) return;
        final Step step = STEPS.get(currentStep);

        tvStepBadge.setText(step.stepBadge);
        tvHeadline.setText(step.headline);
        tvDescription.setText(step.description);
        btnNext.setText(currentStep == STEPS.size() - 1 ? "LET'S GO" : "NEXT");
        renderDots();

        if (callbacks != null) {
            callbacks.onSelectTabForTutorial(step.tabIndex);
        }

        handler.removeCallbacksAndMessages(null);
        handler.postDelayed(() -> positionSpotlightAndTooltip(step, animateTransition), 120L);
    }

    private void renderDots() {
        dotsContainer.removeAllViews();
        int activeW = Math.round(18f * density);
        int dotSize = Math.round(6f * density);
        int margin = Math.round(5f * density);

        for (int i = 0; i < STEPS.size(); i++) {
            View dot = new View(activity);
            boolean active = (i == currentStep);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(active ? activeW : dotSize, dotSize);
            lp.setMarginEnd(margin);
            dot.setLayoutParams(lp);
            dot.setBackgroundResource(active ? R.drawable.bg_dot_active : R.drawable.bg_dot_inactive);
            dotsContainer.addView(dot);
        }
    }

    private void positionSpotlightAndTooltip(Step step, boolean animateMorph) {
        if (!showing || overlayRoot == null || rootHost == null) return;

        View target = callbacks != null ? callbacks.onFindTutorialTarget(step.targetViewId) : null;
        int hostW = rootHost.getWidth();
        int hostH = rootHost.getHeight();
        if (hostW <= 0 || hostH <= 0) return;

        RectF holeRect = new RectF();
        if (target != null && target.getVisibility() == View.VISIBLE && target.getWidth() > 0 && target.getHeight() > 0) {
            int[] hostLoc = new int[2];
            int[] targetLoc = new int[2];
            rootHost.getLocationInWindow(hostLoc);
            target.getLocationInWindow(targetLoc);

            float pad = step.paddingDp * density;
            float left = Math.max(8f * density, (targetLoc[0] - hostLoc[0]) - pad);
            float top = Math.max(safeTopInset + 6f * density, (targetLoc[1] - hostLoc[1]) - pad);
            float right = Math.min(hostW - 8f * density, (targetLoc[0] - hostLoc[0]) + target.getWidth() + pad);
            float bottom = Math.min(hostH - safeBottomInset - 6f * density, (targetLoc[1] - hostLoc[1]) + target.getHeight() + pad);

            float maxHoleH = hostH * 0.44f;
            if ((bottom - top) > maxHoleH) {
                bottom = top + maxHoleH;
            }
            holeRect.set(left, top, right, bottom);
        } else {
            float cx = hostW / 2f;
            float cy = hostH * 0.36f;
            holeRect.set(cx - 120f * density, cy - 50f * density, cx + 120f * density, cy + 50f * density);
        }

        maskView.setSpotlightRect(holeRect, step.cornerDp * density, animateMorph);

        tooltipCard.post(() -> {
            if (!showing) return;
            int cardH = tooltipCard.getHeight();
            if (cardH <= 0) cardH = Math.round(176f * density);

            float gap = 16f * density;
            float topLimit = safeTopInset + 16f * density;
            float bottomLimit = hostH - safeBottomInset - 18f * density;

            float spaceBelow = bottomLimit - (holeRect.bottom + gap);
            float spaceAbove = (holeRect.top - gap) - topLimit;

            float targetY;
            if (spaceBelow >= cardH || spaceBelow >= spaceAbove) {
                targetY = Math.min(bottomLimit - cardH, holeRect.bottom + gap);
            } else {
                targetY = Math.max(topLimit, holeRect.top - gap - cardH);
            }
            targetY = Math.max(topLimit, Math.min(bottomLimit - cardH, targetY));

            if (!animateMorph) {
                tooltipCard.setTranslationY(targetY + 14f * density);
                tooltipCard.setAlpha(0f);
                tooltipCard.setScaleX(0.95f);
                tooltipCard.setScaleY(0.95f);
                tooltipCard.animate().alpha(1f).setDuration(220L).start();
                ZenMotion.springToScale(tooltipCard, 1f, 420f, 0.72f);
            }

            SpringAnimation animY = new SpringAnimation(tooltipCard, DynamicAnimation.TRANSLATION_Y, targetY);
            animY.getSpring().setStiffness(380f).setDampingRatio(0.76f);
            animY.start();
        });
    }

    public void finishTutorial() {
        if (!showing) return;
        showing = false;
        handler.removeCallbacksAndMessages(null);

        final View toRemove = overlayRoot;
        overlayRoot = null;
        if (toRemove != null) {
            toRemove.animate()
                    .alpha(0f)
                    .setDuration(200L)
                    .withEndAction(() -> {
                        try {
                            rootHost.removeView(toRemove);
                        } catch (Exception ignored) {
                        }
                    })
                    .start();
        }
        if (callbacks != null) {
            callbacks.onTutorialFinished();
        }
    }

    public void dismissImmediate() {
        showing = false;
        handler.removeCallbacksAndMessages(null);
        if (overlayRoot != null && rootHost != null) {
            try {
                rootHost.removeView(overlayRoot);
            } catch (Exception ignored) {
            }
            overlayRoot = null;
        }
    }
}
