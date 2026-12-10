package com.zenflip.focus;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.TextView;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

/**
 * Warm, minimal Liquid Glass prompt shown once after 2.5 hours of active foreground usage.
 * Declining or dismissing permanently stops future auto-prompts without blocking manual access.
 */
public class SupportPromptDialog {

    public interface OnPromptChoiceListener {
        void onAgreeToSupport();
        void onDeclinePermanently();
    }

    private final Activity activity;
    private final View backdropBlurTarget;
    private final OnPromptChoiceListener listener;
    private Dialog dialog;
    private boolean choiceHandled = false;

    public SupportPromptDialog(Activity activity, View backdropBlurTarget, OnPromptChoiceListener listener) {
        this.activity = activity;
        this.backdropBlurTarget = backdropBlurTarget;
        this.listener = listener;
    }

    public boolean isShowing() {
        return dialog != null && dialog.isShowing();
    }

    public void show() {
        if (activity.isFinishing() || activity.isDestroyed() || isShowing()) return;
        choiceHandled = false;

        dialog = new Dialog(activity, R.style.Theme_ZenFlip_FullScreenDialog);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(R.layout.dialog_support_prompt);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);

        Window win = dialog.getWindow();
        if (win != null) {
            WindowCompat.setDecorFitsSystemWindows(win, false);
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }

        View scrim = dialog.findViewById(R.id.supportPromptScrim);
        View card = dialog.findViewById(R.id.supportPromptCard);
        TextView btnAgree = dialog.findViewById(R.id.btnSupportPromptAgree);
        TextView btnDecline = dialog.findViewById(R.id.btnSupportPromptDecline);

        final int bL = scrim.getPaddingLeft();
        final int bT = scrim.getPaddingTop();
        final int bR = scrim.getPaddingRight();
        final int bB = scrim.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(scrim, (v, insets) -> {
            Insets sys = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets cut = insets.getInsets(WindowInsetsCompat.Type.displayCutout());
            v.setPadding(
                    bL + Math.max(sys.left, cut.left),
                    bT + Math.max(sys.top, cut.top),
                    bR + Math.max(sys.right, cut.right),
                    bB + Math.max(sys.bottom, cut.bottom)
            );
            return insets;
        });

        ZenMotion.attachSpringPress(btnAgree);
        ZenMotion.attachSpringPress(btnDecline, 0.95f, true);

        btnAgree.setOnClickListener(v -> {
            choiceHandled = true;
            ZenMotion.performConfirmHaptic(v);
            dismiss();
            if (listener != null) listener.onAgreeToSupport();
        });

        btnDecline.setOnClickListener(v -> {
            choiceHandled = true;
            dismiss();
            if (listener != null) listener.onDeclinePermanently();
        });

        scrim.setOnClickListener(v -> dialog.cancel());
        card.setOnClickListener(v -> {});

        dialog.setOnCancelListener(d -> {
            if (!choiceHandled) {
                choiceHandled = true;
                if (listener != null) listener.onDeclinePermanently();
            }
        });

        dialog.setOnDismissListener(d -> LiquidGlassHelper.setBackdropBlur(backdropBlurTarget, false, 0f));

        LiquidGlassHelper.setBackdropBlur(backdropBlurTarget, true, 12f);
        dialog.show();
        ViewCompat.requestApplyInsets(scrim);
        ZenMotion.animateFloatingCardIn(card);
    }

    public void dismiss() {
        if (dialog != null && dialog.isShowing()) {
            try {
                dialog.dismiss();
            } catch (Exception ignored) {
            }
        }
        LiquidGlassHelper.setBackdropBlur(backdropBlurTarget, false, 0f);
    }
}
