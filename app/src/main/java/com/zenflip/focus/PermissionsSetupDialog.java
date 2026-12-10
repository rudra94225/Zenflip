package com.zenflip.focus;

import android.Manifest;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.accessibility.AccessibilityManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import java.util.ArrayList;
import java.util.List;

public class PermissionsSetupDialog {

    public static final int REQ_CODE_NOTIFICATIONS = 4201;

    public interface OnSetupFinishedListener {
        void onSetupFinished();
    }

    private enum PermType {
        ACCESSIBILITY,
        OVERLAY,
        USAGE_STATS,
        BATTERY,
        NOTIFICATIONS
    }

    private static class PermItem {
        final PermType type;
        final int iconRes;
        final String title;
        final String description;
        final boolean essential;
        boolean wasGranted;

        View cardRoot;
        TextView tvStatusPill;
        TextView tvEssentialTag;

        PermItem(PermType type, int iconRes, String title, String description, boolean essential) {
            this.type = type;
            this.iconRes = iconRes;
            this.title = title;
            this.description = description;
            this.essential = essential;
        }
    }

    private final Activity activity;
    private final OnSetupFinishedListener finishListener;
    private final List<PermItem> items = new ArrayList<>();

    private Dialog dialog;
    private TextView tvProgressPill;
    private View progressFill;
    private View progressTrack;
    private TextView btnContinue;
    private TextView btnSkip;
    private LinearLayout cardsContainer;

    public PermissionsSetupDialog(Activity activity, OnSetupFinishedListener finishListener) {
        this.activity = activity;
        this.finishListener = finishListener;
        buildPermissionSpecs();
    }

    private void buildPermissionSpecs() {
        items.clear();
        items.add(new PermItem(
                PermType.ACCESSIBILITY,
                R.drawable.ic_perm_shield,
                "Focus Shield Engine",
                "Blocks Shorts, Reels & distracting apps—and runs YouTube Auto-Focus privately on-device.",
                true
        ));
        items.add(new PermItem(
                PermType.OVERLAY,
                R.drawable.ic_perm_overlay,
                "Instant Shield Overlay",
                "Shows the calm focus shield cleanly on top so YouTube mini-players never leak through.",
                true
        ));
        items.add(new PermItem(
                PermType.USAGE_STATS,
                R.drawable.ic_perm_usage,
                "Daily App Limits",
                "Measures today's screen time per app locally so ZenFlip can enforce your custom daily caps.",
                false
        ));
        items.add(new PermItem(
                PermType.BATTERY,
                R.drawable.ic_perm_battery,
                "Unrestricted Timer",
                "Stops Android from pausing your focus timer or YouTube Auto-Focus in the background.",
                false
        ));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            items.add(new PermItem(
                    PermType.NOTIFICATIONS,
                    R.drawable.ic_perm_bell,
                    "Live Session Indicator",
                    "Keeps your active focus countdown and Auto-Focus progress visible in the shade.",
                    false
            ));
        }
    }

    public boolean isShowing() {
        return dialog != null && dialog.isShowing();
    }

    public void show() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (isShowing()) return;

        dialog = new Dialog(activity, R.style.Theme_ZenFlip_FullScreenDialog);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(R.layout.dialog_permissions_setup);
        dialog.setCancelable(false);
        dialog.setCanceledOnTouchOutside(false);

        Window win = dialog.getWindow();
        if (win != null) {
            WindowCompat.setDecorFitsSystemWindows(win, false);
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }

        View root = dialog.findViewById(R.id.permSetupRoot);
        tvProgressPill = dialog.findViewById(R.id.tvPermProgressPill);
        progressTrack = dialog.findViewById(R.id.permProgressTrack);
        progressFill = dialog.findViewById(R.id.permProgressFill);
        cardsContainer = dialog.findViewById(R.id.permCardsContainer);
        btnContinue = dialog.findViewById(R.id.btnPermContinue);
        btnSkip = dialog.findViewById(R.id.btnPermSkip);

        final int basePadL = root.getPaddingLeft();
        final int basePadT = root.getPaddingTop();
        final int basePadR = root.getPaddingRight();
        final int basePadB = root.getPaddingBottom();

        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets sys = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets cut = insets.getInsets(WindowInsetsCompat.Type.displayCutout());
            v.setPadding(
                    basePadL + Math.max(sys.left, cut.left),
                    basePadT + Math.max(sys.top, cut.top),
                    basePadR + Math.max(sys.right, cut.right),
                    basePadB + Math.max(sys.bottom, cut.bottom)
            );
            return insets;
        });

        inflatePermissionCards();

        ZenMotion.attachSpringPress(btnContinue);
        ZenMotion.attachSpringPress(btnSkip, 0.95f, true);

        btnContinue.setOnClickListener(v -> {
            if (areEssentialsGranted()) {
                ZenMotion.performConfirmHaptic(v);
                completeAndDismiss();
            } else {
                for (PermItem item : items) {
                    if (item.essential && !isPermissionGranted(item.type)) {
                        requestPermission(item.type);
                        return;
                    }
                }
                completeAndDismiss();
            }
        });

        btnSkip.setOnClickListener(v -> completeAndDismiss());

        refreshPermissions(false);
        dialog.show();
        ViewCompat.requestApplyInsets(root);
        ZenMotion.animateStaggeredChildren(cardsContainer, 60L, 55L);
    }

    private void inflatePermissionCards() {
        cardsContainer.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(activity);
        for (PermItem item : items) {
            View card = inflater.inflate(R.layout.item_permission_card, cardsContainer, false);
            ImageView ivIcon = card.findViewById(R.id.ivPermIcon);
            TextView tvTitle = card.findViewById(R.id.tvPermTitle);
            TextView tvDesc = card.findViewById(R.id.tvPermDesc);
            TextView tvTag = card.findViewById(R.id.tvPermEssentialTag);
            TextView tvPill = card.findViewById(R.id.tvPermActionPill);

            ivIcon.setImageResource(item.iconRes);
            tvTitle.setText(item.title);
            tvDesc.setText(item.description);
            tvTag.setText(item.essential ? "ESSENTIAL" : "RECOMMENDED");
            tvTag.setTextColor(ContextCompat.getColor(activity,
                    item.essential ? R.color.accent_amber : R.color.text_muted));

            item.cardRoot = card;
            item.tvStatusPill = tvPill;
            item.tvEssentialTag = tvTag;
            item.wasGranted = isPermissionGranted(item.type);

            ZenMotion.attachSpringPress(card, 0.98f, true);
            card.setOnClickListener(v -> {
                if (!isPermissionGranted(item.type)) {
                    requestPermission(item.type);
                } else {
                    ZenMotion.popBadge(item.tvStatusPill);
                }
            });

            cardsContainer.addView(card);
        }
    }

    public void refreshPermissions(boolean animateNewGrants) {
        if (!isShowing()) return;

        int readyCount = 0;
        for (PermItem item : items) {
            boolean granted = isPermissionGranted(item.type);
            boolean newlyGranted = animateNewGrants && granted && !item.wasGranted;
            item.wasGranted = granted;
            if (granted) readyCount++;

            bindCardState(item, granted, newlyGranted);
        }

        final int total = items.size();
        final int ready = readyCount;
        tvProgressPill.setText("QUICK SETUP  •  " + ready + " OF " + total + " READY");
        tvProgressPill.setTextColor(ContextCompat.getColor(activity,
                ready == total ? R.color.accent_emerald : R.color.text_secondary));

        progressTrack.post(() -> {
            int trackW = progressTrack.getWidth();
            if (trackW > 0) {
                float frac = total == 0 ? 1f : (ready / (float) total);
                int targetW = Math.max(Math.round(trackW * 0.06f), Math.round(trackW * frac));
                ViewGroup.LayoutParams lp = progressFill.getLayoutParams();
                lp.width = targetW;
                progressFill.setLayoutParams(lp);
            }
        });

        boolean essentialsReady = areEssentialsGranted();
        if (essentialsReady) {
            btnContinue.setText(ready == total ? "ALL SET  •  CONTINUE" : "CONTINUE TO GUIDE");
            btnContinue.setBackgroundResource(R.drawable.bg_white_pill);
            btnContinue.setTextColor(ContextCompat.getColor(activity, R.color.bg_amoled));
            btnContinue.setAlpha(1f);
            btnSkip.setVisibility(ready == total ? View.GONE : View.VISIBLE);
            btnSkip.setText("Finish remaining optional permissions later in Shield");
        } else {
            btnContinue.setText("ENABLE ESSENTIAL SHIELD");
            btnContinue.setBackgroundResource(R.drawable.bg_ghost_pill);
            btnContinue.setTextColor(ContextCompat.getColor(activity, R.color.text_primary));
            btnContinue.setAlpha(0.95f);
            btnSkip.setVisibility(View.VISIBLE);
            btnSkip.setText("Skip for now");
        }
    }

    private void bindCardState(PermItem item, boolean granted, boolean animatePop) {
        if (item.tvStatusPill == null) return;
        if (granted) {
            item.tvStatusPill.setText("Granted ✓");
            item.tvStatusPill.setTextColor(ContextCompat.getColor(activity, R.color.accent_emerald));
            item.tvStatusPill.setBackgroundResource(R.drawable.bg_badge_emerald);
            item.tvEssentialTag.setText("READY");
            item.tvEssentialTag.setTextColor(ContextCompat.getColor(activity, R.color.accent_emerald));
            if (animatePop) {
                ZenMotion.popBadge(item.tvStatusPill);
            }
        } else {
            item.tvStatusPill.setText("Enable");
            item.tvStatusPill.setTextColor(ContextCompat.getColor(activity, R.color.bg_amoled));
            item.tvStatusPill.setBackgroundResource(R.drawable.bg_white_pill);
            item.tvEssentialTag.setText(item.essential ? "ESSENTIAL" : "RECOMMENDED");
            item.tvEssentialTag.setTextColor(ContextCompat.getColor(activity,
                    item.essential ? R.color.accent_amber : R.color.text_muted));
        }
    }

    private boolean areEssentialsGranted() {
        for (PermItem item : items) {
            if (item.essential && !isPermissionGranted(item.type)) {
                return false;
            }
        }
        return true;
    }

    private boolean isPermissionGranted(PermType type) {
        switch (type) {
            case ACCESSIBILITY:
                return isAccessibilityEnabled(activity);
            case OVERLAY:
                return Settings.canDrawOverlays(activity);
            case USAGE_STATS:
                return UsageStatsHelper.hasUsageStatsPermission(activity);
            case BATTERY:
                return isIgnoringBatteryOptimizations(activity);
            case NOTIFICATIONS:
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true;
                return ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS)
                        == PackageManager.PERMISSION_GRANTED;
            default:
                return false;
        }
    }

    private void requestPermission(PermType type) {
        try {
            switch (type) {
                case ACCESSIBILITY:
                    activity.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    Toast.makeText(activity, "Find & enable 'ZenFlip Focus Shield'", Toast.LENGTH_LONG).show();
                    break;
                case OVERLAY:
                    Intent ov = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + activity.getPackageName()));
                    activity.startActivity(ov);
                    break;
                case USAGE_STATS:
                    activity.startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
                    Toast.makeText(activity, "Select ZenFlip and allow Usage Access", Toast.LENGTH_LONG).show();
                    break;
                case BATTERY:
                    try {
                        Intent bat = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:" + activity.getPackageName()));
                        activity.startActivity(bat);
                    } catch (Exception e) {
                        activity.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                    }
                    break;
                case NOTIFICATIONS:
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        ActivityCompat.requestPermissions(
                                activity,
                                new String[]{Manifest.permission.POST_NOTIFICATIONS},
                                REQ_CODE_NOTIFICATIONS
                        );
                    }
                    break;
            }
        } catch (Exception e) {
            Toast.makeText(activity, "Open Android Settings to enable this permission.", Toast.LENGTH_SHORT).show();
        }
    }

    private void completeAndDismiss() {
        dismiss();
        if (finishListener != null) {
            finishListener.onSetupFinished();
        }
    }

    public void dismiss() {
        if (dialog != null && dialog.isShowing()) {
            try {
                dialog.dismiss();
            } catch (Exception ignored) {
            }
        }
    }

    public static boolean isAccessibilityEnabled(Context context) {
        AccessibilityManager am = (AccessibilityManager) context.getSystemService(Context.ACCESSIBILITY_SERVICE);
        if (am == null) return false;
        List<AccessibilityServiceInfo> list = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
        for (AccessibilityServiceInfo info : list) {
            if (info.getId() != null && info.getId().contains(context.getPackageName())) {
                return true;
            }
        }
        return false;
    }

    public static boolean isIgnoringBatteryOptimizations(Context context) {
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(context.getPackageName());
    }
}
