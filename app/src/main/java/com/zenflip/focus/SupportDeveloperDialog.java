package com.zenflip.focus;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

/**
 * Full-screen Pure-AMOLED + Liquid Glass Support Developer page.
 * - Numeric input box strictly bounded to ₹10–₹100 (blocks typing >100 or submitting <10).
 * - Exactly 3 quick-select buttons below: ₹10, ₹50, ₹100.
 * - Zero manual self-confirm button: verifies once against real server-pushed receipts.
 */
public class SupportDeveloperDialog {

    public interface OnPaymentVerifiedListener {
        void onPaymentVerified(int verifiedAmountInr, String durationLabel);
    }

    private final Activity activity;
    private final SupportDeveloperManager supportManager;
    private final OnPaymentVerifiedListener verifiedListener;
    private Dialog dialog;

    private int currentValidAmount = SupportDeveloperManager.DEFAULT_SUPPORT_AMOUNT_INR;
    private boolean isAmountValid = true;
    private boolean updatingTextProgrammatically = false;

    private View inputBoxContainer;
    private EditText etSupportAmount;
    private TextView tvTierBadge;
    private TextView tvValidationError;
    private TextView btnQuick10;
    private TextView btnQuick50;
    private TextView btnQuick100;
    private TextView btnPayUpi;
    private TextView btnVerifyQr;
    private View verifyStatusCard;
    private TextView tvVerifyStatus;

    public SupportDeveloperDialog(Activity activity,
                                  SupportDeveloperManager supportManager,
                                  OnPaymentVerifiedListener verifiedListener) {
        this.activity = activity;
        this.supportManager = supportManager;
        this.verifiedListener = verifiedListener;
    }

    public boolean isShowing() {
        return dialog != null && dialog.isShowing();
    }

    public void show() {
        if (activity.isFinishing() || activity.isDestroyed() || isShowing()) return;
        if (supportManager.isSupportHiddenByPayment()) return;

        currentValidAmount = SupportDeveloperManager.DEFAULT_SUPPORT_AMOUNT_INR;
        isAmountValid = true;

        dialog = new Dialog(activity, R.style.Theme_ZenFlip_FullScreenDialog);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(R.layout.dialog_support_developer);
        dialog.setCancelable(true);

        Window win = dialog.getWindow();
        if (win != null) {
            WindowCompat.setDecorFitsSystemWindows(win, false);
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }

        View root = dialog.findViewById(R.id.supportPageRoot);
        View card = dialog.findViewById(R.id.supportPageCard);
        View btnClose = dialog.findViewById(R.id.btnSupportClose);
        TextView tvUpiHint = dialog.findViewById(R.id.tvSupportUpiIdHint);

        tvTierBadge = dialog.findViewById(R.id.tvSupportTierBadge);
        inputBoxContainer = dialog.findViewById(R.id.supportAmountInputBox);
        etSupportAmount = dialog.findViewById(R.id.etSupportAmount);
        tvValidationError = dialog.findViewById(R.id.tvAmountValidationError);
        btnQuick10 = dialog.findViewById(R.id.btnQuickAmount10);
        btnQuick50 = dialog.findViewById(R.id.btnQuickAmount50);
        btnQuick100 = dialog.findViewById(R.id.btnQuickAmount100);
        btnPayUpi = dialog.findViewById(R.id.btnPayViaUpiApp);
        btnVerifyQr = dialog.findViewById(R.id.btnVerifyQrPayment);
        verifyStatusCard = dialog.findViewById(R.id.supportVerifyStatusCard);
        tvVerifyStatus = dialog.findViewById(R.id.tvSupportVerifyStatus);

        final int bL = root.getPaddingLeft();
        final int bT = root.getPaddingTop();
        final int bR = root.getPaddingRight();
        final int bB = root.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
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

        String upiId = SupportDeveloperManager.getConfiguredUpiId();
        tvUpiHint.setText(upiId.isEmpty()
                ? ("Scan UPI QR  •  " + SupportDeveloperManager.DEVELOPER_PAYEE_NAME)
                : (upiId + "  •  " + SupportDeveloperManager.DEVELOPER_PAYEE_NAME));

        ZenMotion.attachSpringPress(btnClose, 0.94f, true);
        ZenMotion.attachSpringPress(btnQuick10, 0.94f, false);
        ZenMotion.attachSpringPress(btnQuick50, 0.94f, false);
        ZenMotion.attachSpringPress(btnQuick100, 0.94f, false);
        ZenMotion.attachSpringPress(btnPayUpi);
        ZenMotion.attachSpringPress(btnVerifyQr, 0.95f, true);

        // Strict numeric InputFilter: digits only, no leading 0, and NEVER allows typing > 100
        InputFilter rangeGuardFilter = (source, start, end, dest, dstart, dend) -> {
            StringBuilder candidate = new StringBuilder();
            candidate.append(dest, 0, dstart);
            for (int i = start; i < end; i++) {
                char c = source.charAt(i);
                if (!Character.isDigit(c)) {
                    return "";
                }
                candidate.append(c);
            }
            candidate.append(dest, dend, dest.length());
            String nextStr = candidate.toString();
            if (nextStr.isEmpty()) {
                return null;
            }
            // Reject leading zero (prevents "0", "00", "05")
            if (nextStr.startsWith("0")) {
                ZenMotion.shakeHorizontal(inputBoxContainer);
                return "";
            }
            try {
                int parsed = Integer.parseInt(nextStr);
                if (parsed > SupportDeveloperManager.MAX_SUPPORT_AMOUNT_INR) {
                    ZenMotion.shakeHorizontal(inputBoxContainer);
                    return "";
                }
            } catch (NumberFormatException e) {
                return "";
            }
            return null;
        };
        etSupportAmount.setFilters(new InputFilter[]{
                new InputFilter.LengthFilter(3),
                rangeGuardFilter
        });

        etSupportAmount.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                if (updatingTextProgrammatically) return;
                evaluateTypedAmount(s == null ? "" : s.toString().trim(), false);
            }
        });

        btnQuick10.setOnClickListener(v -> selectQuickAmount(10, v));
        btnQuick50.setOnClickListener(v -> selectQuickAmount(50, v));
        btnQuick100.setOnClickListener(v -> selectQuickAmount(100, v));

        btnClose.setOnClickListener(v -> dismiss());

        btnPayUpi.setOnClickListener(v -> {
            if (!isAmountValid || !SupportDeveloperManager.isValidAmountInr(currentValidAmount)) {
                tvValidationError.setVisibility(View.VISIBLE);
                ZenMotion.shakeHorizontal(inputBoxContainer);
                Toast.makeText(activity, "Enter an amount between ₹10 and ₹100", Toast.LENGTH_SHORT).show();
                return;
            }
            ZenMotion.performConfirmHaptic(v);
            supportManager.beginOneTimePaymentAndLaunchUpi(
                    activity,
                    currentValidAmount,
                    true,
                    createVerificationListener()
            );
        });

        btnVerifyQr.setOnClickListener(v -> {
            if (!isAmountValid || !SupportDeveloperManager.isValidAmountInr(currentValidAmount)) {
                tvValidationError.setVisibility(View.VISIBLE);
                ZenMotion.shakeHorizontal(inputBoxContainer);
                Toast.makeText(activity, "Enter the exact ₹10–₹100 amount you paid first", Toast.LENGTH_SHORT).show();
                return;
            }
            ZenMotion.performTapHaptic(v);
            supportManager.beginOneTimePaymentAndLaunchUpi(
                    activity,
                    currentValidAmount,
                    false,
                    createVerificationListener()
            );
        });

        dialog.setOnDismissListener(d -> {
            if (supportManager.isSupportHiddenByPayment()) {
                supportManager.stopPaymentVerification(true);
            } else {
                supportManager.stopPaymentVerification(false);
            }
        });

        setAmountFieldText(SupportDeveloperManager.DEFAULT_SUPPORT_AMOUNT_INR);
        evaluateTypedAmount(String.valueOf(SupportDeveloperManager.DEFAULT_SUPPORT_AMOUNT_INR), false);

        dialog.show();
        ViewCompat.requestApplyInsets(root);
        if (card != null) {
            ZenMotion.animateFloatingCardIn(card);
        }

        if (supportManager.hasActivePendingPaymentSession()) {
            supportManager.resumePendingPaymentVerificationIfAny(createVerificationListener());
        }
    }

    private void selectQuickAmount(int amount, View tappedView) {
        ZenMotion.performTickHaptic(tappedView);
        setAmountFieldText(amount);
        evaluateTypedAmount(String.valueOf(amount), true);
    }

    private void setAmountFieldText(int amount) {
        updatingTextProgrammatically = true;
        String text = String.valueOf(amount);
        etSupportAmount.setText(text);
        etSupportAmount.setSelection(text.length());
        updatingTextProgrammatically = false;
    }

    private void evaluateTypedAmount(String raw, boolean animateBadge) {
        int parsed = -1;
        if (!raw.isEmpty()) {
            try {
                parsed = Integer.parseInt(raw);
            } catch (NumberFormatException ignored) {
            }
        }

        if (SupportDeveloperManager.isValidAmountInr(parsed)) {
            currentValidAmount = parsed;
            isAmountValid = true;
            tvValidationError.setVisibility(View.GONE);

            String tierLabel = SupportDeveloperManager.getTierLabelForAmount(parsed).toUpperCase();
            tvTierBadge.setText("HIDES SUPPORT PROMPTS FOR " + tierLabel);
            if (animateBadge) {
                ZenMotion.popBadge(tvTierBadge);
            }

            btnPayUpi.setAlpha(1f);
            btnPayUpi.setText("PAY  ₹" + parsed + "  VIA UPI APP");
        } else {
            isAmountValid = false;
            tvValidationError.setVisibility(View.VISIBLE);
            tvValidationError.setText("Minimum ₹10 and maximum ₹100");
            btnPayUpi.setAlpha(0.45f);
            btnPayUpi.setText("ENTER ₹10 – ₹100 TO PAY");
        }

        styleQuickPreset(btnQuick10, isAmountValid && currentValidAmount == 10);
        styleQuickPreset(btnQuick50, isAmountValid && currentValidAmount == 50);
        styleQuickPreset(btnQuick100, isAmountValid && currentValidAmount == 100);
    }

    private void styleQuickPreset(TextView pill, boolean active) {
        if (pill == null) return;
        pill.setBackgroundResource(active ? R.drawable.bg_chip_active : R.drawable.bg_chip_dark);
        pill.setTextColor(active ? Color.BLACK : ContextCompat.getColor(activity, R.color.text_secondary));
    }

    private SupportDeveloperManager.VerificationListener createVerificationListener() {
        return new SupportDeveloperManager.VerificationListener() {
            @Override
            public void onWaitingForReceipt(String refCode, int expectedAmountInr) {
                if (!isShowing()) return;
                verifyStatusCard.setVisibility(View.VISIBLE);
                verifyStatusCard.setBackgroundResource(R.drawable.bg_badge_emerald);
                tvVerifyStatus.setTextColor(ContextCompat.getColor(activity, R.color.accent_emerald));
                tvVerifyStatus.setText("Checking for your ₹" + expectedAmountInr
                        + " payment receipt... You can close this screen and keep using ZenFlip — it auto-confirms within ~1 min once received.");
            }

            @Override
            public void onPaymentVerified(int verifiedAmountInr, String durationLabel) {
                if (isShowing()) {
                    dismiss();
                }
                Toast.makeText(
                        activity,
                        "Verified ₹" + verifiedAmountInr + " received! Thank you — hidden for " + durationLabel + " ❤️",
                        Toast.LENGTH_LONG
                ).show();
                if (verifiedListener != null) {
                    verifiedListener.onPaymentVerified(verifiedAmountInr, durationLabel);
                }
            }

            @Override
            public void onVerificationStatus(String statusMessage) {
                if (!isShowing()) return;
                verifyStatusCard.setVisibility(View.VISIBLE);
                verifyStatusCard.setBackgroundResource(R.drawable.bg_badge_amber);
                tvVerifyStatus.setTextColor(ContextCompat.getColor(activity, R.color.accent_amber));
                tvVerifyStatus.setText(statusMessage);
            }

            @Override
            public void onVerificationTimedOut() {
                if (!isShowing()) return;
                verifyStatusCard.setVisibility(View.VISIBLE);
                verifyStatusCard.setBackgroundResource(R.drawable.bg_badge_amber);
                tvVerifyStatus.setTextColor(ContextCompat.getColor(activity, R.color.accent_amber));
                tvVerifyStatus.setText("No payment receipt received in this 30-min window. If your payment failed, tap Pay again anytime.");
            }
        };
    }

    public void dismiss() {
        if (dialog != null && dialog.isShowing()) {
            try {
                dialog.dismiss();
            } catch (Exception ignored) {
            }
        }
    }
}
