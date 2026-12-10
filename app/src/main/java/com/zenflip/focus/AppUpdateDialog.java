package com.zenflip.focus;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import java.io.File;

/**
 * Liquid Glass 3-Option In-App Update Modal:
 * 1. UPDATE NOW -> Immediately starts fast in-app download & triggers in-place install.
 * 2. REMIND ME LATER -> Closes for now and re-prompts the next time ZenFlip is opened.
 * 3. CANCEL -> Cancels any download and waits until the next 3-day automatic update check.
 */
public class AppUpdateDialog {

    private final Activity activity;
    private final View backdropBlurTarget;
    private final AppUpdateManager updateManager;
    private final AppUpdateManager.ReleaseInfo releaseInfo;

    private Dialog dialog;
    private View progressSection;
    private View progressTrack;
    private View progressFill;
    private TextView tvPercent;
    private TextView tvSpeed;
    private TextView tvBytes;
    private TextView tvStatusBanner;
    private TextView btnUpdateNow;
    private TextView btnRemindLater;
    private TextView btnCancel;

    private File readyApkFile;
    private boolean awaitingPermissionReturn = false;

    public AppUpdateDialog(Activity activity,
                           View backdropBlurTarget,
                           AppUpdateManager updateManager,
                           AppUpdateManager.ReleaseInfo releaseInfo) {
        this.activity = activity;
        this.backdropBlurTarget = backdropBlurTarget;
        this.updateManager = updateManager;
        this.releaseInfo = releaseInfo;
    }

    public boolean isShowing() {
        return dialog != null && dialog.isShowing();
    }

    public void show() {
        if (activity.isFinishing() || activity.isDestroyed() || isShowing()) return;

        dialog = new Dialog(activity, R.style.Theme_ZenFlip_FullScreenDialog);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(R.layout.dialog_app_update);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(false);

        Window win = dialog.getWindow();
        if (win != null) {
            WindowCompat.setDecorFitsSystemWindows(win, false);
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }

        View scrim = dialog.findViewById(R.id.updateDialogScrim);
        View card = dialog.findViewById(R.id.updateDialogCard);
        TextView tvBadge = dialog.findViewById(R.id.tvUpdateVersionBadge);
        TextView tvTitle = dialog.findViewById(R.id.tvUpdateTitle);
        TextView tvNotes = dialog.findViewById(R.id.tvUpdateReleaseNotes);

        progressSection = dialog.findViewById(R.id.updateProgressSection);
        progressTrack = dialog.findViewById(R.id.updateProgressTrack);
        progressFill = dialog.findViewById(R.id.updateProgressFill);
        tvPercent = dialog.findViewById(R.id.tvUpdatePercent);
        tvSpeed = dialog.findViewById(R.id.tvUpdateSpeed);
        tvBytes = dialog.findViewById(R.id.tvUpdateBytes);
        tvStatusBanner = dialog.findViewById(R.id.tvUpdateStatusBanner);
        btnUpdateNow = dialog.findViewById(R.id.btnUpdateNow);
        btnRemindLater = dialog.findViewById(R.id.btnUpdateRemindLater);
        btnCancel = dialog.findViewById(R.id.btnUpdateCancel);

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

        tvBadge.setText("UPDATE READY  •  " + releaseInfo.tagName);
        tvTitle.setText(releaseInfo.releaseName);
        tvNotes.setText(releaseInfo.releaseNotes);

        ZenMotion.attachSpringPress(btnUpdateNow);
        ZenMotion.attachSpringPress(btnRemindLater);
        ZenMotion.attachSpringPress(btnCancel);

        // Option 1: UPDATE NOW -> instant high-speed download & in-place install
        btnUpdateNow.setOnClickListener(v -> {
            if (readyApkFile != null && readyApkFile.exists()) {
                triggerInstallOrPermission(readyApkFile);
            } else if (!updateManager.isDownloading()) {
                beginDownload();
            }
        });

        // Option 2: REMIND ME LATER -> shows again next time the app is opened
        btnRemindLater.setOnClickListener(v -> {
            if (updateManager.isDownloading()) {
                updateManager.cancelDownload();
            }
            updateManager.markRemindMeLater();
            dismiss();
        });

        // Option 3: CANCEL -> waits until the next 3-day automatic check-in
        btnCancel.setOnClickListener(v -> {
            if (updateManager.isDownloading()) {
                updateManager.cancelDownload();
            }
            updateManager.markCancelledUntilNextPeriodicCheck();
            dismiss();
        });

        dialog.setOnCancelListener(d -> {
            if (updateManager.isDownloading()) {
                updateManager.cancelDownload();
            }
            updateManager.markCancelledUntilNextPeriodicCheck();
        });

        dialog.setOnDismissListener(d -> {
            if (updateManager.isDownloading()) {
                updateManager.cancelDownload();
            }
            LiquidGlassHelper.setBackdropBlur(backdropBlurTarget, false, 0f);
        });

        LiquidGlassHelper.setBackdropBlur(backdropBlurTarget, true, 12f);
        dialog.show();
        ViewCompat.requestApplyInsets(scrim);
        ZenMotion.animateFloatingCardIn(card);
    }

    private void beginDownload() {
        tvStatusBanner.setVisibility(View.GONE);
        progressSection.setVisibility(View.VISIBLE);
        tvPercent.setText("0%");
        tvSpeed.setText("Connecting...");
        tvBytes.setText("Starting fast in-app download...");
        btnUpdateNow.setEnabled(false);
        btnUpdateNow.setAlpha(0.65f);
        btnUpdateNow.setText("DOWNLOADING...");
        btnRemindLater.setVisibility(View.GONE);
        btnCancel.setText("CANCEL DOWNLOAD");

        updateManager.downloadApk(releaseInfo, new AppUpdateManager.DownloadCallback() {
            @Override
            public void onProgress(int percent, long downloadedBytes, long totalBytes, double bytesPerSecond) {
                if (!isShowing()) return;
                tvPercent.setText(percent + "%");
                tvSpeed.setText(AppUpdateManager.formatSpeed(bytesPerSecond));
                if (totalBytes > 0L) {
                    tvBytes.setText(AppUpdateManager.formatMegabytes(downloadedBytes)
                            + " / " + AppUpdateManager.formatMegabytes(totalBytes));
                } else {
                    tvBytes.setText(AppUpdateManager.formatMegabytes(downloadedBytes) + " downloaded");
                }
                progressTrack.post(() -> {
                    int trackW = progressTrack.getWidth();
                    if (trackW > 0) {
                        float frac = Math.max(0.04f, Math.min(1f, percent / 100f));
                        ViewGroup.LayoutParams lp = progressFill.getLayoutParams();
                        lp.width = Math.round(trackW * frac);
                        progressFill.setLayoutParams(lp);
                    }
                });
            }

            @Override
            public void onReadyToInstall(File apkFile) {
                if (!isShowing()) return;
                readyApkFile = apkFile;
                tvPercent.setText("100%");
                tvSpeed.setText("Verified ✓");
                tvBytes.setText("Installing directly over ZenFlip (keeps all data & tutorial state)...");
                btnUpdateNow.setEnabled(true);
                btnUpdateNow.setAlpha(1f);
                btnRemindLater.setVisibility(View.VISIBLE);
                btnCancel.setText("CANCEL");
                ZenMotion.popBadge(tvPercent);
                triggerInstallOrPermission(apkFile);
            }

            @Override
            public void onError(String message) {
                if (!isShowing()) return;
                btnUpdateNow.setEnabled(true);
                btnUpdateNow.setAlpha(1f);
                btnUpdateNow.setText("RETRY UPDATE");
                btnRemindLater.setVisibility(View.VISIBLE);
                btnCancel.setText("CANCEL");
                tvStatusBanner.setText(message);
                tvStatusBanner.setTextColor(ContextCompat.getColor(activity, R.color.accent_rose));
                tvStatusBanner.setBackgroundResource(R.drawable.bg_badge_rose);
                tvStatusBanner.setVisibility(View.VISIBLE);
                ZenMotion.shakeHorizontal(tvStatusBanner);
            }
        });
    }

    private void triggerInstallOrPermission(File apkFile) {
        if (updateManager.canRequestPackageInstalls()) {
            awaitingPermissionReturn = false;
            tvStatusBanner.setVisibility(View.GONE);
            btnUpdateNow.setText("INSTALL NOW");
            boolean launched = updateManager.launchInPlaceInstall(activity, apkFile);
            if (!launched) {
                Toast.makeText(activity, "Could not start Android installer.", Toast.LENGTH_SHORT).show();
            }
        } else {
            awaitingPermissionReturn = true;
            tvStatusBanner.setText("Allow 'Install unknown apps' for ZenFlip in Settings, then return here to install.");
            tvStatusBanner.setTextColor(ContextCompat.getColor(activity, R.color.accent_amber));
            tvStatusBanner.setBackgroundResource(R.drawable.bg_badge_amber);
            tvStatusBanner.setVisibility(View.VISIBLE);
            btnUpdateNow.setText("ALLOW & INSTALL");
            updateManager.openUnknownAppSourcesSettings(activity);
        }
    }

    public void onHostResumed() {
        if (!isShowing() || !awaitingPermissionReturn) return;
        if (readyApkFile != null && readyApkFile.exists() && updateManager.canRequestPackageInstalls()) {
            awaitingPermissionReturn = false;
            tvStatusBanner.setVisibility(View.GONE);
            btnUpdateNow.setText("INSTALLING...");
            updateManager.launchInPlaceInstall(activity, readyApkFile);
        }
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
