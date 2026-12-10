package com.zenflip.focus;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.switchmaterial.SwitchMaterial;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends AppCompatActivity {

    private static final long IDLE_ZEN_DELAY_MS = 2000L;

    private static final String[] EXAM_FILTERS = new String[]{
            "All", "Boards", "JEE", "NEET", "UPSC", "GATE", "CA", "Med", "Coding", "General"
    };

    private static final String[] USER_EXAMS = new String[]{
            "Boards", "JEE", "NEET", "UPSC", "GATE", "CA", "Med", "Coding", "General"
    };

    private PrefsManager prefs;
    private ZenFlipViewModel viewModel;
    private ChallengersRepository challengersRepo;
    private CloudSyncManager cloudSync;
    private BotChallengerEngine botEngine;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private Dialog emailOnboardingDialog;
    private PermissionsSetupDialog permissionsSetupDialog;
    private SpotlightTutorialOverlay spotlightTutorial;
    private AppUpdateManager appUpdateManager;
    private AppUpdateDialog appUpdateDialog;
    private SupportDeveloperManager supportManager;
    private SupportPromptDialog supportPromptDialog;
    private SupportDeveloperDialog supportDeveloperDialog;
    private boolean updatePromptShownThisOpen = false;
    private boolean applyingRemoteSettingsToUi = false;

    // Root & Tabs
    private ViewGroup rootContainer;
    private View tabClock, tabShield, tabStudy, tabRank;
    private SlidingPillBar bottomDock;
    private SlidingPillBar modePillBar;

    // WindowInsets / DisplayCutout safe area tracking
    private int insetSysL, insetSysT, insetSysR, insetSysB;
    private int insetCutL, insetCutT, insetCutR, insetCutB;
    private int baseShieldPadL, baseShieldPadT, baseShieldPadR, baseShieldPadB;
    private int baseStudyPadL, baseStudyPadT, baseStudyPadR, baseStudyPadB;
    private int baseRankPadL, baseRankPadT, baseRankPadR, baseRankPadB;
    private int baseDockMarginB, baseDockMarginE;

    // Flip Clock & Idle Zen Mode UI
    private View clockTopHeader, clockControlsRow, flipClockContainer;
    private FlipDigitView flipHours, flipMinutes;
    private TextView tvClockDate, tvClockDay, tvBattery, tvClockModeCorner, tvClockSecondsCorner;
    private TextView btnSetTime, btnStartPause, btnReset;
    private boolean isIdleZenActive = false;
    private boolean idleZenScheduled = false;

    // Shield UI
    private TextView tvPermAccessBadge, tvPermUsageBadge, tvPermOverlayBadge, tvPermBatteryBadge;
    private SwitchMaterial switchAlwaysActive, switchBlockShorts, switchBlockReels;
    private EditText etSearchApps;
    private RecyclerView rvApps;
    private AppListAdapter appAdapter;
    private final List<AppEntry> allInstalledApps = new ArrayList<>();

    // Study & Offline Auto-Focus Engine UI
    private SwitchMaterial switchAutoFocusYt, switchBlockNonEduYt, switchDebugToast;
    private EditText etTestVideoTitle;
    private TextView tvOfflineEngineStatus, tvDebugLastRead, tvTestClassifierResult;
    private View btnStudyReplayGuide, btnStudyCheckUpdates, btnStudySupportDev, dividerStudySupportDev;
    private View btnStudyVisitGitHub, btnStudyVisitInstagram, btnStudyReportBug;

    // Rank / Offline-First Cloud Challengers UI
    private TextView tvRankHeaderStats, tvRankHeaderBadge, btnRankProfile, tvRankSyncStatus, tvRankEmptyState;
    private LinearLayout examChipContainer;
    private RecyclerView rvChallengers;
    private TextView tvYouRank, tvYouName, tvYouTime, tvYouGap;
    private ChallengerAdapter challengerAdapter;
    private List<ChallengerEntry> realUsers = new ArrayList<>();
    private CloudSyncManager.SyncState currentSyncState = CloudSyncManager.SyncState.OFFLINE;
    private String currentSyncStatusText = "";

    private final Runnable enterIdleZenRunnable = this::enterIdleZenMode;

    private final BroadcastReceiver timerReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (FocusTimerService.BROADCAST_TICK.equals(intent.getAction())) {
                long seconds = intent.getLongExtra("seconds", 0L);
                boolean running = intent.getBooleanExtra("running", false);
                boolean autoFocus = intent.getBooleanExtra("auto_focus", false);
                long autoSeconds = intent.getLongExtra("auto_seconds", prefs.getAutoYtTodaySeconds());
                renderClock(autoFocus ? autoSeconds : seconds, running, true);
                if (viewModel.getSelectedTab() == 2) {
                    updateOfflineEngineStatus();
                }
            }
        }
    };

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction())) {
                int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0 && scale > 0 && tvBattery != null) {
                    int pct = Math.round((level * 100f) / scale);
                    tvBattery.setText(pct + "%");
                }
            }
        }
    };

    private final Runnable rankLiveTicker = new Runnable() {
        @Override
        public void run() {
            if (viewModel.getSelectedTab() == 3) {
                refreshChallengersView();
            }
            uiHandler.postDelayed(this, 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }

        setContentView(R.layout.activity_main);

        prefs = new PrefsManager(this);
        viewModel = new ViewModelProvider(this).get(ZenFlipViewModel.class);
        botEngine = new BotChallengerEngine(prefs);
        cloudSync = CloudSyncManager.getInstance(this);
        challengersRepo = new ChallengersRepository(this);

        if (!prefs.isDefaultsV3Initialized()) {
            executor.execute(() -> SocialAppDetector.applySmartDefaults(this, prefs));
        }

        initNavigation();
        initWindowInsets();
        initClockSection();
        initShieldSection();
        initStudySection();
        initRankSection();

        selectTab(viewModel.getSelectedTab(), false, false);

        appUpdateManager = new AppUpdateManager(this);
        supportManager = new SupportDeveloperManager(this);
        supportManager.setEligibilityCallback(new SupportDeveloperManager.PromptEligibilityCallback() {
            @Override
            public boolean canShowSupportPromptNow() {
                return !isFinishing() && !isDestroyed()
                        && prefs.hasCompletedOnboarding()
                        && prefs.hasCompletedPermissionsSetup()
                        && prefs.hasCompletedTutorial()
                        && !isIdleZenActive
                        && !isOnboardingOverlayActive();
            }

            @Override
            public void onShowSupportPrompt() {
                showSupportPromptDialog();
            }
        });

        runOnboardingSequenceIfNeeded();
        checkForAppUpdateInBackground(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter tickFilter = new IntentFilter(FocusTimerService.BROADCAST_TICK);
        ContextCompat.registerReceiver(this, timerReceiver, tickFilter, ContextCompat.RECEIVER_NOT_EXPORTED);

        IntentFilter batFilter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        registerReceiver(batteryReceiver, batFilter);

        updateDateAndDay();
        boolean running = prefs.isSessionRunning();
        renderClock(prefs.isAutoFocusActive() && !prefs.isManualSessionRunning()
                ? prefs.getAutoYtTodaySeconds()
                : prefs.getCurrentSeconds(), running, false);
        updatePermissionBadges();
        updateDebugPreview();
        updateOfflineEngineStatus();
        updateSupportEntryVisibility();

        if (permissionsSetupDialog != null && permissionsSetupDialog.isShowing()) {
            permissionsSetupDialog.refreshPermissions(true);
        }

        if (supportManager != null) {
            supportManager.onActivityResumed();
            // ONLY checks if there is an active <30m pending payment attempt; NEVER checks on normal app opens
            if (supportManager.hasActivePendingPaymentSession()
                    && (supportDeveloperDialog == null || !supportDeveloperDialog.isShowing())) {
                supportManager.resumePendingPaymentVerificationIfAny(new SupportDeveloperManager.VerificationListener() {
                    @Override public void onWaitingForReceipt(String refCode, int expectedAmountInr) {}
                    @Override public void onVerificationStatus(String statusMessage) {}
                    @Override public void onVerificationTimedOut() {}
                    @Override
                    public void onPaymentVerified(int verifiedAmountInr, String durationLabel) {
                        updateSupportEntryVisibility();
                        Toast.makeText(
                                MainActivity.this,
                                "Verified ₹" + verifiedAmountInr + " received! Thank you — hidden for " + durationLabel + " ❤️",
                                Toast.LENGTH_LONG
                        ).show();
                    }
                });
            }
        }
        if (appUpdateDialog != null && appUpdateDialog.isShowing()) {
            appUpdateDialog.onHostResumed();
        }
        checkForAppUpdateInBackground(false);

        if (viewModel.getSelectedTab() == 1) {
            loadInstalledApps();
        }
        if (viewModel.getSelectedTab() == 0 && running && !isOnboardingOverlayActive()) {
            scheduleIdleZenTimer();
        } else {
            exitIdleZenMode(false);
        }
        updateImmersiveState();

        challengersRepo.startListening((users, state, statusText) -> runOnUiThread(() -> {
            realUsers = users;
            currentSyncState = state;
            currentSyncStatusText = statusText;
            syncSettingsWidgetsFromPrefs();
            refreshChallengersView();
        }));

        if (prefs.hasCompletedOnboarding()) {
            cloudSync.syncNow(prefs.isSessionRunning(), false);
        }
        runOnboardingSequenceIfNeeded();

        uiHandler.removeCallbacks(rankLiveTicker);
        uiHandler.post(rankLiveTicker);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PermissionsSetupDialog.REQ_CODE_NOTIFICATIONS) {
            if (permissionsSetupDialog != null && permissionsSetupDialog.isShowing()) {
                permissionsSetupDialog.refreshPermissions(true);
            }
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            updateImmersiveState();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (supportManager != null) {
            supportManager.onActivityPaused();
        }
        cancelIdleZenTimer();
        uiHandler.removeCallbacks(rankLiveTicker);
        challengersRepo.stopListening();
        try {
            unregisterReceiver(timerReceiver);
        } catch (Exception ignored) {
        }
        try {
            unregisterReceiver(batteryReceiver);
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Reset session gate when leaving ZenFlip so "Remind Me Later" shows again on next app open
        if (!isChangingConfigurations() && !isOnboardingOverlayActive()) {
            updatePromptShownThisOpen = false;
        }
    }

    @Override
    protected void onDestroy() {
        if (emailOnboardingDialog != null && emailOnboardingDialog.isShowing()) {
            emailOnboardingDialog.dismiss();
        }
        if (permissionsSetupDialog != null) {
            permissionsSetupDialog.dismiss();
        }
        if (spotlightTutorial != null) {
            spotlightTutorial.dismissImmediate();
        }
        if (appUpdateDialog != null) {
            appUpdateDialog.dismiss();
        }
        if (supportPromptDialog != null) {
            supportPromptDialog.dismiss();
        }
        if (supportDeveloperDialog != null) {
            supportDeveloperDialog.dismiss();
        }
        if (supportManager != null) {
            supportManager.stopPaymentVerification(false);
        }
        LiquidGlassHelper.setBackdropBlur(rootContainer, false, 0f);
        super.onDestroy();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (isIdleZenActive) {
                exitIdleZenMode(true);
                return true;
            }
            if (viewModel.getSelectedTab() == 0 && prefs.isSessionRunning() && !isOnboardingOverlayActive()) {
                scheduleIdleZenTimer();
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    // ==================== STRICT 3-STEP ONBOARDING ORCHESTRATOR ====================

    private boolean isOnboardingOverlayActive() {
        boolean emailOpen = emailOnboardingDialog != null && emailOnboardingDialog.isShowing();
        boolean permOpen = permissionsSetupDialog != null && permissionsSetupDialog.isShowing();
        boolean tutOpen = spotlightTutorial != null && spotlightTutorial.isShowing();
        boolean updOpen = appUpdateDialog != null && appUpdateDialog.isShowing();
        boolean supPromptOpen = supportPromptDialog != null && supportPromptDialog.isShowing();
        boolean supPageOpen = supportDeveloperDialog != null && supportDeveloperDialog.isShowing();
        return emailOpen || permOpen || tutOpen || updOpen || supPromptOpen || supPageOpen;
    }

    // ==================== IN-APP AUTO-UPDATER & SUPPORT DEVELOPER HELPERS ====================

    private void checkForAppUpdateInBackground(boolean isManualCheck) {
        if (appUpdateManager == null) return;
        if (!isManualCheck && updatePromptShownThisOpen) return;
        if (isManualCheck) {
            Toast.makeText(this, "Checking for ZenFlip updates...", Toast.LENGTH_SHORT).show();
        }
        appUpdateManager.checkForUpdateAsync(isManualCheck, new AppUpdateManager.UpdateCheckCallback() {
            @Override
            public void onUpdateAvailable(AppUpdateManager.ReleaseInfo release) {
                if (isFinishing() || isDestroyed()) return;
                if (!isManualCheck && isOnboardingOverlayActive()) return;
                if (isIdleZenActive) exitIdleZenMode(true);
                updatePromptShownThisOpen = true;
                appUpdateDialog = new AppUpdateDialog(MainActivity.this, rootContainer, appUpdateManager, release);
                appUpdateDialog.show();
            }

            @Override
            public void onNoUpdate(AppUpdateManager.CheckStatus status) {
                if (!isManualCheck || isFinishing() || isDestroyed()) return;
                String msg;
                if (status == AppUpdateManager.CheckStatus.OFFLINE) {
                    msg = "You're offline. Connect to the internet to check for updates.";
                } else if (status == AppUpdateManager.CheckStatus.SERVER_UNREACHABLE) {
                    msg = "Could not reach GitHub right now. Try again in a moment.";
                } else {
                    msg = "ZenFlip is already up to date!";
                }
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void showSupportPromptDialog() {
        if (isFinishing() || isDestroyed()) return;
        if (supportManager == null || supportManager.isSupportHiddenByPayment()) return;
        if (isOnboardingOverlayActive()) return;

        supportPromptDialog = new SupportPromptDialog(this, rootContainer, new SupportPromptDialog.OnPromptChoiceListener() {
            @Override
            public void onAgreeToSupport() {
                showSupportDeveloperPage();
            }

            @Override
            public void onDeclinePermanently() {
                supportManager.markPromptDeclinedPermanently();
            }
        });
        supportPromptDialog.show();
    }

    private void showSupportDeveloperPage() {
        if (isFinishing() || isDestroyed()) return;
        if (supportManager == null || supportManager.isSupportHiddenByPayment()) return;

        supportDeveloperDialog = new SupportDeveloperDialog(this, supportManager, (verifiedAmountInr, durationLabel) -> {
            updateSupportEntryVisibility();
        });
        supportDeveloperDialog.show();
    }

    private void runOnboardingSequenceIfNeeded() {
        if (isFinishing() || isDestroyed()) return;
        if (isOnboardingOverlayActive()) return;

        if (!prefs.hasCompletedOnboarding()) {
            showEmailOnboardingDialog();
            return;
        }
        if (!prefs.hasCompletedPermissionsSetup()) {
            showPermissionsSetupDialog();
            return;
        }
        if (!prefs.hasCompletedTutorial()) {
            rootContainer.postDelayed(this::startSpotlightTutorial, 260L);
        }
    }

    private void showEmailOnboardingDialog() {
        if (isFinishing() || isDestroyed()) return;
        if (emailOnboardingDialog != null && emailOnboardingDialog.isShowing()) return;

        Dialog dialog = new Dialog(this, R.style.Theme_ZenFlip_FullScreenDialog);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(R.layout.dialog_email_onboarding);
        dialog.setCancelable(false);
        dialog.setCanceledOnTouchOutside(false);

        Window win = dialog.getWindow();
        if (win != null) {
            WindowCompat.setDecorFitsSystemWindows(win, false);
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }

        View onboardingRoot = dialog.findViewById(R.id.onboardingRoot);
        View cardContainer = dialog.findViewById(R.id.onboardingCardContainer);
        EditText etEmail = dialog.findViewById(R.id.etOnboardingEmail);
        EditText etUsername = dialog.findViewById(R.id.etOnboardingUsername);
        TextView tvError = dialog.findViewById(R.id.tvOnboardingError);
        TextView tvStatus = dialog.findViewById(R.id.tvOnboardingStatus);
        TextView btnContinue = dialog.findViewById(R.id.btnOnboardingContinue);

        if (onboardingRoot != null) {
            final int bL = onboardingRoot.getPaddingLeft();
            final int bT = onboardingRoot.getPaddingTop();
            final int bR = onboardingRoot.getPaddingRight();
            final int bB = onboardingRoot.getPaddingBottom();
            ViewCompat.setOnApplyWindowInsetsListener(onboardingRoot, (v, insets) -> {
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
        }

        ZenMotion.attachSpringPress(btnContinue);

        if (prefs.hasUserEmail()) {
            etEmail.setText(prefs.getUserEmail());
        }

        Runnable resetInputsForRetry = () -> {
            btnContinue.setEnabled(true);
            btnContinue.setAlpha(1f);
            etEmail.setEnabled(true);
            etUsername.setEnabled(true);
            tvStatus.setVisibility(View.GONE);
        };

        Runnable submitAction = () -> {
            String normalizedEmail = AccountIdentity.normalizeEmail(etEmail.getText().toString());
            if (!AccountIdentity.isValidEmail(normalizedEmail)) {
                tvError.setText("Please enter a valid email address (e.g. name@gmail.com).");
                tvError.setVisibility(View.VISIBLE);
                ZenMotion.shakeHorizontal(etEmail);
                etEmail.requestFocus();
                return;
            }

            String cleanUsername = AccountIdentity.cleanDisplayUsername(etUsername.getText().toString());
            String usernameErr = AccountIdentity.validateUsernameLocally(cleanUsername);
            if (usernameErr != null) {
                tvError.setText(usernameErr);
                tvError.setVisibility(View.VISIBLE);
                ZenMotion.shakeHorizontal(etUsername);
                etUsername.requestFocus();
                return;
            }

            tvError.setVisibility(View.GONE);
            tvStatus.setVisibility(View.VISIBLE);
            tvStatus.setText("Checking username availability & cloud backup...");
            btnContinue.setEnabled(false);
            btnContinue.setAlpha(0.6f);
            etEmail.setEnabled(false);
            etUsername.setEnabled(false);

            AtomicBoolean completed = new AtomicBoolean(false);
            Runnable timeoutGuard = () -> {
                if (!completed.get() && !isFinishing() && !isDestroyed() && dialog.isShowing()) {
                    resetInputsForRetry.run();
                    tvError.setText("Connection is slow — please check your internet and tap Continue again.");
                    tvError.setVisibility(View.VISIBLE);
                    ZenMotion.shakeHorizontal(cardContainer);
                }
            };
            uiHandler.postDelayed(timeoutGuard, 10000L);

            cloudSync.onboardWithEmailAndUsername(normalizedEmail, cleanUsername, false, (success, usernameTaken, msg) -> {
                uiHandler.removeCallbacks(timeoutGuard);
                if (!completed.compareAndSet(false, true)) return;
                if (isFinishing() || isDestroyed()) return;

                if (!success) {
                    completed.set(false);
                    resetInputsForRetry.run();
                    tvError.setText(msg != null && !msg.isEmpty() ? msg : "Could not complete setup. Please try again.");
                    tvError.setVisibility(View.VISIBLE);
                    ZenMotion.shakeHorizontal(usernameTaken ? etUsername : cardContainer);
                    if (usernameTaken) {
                        etUsername.requestFocus();
                        etUsername.selectAll();
                    }
                    return;
                }

                ZenMotion.performConfirmHaptic(btnContinue);
                if (dialog.isShowing()) {
                    dialog.dismiss();
                }
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
                syncSettingsWidgetsFromPrefs();
                refreshChallengersView();

                uiHandler.postDelayed(this::runOnboardingSequenceIfNeeded, 160L);
            });
        };

        btnContinue.setOnClickListener(v -> submitAction.run());
        etUsername.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submitAction.run();
                return true;
            }
            return false;
        });

        emailOnboardingDialog = dialog;
        dialog.show();
        if (onboardingRoot != null) ViewCompat.requestApplyInsets(onboardingRoot);
        if (cardContainer != null) ZenMotion.animateFloatingCardIn(cardContainer);
    }

    private void showPermissionsSetupDialog() {
        if (isFinishing() || isDestroyed()) return;
        if (permissionsSetupDialog != null && permissionsSetupDialog.isShowing()) return;

        permissionsSetupDialog = new PermissionsSetupDialog(this, () -> {
            prefs.setPermissionsSetupCompleted(true);
            updatePermissionBadges();
            updateOfflineEngineStatus();

            if (!prefs.hasCompletedTutorial()) {
                uiHandler.postDelayed(this::startSpotlightTutorial, 220L);
            }
        });
        permissionsSetupDialog.show();
    }

    private void startSpotlightTutorial() {
        if (isFinishing() || isDestroyed()) return;
        if (spotlightTutorial != null && spotlightTutorial.isShowing()) return;

        exitIdleZenMode(false);
        cancelIdleZenTimer();

        spotlightTutorial = new SpotlightTutorialOverlay(
                this,
                rootContainer,
                new SpotlightTutorialOverlay.HostCallbacks() {
                    @Override
                    public void onSelectTabForTutorial(int tabIndex) {
                        selectTab(tabIndex, true, true);
                    }

                    @Override
                    public View onFindTutorialTarget(int targetViewId) {
                        return findViewById(targetViewId);
                    }

                    @Override
                    public void onTutorialFinished() {
                        prefs.setTutorialCompleted(true);
                        selectTab(0, true, true);
                        if (prefs.isSessionRunning()) {
                            scheduleIdleZenTimer();
                        }
                    }
                }
        );
        spotlightTutorial.setSafeInsets(
                Math.max(insetSysT, insetCutT),
                Math.max(insetSysB, insetCutB)
        );
        spotlightTutorial.start();
    }

    private void syncSettingsWidgetsFromPrefs() {
        applyingRemoteSettingsToUi = true;
        try {
            if (switchAlwaysActive != null && switchAlwaysActive.isChecked() != prefs.isAlwaysActive()) {
                switchAlwaysActive.setChecked(prefs.isAlwaysActive());
            }
            if (switchBlockShorts != null && switchBlockShorts.isChecked() != prefs.isBlockShorts()) {
                switchBlockShorts.setChecked(prefs.isBlockShorts());
            }
            if (switchBlockReels != null && switchBlockReels.isChecked() != prefs.isBlockReels()) {
                switchBlockReels.setChecked(prefs.isBlockReels());
            }
            if (switchAutoFocusYt != null && switchAutoFocusYt.isChecked() != prefs.isAutoFocusOnEduYt()) {
                switchAutoFocusYt.setChecked(prefs.isAutoFocusOnEduYt());
            }
            if (switchBlockNonEduYt != null && switchBlockNonEduYt.isChecked() != prefs.isBlockNonEduYt()) {
                switchBlockNonEduYt.setChecked(prefs.isBlockNonEduYt());
            }
            updateSupportEntryVisibility();
            if (modePillBar != null && !prefs.isSessionRunning()) {
                modePillBar.setSelectedIndex(prefs.isTimerMode() ? 0 : 1, false);
                renderClock(prefs.getCurrentSeconds(), false, false);
            }
            updateOfflineEngineStatus();
        } finally {
            applyingRemoteSettingsToUi = false;
        }
    }

    private boolean isLandscape() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    private int dp(int dpValue) {
        return Math.round(dpValue * getResources().getDisplayMetrics().density);
    }

    // ==================== SAFE-AREA INSETS & TRUE IMMERSIVE MODE ====================

    private void initWindowInsets() {
        baseShieldPadL = tabShield.getPaddingLeft();
        baseShieldPadT = tabShield.getPaddingTop();
        baseShieldPadR = tabShield.getPaddingRight();
        baseShieldPadB = tabShield.getPaddingBottom();

        baseStudyPadL = tabStudy.getPaddingLeft();
        baseStudyPadT = tabStudy.getPaddingTop();
        baseStudyPadR = tabStudy.getPaddingRight();
        baseStudyPadB = tabStudy.getPaddingBottom();

        baseRankPadL = tabRank.getPaddingLeft();
        baseRankPadT = tabRank.getPaddingTop();
        baseRankPadR = tabRank.getPaddingRight();
        baseRankPadB = tabRank.getPaddingBottom();

        FrameLayout.LayoutParams dockLp = (FrameLayout.LayoutParams) bottomDock.getLayoutParams();
        baseDockMarginB = dockLp.bottomMargin;
        baseDockMarginE = dockLp.getMarginEnd();

        ViewCompat.setOnApplyWindowInsetsListener(rootContainer, (v, windowInsets) -> {
            Insets sys = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets cut = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout());

            insetSysL = sys.left;
            insetSysT = sys.top;
            insetSysR = sys.right;
            insetSysB = sys.bottom;

            insetCutL = cut.left;
            insetCutT = cut.top;
            insetCutR = cut.right;
            insetCutB = cut.bottom;

            applyAllSafeAreaPadding();
            if (spotlightTutorial != null) {
                spotlightTutorial.setSafeInsets(
                        Math.max(insetSysT, insetCutT),
                        Math.max(insetSysB, insetCutB)
                );
            }
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(rootContainer);
    }

    private void applyAllSafeAreaPadding() {
        int safeL = Math.max(insetSysL, insetCutL);
        int safeT = Math.max(insetSysT, insetCutT);
        int safeR = Math.max(insetSysR, insetCutR);
        int safeB = Math.max(insetSysB, insetCutB);

        tabShield.setPadding(baseShieldPadL + safeL, baseShieldPadT + safeT, baseShieldPadR + safeR, baseShieldPadB + safeB);
        tabStudy.setPadding(baseStudyPadL + safeL, baseStudyPadT + safeT, baseStudyPadR + safeR, baseStudyPadB + safeB);
        tabRank.setPadding(baseRankPadL + safeL, baseRankPadT + safeT, baseRankPadR + safeR, baseRankPadB + safeB);

        FrameLayout.LayoutParams dockLp = (FrameLayout.LayoutParams) bottomDock.getLayoutParams();
        if (isLandscape()) {
            dockLp.setMarginEnd(baseDockMarginE + safeR);
            dockLp.bottomMargin = baseDockMarginB;
        } else {
            dockLp.bottomMargin = baseDockMarginB + safeB;
            dockLp.setMarginEnd(baseDockMarginE);
        }
        bottomDock.setLayoutParams(dockLp);

        applyClockSafePadding();
    }

    private void applyClockSafePadding() {
        int minH = dp(24);
        int minV = dp(20);
        boolean land = isLandscape();

        int padL;
        int padT;
        int padR;
        int padB;

        if (isIdleZenActive) {
            padL = Math.max(minH, insetCutL + dp(16));
            padR = Math.max(minH, insetCutR + dp(16));
            padT = Math.max(minV, insetCutT + dp(12));
            padB = Math.max(minV, insetCutB + dp(12));
        } else if (land) {
            int safeL = Math.max(insetSysL, insetCutL);
            int safeR = Math.max(insetSysR, insetCutR);
            int safeT = Math.max(insetSysT, insetCutT);
            int safeB = Math.max(insetSysB, insetCutB);

            padL = Math.max(minH, safeL + dp(16));
            padR = Math.max(minH, safeR + dp(12)) + dp(84);
            padT = Math.max(minV, safeT + dp(8));
            padB = Math.max(minV, safeB + dp(8));
        } else {
            int safeL = Math.max(insetSysL, insetCutL);
            int safeR = Math.max(insetSysR, insetCutR);
            int safeT = Math.max(insetSysT, insetCutT);
            int safeB = Math.max(insetSysB, insetCutB);

            padL = Math.max(minH, safeL + dp(12));
            padR = Math.max(minH, safeR + dp(12));
            padT = Math.max(minV, safeT + dp(8));
            padB = Math.max(minV, safeB) + dp(82);
        }

        tabClock.setPadding(padL, padT, padR, padB);
    }

    private void updateImmersiveState() {
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (controller == null) return;

        controller.setSystemBarsBehavior(
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        );

        boolean shouldHideBars = (viewModel.getSelectedTab() == 0)
                && (isIdleZenActive || isLandscape())
                && !isOnboardingOverlayActive();
        if (shouldHideBars) {
            controller.hide(WindowInsetsCompat.Type.systemBars());
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars());
        }
    }

    private void initNavigation() {
        rootContainer = findViewById(R.id.rootContainer);
        tabClock = findViewById(R.id.tabClock);
        tabShield = findViewById(R.id.tabShield);
        tabStudy = findViewById(R.id.tabStudy);
        tabRank = findViewById(R.id.tabRank);

        bottomDock = findViewById(R.id.bottomDock);
        bottomDock.setItems(new String[]{"CLOCK", "SHIELD", "STUDY", "RANK"}, index -> selectTab(index, true, true));
    }

    private void selectTab(int index, boolean animatePill, boolean animateContent) {
        if (isIdleZenActive) {
            exitIdleZenMode(false);
        }
        cancelIdleZenTimer();

        int prev = viewModel.getSelectedTab();
        viewModel.setSelectedTab(index);

        tabClock.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        tabShield.setVisibility(index == 1 ? View.VISIBLE : View.GONE);
        tabStudy.setVisibility(index == 2 ? View.VISIBLE : View.GONE);
        tabRank.setVisibility(index == 3 ? View.VISIBLE : View.GONE);

        if (animateContent && prev != index) {
            View active = index == 0 ? tabClock : (index == 1 ? tabShield : (index == 2 ? tabStudy : tabRank));
            ZenMotion.animateTabEnter(active);
        }

        bottomDock.setSelectedIndex(index, animatePill);
        updateImmersiveState();

        if (index == 0 && prefs.isSessionRunning() && !isOnboardingOverlayActive()) {
            scheduleIdleZenTimer();
        } else if (index == 1) {
            updatePermissionBadges();
            loadInstalledApps();
        } else if (index == 2) {
            updateDebugPreview();
            updateOfflineEngineStatus();
            updateSupportEntryVisibility();
        } else if (index == 3) {
            refreshChallengersView();
        }
    }

    // ==================== 2-SECOND IDLE ZEN MODE ====================

    private void scheduleIdleZenTimer() {
        uiHandler.removeCallbacks(enterIdleZenRunnable);
        idleZenScheduled = false;
        if (viewModel.getSelectedTab() == 0 && prefs.isSessionRunning() && !isIdleZenActive && !isOnboardingOverlayActive()) {
            idleZenScheduled = true;
            uiHandler.postDelayed(enterIdleZenRunnable, IDLE_ZEN_DELAY_MS);
        }
    }

    private void cancelIdleZenTimer() {
        idleZenScheduled = false;
        uiHandler.removeCallbacks(enterIdleZenRunnable);
    }

    private void enterIdleZenMode() {
        if (isIdleZenActive || viewModel.getSelectedTab() != 0 || !prefs.isSessionRunning() || isOnboardingOverlayActive()) {
            return;
        }
        isIdleZenActive = true;
        cancelIdleZenTimer();
        updateImmersiveState();

        View[] fadeTargets = getZenHideViews();
        for (View v : fadeTargets) {
            if (v != null && v.getVisibility() == View.VISIBLE) {
                v.animate().cancel();
                v.animate()
                        .alpha(0f)
                        .setDuration(220L)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            }
        }

        uiHandler.postDelayed(() -> {
            if (!isIdleZenActive) return;

            AutoTransition transition = new AutoTransition();
            transition.setDuration(300L);
            transition.setInterpolator(new DecelerateInterpolator());
            TransitionManager.beginDelayedTransition(rootContainer, transition);

            for (View v : fadeTargets) {
                if (v != null) {
                    v.setVisibility(View.GONE);
                }
            }

            applyClockSafePadding();

            flipClockContainer.post(() -> {
                if (!isIdleZenActive) return;
                int parentWidth = tabClock.getWidth() - tabClock.getPaddingLeft() - tabClock.getPaddingRight();
                int parentHeight = tabClock.getHeight() - tabClock.getPaddingTop() - tabClock.getPaddingBottom();
                int clockWidth = flipClockContainer.getWidth();
                int clockHeight = flipClockContainer.getHeight();

                if (parentWidth > 0 && parentHeight > 0 && clockWidth > 0 && clockHeight > 0) {
                    float safeScale = Math.min(
                            (parentWidth * 0.90f) / clockWidth,
                            (parentHeight * 0.85f) / clockHeight
                    );
                    safeScale = Math.max(1.0f, Math.min(1.18f, safeScale));

                    flipClockContainer.setPivotX(clockWidth / 2f);
                    flipClockContainer.setPivotY(clockHeight / 2f);
                    ZenMotion.springToScale(flipClockContainer, safeScale, 260f, 0.82f);
                }
            });
        }, 210L);
    }

    private void exitIdleZenMode(boolean animate) {
        cancelIdleZenTimer();
        if (!isIdleZenActive) {
            if (!prefs.isSessionRunning()) {
                restoreClockChromeImmediate();
            }
            updateImmersiveState();
            return;
        }
        isIdleZenActive = false;
        updateImmersiveState();

        View[] fadeTargets = getZenHideViews();

        if (!animate) {
            restoreClockChromeImmediate();
            return;
        }

        AutoTransition transition = new AutoTransition();
        transition.setDuration(260L);
        transition.setInterpolator(new DecelerateInterpolator());
        TransitionManager.beginDelayedTransition(rootContainer, transition);

        applyClockSafePadding();
        ZenMotion.springToScale(flipClockContainer, 1f, 340f, 0.82f);

        for (View v : fadeTargets) {
            if (v != null) {
                v.animate().cancel();
                v.setAlpha(0f);
                v.setVisibility(View.VISIBLE);
                v.animate()
                        .alpha(1f)
                        .setDuration(240L)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            }
        }

        if (viewModel.getSelectedTab() == 0 && prefs.isSessionRunning() && !isOnboardingOverlayActive()) {
            scheduleIdleZenTimer();
        }
    }

    private void restoreClockChromeImmediate() {
        applyClockSafePadding();
        if (flipClockContainer != null) {
            flipClockContainer.animate().cancel();
            flipClockContainer.setScaleX(1f);
            flipClockContainer.setScaleY(1f);
        }
        for (View v : getZenHideViews()) {
            if (v != null) {
                v.animate().cancel();
                v.setAlpha(1f);
                v.setVisibility(View.VISIBLE);
            }
        }
    }

    private View[] getZenHideViews() {
        if (isLandscape()) {
            return new View[]{clockTopHeader, clockControlsRow, bottomDock, tvClockModeCorner};
        }
        return new View[]{clockTopHeader, clockControlsRow, bottomDock, tvClockDate, tvClockDay, tvClockModeCorner};
    }

    // ==================== TAB 1: FLIP CLOCK ====================

    private void initClockSection() {
        clockTopHeader = findViewById(R.id.clockTopHeader);
        clockControlsRow = findViewById(R.id.clockControlsRow);
        flipClockContainer = findViewById(R.id.flipClockContainer);
        modePillBar = findViewById(R.id.modePillBar);
        flipHours = findViewById(R.id.flipHours);
        flipMinutes = findViewById(R.id.flipMinutes);
        tvClockDate = findViewById(R.id.tvClockDate);
        tvClockDay = findViewById(R.id.tvClockDay);
        tvBattery = findViewById(R.id.tvBattery);
        tvClockModeCorner = findViewById(R.id.tvClockModeCorner);
        tvClockSecondsCorner = findViewById(R.id.tvClockSecondsCorner);
        btnSetTime = findViewById(R.id.btnSetTime);
        btnStartPause = findViewById(R.id.btnStartPause);
        btnReset = findViewById(R.id.btnReset);

        ZenMotion.attachSpringPress(btnSetTime);
        ZenMotion.attachSpringPress(btnStartPause);
        ZenMotion.attachSpringPress(btnReset);
        ZenMotion.attachSpringPress(flipClockContainer, 0.985f, false);

        modePillBar.setItems(new String[]{"TIMER", "COUNTER"}, index -> switchClockMode(index == 0));
        modePillBar.setSelectedIndex(prefs.isTimerMode() ? 0 : 1, false);

        View.OnClickListener openWheelPicker = v -> {
            if (prefs.isSessionRunning()) {
                Toast.makeText(this, "Pause timer before adjusting dial", Toast.LENGTH_SHORT).show();
                return;
            }
            TimePickerBottomSheet.show(this, prefs.isTimerMode(), prefs.getCurrentSeconds(),
                    (isTimer, totalSeconds) -> {
                        prefs.setTimerMode(isTimer);
                        if (isTimer) {
                            prefs.setTimerPresetSeconds(totalSeconds);
                            prefs.setCurrentSeconds(totalSeconds);
                        } else {
                            prefs.setCurrentSeconds(0L);
                        }
                        modePillBar.setSelectedIndex(isTimer ? 0 : 1, true);
                        renderClock(prefs.getCurrentSeconds(), false, true);
                        cloudSync.syncProfileAndSettingsNow();
                    });
        };

        btnSetTime.setOnClickListener(openWheelPicker);
        flipClockContainer.setOnClickListener(openWheelPicker);

        btnStartPause.setOnClickListener(v -> {
            ZenMotion.performConfirmHaptic(v);
            Intent svc = new Intent(this, FocusTimerService.class);
            if (prefs.isSessionRunning()) {
                svc.setAction(FocusTimerService.ACTION_PAUSE);
                startService(svc);
            } else {
                svc.setAction(FocusTimerService.ACTION_START);
                ContextCompat.startForegroundService(this, svc);
            }
        });

        btnReset.setOnClickListener(v -> {
            ZenMotion.performTickHaptic(v);
            Intent svc = new Intent(this, FocusTimerService.class);
            svc.setAction(FocusTimerService.ACTION_RESET);
            startService(svc);
        });

        updateDateAndDay();
        renderClock(prefs.getCurrentSeconds(), prefs.isSessionRunning(), false);
    }

    private void switchClockMode(boolean isTimer) {
        if (prefs.isSessionRunning()) {
            modePillBar.setSelectedIndex(prefs.isTimerMode() ? 0 : 1, true);
            Toast.makeText(this, "Pause current session before switching mode", Toast.LENGTH_SHORT).show();
            return;
        }
        prefs.setTimerMode(isTimer);
        long val = isTimer ? prefs.getTimerPresetSeconds() : 0L;
        prefs.setCurrentSeconds(val);
        renderClock(val, false, true);
        cloudSync.syncProfileAndSettingsNow();
    }

    private void updateDateAndDay() {
        Date now = new Date();
        tvClockDate.setText(new SimpleDateFormat("MM/dd/yy", Locale.US).format(now));
        tvClockDay.setText(new SimpleDateFormat("EEEE", Locale.US).format(now));
    }

    private void renderClock(long totalSeconds, boolean running, boolean animate) {
        int hours = (int) (totalSeconds / 3600L);
        int minutes = (int) ((totalSeconds % 3600L) / 60L);
        int secs = (int) (totalSeconds % 60L);

        flipHours.setValue(hours, animate);
        flipMinutes.setValue(minutes, animate);
        tvClockSecondsCorner.setText(String.format(Locale.US, "%02d", secs));
        tvClockModeCorner.setText(prefs.isAutoFocusActive() && !prefs.isManualSessionRunning()
                ? "AUTO"
                : (prefs.isTimerMode() ? (running ? "FLOW" : "TIMER") : "COUNT"));

        btnStartPause.setText(running ? "PAUSE" : "START");
        if (running) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            if (viewModel.getSelectedTab() == 0 && !isIdleZenActive && !idleZenScheduled && !isOnboardingOverlayActive()) {
                scheduleIdleZenTimer();
            }
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            exitIdleZenMode(true);
        }
    }

    // ==================== TAB 2: SHIELD & PERMISSIONS HUB ====================

    private void initShieldSection() {
        tvPermAccessBadge = findViewById(R.id.tvPermAccessBadge);
        tvPermUsageBadge = findViewById(R.id.tvPermUsageBadge);
        tvPermOverlayBadge = findViewById(R.id.tvPermOverlayBadge);
        tvPermBatteryBadge = findViewById(R.id.tvPermBatteryBadge);

        View rowAcc = findViewById(R.id.permAccessibility);
        View rowUsage = findViewById(R.id.permUsage);
        View rowOverlay = findViewById(R.id.permOverlay);
        View rowBat = findViewById(R.id.permBattery);

        ZenMotion.attachSpringPress(rowAcc, 0.98f, true);
        ZenMotion.attachSpringPress(rowUsage, 0.98f, true);
        ZenMotion.attachSpringPress(rowOverlay, 0.98f, true);
        ZenMotion.attachSpringPress(rowBat, 0.98f, true);

        rowAcc.setOnClickListener(v -> {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            Toast.makeText(this, "Enable 'ZenFlip Focus Shield'", Toast.LENGTH_LONG).show();
        });

        rowUsage.setOnClickListener(v -> {
            startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
            Toast.makeText(this, "Grant Usage Access to ZenFlip", Toast.LENGTH_LONG).show();
        });

        rowOverlay.setOnClickListener(v -> {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        });

        rowBat.setOnClickListener(v -> {
            try {
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            }
        });

        switchAlwaysActive = findViewById(R.id.switchAlwaysActive);
        switchBlockShorts = findViewById(R.id.switchBlockShorts);
        switchBlockReels = findViewById(R.id.switchBlockReels);

        switchAlwaysActive.setChecked(prefs.isAlwaysActive());
        switchBlockShorts.setChecked(prefs.isBlockShorts());
        switchBlockReels.setChecked(prefs.isBlockReels());

        switchAlwaysActive.setOnCheckedChangeListener((b, c) -> {
            if (applyingRemoteSettingsToUi) return;
            ZenMotion.performTickHaptic(b);
            prefs.setAlwaysActive(c);
            updateOfflineEngineStatus();
            cloudSync.syncProfileAndSettingsNow();
        });
        switchBlockShorts.setOnCheckedChangeListener((b, c) -> {
            if (applyingRemoteSettingsToUi) return;
            ZenMotion.performTickHaptic(b);
            prefs.setBlockShorts(c);
            cloudSync.syncProfileAndSettingsNow();
        });
        switchBlockReels.setOnCheckedChangeListener((b, c) -> {
            if (applyingRemoteSettingsToUi) return;
            ZenMotion.performTickHaptic(b);
            prefs.setBlockReels(c);
            cloudSync.syncProfileAndSettingsNow();
        });

        View btnRescan = findViewById(R.id.btnRescanSocial);
        ZenMotion.attachSpringPress(btnRescan);
        btnRescan.setOnClickListener(v -> executor.execute(() -> {
            int added = SocialAppDetector.applySmartDefaults(this, prefs);
            runOnUiThread(() -> {
                applyingRemoteSettingsToUi = true;
                switchBlockShorts.setChecked(prefs.isBlockShorts());
                switchBlockReels.setChecked(prefs.isBlockReels());
                applyingRemoteSettingsToUi = false;
                loadInstalledApps();
                cloudSync.syncProfileAndSettingsNow();
                Toast.makeText(this,
                        "Safe social defaults applied (" + added + " distraction apps; system apps protected; YT/IG Shorts & Reels only)",
                        Toast.LENGTH_LONG).show();
            });
        }));

        rvApps = findViewById(R.id.rvApps);
        rvApps.setLayoutManager(new LinearLayoutManager(this));
        appAdapter = new AppListAdapter();
        rvApps.setAdapter(appAdapter);

        etSearchApps = findViewById(R.id.etSearchApps);
        etSearchApps.setText(viewModel.getAppSearchQuery());
        etSearchApps.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                viewModel.setAppSearchQuery(s.toString());
                appAdapter.filter(s.toString());
            }
            @Override public void afterTextChanged(Editable s) {}
        });
    }

    private void updatePermissionBadges() {
        styleBadge(tvPermAccessBadge, isAccessibilityServiceEnabled());
        styleBadge(tvPermUsageBadge, UsageStatsHelper.hasUsageStatsPermission(this));
        styleBadge(tvPermOverlayBadge, Settings.canDrawOverlays(this));
        styleBadge(tvPermBatteryBadge, isIgnoringBatteryOptimizations());
    }

    private void styleBadge(TextView badge, boolean granted) {
        if (badge == null) return;
        if (granted) {
            badge.setText("ACTIVE");
            badge.setTextColor(ContextCompat.getColor(this, R.color.accent_emerald));
            badge.setBackgroundResource(R.drawable.bg_badge_emerald);
        } else {
            badge.setText("ENABLE");
            badge.setTextColor(ContextCompat.getColor(this, R.color.accent_amber));
            badge.setBackgroundResource(R.drawable.bg_badge_amber);
        }
    }

    private boolean isAccessibilityServiceEnabled() {
        return PermissionsSetupDialog.isAccessibilityEnabled(this);
    }

    private boolean isIgnoringBatteryOptimizations() {
        return PermissionsSetupDialog.isIgnoringBatteryOptimizations(this);
    }

    private void loadInstalledApps() {
        executor.execute(() -> {
            PackageManager pm = getPackageManager();
            Map<String, Long> usageMap = UsageStatsHelper.getTodayUsageMillisMap(this);
            List<ApplicationInfo> apps = pm.getInstalledApplications(PackageManager.GET_META_DATA);
            List<AppEntry> entries = new ArrayList<>();
            for (ApplicationInfo ai : apps) {
                if (ai.packageName.equals(getPackageName())) continue;
                if (pm.getLaunchIntentForPackage(ai.packageName) == null) continue;
                String label = pm.getApplicationLabel(ai).toString();
                Drawable icon = pm.getApplicationIcon(ai);
                long usedMs = usageMap.containsKey(ai.packageName) ? usageMap.get(ai.packageName) : 0L;
                entries.add(new AppEntry(label, ai.packageName, icon, usedMs));
            }
            runOnUiThread(() -> {
                allInstalledApps.clear();
                allInstalledApps.addAll(entries);
                appAdapter.setItems(allInstalledApps);
            });
        });
    }

    private void showAppLimitDialog(AppEntry item) {
        String[] options = new String[]{"No Limit (Off)", "15 min / day", "30 min / day", "45 min / day", "1 hour / day", "2 hours / day", "Custom (Dial)..."};
        int[] values = new int[]{0, 15, 30, 45, 60, 120, -1};

        new AlertDialog.Builder(this, R.style.Theme_ZenFlip_Dialog)
                .setTitle("Daily Limit • " + item.label)
                .setItems(options, (d, which) -> {
                    int val = values[which];
                    if (val == -1) {
                        int existing = Math.max(5, prefs.getAppDailyLimitMinutes(item.packageName));
                        TimePickerBottomSheet.show(this, true, existing * 60L, (isTimer, totalSec) -> {
                            int mins = (int) Math.max(1L, totalSec / 60L);
                            prefs.setAppDailyLimitMinutes(item.packageName, mins);
                            appAdapter.notifyDataSetChanged();
                        });
                    } else {
                        prefs.setAppDailyLimitMinutes(item.packageName, val);
                        appAdapter.notifyDataSetChanged();
                    }
                })
                .show();
    }

    // ==================== TAB 3: OFFLINE YOUTUBE AUTO-FOCUS & CLASSIFIER ====================

    private void initStudySection() {
        switchAutoFocusYt = findViewById(R.id.switchAutoFocusYt);
        switchBlockNonEduYt = findViewById(R.id.switchBlockNonEduYt);
        switchDebugToast = findViewById(R.id.switchDebugToast);
        tvOfflineEngineStatus = findViewById(R.id.tvOfflineEngineStatus);
        tvDebugLastRead = findViewById(R.id.tvDebugLastRead);
        etTestVideoTitle = findViewById(R.id.etTestVideoTitle);
        tvTestClassifierResult = findViewById(R.id.tvTestClassifierResult);
        btnStudyReplayGuide = findViewById(R.id.btnStudyReplayGuide);
        btnStudyCheckUpdates = findViewById(R.id.btnStudyCheckUpdates);
        btnStudySupportDev = findViewById(R.id.btnStudySupportDev);
        dividerStudySupportDev = findViewById(R.id.dividerStudySupportDev);
        btnStudyVisitGitHub = findViewById(R.id.btnStudyVisitGitHub);
        btnStudyVisitInstagram = findViewById(R.id.btnStudyVisitInstagram);
        btnStudyReportBug = findViewById(R.id.btnStudyReportBug);

        switchAutoFocusYt.setChecked(prefs.isAutoFocusOnEduYt());
        switchBlockNonEduYt.setChecked(prefs.isBlockNonEduYt());
        switchDebugToast.setChecked(prefs.isDebugToast());

        switchAutoFocusYt.setOnCheckedChangeListener((b, checked) -> {
            if (applyingRemoteSettingsToUi) return;
            ZenMotion.performTickHaptic(b);
            prefs.setAutoFocusOnEduYt(checked);
            updateOfflineEngineStatus();
            cloudSync.syncProfileAndSettingsNow();
            if (checked && !isAccessibilityServiceEnabled()) {
                Toast.makeText(this, "Enable Focus Shield Engine in SHIELD tab to activate Auto-Focus", Toast.LENGTH_LONG).show();
            }
        });

        switchBlockNonEduYt.setOnCheckedChangeListener((b, checked) -> {
            if (applyingRemoteSettingsToUi) return;
            ZenMotion.performTickHaptic(b);
            prefs.setBlockNonEduYt(checked);
            updateOfflineEngineStatus();
            cloudSync.syncProfileAndSettingsNow();
        });

        switchDebugToast.setOnCheckedChangeListener((b, checked) -> {
            ZenMotion.performTickHaptic(b);
            prefs.setDebugToast(checked);
            updateDebugPreview();
        });

        View btnTest = findViewById(R.id.btnTestClassifier);
        ZenMotion.attachSpringPress(btnTest);
        btnTest.setOnClickListener(v -> {
            String sample = etTestVideoTitle.getText().toString().trim();
            if (sample.isEmpty()) {
                ZenMotion.shakeHorizontal(etTestVideoTitle);
                Toast.makeText(this, "Type any YouTube video title to test offline", Toast.LENGTH_SHORT).show();
                return;
            }
            OfflineEduClassifier.Result r = OfflineEduClassifier.classify(
                    sample, "", "", prefs.getStudyChannels(), null
            );
            tvTestClassifierResult.setVisibility(View.VISIBLE);
            String tag = r.isEducational ? "EDU" : "NON-EDU";
            tvTestClassifierResult.setText(tag + " (" + r.confidencePercent + "%)  •  " + r.reason);
            tvTestClassifierResult.setTextColor(ContextCompat.getColor(this,
                    r.isEducational ? R.color.accent_emerald : R.color.accent_rose));
            ZenMotion.popBadge(tvTestClassifierResult);
        });

        ZenMotion.attachSpringPress(btnStudyReplayGuide, 0.97f, true);
        ZenMotion.attachSpringPress(btnStudyCheckUpdates, 0.97f, true);
        ZenMotion.attachSpringPress(btnStudySupportDev, 0.97f, true);

        btnStudyReplayGuide.setOnClickListener(v -> {
            ZenMotion.performTapHaptic(v);
            startSpotlightTutorial();
        });

        btnStudyCheckUpdates.setOnClickListener(v -> {
            ZenMotion.performTapHaptic(v);
            checkForAppUpdateInBackground(true);
        });

        btnStudySupportDev.setOnClickListener(v -> {
            ZenMotion.performTapHaptic(v);
            showSupportDeveloperPage();
        });

        ZenMotion.attachSpringPress(btnStudyVisitGitHub, 0.97f, true);
        ZenMotion.attachSpringPress(btnStudyVisitInstagram, 0.97f, true);

        btnStudyVisitGitHub.setOnClickListener(v -> {
            ZenMotion.performTapHaptic(v);
            SupportDeveloperManager.openDeveloperGitHub(this);
        });

        btnStudyVisitInstagram.setOnClickListener(v -> {
            ZenMotion.performTapHaptic(v);
            SupportDeveloperManager.openDeveloperInstagram(this);
        });

        ZenMotion.attachSpringPress(btnStudyReportBug, 0.97f, true);
        btnStudyReportBug.setOnClickListener(v -> {
            ZenMotion.performTapHaptic(v);
            SupportDeveloperManager.openBugReportEmail(this);
        });

        updateSupportEntryVisibility();
        updateDebugPreview();
        updateOfflineEngineStatus();
    }

    private void updateOfflineEngineStatus() {
        if (tvOfflineEngineStatus == null) return;
        String ytToday = UsageStatsHelper.formatSecondsCompact(prefs.getAutoYtTodaySeconds());
        boolean accOn = isAccessibilityServiceEnabled();

        if (!accOn) {
            tvOfflineEngineStatus.setText("Focus Shield Engine OFF  •  Enable in SHIELD tab to detect YouTube");
            tvOfflineEngineStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_amber));
        } else if (!prefs.isShieldEnforcedNow()) {
            tvOfflineEngineStatus.setText("Standby (Always Active Shield OFF)  •  Starts when Focus Mode is ON  •  " + ytToday + " YT today");
            tvOfflineEngineStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_amber));
        } else if (prefs.isAutoFocusActive()) {
            String vid = prefs.getAutoFocusVideoTitle();
            tvOfflineEngineStatus.setText("Auto-Focus LIVE (" + ytToday + " today)" + (vid.isEmpty() ? "" : "  •  " + vid));
            tvOfflineEngineStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_emerald));
        } else if (prefs.isAutoFocusOnEduYt() || prefs.isBlockNonEduYt()) {
            String gateLabel = prefs.isAlwaysActive() ? "Always Active" : "Focus Mode Active";
            tvOfflineEngineStatus.setText("Instant Offline Engine Ready (" + gateLabel + ")  •  " + ytToday + " YT today");
            tvOfflineEngineStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_emerald));
        } else {
            tvOfflineEngineStatus.setText("Offline Engine Paused  •  Turn on Auto-Focus or Blocker above");
            tvOfflineEngineStatus.setTextColor(ContextCompat.getColor(this, R.color.text_muted));
        }
        updateDebugPreview();
    }

    private void updateDebugPreview() {
        if (tvDebugLastRead == null) return;
        String last = prefs.getDebugLastRead();
        if (!last.isEmpty()) {
            tvDebugLastRead.setVisibility(View.VISIBLE);
            tvDebugLastRead.setText("Last video: " + last);
        } else {
            tvDebugLastRead.setVisibility(View.GONE);
        }
    }

    private void updateSupportEntryVisibility() {
        boolean hidden = SupportDeveloperManager.isSupportHiddenByPayment(prefs);
        int vis = hidden ? View.GONE : View.VISIBLE;
        if (btnStudySupportDev != null) {
            btnStudySupportDev.setVisibility(vis);
        }
        if (dividerStudySupportDev != null) {
            dividerStudySupportDev.setVisibility(vis);
        }
    }

    // ==================== TAB 4: UNIFIED EMAIL CLOUD CHALLENGERS + 9 REALISTIC BOTS ====================

    private void initRankSection() {
        tvRankHeaderStats = findViewById(R.id.tvRankHeaderStats);
        tvRankHeaderBadge = findViewById(R.id.tvRankHeaderBadge);
        btnRankProfile = findViewById(R.id.btnRankProfile);
        tvRankSyncStatus = findViewById(R.id.tvRankSyncStatus);
        examChipContainer = findViewById(R.id.examChipContainer);
        rvChallengers = findViewById(R.id.rvChallengers);
        tvRankEmptyState = findViewById(R.id.tvRankEmptyState);
        tvYouRank = findViewById(R.id.tvYouRank);
        tvYouName = findViewById(R.id.tvYouName);
        tvYouTime = findViewById(R.id.tvYouTime);
        tvYouGap = findViewById(R.id.tvYouGap);

        rvChallengers.setLayoutManager(new LinearLayoutManager(this));
        challengerAdapter = new ChallengerAdapter();
        rvChallengers.setAdapter(challengerAdapter);

        ZenMotion.attachSpringPress(btnRankProfile);
        ZenMotion.attachSpringPress(tvRankSyncStatus, 0.98f, true);

        btnRankProfile.setOnClickListener(v -> showProfileDialog());
        tvRankSyncStatus.setOnClickListener(v -> {
            if (cloudSync.getSyncState() == CloudSyncManager.SyncState.UNCONFIGURED) {
                showFirebaseSetupDialog();
            } else {
                cloudSync.forceRetrySync(prefs.isSessionRunning());
                String err = cloudSync.getLastSyncError();
                Toast.makeText(this,
                        err.isEmpty() ? "Syncing with Firebase Cloud..." : ("Retrying sync • " + err),
                        Toast.LENGTH_SHORT).show();
            }
        });

        renderExamChips();
        refreshChallengersView();
    }

    private void renderExamChips() {
        examChipContainer.removeAllViews();
        float d = getResources().getDisplayMetrics().density;
        String activeExam = viewModel.getSelectedExamFilter();

        for (String exam : EXAM_FILTERS) {
            boolean selected = exam.equals(activeExam);
            TextView chip = new TextView(this);
            chip.setText(exam);
            chip.setTextSize(11f);
            chip.setLetterSpacing(0.06f);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding((int) (14 * d), (int) (8 * d), (int) (14 * d), (int) (8 * d));
            chip.setBackgroundResource(selected ? R.drawable.bg_chip_active : R.drawable.bg_chip_dark);
            chip.setTextColor(selected ? Color.BLACK : ContextCompat.getColor(this, R.color.text_secondary));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = (int) (8 * d);
            chip.setLayoutParams(lp);

            ZenMotion.attachSpringPress(chip, 0.94f, true);
            chip.setOnClickListener(v -> {
                viewModel.setSelectedExamFilter(exam);
                renderExamChips();
                refreshChallengersView();
            });
            examChipContainer.addView(chip);
        }
    }

    private int getColorForSyncState(CloudSyncManager.SyncState state) {
        if (state == CloudSyncManager.SyncState.SYNCED) {
            return ContextCompat.getColor(this, R.color.accent_emerald);
        } else if (state == CloudSyncManager.SyncState.ERROR) {
            return ContextCompat.getColor(this, R.color.accent_rose);
        } else if (state == CloudSyncManager.SyncState.SYNCING
                || state == CloudSyncManager.SyncState.UNCONFIGURED) {
            return ContextCompat.getColor(this, R.color.accent_amber);
        }
        return ContextCompat.getColor(this, R.color.text_muted);
    }

    private void refreshChallengersView() {
        if (rvChallengers == null) return;

        String statusLine = currentSyncStatusText == null || currentSyncStatusText.isEmpty()
                ? cloudSync.getFormattedSyncStatus()
                : currentSyncStatusText;
        tvRankSyncStatus.setText(statusLine);
        tvRankSyncStatus.setTextColor(getColorForSyncState(currentSyncState));

        long nowEpoch = System.currentTimeMillis() / 1000L;
        String filter = viewModel.getSelectedExamFilter();
        String myAccountKey = prefs.getAccountKey();
        String myProfileId = prefs.getOrCreateLocalProfileId();

        List<ChallengerEntry> merged = new ArrayList<>();

        List<ChallengerEntry> bots = botEngine.getBotsSnapshot(nowEpoch);
        for (ChallengerEntry bot : bots) {
            if ("All".equals(filter) || filter.equalsIgnoreCase(bot.exam)) {
                merged.add(bot);
            }
        }

        for (ChallengerEntry u : realUsers) {
            boolean isSelf = u.isCurrentUser
                    || (!myAccountKey.isEmpty() && myAccountKey.equals(u.id))
                    || (!myProfileId.isEmpty() && myProfileId.equalsIgnoreCase(u.profileId));
            if (isSelf) continue;
            if ("All".equals(filter) || filter.equalsIgnoreCase(u.exam)) {
                merged.add(u);
            }
        }

        long myTodaySeconds = prefs.getTodayStudySeconds();
        boolean myLive = prefs.isSessionRunning();
        String myExam = prefs.getUserExam();
        String myLabel = prefs.getUserNickname() + (prefs.isGhostMode() ? " (Ghost)" : " (You)");
        ChallengerEntry localMe = new ChallengerEntry(
                !myAccountKey.isEmpty() ? myAccountKey : myProfileId,
                myProfileId,
                myLabel,
                myExam,
                "app",
                myTodaySeconds,
                myLive,
                nowEpoch,
                true,
                false
        );

        if ("All".equals(filter) || filter.equalsIgnoreCase(myExam)) {
            merged.add(localMe);
        }

        Collections.sort(merged, (a, b) -> {
            long sa = a.getLiveSeconds(nowEpoch);
            long sb = b.getLiveSeconds(nowEpoch);
            if (sa != sb) return Long.compare(sb, sa);
            boolean la = a.isActivelyLive(nowEpoch);
            boolean lb = b.isActivelyLive(nowEpoch);
            if (la != lb) return lb ? 1 : -1;
            return a.name.compareToIgnoreCase(b.name);
        });

        int liveCount = 0;
        int myRank = -1;
        for (int i = 0; i < merged.size(); i++) {
            ChallengerEntry item = merged.get(i);
            if (item.isActivelyLive(nowEpoch)) liveCount++;
            if (item.isCurrentUser) myRank = i + 1;
        }

        tvRankHeaderStats.setText(liveCount + " studying live  •  " + merged.size() + " today");
        tvRankHeaderBadge.setText(myRank > 0 ? ("#" + myRank) : "#--");

        tvYouRank.setText(myRank > 0 ? ("#" + myRank) : "#--");
        tvYouName.setText(prefs.getUserNickname() + " (" + myProfileId + ") • " + myExam);
        tvYouTime.setText(UsageStatsHelper.formatSecondsCompact(myTodaySeconds));

        if (myRank == 1) {
            tvYouGap.setText("Leading the board today!");
        } else if (myRank > 1) {
            ChallengerEntry ahead = merged.get(myRank - 2);
            long diffSec = Math.max(60L, ahead.getLiveSeconds(nowEpoch) - myTodaySeconds);
            long minsNeeded = Math.max(1L, (diffSec + 59L) / 60L);
            tvYouGap.setText(minsNeeded + "m to beat #" + (myRank - 1) + " (" + ahead.name + ")");
        } else {
            tvYouGap.setText("Switch filter to All or " + myExam + " to see your rank");
        }

        tvRankEmptyState.setVisibility(merged.isEmpty() ? View.VISIBLE : View.GONE);
        challengerAdapter.submit(merged, nowEpoch);
    }

    private void showProfileDialog() {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * d);
        container.setPadding(pad, pad, pad, pad);

        LinearLayout cloudHeader = new LinearLayout(this);
        cloudHeader.setOrientation(LinearLayout.VERTICAL);
        cloudHeader.setBackgroundResource(R.drawable.bg_amoled_card);
        cloudHeader.setPadding((int) (14 * d), (int) (12 * d), (int) (14 * d), (int) (12 * d));

        TextView tvSyncHeader = new TextView(this);
        tvSyncHeader.setText(cloudSync.getFormattedSyncStatus());
        tvSyncHeader.setTextSize(11f);
        tvSyncHeader.setTextColor(getColorForSyncState(cloudSync.getSyncState()));
        cloudHeader.addView(tvSyncHeader);

        TextView tvPrivateEmail = new TextView(this);
        tvPrivateEmail.setText("Private Cloud Email: " + AccountIdentity.maskEmailForPrivateDisplay(prefs.getUserEmail()) + " (hidden from others)");
        tvPrivateEmail.setTextSize(10.5f);
        tvPrivateEmail.setTextColor(ContextCompat.getColor(this, R.color.text_muted));
        tvPrivateEmail.setPadding(0, (int) (4 * d), 0, 0);
        cloudHeader.addView(tvPrivateEmail);

        TextView tvSwitchEmailLink = new TextView(this);
        tvSwitchEmailLink.setText("SWITCH LINKED EMAIL  →");
        tvSwitchEmailLink.setTextSize(11f);
        tvSwitchEmailLink.setLetterSpacing(0.1f);
        tvSwitchEmailLink.setTextColor(ContextCompat.getColor(this, R.color.accent_white));
        tvSwitchEmailLink.setPadding(0, (int) (8 * d), 0, (int) (4 * d));
        cloudHeader.addView(tvSwitchEmailLink);

        TextView tvReplayGuideLink = new TextView(this);
        tvReplayGuideLink.setText("REPLAY APP GUIDE  →");
        tvReplayGuideLink.setTextSize(11f);
        tvReplayGuideLink.setLetterSpacing(0.1f);
        tvReplayGuideLink.setTextColor(ContextCompat.getColor(this, R.color.accent_emerald));
        tvReplayGuideLink.setPadding(0, (int) (6 * d), 0, (int) (2 * d));
        cloudHeader.addView(tvReplayGuideLink);

        TextView tvCheckUpdatesLink = new TextView(this);
        tvCheckUpdatesLink.setText("CHECK FOR UPDATES  →");
        tvCheckUpdatesLink.setTextSize(11f);
        tvCheckUpdatesLink.setLetterSpacing(0.1f);
        tvCheckUpdatesLink.setTextColor(ContextCompat.getColor(this, R.color.accent_white));
        tvCheckUpdatesLink.setPadding(0, (int) (8 * d), 0, (int) (2 * d));
        cloudHeader.addView(tvCheckUpdatesLink);

        TextView tvSupportDevLink = null;
        if (!SupportDeveloperManager.isSupportHiddenByPayment(prefs)) {
            tvSupportDevLink = new TextView(this);
            tvSupportDevLink.setText("SUPPORT DEVELOPER  →");
            tvSupportDevLink.setTextSize(11f);
            tvSupportDevLink.setLetterSpacing(0.1f);
            tvSupportDevLink.setTextColor(ContextCompat.getColor(this, R.color.accent_amber));
            tvSupportDevLink.setPadding(0, (int) (8 * d), 0, (int) (2 * d));
            cloudHeader.addView(tvSupportDevLink);
        }

        container.addView(cloudHeader);

        EditText etProfileId = new EditText(this);
        etProfileId.setHint("Profile ID (e.g. ZF-AYUSH)");
        etProfileId.setText(prefs.getOrCreateLocalProfileId());
        etProfileId.setSingleLine(true);
        LinearLayout.LayoutParams idLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        idLp.topMargin = (int) (12 * d);
        etProfileId.setLayoutParams(idLp);
        container.addView(etProfileId);

        EditText etNick = new EditText(this);
        etNick.setHint("Unique Username (3–24 chars, no email)");
        etNick.setText(prefs.getUserNickname());
        etNick.setSingleLine(true);
        LinearLayout.LayoutParams nickLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nickLp.topMargin = (int) (10 * d);
        etNick.setLayoutParams(nickLp);
        container.addView(etNick);

        TextView tvProfileError = new TextView(this);
        tvProfileError.setTextSize(11.5f);
        tvProfileError.setTextColor(ContextCompat.getColor(this, R.color.accent_rose));
        tvProfileError.setVisibility(View.GONE);
        LinearLayout.LayoutParams errLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        errLp.topMargin = (int) (6 * d);
        tvProfileError.setLayoutParams(errLp);
        container.addView(tvProfileError);

        Spinner spExam = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, USER_EXAMS);
        spExam.setAdapter(adapter);
        for (int i = 0; i < USER_EXAMS.length; i++) {
            if (USER_EXAMS[i].equalsIgnoreCase(prefs.getUserExam())) {
                spExam.setSelection(i);
                break;
            }
        }
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spLp.topMargin = (int) (12 * d);
        spExam.setLayoutParams(spLp);
        container.addView(spExam);

        SwitchMaterial swGhost = new SwitchMaterial(this);
        swGhost.setText("Ghost Mode (Hide from public board, keep Cloud Save)");
        swGhost.setChecked(prefs.isGhostMode());
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swLp.topMargin = (int) (12 * d);
        swGhost.setLayoutParams(swLp);
        container.addView(swGhost);

        AlertDialog profileDialog = new AlertDialog.Builder(this, R.style.Theme_ZenFlip_Dialog)
                .setTitle("Your Challenger ID")
                .setView(container)
                .setPositiveButton("Save", null)
                .setNeutralButton("Cloud Sync", (d2, w2) -> showFirebaseSetupDialog())
                .setNegativeButton("Cancel", null)
                .create();

        LiquidGlassHelper.setBackdropBlur(rootContainer, true, 10f);
        profileDialog.setOnDismissListener(dlg -> LiquidGlassHelper.setBackdropBlur(rootContainer, false, 0f));

        tvSwitchEmailLink.setOnClickListener(v -> {
            profileDialog.dismiss();
            showSwitchEmailDialog();
        });

        tvReplayGuideLink.setOnClickListener(v -> {
            profileDialog.dismiss();
            uiHandler.postDelayed(this::startSpotlightTutorial, 180L);
        });

        tvCheckUpdatesLink.setOnClickListener(v -> {
            profileDialog.dismiss();
            uiHandler.postDelayed(() -> checkForAppUpdateInBackground(true), 180L);
        });

        if (tvSupportDevLink != null) {
            tvSupportDevLink.setOnClickListener(v -> {
                profileDialog.dismiss();
                uiHandler.postDelayed(this::showSupportDeveloperPage, 180L);
            });
        }

        profileDialog.setOnShowListener(dlg -> {
            android.widget.Button btnSave = profileDialog.getButton(AlertDialog.BUTTON_POSITIVE);
            btnSave.setOnClickListener(v -> {
                String candidateName = AccountIdentity.cleanDisplayUsername(etNick.getText().toString());
                String localErr = AccountIdentity.validateUsernameLocally(candidateName);
                if (localErr != null) {
                    tvProfileError.setText(localErr);
                    tvProfileError.setVisibility(View.VISIBLE);
                    ZenMotion.shakeHorizontal(etNick);
                    return;
                }

                tvProfileError.setVisibility(View.GONE);
                btnSave.setEnabled(false);
                btnSave.setText("Checking...");

                cloudSync.updateProfileWithUniqueUsername(
                        etProfileId.getText().toString(),
                        candidateName,
                        USER_EXAMS[spExam.getSelectedItemPosition()],
                        swGhost.isChecked(),
                        (success, usernameTaken, msg) -> {
                            if (isFinishing() || isDestroyed()) return;
                            if (!success) {
                                btnSave.setEnabled(true);
                                btnSave.setText("Save");
                                tvProfileError.setText(msg != null && !msg.isEmpty() ? msg : "Username unavailable.");
                                tvProfileError.setVisibility(View.VISIBLE);
                                ZenMotion.shakeHorizontal(etNick);
                                return;
                            }
                            if (profileDialog.isShowing()) {
                                profileDialog.dismiss();
                            }
                            refreshChallengersView();
                            Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
                        }
                );
            });
        });

        profileDialog.show();
    }

    private void showSwitchEmailDialog() {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * d);
        container.setPadding(pad, pad, pad, pad);

        TextView tvNotice = new TextView(this);
        tvNotice.setText("Current private email: " + AccountIdentity.maskEmailForPrivateDisplay(prefs.getUserEmail())
                + "\n\nEnter another email to load its saved progress. Leave username blank if that email already has a ZenFlip profile, or type a unique username for a new account.");
        tvNotice.setTextSize(12f);
        tvNotice.setTextColor(ContextCompat.getColor(this, R.color.text_secondary));
        container.addView(tvNotice);

        EditText etNewEmail = new EditText(this);
        etNewEmail.setHint("Email address (private)");
        etNewEmail.setInputType(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        etNewEmail.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (14 * d);
        etNewEmail.setLayoutParams(lp);
        container.addView(etNewEmail);

        EditText etNewUsername = new EditText(this);
        etNewUsername.setHint("Unique username (optional if returning email)");
        etNewUsername.setSingleLine(true);
        LinearLayout.LayoutParams lpUser = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpUser.topMargin = (int) (10 * d);
        etNewUsername.setLayoutParams(lpUser);
        container.addView(etNewUsername);

        TextView tvSwitchErr = new TextView(this);
        tvSwitchErr.setTextSize(11.5f);
        tvSwitchErr.setTextColor(ContextCompat.getColor(this, R.color.accent_rose));
        tvSwitchErr.setVisibility(View.GONE);
        LinearLayout.LayoutParams lpErr = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpErr.topMargin = (int) (8 * d);
        tvSwitchErr.setLayoutParams(lpErr);
        container.addView(tvSwitchErr);

        AlertDialog switchDialog = new AlertDialog.Builder(this, R.style.Theme_ZenFlip_Dialog)
                .setTitle("Switch Cloud Save Email")
                .setView(container)
                .setPositiveButton("Switch & Restore", null)
                .setNegativeButton("Cancel", null)
                .create();

        LiquidGlassHelper.setBackdropBlur(rootContainer, true, 10f);
        switchDialog.setOnDismissListener(dlg -> LiquidGlassHelper.setBackdropBlur(rootContainer, false, 0f));

        switchDialog.setOnShowListener(dlg -> {
            android.widget.Button btnSwitch = switchDialog.getButton(AlertDialog.BUTTON_POSITIVE);
            btnSwitch.setOnClickListener(v -> {
                String norm = AccountIdentity.normalizeEmail(etNewEmail.getText().toString());
                if (!AccountIdentity.isValidEmail(norm)) {
                    tvSwitchErr.setText("Please enter a valid email address.");
                    tvSwitchErr.setVisibility(View.VISIBLE);
                    ZenMotion.shakeHorizontal(etNewEmail);
                    return;
                }
                String optUser = AccountIdentity.cleanDisplayUsername(etNewUsername.getText().toString());
                if (!optUser.isEmpty()) {
                    String err = AccountIdentity.validateUsernameLocally(optUser);
                    if (err != null) {
                        tvSwitchErr.setText(err);
                        tvSwitchErr.setVisibility(View.VISIBLE);
                        ZenMotion.shakeHorizontal(etNewUsername);
                        return;
                    }
                }
                if (norm.equals(prefs.getUserEmail()) && optUser.isEmpty()) {
                    cloudSync.forceRetrySync(prefs.isSessionRunning());
                    switchDialog.dismiss();
                    Toast.makeText(this, "Refreshing cloud sync...", Toast.LENGTH_SHORT).show();
                    return;
                }

                tvSwitchErr.setVisibility(View.GONE);
                btnSwitch.setEnabled(false);
                btnSwitch.setText("Checking...");

                cloudSync.onboardWithEmailAndUsername(norm, optUser, true, (success, usernameTaken, msg) -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (!success) {
                        btnSwitch.setEnabled(true);
                        btnSwitch.setText("Switch & Restore");
                        tvSwitchErr.setText(msg != null && !msg.isEmpty() ? msg : "Could not switch account.");
                        tvSwitchErr.setVisibility(View.VISIBLE);
                        return;
                    }
                    if (switchDialog.isShowing()) {
                        switchDialog.dismiss();
                    }
                    syncSettingsWidgetsFromPrefs();
                    refreshChallengersView();
                    Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
                });
            });
        });

        switchDialog.show();
    }

    private void showFirebaseSetupDialog() {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * d);
        container.setPadding(pad, pad, pad, pad);

        EditText etUrl = new EditText(this);
        etUrl.setHint("https://your-project-default-rtdb.firebaseio.com");
        etUrl.setText(prefs.getFirebaseDbUrl());
        etUrl.setSingleLine(true);
        container.addView(etUrl);

        EditText etKey = new EditText(this);
        etKey.setHint("Firebase Web API Key (AIza...)");
        etKey.setText(prefs.getFirebaseApiKey());
        etKey.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (10 * d);
        etKey.setLayoutParams(lp);
        container.addView(etKey);

        AlertDialog fbDialog = new AlertDialog.Builder(this, R.style.Theme_ZenFlip_Dialog)
                .setTitle("Optional Firebase RTDB Sync")
                .setView(container)
                .setPositiveButton("Connect", (dialog, which) -> {
                    cloudSync.reconfigureManualFirebase(
                            etUrl.getText().toString(),
                            etKey.getText().toString()
                    );
                    Toast.makeText(this, "Connecting & syncing with Firebase RTDB...", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .create();

        LiquidGlassHelper.setBackdropBlur(rootContainer, true, 10f);
        fbDialog.setOnDismissListener(dlg -> LiquidGlassHelper.setBackdropBlur(rootContainer, false, 0f));
        fbDialog.show();
    }

    // ==================== ADAPTERS ====================

    private static class AppEntry {
        final String label;
        final String packageName;
        final Drawable icon;
        final long todayUsageMs;

        AppEntry(String label, String packageName, Drawable icon, long todayUsageMs) {
            this.label = label;
            this.packageName = packageName;
            this.icon = icon;
            this.todayUsageMs = todayUsageMs;
        }
    }

    private class AppListAdapter extends RecyclerView.Adapter<AppListAdapter.VH> {
        private final List<AppEntry> full = new ArrayList<>();
        private final List<AppEntry> visible = new ArrayList<>();

        void setItems(List<AppEntry> items) {
            full.clear();
            full.addAll(items);
            filter(etSearchApps != null ? etSearchApps.getText().toString() : "");
        }

        void filter(String query) {
            String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
            visible.clear();
            Set<String> blocked = prefs.getBlockedApps();
            Map<String, Integer> limits = prefs.getAppDailyLimitsMinutes();

            for (AppEntry e : full) {
                if (q.isEmpty() || e.label.toLowerCase(Locale.US).contains(q)
                        || e.packageName.toLowerCase(Locale.US).contains(q)) {
                    visible.add(e);
                }
            }

            Collections.sort(visible, (a, b) -> {
                boolean ab = blocked.contains(a.packageName) || limits.containsKey(a.packageName);
                boolean bb = blocked.contains(b.packageName) || limits.containsKey(b.packageName);
                if (ab != bb) return ab ? -1 : 1;
                if (a.todayUsageMs != b.todayUsageMs) return Long.compare(b.todayUsageMs, a.todayUsageMs);
                return a.label.compareToIgnoreCase(b.label);
            });
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_app_row, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            AppEntry item = visible.get(position);
            holder.tvName.setText(item.label);
            holder.ivIcon.setImageDrawable(item.icon);

            String usageText = UsageStatsHelper.hasUsageStatsPermission(MainActivity.this)
                    ? UsageStatsHelper.formatDurationShort(item.todayUsageMs) + " today"
                    : "Grant Usage Access for time";
            holder.tvUsage.setText(usageText);

            int limitMins = prefs.getAppDailyLimitMinutes(item.packageName);
            if (limitMins > 0) {
                holder.btnLimit.setText(limitMins + "m");
                holder.btnLimit.setTextColor(ContextCompat.getColor(MainActivity.this, R.color.accent_amber));
                holder.btnLimit.setBackgroundResource(R.drawable.bg_badge_amber);
            } else {
                holder.btnLimit.setText("LIMIT");
                holder.btnLimit.setTextColor(ContextCompat.getColor(MainActivity.this, R.color.text_secondary));
                holder.btnLimit.setBackgroundResource(R.drawable.bg_ghost_pill);
            }
            ZenMotion.attachSpringPress(holder.btnLimit, 0.94f, true);
            holder.btnLimit.setOnClickListener(v -> showAppLimitDialog(item));

            holder.swBlock.setOnCheckedChangeListener(null);
            holder.swBlock.setChecked(prefs.getBlockedApps().contains(item.packageName));
            holder.swBlock.setOnCheckedChangeListener((btn, isChecked) -> {
                ZenMotion.performTickHaptic(btn);
                prefs.setAppBlocked(item.packageName, isChecked);
            });
        }

        @Override
        public int getItemCount() {
            return visible.size();
        }

        class VH extends RecyclerView.ViewHolder {
            final ImageView ivIcon;
            final TextView tvName, tvUsage, btnLimit;
            final SwitchMaterial swBlock;

            VH(@NonNull View itemView) {
                super(itemView);
                ivIcon = itemView.findViewById(R.id.ivAppIcon);
                tvName = itemView.findViewById(R.id.tvAppName);
                tvUsage = itemView.findViewById(R.id.tvAppUsage);
                btnLimit = itemView.findViewById(R.id.btnAppLimit);
                swBlock = itemView.findViewById(R.id.switchBlockApp);
            }
        }
    }

    private class ChallengerAdapter extends RecyclerView.Adapter<ChallengerAdapter.VH> {
        private List<ChallengerEntry> items = new ArrayList<>();
        private long nowEpoch = System.currentTimeMillis() / 1000L;

        void submit(List<ChallengerEntry> list, long nowEpochSeconds) {
            this.items = list;
            this.nowEpoch = nowEpochSeconds;
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_challenger_row, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            ChallengerEntry item = items.get(position);
            boolean activeLive = item.isActivelyLive(nowEpoch);

            holder.tvRank.setText("#" + (position + 1));
            if (position == 0) {
                holder.tvRank.setTextColor(ContextCompat.getColor(MainActivity.this, R.color.podium_gold));
            } else if (position == 1) {
                holder.tvRank.setTextColor(ContextCompat.getColor(MainActivity.this, R.color.podium_silver));
            } else if (position == 2) {
                holder.tvRank.setTextColor(ContextCompat.getColor(MainActivity.this, R.color.podium_bronze));
            } else {
                holder.tvRank.setTextColor(ContextCompat.getColor(MainActivity.this, R.color.text_secondary));
            }

            holder.tvName.setText(item.name);
            holder.tvExam.setText(item.exam + (item.profileId.isEmpty() ? "" : ("  •  " + item.profileId)));
            holder.dot.setBackgroundResource(activeLive ? R.drawable.bg_live_dot : R.drawable.bg_offline_dot);

            if (activeLive) {
                holder.tvTag.setText("STUDYING");
                holder.tvTag.setTextColor(ContextCompat.getColor(MainActivity.this, R.color.accent_emerald));
                holder.tvTag.setBackgroundResource(R.drawable.bg_badge_emerald);
            } else {
                holder.tvTag.setText("OFFLINE");
                holder.tvTag.setTextColor(ContextCompat.getColor(MainActivity.this, R.color.text_muted));
                holder.tvTag.setBackgroundResource(R.drawable.bg_badge_neutral);
            }

            long liveSec = item.getLiveSeconds(nowEpoch);
            holder.tvTime.setText(UsageStatsHelper.formatSecondsCompact(liveSec));
            holder.tvName.setTextColor(ContextCompat.getColor(MainActivity.this,
                    item.isCurrentUser ? R.color.accent_emerald : R.color.text_primary));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        class VH extends RecyclerView.ViewHolder {
            final TextView tvRank, tvName, tvExam, tvTag, tvTime;
            final View dot;

            VH(@NonNull View itemView) {
                super(itemView);
                tvRank = itemView.findViewById(R.id.tvRankPos);
                dot = itemView.findViewById(R.id.viewStatusDot);
                tvName = itemView.findViewById(R.id.tvChallengerName);
                tvExam = itemView.findViewById(R.id.tvChallengerExam);
                tvTag = itemView.findViewById(R.id.tvChallengerTag);
                tvTime = itemView.findViewById(R.id.tvChallengerTime);
            }
        }
    }
}
